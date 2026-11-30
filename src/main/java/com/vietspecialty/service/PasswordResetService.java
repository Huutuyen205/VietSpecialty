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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * Quên mật khẩu bằng email.
 * - Token ngẫu nhiên 256 bit, dùng một lần, có hạn; chỉ lưu SHA-256 trong CSDL.
 * - Yêu cầu luôn cho cùng một kết quả dù email có tồn tại hay không (không dò được email); email gửi bất đồng bộ
 *   để thời gian phản hồi không lộ email tồn tại.
 * - Giới hạn số lần yêu cầu mỗi giờ cho mỗi tài khoản; cấp token mới thì vô hiệu token cũ.
 * - Đặt lại thành công: đổi mật khẩu, vô hiệu mọi token, hủy mọi phiên đăng nhập đang có của tài khoản.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PasswordResetService {

    public static final String INVALID_LINK_MESSAGE = "Liên kết đặt lại mật khẩu không hợp lệ hoặc đã hết hạn. Vui lòng yêu cầu liên kết mới.";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final PasswordResetTokenRepository tokenRepository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AppProperties appProperties;
    private final SessionInvalidator sessionInvalidator;
    private final ObjectProvider<PasswordResetMailer> mailerProvider;
    private final ObjectProvider<Executor> mailExecutorProvider;

    /** Gửi (nếu có thể) liên kết đặt lại. Không bao giờ báo email có tồn tại hay không. */
    @Transactional
    public void requestReset(String rawEmail) {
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

        String token = newToken();
        int ttl = appProperties.getPasswordReset().getTokenTtlMinutes();
        tokenRepository.save(PasswordResetToken.builder()
                .user(user)
                .tokenHash(sha256(token))
                .expiresAt(now.plusMinutes(ttl))
                .build());

        String link = trimTrailingSlash(appProperties.getBaseUrl()) + "/reset-password?token=" + token;
        String toEmail = user.getEmail();
        String fullName = user.getFullName();
        Runnable send = () -> {
            try {
                PasswordResetMailer mailer = mailerProvider.getIfAvailable(() -> new LoggingPasswordResetMailer(appProperties));
                mailer.sendResetLink(toEmail, fullName, link, ttl);
            } catch (Exception e) {
                // Lỗi gửi mail không được lộ ra người dùng (cũng sẽ lộ email tồn tại)
                log.error("Gửi email đặt lại mật khẩu thất bại: {}", e.getMessage());
            }
        };
        Executor executor = mailExecutorProvider.getIfUnique();
        if (executor != null) {
            CompletableFuture.runAsync(send, executor);
        } else {
            CompletableFuture.runAsync(send);
        }
    }

    /** Token còn dùng được (tồn tại, chưa dùng, chưa hết hạn, tài khoản đang hoạt động)? */
    @Transactional(readOnly = true)
    public boolean isTokenUsable(String token) {
        if (token == null || token.isBlank() || token.length() > 100) {
            return false;
        }
        return tokenRepository.findByTokenHash(sha256(token))
                .filter(t -> usable(t, LocalDateTime.now()))
                .isPresent();
    }

    @Transactional
    public void resetPassword(String token, String newPassword, String confirmPassword) {
        if (newPassword == null || newPassword.length() < 8 || newPassword.length() > 64) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Mật khẩu mới phải từ 8 đến 64 ký tự");
        }
        if (!newPassword.equals(confirmPassword)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Mật khẩu nhập lại không khớp");
        }
        if (token == null || token.isBlank() || token.length() > 100) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, INVALID_LINK_MESSAGE);
        }

        // Khóa dòng token: hai yêu cầu đồng thời chỉ một yêu cầu thành công
        LocalDateTime now = LocalDateTime.now();
        PasswordResetToken t = tokenRepository.findByTokenHashForUpdate(sha256(token))
                .filter(x -> usable(x, now))
                .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_ERROR, INVALID_LINK_MESSAGE));

        User user = t.getUser();
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        user.setPasswordSet(true);
        userRepository.save(user);

        tokenRepository.invalidateAllForUser(user.getId(), now);
        sessionInvalidator.invalidateUserSessions(user.getId());
        log.info("Đặt lại mật khẩu thành công cho userId={}", user.getId());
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

    static String sha256(String value) {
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
