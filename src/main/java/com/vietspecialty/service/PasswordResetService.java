package com.vietspecialty.service;

import com.vietspecialty.config.AppProperties;
import com.vietspecialty.domain.entity.PasswordResetToken;
import com.vietspecialty.domain.entity.User;
import com.vietspecialty.domain.enums.UserStatus;
import com.vietspecialty.exception.BusinessException;
import com.vietspecialty.exception.ErrorCode;
import com.vietspecialty.repository.PasswordResetTokenRepository;
import com.vietspecialty.repository.UserRepository;
import com.vietspecialty.security.SessionInvalidator;
import com.vietspecialty.service.mail.LoggingPasswordResetMailer;
import com.vietspecialty.service.mail.PasswordResetMailer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * Quên mật khẩu bằng email (gồm cả liên kết 256 bit và mã xác nhận 6 chữ số trên cùng một dòng token).
 * - Token liên kết lưu SHA-256 (hiệu lực 30 phút); mã 6 chữ số lưu BCrypt qua PasswordEncoder (hiệu lực 10 phút).
 * - Dùng một trong hai sẽ vô hiệu cả hai; yêu cầu mới vô hiệu các mã/liên kết cũ.
 * - Mã 6 số cho phép tối đa 5 lần nhập sai (commit bộ đếm kể cả khi ném lỗi, có khóa dòng chống đua song song);
 *   hết 5 lần mã bị vô hiệu nhưng liên kết vẫn còn dùng được.
 * - Số phép tính PasswordEncoder không đổi giữa các nhánh để tránh rò rỉ thời gian.
 */
@Slf4j
@Service
public class PasswordResetService {

    public static final String INVALID_LINK_MESSAGE = "Liên kết đặt lại mật khẩu không hợp lệ hoặc đã hết hạn. Vui lòng yêu cầu liên kết mới.";
    public static final String INVALID_CODE_MESSAGE = "Mã xác nhận không hợp lệ hoặc đã hết hạn. Vui lòng kiểm tra lại hoặc yêu cầu mã mới.";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final PasswordResetTokenRepository tokenRepository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AppProperties appProperties;
    private final SessionInvalidator sessionInvalidator;
    private final ObjectProvider<PasswordResetMailer> mailerProvider;
    private final ObjectProvider<Executor> mailExecutorProvider;
    private final PlatformTransactionManager transactionManager;
    private final String dummyCodeHash;

    private volatile Supplier<String> codeGenerator = PasswordResetService::newSixDigitCode;

    public PasswordResetService(
            PasswordResetTokenRepository tokenRepository,
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            AppProperties appProperties,
            SessionInvalidator sessionInvalidator,
            ObjectProvider<PasswordResetMailer> mailerProvider,
            ObjectProvider<Executor> mailExecutorProvider,
            PlatformTransactionManager transactionManager
    ) {
        this.tokenRepository = tokenRepository;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.appProperties = appProperties;
        this.sessionInvalidator = sessionInvalidator;
        this.mailerProvider = mailerProvider;
        this.mailExecutorProvider = mailExecutorProvider;
        this.transactionManager = transactionManager;
        this.dummyCodeHash = passwordEncoder.encode("000000");
    }

    /** Kiểm tra hệ thống đã cấu hình bộ gửi email thật hay chưa (chỉ phụ thuộc cấu hình, không phụ thuộc tài khoản). */
    public boolean isMailConfigured() {
        return resolveMailer().isConfigured();
    }

    public int tokenTtlMinutes() {
        return appProperties.getPasswordReset().getTokenTtlMinutes();
    }

    public int codeTtlMinutes() {
        return appProperties.getPasswordReset().getCodeTtlMinutes();
    }

    public int maxCodeAttemptsPerIpPerHour() {
        return appProperties.getPasswordReset().getMaxCodeAttemptsPerIpPerHour();
    }

    /** Gửi (nếu có thể) email gồm liên kết + mã 6 chữ số. Không bao giờ lộ email có tồn tại hay không. */
    @Transactional
    public void requestReset(String rawEmail) {
        // Băm mã trước khi tra cứu tài khoản để mọi nhánh thực hiện đúng 1 phép tính PasswordEncoder
        String code = codeGenerator.get();
        String codeHash = passwordEncoder.encode(code);

        String email = rawEmail == null ? "" : rawEmail.trim().toLowerCase(Locale.ROOT);
        if (email.isEmpty() || email.length() > 150) {
            return;
        }
        User user = userRepository.findByEmailIgnoreCase(email).orElse(null);
        if (user == null || user.getStatus() != UserStatus.ACTIVE) {
            log.info("Yêu cầu quên mật khẩu cho email không có tài khoản hoạt động (bỏ qua, phản hồi như bình thường)");
            return;
        }

        LocalDateTime now = LocalDateTime.now();
        int maxPerHour = appProperties.getPasswordReset().getMaxRequestsPerHour();
        if (tokenRepository.countByUserIdAndCreatedAtAfter(user.getId(), now.minusHours(1)) >= maxPerHour) {
            log.warn("Vượt giới hạn {} yêu cầu/giờ đặt lại mật khẩu cho userId={}", maxPerHour, user.getId());
            return;
        }

        tokenRepository.invalidateAllForUser(user.getId(), now);
        User tokenOwner = Optional.ofNullable(userRepository.getReferenceById(user.getId())).orElse(user);

        String token = newToken();
        int tokenTtl = appProperties.getPasswordReset().getTokenTtlMinutes();
        int codeTtl = appProperties.getPasswordReset().getCodeTtlMinutes();
        tokenRepository.save(PasswordResetToken.builder()
                .user(tokenOwner)
                .tokenHash(sha256(token))
                .codeHash(codeHash)
                .expiresAt(now.plusMinutes(tokenTtl))
                .codeExpiresAt(now.plusMinutes(codeTtl))
                .codeAttempts(0)
                .build());

        String link = trimTrailingSlash(appProperties.getBaseUrl()) + "/reset-password?token=" + token;
        String toEmail = user.getEmail();
        String fullName = user.getFullName();
        Runnable send = () -> {
            try {
                resolveMailer().sendResetEmail(toEmail, fullName, link, code, tokenTtl, codeTtl);
            } catch (Exception e) {
                log.error("Gửi email đặt lại mật khẩu thất bại ({})", e.getClass().getSimpleName());
            }
        };
        Executor executor = mailExecutorProvider.getIfUnique();
        if (executor != null) {
            CompletableFuture.runAsync(send, executor);
        } else {
            CompletableFuture.runAsync(send);
        }
    }

    /** Token liên kết còn dùng được (tồn tại, chưa dùng, chưa hết hạn, tài khoản đang hoạt động)? */
    @Transactional(readOnly = true)
    public boolean isTokenUsable(String token) {
        if (token == null || token.isBlank() || token.length() > 100) {
            return false;
        }
        return tokenRepository.findByTokenHash(sha256(token))
                .filter(t -> usable(t, LocalDateTime.now()))
                .isPresent();
    }

    /** Đặt lại mật khẩu bằng liên kết token trong email. */
    @Transactional
    public void resetPassword(String token, String newPassword, String confirmPassword) {
        validateNewPassword(newPassword, confirmPassword);
        if (token == null || token.isBlank() || token.length() > 100) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, INVALID_LINK_MESSAGE);
        }

        LocalDateTime now = LocalDateTime.now();
        PasswordResetToken t = tokenRepository.findByTokenHashForUpdate(sha256(token))
                .filter(x -> usable(x, now))
                .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_ERROR, INVALID_LINK_MESSAGE));

        completePasswordReset(t.getUser(), newPassword, now);
    }

    /**
     * Đặt lại mật khẩu bằng email + mã xác nhận 6 chữ số.
     * - Kiểm tra quy tắc mật khẩu TRƯỚC để mật khẩu quá ngắn/không khớp không làm mất lượt thử mã.
     * - Khóa dòng PESSIMISTIC_WRITE và commit bộ đếm nhập sai trước khi ném BusinessException.
     */
    public void resetPasswordWithCode(String rawEmail, String rawCode, String newPassword, String confirmPassword) {
        validateNewPassword(newPassword, confirmPassword);

        String email = rawEmail == null ? "" : rawEmail.trim().toLowerCase(Locale.ROOT);
        String code = rawCode == null ? "" : rawCode.trim().replace(" ", "");
        boolean validEmailShape = !email.isEmpty() && email.length() <= 150;
        boolean validCodeShape = code.matches("^\\d{6}$");
        String candidateForMatch = validCodeShape ? code : "000000";

        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        Boolean succeeded = tx.execute(status -> {
            User lookupUser = validEmailShape
                    ? userRepository.findByEmailIgnoreCase(email).orElse(null)
                    : null;
            List<PasswordResetToken> rows = (lookupUser != null && lookupUser.getStatus() == UserStatus.ACTIVE)
                    ? tokenRepository.findActiveByUserIdForUpdate(lookupUser.getId())
                    : List.of();
            PasswordResetToken t = rows.isEmpty() ? null : rows.get(0);
            LocalDateTime now = LocalDateTime.now();
            int maxAttempts = appProperties.getPasswordReset().getCodeMaxAttempts();

            boolean codeUsable = t != null
                    && t.getUsedAt() == null
                    && t.getExpiresAt().isAfter(now)
                    && lookupUser != null
                    && lookupUser.getStatus() == UserStatus.ACTIVE
                    && t.getCodeHash() != null
                    && t.getCodeExpiresAt() != null
                    && t.getCodeExpiresAt().isAfter(now)
                    && t.getCodeAttempts() < maxAttempts;

            String targetHash = codeUsable ? t.getCodeHash() : dummyCodeHash;
            boolean hashMatched = passwordEncoder.matches(candidateForMatch, targetHash);

            if (codeUsable && validCodeShape && hashMatched) {
                completePasswordReset(lookupUser, newPassword, now);
                return true;
            }
            if (codeUsable) {
                t.setCodeAttempts(t.getCodeAttempts() + 1);
                tokenRepository.saveAndFlush(t);
            }
            return false;
        });

        if (!Boolean.TRUE.equals(succeeded)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, INVALID_CODE_MESSAGE);
        }
    }

    private void validateNewPassword(String newPassword, String confirmPassword) {
        if (newPassword == null || newPassword.length() < 8 || newPassword.length() > 64) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Mật khẩu mới phải từ 8 đến 64 ký tự");
        }
        if (!newPassword.equals(confirmPassword)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Mật khẩu nhập lại không khớp");
        }
    }

    private void completePasswordReset(User user, String newPassword, LocalDateTime now) {
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        user.setPasswordSet(true);
        userRepository.save(user);

        tokenRepository.invalidateAllForUser(user.getId(), now);
        sessionInvalidator.invalidateUserSessions(user.getId());
        log.info("Đặt lại mật khẩu thành công cho userId={}", user.getId());
    }

    private PasswordResetMailer resolveMailer() {
        return mailerProvider.getIfAvailable(() -> new LoggingPasswordResetMailer(appProperties));
    }

    void setCodeGeneratorForTesting(Supplier<String> generator) {
        this.codeGenerator = generator != null ? generator : PasswordResetService::newSixDigitCode;
    }

    private static boolean usable(PasswordResetToken t, LocalDateTime now) {
        return t.getUsedAt() == null
                && t.getExpiresAt().isAfter(now)
                && t.getUser() != null
                && t.getUser().getStatus() == UserStatus.ACTIVE;
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String newSixDigitCode() {
        return String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
    }

    public static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String trimTrailingSlash(String s) {
        return s != null && s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }
}
