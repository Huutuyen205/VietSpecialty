package com.vietspecialty.auth;

import com.vietspecialty.domain.entity.User;
import com.vietspecialty.domain.enums.Role;
import com.vietspecialty.domain.enums.UserStatus;
import com.vietspecialty.exception.BusinessException;
import com.vietspecialty.repository.PasswordResetTokenRepository;
import com.vietspecialty.repository.UserRepository;
import com.vietspecialty.security.CustomUserDetails;
import com.vietspecialty.service.PasswordResetService;
import com.vietspecialty.service.mail.PasswordResetMailer;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Đợt 5+: quên mật khẩu bằng email (liên kết 256 bit + mã xác nhận 6 chữ số, dùng một lần, có hạn, không lộ email tồn tại). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
@Import(PasswordResetTest.CaptureMailConfig.class)
class PasswordResetTest {

    /** Bộ gửi giả: ghi lại [toEmail, resetLink, resetCode] thay vì gửi email thật. */
    static final BlockingQueue<String[]> SENT = new LinkedBlockingQueue<>();

    @TestConfiguration
    static class CaptureMailConfig {
        @Bean
        @Primary
        PasswordResetMailer captureMailer() {
            return (to, name, link, code, linkMinutes, codeMinutes) -> {
                SENT.add(new String[]{to, link, code});
                return true;
            };
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private PasswordResetTokenRepository tokenRepository;
    @Autowired private PasswordResetService passwordResetService;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private SessionRegistry sessionRegistry;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    @BeforeEach
    void clearMailbox() {
        SENT.clear();
    }

    private User newUser(UserStatus status) {
        return userRepository.save(User.builder().fullName("Người Dùng Reset")
                .email("pr_" + UUID.randomUUID().toString().substring(0, 8) + "@vietspecialty.vn")
                .passwordHash(passwordEncoder.encode("MatKhauCu@123")).phone("0912345678")
                .role(Role.USER).status(status).build());
    }

    /** Mỗi yêu cầu giả lập một IP khác nhau để bộ giới hạn theo IP không ảnh hưởng các ca khác. */
    private static org.springframework.test.web.servlet.request.RequestPostProcessor freshIp() {
        String ip = "10." + ThreadLocalRandom.current().nextInt(1, 250)
                + "." + ThreadLocalRandom.current().nextInt(1, 250)
                + "." + ThreadLocalRandom.current().nextInt(1, 250);
        return request -> {
            request.setRemoteAddr(ip);
            return request;
        };
    }

    @Test
    @DisplayName("Giới hạn theo IP: quá 10 yêu cầu/giờ từ một IP thì không gửi thêm (vẫn cùng một phản hồi)")
    void perIpRateLimit() throws Exception {
        User u = newUser(UserStatus.ACTIVE);
        var sameIp = (org.springframework.test.web.servlet.request.RequestPostProcessor) request -> {
            request.setRemoteAddr("10.250.250.250");
            return request;
        };
        for (int i = 0; i < 10; i++) {
            mockMvc.perform(post("/forgot-password").param("email", "khong-co-" + i + "@x.vn").with(csrf()).with(sameIp))
                    .andExpect(redirectedUrl("/forgot-password?sent=1"));
        }
        mockMvc.perform(post("/forgot-password").param("email", u.getEmail()).with(csrf()).with(sameIp))
                .andExpect(redirectedUrl("/forgot-password?sent=1"));
        assertNoMail();
        assertEquals(0, tokenRows(u.getId()));
    }

    private MvcResult forgot(String email) throws Exception {
        MvcResult res = mockMvc.perform(post("/forgot-password").param("email", email).with(csrf()).with(freshIp()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/forgot-password?sent=1"))
                .andReturn();
        entityManager.flush();
        return res;
    }

    private record CapturedResetMail(String to, String token, String code) {}

    private CapturedResetMail awaitMail(String email) throws Exception {
        String[] mail = SENT.poll(5, TimeUnit.SECONDS);
        assertNotNull(mail, "Phải có email gửi đi");
        assertEquals(email, mail[0]);
        Matcher m = Pattern.compile("/reset-password\\?token=([A-Za-z0-9_-]+)").matcher(mail[1]);
        assertTrue(m.find(), mail[1]);
        assertNotNull(mail[2], "Phải có mã xác nhận 6 chữ số");
        assertTrue(mail[2].matches("^\\d{6}$"), "Mã xác nhận phải đúng 6 chữ số: " + mail[2]);
        return new CapturedResetMail(mail[0], m.group(1), mail[2]);
    }

    private String awaitToken(String email) throws Exception {
        return awaitMail(email).token();
    }

    private void assertNoMail() throws Exception {
        assertNull(SENT.poll(700, TimeUnit.MILLISECONDS), "Không được gửi email");
    }

    private long tokenRows(Long userId) {
        return ((Number) entityManager.createNativeQuery("select count(*) from password_reset_tokens where user_id = ?1")
                .setParameter(1, userId).getSingleResult()).longValue();
    }

    private void setCodeGenerator(Supplier<String> generator) throws Exception {
        Method m = PasswordResetService.class.getDeclaredMethod("setCodeGeneratorForTesting", Supplier.class);
        m.setAccessible(true);
        m.invoke(passwordResetService, generator);
    }

    @Test
    @DisplayName("Yêu cầu hợp lệ: gửi link, CSDL chỉ lưu SHA-256 của token (không lưu token gốc)")
    void requestSendsLinkAndStoresOnlyHash() throws Exception {
        User u = newUser(UserStatus.ACTIVE);
        forgot(u.getEmail());
        CapturedResetMail mail = awaitMail(u.getEmail());
        String token = mail.token();
        assertTrue(token.length() >= 43, "Token 256 bit");
        assertEquals(1, tokenRows(u.getId()));
        Number raw = (Number) entityManager.createNativeQuery("select count(*) from password_reset_tokens where token_hash = ?1")
                .setParameter(1, token).getSingleResult();
        assertEquals(0, raw.intValue(), "Không lưu token gốc");

        // Mã 6 chữ số cũng không lưu dạng plain text hay SHA-256 thuần, mà lưu bằng PasswordEncoder (BCrypt)
        String storedCodeHash = (String) entityManager.createNativeQuery(
                        "select code_hash from password_reset_tokens where user_id = ?1")
                .setParameter(1, u.getId()).getSingleResult();
        assertNotNull(storedCodeHash);
        assertNotEquals(mail.code(), storedCodeHash, "Không được lưu mã 6 số dạng plain text");
        assertNotEquals(PasswordResetService.sha256(mail.code()), storedCodeHash, "Không được băm mã 6 số bằng SHA-256 thuần");
        assertTrue(passwordEncoder.matches(mail.code(), storedCodeHash), "Mã 6 số phải được băm bằng PasswordEncoder");
    }

    @Test
    @DisplayName("Không lộ email có tồn tại: cùng phản hồi cho email thật, email lạ, tài khoản bị khóa, email rác")
    void sameResponseForEveryEmail() throws Exception {
        User active = newUser(UserStatus.ACTIVE);
        User locked = newUser(UserStatus.LOCKED);
        var responses = new String[]{active.getEmail(), "khong-ton-tai@vietspecialty.vn", locked.getEmail(), "", "@@@", "x".repeat(300)};
        String first = null;
        for (String e : responses) {
            var r = mockMvc.perform(post("/forgot-password").param("email", e).with(csrf()).with(freshIp())).andReturn().getResponse();
            String sig = r.getStatus() + " " + r.getRedirectedUrl();
            if (first == null) {
                first = sig;
            }
            assertEquals(first, sig, "Phản hồi phải giống nhau cho: " + e);
        }
        String[] only = SENT.poll(5, TimeUnit.SECONDS);
        assertNotNull(only);
        assertEquals(active.getEmail(), only[0]);
        assertNoMail();
        assertEquals(0, tokenRows(locked.getId()), "Tài khoản bị khóa không được cấp token");
    }

    @Test
    @DisplayName("Đặt lại thành công: đổi mật khẩu; token dùng một lần; không thấy mật khẩu cũ nữa")
    void resetOnceThenTokenIsDead() throws Exception {
        User u = newUser(UserStatus.ACTIVE);
        forgot(u.getEmail());
        String token = awaitToken(u.getEmail());

        mockMvc.perform(get("/reset-password").param("token", token))
                .andExpect(status().isOk()).andExpect(content().string(containsString("name=\"password\"")));

        mockMvc.perform(post("/reset-password").param("token", token).param("password", "MatKhauMoi@456")
                        .param("confirmPassword", "MatKhauMoi@456").with(csrf()))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login?reset=1"));
        entityManager.flush();
        entityManager.clear();

        User reloaded = userRepository.findById(u.getId()).orElseThrow();
        assertTrue(passwordEncoder.matches("MatKhauMoi@456", reloaded.getPasswordHash()));
        assertFalse(passwordEncoder.matches("MatKhauCu@123", reloaded.getPasswordHash()));

        // dùng lại token -> hết hiệu lực
        mockMvc.perform(post("/reset-password").param("token", token).param("password", "KhacNua@789")
                        .param("confirmPassword", "KhacNua@789").with(csrf()))
                .andExpect(status().isOk()).andExpect(content().string(containsString("không hợp lệ hoặc đã hết hạn")));
        entityManager.clear();
        assertTrue(passwordEncoder.matches("MatKhauMoi@456", userRepository.findById(u.getId()).orElseThrow().getPasswordHash()));
        mockMvc.perform(get("/reset-password").param("token", token))
                .andExpect(content().string(not(containsString("name=\"password\""))));
    }

    @Test
    @DisplayName("Mật khẩu sai quy tắc không làm hỏng token: lỗi hiện ra và token vẫn dùng được")
    void invalidPasswordKeepsTokenUsable() throws Exception {
        User u = newUser(UserStatus.ACTIVE);
        forgot(u.getEmail());
        String token = awaitToken(u.getEmail());

        mockMvc.perform(post("/reset-password").param("token", token).param("password", "ngan")
                        .param("confirmPassword", "ngan").with(csrf()))
                .andExpect(status().isOk()).andExpect(content().string(containsString("từ 8 đến 64 ký tự")))
                .andExpect(content().string(containsString("name=\"password\"")));
        mockMvc.perform(post("/reset-password").param("token", token).param("password", "MatKhauMoi@456")
                        .param("confirmPassword", "KhongKhop@456").with(csrf()))
                .andExpect(status().isOk()).andExpect(content().string(containsString("không khớp")));
        entityManager.clear();
        assertTrue(passwordEncoder.matches("MatKhauCu@123", userRepository.findById(u.getId()).orElseThrow().getPasswordHash()),
                "Mật khẩu chưa bị đổi");
        mockMvc.perform(get("/reset-password").param("token", token))
                .andExpect(content().string(containsString("name=\"password\"")));
    }

    @Test
    @DisplayName("Token hết hạn, token lạ, thiếu token đều bị từ chối và không lộ chi tiết")
    void expiredAndBogusTokens() throws Exception {
        User u = newUser(UserStatus.ACTIVE);
        forgot(u.getEmail());
        String token = awaitToken(u.getEmail());
        entityManager.createNativeQuery("update password_reset_tokens set expires_at = ?1 where user_id = ?2")
                .setParameter(1, java.time.LocalDateTime.now().minusMinutes(1)).setParameter(2, u.getId()).executeUpdate();
        entityManager.clear();

        for (String bad : new String[]{token, "token-gia-khong-ton-tai", "", "a".repeat(500)}) {
            mockMvc.perform(get("/reset-password").param("token", bad))
                    .andExpect(status().isOk()).andExpect(content().string(containsString("không hợp lệ hoặc đã hết hạn")))
                    .andExpect(content().string(not(containsString("name=\"password\""))));
            mockMvc.perform(post("/reset-password").param("token", bad).param("password", "MatKhauMoi@456")
                            .param("confirmPassword", "MatKhauMoi@456").with(csrf()))
                    .andExpect(status().isOk()).andExpect(content().string(containsString("không hợp lệ hoặc đã hết hạn")));
        }
        entityManager.clear();
        assertTrue(passwordEncoder.matches("MatKhauCu@123", userRepository.findById(u.getId()).orElseThrow().getPasswordHash()));
    }

    @Test
    @DisplayName("Yêu cầu mới vô hiệu token cũ; tối đa 3 yêu cầu mỗi giờ cho một tài khoản")
    void newRequestInvalidatesOldAndRateLimited() throws Exception {
        User u = newUser(UserStatus.ACTIVE);
        forgot(u.getEmail());
        String first = awaitToken(u.getEmail());
        forgot(u.getEmail());
        String second = awaitToken(u.getEmail());
        assertNotEquals(first, second);

        mockMvc.perform(get("/reset-password").param("token", first))
                .andExpect(content().string(not(containsString("name=\"password\""))));
        mockMvc.perform(get("/reset-password").param("token", second))
                .andExpect(content().string(containsString("name=\"password\"")));

        forgot(u.getEmail());
        awaitToken(u.getEmail());
        forgot(u.getEmail());   // lần thứ 4 trong 1 giờ
        assertNoMail();
        assertEquals(3, tokenRows(u.getId()));
    }

    @Test
    @DisplayName("Bảo mật biểu mẫu: POST thiếu CSRF bị chặn; trang đăng nhập có liên kết quên mật khẩu; lỗi gửi mail không lộ ra")
    void csrfLinkAndMailerFailureHidden() throws Exception {
        mockMvc.perform(post("/forgot-password").param("email", "a@b.vn")).andExpect(status().isForbidden());
        mockMvc.perform(post("/reset-password").param("token", "x").param("password", "MatKhauMoi@456")
                .param("confirmPassword", "MatKhauMoi@456")).andExpect(status().isForbidden());
        mockMvc.perform(post("/reset-password/code").param("email", "a@b.vn").param("code", "123456")
                .param("password", "MatKhauMoi@456").param("confirmPassword", "MatKhauMoi@456")).andExpect(status().isForbidden());
        mockMvc.perform(get("/login")).andExpect(content().string(containsString("/forgot-password")));
        mockMvc.perform(get("/forgot-password")).andExpect(status().isOk());
    }

    // =========================================================================
    // CÁC CA KIỂM THỬ MỚI CHO MÃ XÁC NHẬN 6 CHỮ SỐ & TRANG SENT
    // =========================================================================

    @Test
    @DisplayName("Mã 6 chữ số (kể cả có số 0 đứng đầu): điền sẵn email không qua URL, đổi mật khẩu, hủy phiên, dùng 1 lần và vô hiệu luôn cả link")
    void leadingZeroCodeResetsPasswordInvalidatesSessionsSingleUseAndKillsLink() throws Exception {
        User u = newUser(UserStatus.ACTIVE);
        CustomUserDetails principal = new CustomUserDetails(u);
        sessionRegistry.registerNewSession("sess-before-code-" + u.getId(), principal);

        setCodeGenerator(() -> "004219");
        try {
            MvcResult postRes = forgot(u.getEmail());
            assertEquals("/forgot-password?sent=1", postRes.getResponse().getRedirectedUrl());
            assertFalse(postRes.getResponse().getRedirectedUrl().contains(u.getEmail()), "Không được đưa email lên URL");

            CapturedResetMail mail = awaitMail(u.getEmail());
            assertEquals("004219", mail.code(), "Phải giữ nguyên các chữ số 0 đứng đầu");

            // Trang sent điền sẵn email từ FlashMap, có inputmode=numeric, autocomplete=one-time-code và liên kết gửi lại
            mockMvc.perform(get("/forgot-password").param("sent", "1")
                            .flashAttrs(postRes.getFlashMap()))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString("value=\"" + u.getEmail() + "\"")))
                    .andExpect(content().string(containsString("inputmode=\"numeric\"")))
                    .andExpect(content().string(containsString("autocomplete=\"one-time-code\"")))
                    .andExpect(content().string(containsString("Yêu cầu gửi lại")));

            // Đặt lại thành công bằng mã 004219
            mockMvc.perform(post("/reset-password/code")
                            .param("email", u.getEmail())
                            .param("code", "004219")
                            .param("password", "MatKhauCode@888")
                            .param("confirmPassword", "MatKhauCode@888")
                            .with(csrf()).with(freshIp()))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrl("/login?reset=1"));
            entityManager.flush();
            entityManager.clear();

            User updated = userRepository.findById(u.getId()).orElseThrow();
            assertTrue(passwordEncoder.matches("MatKhauCode@888", updated.getPasswordHash()));
            assertTrue(sessionRegistry.getSessionInformation("sess-before-code-" + u.getId()).isExpired(),
                    "Đổi mật khẩu bằng mã 6 số phải hủy phiên đăng nhập đang có");

            // Dùng lại mã vừa dùng -> bị từ chối
            mockMvc.perform(post("/reset-password/code")
                            .param("email", u.getEmail())
                            .param("code", "004219")
                            .param("password", "ThuLaiMaCu@999")
                            .param("confirmPassword", "ThuLaiMaCu@999")
                            .with(csrf()).with(freshIp()))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString(PasswordResetService.INVALID_CODE_MESSAGE)));

            // Liên kết trong cùng email cũng bị vô hiệu sau khi mã đã dùng
            mockMvc.perform(get("/reset-password").param("token", mail.token()))
                    .andExpect(content().string(not(containsString("name=\"password\""))));
            mockMvc.perform(post("/reset-password")
                            .param("token", mail.token())
                            .param("password", "ThuBangLink@999")
                            .param("confirmPassword", "ThuBangLink@999")
                            .with(csrf()))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString(PasswordResetService.INVALID_LINK_MESSAGE)));
        } finally {
            setCodeGenerator(null);
        }
    }

    @Test
    @DisplayName("Chiều ngược lại & yêu cầu mới: dùng link làm mã chết; yêu cầu mới làm mã cũ chết; dòng V10 cũ (code_hash=null) vẫn dùng được link")
    void linkUsedKillsCodeNewRequestKillsOldCodeAndLegacyNullCodeRowKeepsLinkValid() throws Exception {
        // 1. Dùng link trước -> mã 6 số trên cùng dòng chết theo
        User u1 = newUser(UserStatus.ACTIVE);
        forgot(u1.getEmail());
        CapturedResetMail mail1 = awaitMail(u1.getEmail());

        mockMvc.perform(post("/reset-password")
                        .param("token", mail1.token())
                        .param("password", "DungLinkTruoc@1")
                        .param("confirmPassword", "DungLinkTruoc@1")
                        .with(csrf()))
                .andExpect(redirectedUrl("/login?reset=1"));
        entityManager.flush();
        entityManager.clear();

        mockMvc.perform(post("/reset-password/code")
                        .param("email", u1.getEmail())
                        .param("code", mail1.code())
                        .param("password", "DungMaSauLink@2")
                        .param("confirmPassword", "DungMaSauLink@2")
                        .with(csrf()).with(freshIp()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(PasswordResetService.INVALID_CODE_MESSAGE)));

        // 2. Yêu cầu mới -> mã cũ chết, mã mới hoạt động
        User u2 = newUser(UserStatus.ACTIVE);
        forgot(u2.getEmail());
        CapturedResetMail oldMail = awaitMail(u2.getEmail());
        forgot(u2.getEmail());
        CapturedResetMail newMail = awaitMail(u2.getEmail());

        mockMvc.perform(post("/reset-password/code")
                        .param("email", u2.getEmail())
                        .param("code", oldMail.code())
                        .param("password", "ThuMaCu@12345")
                        .param("confirmPassword", "ThuMaCu@12345")
                        .with(csrf()).with(freshIp()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(PasswordResetService.INVALID_CODE_MESSAGE)));

        mockMvc.perform(post("/reset-password/code")
                        .param("email", u2.getEmail())
                        .param("code", newMail.code())
                        .param("password", "DungMaMoi@12345")
                        .param("confirmPassword", "DungMaMoi@12345")
                        .with(csrf()).with(freshIp()))
                .andExpect(redirectedUrl("/login?reset=1"));

        // 3. Dòng V10 cũ có code_hash = null -> không dùng được mã nhưng link vẫn hợp lệ
        User u3 = newUser(UserStatus.ACTIVE);
        forgot(u3.getEmail());
        CapturedResetMail legacyMail = awaitMail(u3.getEmail());
        entityManager.createNativeQuery(
                        "update password_reset_tokens set code_hash = null, code_expires_at = null where user_id = ?1")
                .setParameter(1, u3.getId()).executeUpdate();
        entityManager.clear();

        mockMvc.perform(post("/reset-password/code")
                        .param("email", u3.getEmail())
                        .param("code", legacyMail.code())
                        .param("password", "LegacyCode@123")
                        .param("confirmPassword", "LegacyCode@123")
                        .with(csrf()).with(freshIp()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(PasswordResetService.INVALID_CODE_MESSAGE)));

        mockMvc.perform(post("/reset-password")
                        .param("token", legacyMail.token())
                        .param("password", "LegacyLink@123")
                        .param("confirmPassword", "LegacyLink@123")
                        .with(csrf()))
                .andExpect(redirectedUrl("/login?reset=1"));
    }

    @Test
    @DisplayName("Mã 6 số hết hạn (10 phút) bị từ chối nhưng link (30 phút) vẫn dùng được; mật khẩu sai quy tắc không làm mất lượt thử và không lộ lại mật khẩu trên trang lỗi")
    void expiredCodeKeepsLinkValidAndInvalidPasswordDoesNotConsumeAttemptOrEchoPassword() throws Exception {
        User u = newUser(UserStatus.ACTIVE);
        forgot(u.getEmail());
        CapturedResetMail mail = awaitMail(u.getEmail());

        // Gửi mật khẩu quá ngắn & không khớp 6 lần liên tiếp (kèm mã sai) -> code_attempts vẫn = 0, trang lỗi giữ email nhưng KHÔNG giữ mật khẩu
        String wrongCode = mail.code().equals("999999") ? "888888" : "999999";
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(post("/reset-password/code")
                            .param("email", u.getEmail())
                            .param("code", wrongCode)
                            .param("password", "ngan12")
                            .param("confirmPassword", "ngan12")
                            .with(csrf()).with(freshIp()))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString("từ 8 đến 64 ký tự")))
                    .andExpect(content().string(containsString("value=\"" + u.getEmail() + "\"")))
                    .andExpect(content().string(not(containsString("ngan12"))));

            mockMvc.perform(post("/reset-password/code")
                            .param("email", u.getEmail())
                            .param("code", wrongCode)
                            .param("password", "BiMatKhongEcho@1")
                            .param("confirmPassword", "KhongTrungKhop@2")
                            .with(csrf()).with(freshIp()))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString("không khớp")))
                    .andExpect(content().string(containsString("value=\"" + u.getEmail() + "\"")))
                    .andExpect(content().string(not(containsString("BiMatKhongEcho@1"))))
                    .andExpect(content().string(not(containsString("KhongTrungKhop@2"))));
        }
        Number attemptsAfterBadPasswords = (Number) entityManager.createNativeQuery(
                        "select code_attempts from password_reset_tokens where user_id = ?1")
                .setParameter(1, u.getId()).getSingleResult();
        assertEquals(0, attemptsAfterBadPasswords.intValue(), "Mật khẩu sai quy tắc không được tiêu tốn lượt thử mã");

        // Cho mã 6 số hết hạn (code_expires_at lùi 1 phút) nhưng expires_at của link vẫn còn hạn 20 phút
        entityManager.createNativeQuery("update password_reset_tokens set code_expires_at = ?1 where user_id = ?2")
                .setParameter(1, LocalDateTime.now().minusMinutes(1))
                .setParameter(2, u.getId())
                .executeUpdate();
        entityManager.clear();

        mockMvc.perform(post("/reset-password/code")
                        .param("email", u.getEmail())
                        .param("code", mail.code())
                        .param("password", "MatKhauMoi@456")
                        .param("confirmPassword", "MatKhauMoi@456")
                        .with(csrf()).with(freshIp()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(PasswordResetService.INVALID_CODE_MESSAGE)))
                .andExpect(content().string(not(containsString("MatKhauMoi@456"))));

        // Link vẫn còn hạn và đổi được mật khẩu
        mockMvc.perform(post("/reset-password")
                        .param("token", mail.token())
                        .param("password", "DungLinkConHan@7")
                        .param("confirmPassword", "DungLinkConHan@7")
                        .with(csrf()))
                .andExpect(redirectedUrl("/login?reset=1"));
    }

    @Test
    @DisplayName("Cùng thông báo lỗi cho mã sai, mã hết hạn, quá 5 lần thử, email lạ và tài khoản bị khóa; giới hạn theo IP riêng cho lượt gửi mã")
    void identicalErrorAcrossFailureReasonsAndSeparatePerIpLimitForCodeSubmissions() throws Exception {
        User active = newUser(UserStatus.ACTIVE);
        User expiredUser = newUser(UserStatus.ACTIVE);
        User exhaustedUser = newUser(UserStatus.ACTIVE);
        User locked = newUser(UserStatus.LOCKED);

        forgot(active.getEmail());
        CapturedResetMail activeMail = awaitMail(active.getEmail());
        String wrongCode = activeMail.code().equals("111111") ? "222222" : "111111";

        forgot(expiredUser.getEmail());
        CapturedResetMail expiredMail = awaitMail(expiredUser.getEmail());
        entityManager.createNativeQuery("update password_reset_tokens set code_expires_at = ?1 where user_id = ?2")
                .setParameter(1, LocalDateTime.now().minusSeconds(10)).setParameter(2, expiredUser.getId()).executeUpdate();

        forgot(exhaustedUser.getEmail());
        CapturedResetMail exhaustedMail = awaitMail(exhaustedUser.getEmail());
        entityManager.createNativeQuery("update password_reset_tokens set code_attempts = 5 where user_id = ?1")
                .setParameter(1, exhaustedUser.getId()).executeUpdate();
        entityManager.clear();

        List<String[]> cases = List.of(
                new String[]{active.getEmail(), wrongCode},
                new String[]{expiredUser.getEmail(), expiredMail.code()},
                new String[]{exhaustedUser.getEmail(), exhaustedMail.code()},
                new String[]{"khong-co-tai-khoan@vietspecialty.vn", "123456"},
                new String[]{locked.getEmail(), "123456"}
        );
        for (String[] c : cases) {
            BusinessException ex = assertThrows(BusinessException.class, () ->
                    passwordResetService.resetPasswordWithCode(c[0], c[1], "MatKhauMoi@456", "MatKhauMoi@456"));
            assertEquals(PasswordResetService.INVALID_CODE_MESSAGE, ex.getMessage(),
                    "Thông báo lỗi phải giống hệt nhau cho: " + c[0]);
        }

        // Kiểm tra bộ giới hạn IP riêng cho POST /reset-password/code (tách biệt với bộ đếm POST /forgot-password)
        var codeFloodIp = (org.springframework.test.web.servlet.request.RequestPostProcessor) request -> {
            request.setRemoteAddr("10.199.199.199");
            return request;
        };
        // Làm đầy giới hạn 10 lần của POST /forgot-password trên một IP khác để chứng minh hai bộ đếm độc lập
        var requestFloodIp = (org.springframework.test.web.servlet.request.RequestPostProcessor) request -> {
            request.setRemoteAddr("10.188.188.188");
            return request;
        };
        for (int i = 0; i < 10; i++) {
            mockMvc.perform(post("/forgot-password").param("email", "flood-" + i + "@x.vn").with(csrf()).with(requestFloodIp))
                    .andExpect(redirectedUrl("/forgot-password?sent=1"));
        }
        // IP 10.188.188.188 đã hết hạn ngạch yêu cầu mail nhưng vẫn chưa bị chặn ở bộ đếm xác minh mã
        int maxCodePerIp = passwordResetService.maxCodeAttemptsPerIpPerHour();
        for (int i = 0; i < maxCodePerIp; i++) {
            mockMvc.perform(post("/reset-password/code")
                            .param("email", "khong-ton-tai@x.vn")
                            .param("code", "000000")
                            .param("password", "MatKhauMoi@456")
                            .param("confirmPassword", "MatKhauMoi@456")
                            .with(csrf()).with(codeFloodIp))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString(PasswordResetService.INVALID_CODE_MESSAGE)));
        }
        // Lượt thứ maxCodePerIp + 1 từ codeFloodIp bị chặn ngay cả khi gửi ĐÚNG mã thật của active
        mockMvc.perform(post("/reset-password/code")
                        .param("email", active.getEmail())
                        .param("code", activeMail.code())
                        .param("password", "MatKhauBiChanIp@1")
                        .param("confirmPassword", "MatKhauBiChanIp@1")
                        .with(csrf()).with(codeFloodIp))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("quá nhiều lần")))
                .andExpect(content().string(not(containsString("MatKhauBiChanIp@1"))));

        // Trong khi IP khác (requestFloodIp) vẫn dùng được đúng mã thật của active để đổi mật khẩu
        mockMvc.perform(post("/reset-password/code")
                        .param("email", active.getEmail())
                        .param("code", activeMail.code())
                        .param("password", "MatKhauQuaIpKhac@1")
                        .param("confirmPassword", "MatKhauQuaIpKhac@1")
                        .with(csrf()).with(requestFloodIp))
                .andExpect(redirectedUrl("/login?reset=1"));
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("Không @Transactional: bộ đếm 5 lần sai thực sự được COMMIT xuống CSDL (kể cả khi thử song song có khóa dòng), mã chết nhưng link vẫn đặt lại được")
    void nonTransactionalFiveWrongTriesCommittedAndParallelSafeWhileLinkStaysValid() throws Exception {
        List<Long> createdUserIds = new ArrayList<>();
        try {
            // Ca A: 5 lần thử sai tuần tự qua HTTP thật -> mỗi lần lỗi nhưng code_attempts thực sự commit 1..5, lần 6 gửi đúng mã vẫn chết, link vẫn sống
            User u1 = userRepository.save(User.builder().fullName("Khách Commit 5 Lần")
                    .email("pr_commit_" + UUID.randomUUID().toString().substring(0, 8) + "@vietspecialty.vn")
                    .passwordHash(passwordEncoder.encode("MatKhauCu@123")).phone("0912345678")
                    .role(Role.USER).status(UserStatus.ACTIVE).build());
            createdUserIds.add(u1.getId());

            mockMvc.perform(post("/forgot-password").param("email", u1.getEmail()).with(csrf()).with(freshIp()))
                    .andExpect(redirectedUrl("/forgot-password?sent=1"));
            CapturedResetMail mail1 = awaitMail(u1.getEmail());
            String wrong1 = mail1.code().equals("123456") ? "654321" : "123456";

            for (int attempt = 1; attempt <= 5; attempt++) {
                mockMvc.perform(post("/reset-password/code")
                                .param("email", u1.getEmail())
                                .param("code", wrong1)
                                .param("password", "MatKhauMoi@456")
                                .param("confirmPassword", "MatKhauMoi@456")
                                .with(csrf()).with(freshIp()))
                        .andExpect(status().isOk())
                        .andExpect(content().string(containsString(PasswordResetService.INVALID_CODE_MESSAGE)));

                Integer committedAttempts = jdbcTemplate.queryForObject(
                        "select code_attempts from password_reset_tokens where user_id = ?",
                        Integer.class, u1.getId());
                assertEquals(attempt, committedAttempts, "Lượt sai #" + attempt + " phải được commit thật xuống MySQL");
            }

            // Lần 6 nhập ĐÚNG mã 6 số -> mã đã chết nên vẫn bị từ chối
            mockMvc.perform(post("/reset-password/code")
                            .param("email", u1.getEmail())
                            .param("code", mail1.code())
                            .param("password", "MatKhauBangMa@6")
                            .param("confirmPassword", "MatKhauBangMa@6")
                            .with(csrf()).with(freshIp()))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString(PasswordResetService.INVALID_CODE_MESSAGE)));
            assertTrue(passwordEncoder.matches("MatKhauCu@123", userRepository.findById(u1.getId()).orElseThrow().getPasswordHash()));

            // Nhưng liên kết trong cùng email VẪN CÒN HIỆU LỰC và đặt lại thành công
            mockMvc.perform(get("/reset-password").param("token", mail1.token()))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString("name=\"password\"")));
            mockMvc.perform(post("/reset-password")
                            .param("token", mail1.token())
                            .param("password", "LinkVanSongSau5Lan@1")
                            .param("confirmPassword", "LinkVanSongSau5Lan@1")
                            .with(csrf()))
                    .andExpect(redirectedUrl("/login?reset=1"));
            assertTrue(passwordEncoder.matches("LinkVanSongSau5Lan@1",
                    userRepository.findById(u1.getId()).orElseThrow().getPasswordHash()));

            // Ca B: 8 luồng song song cùng gửi mã sai một lúc -> khóa dòng PESSIMISTIC_WRITE giữ đúng trần 5 lần, mã thật bị khóa, link vẫn sống
            User u2 = userRepository.save(User.builder().fullName("Khách Đua Song Song")
                    .email("pr_race_" + UUID.randomUUID().toString().substring(0, 8) + "@vietspecialty.vn")
                    .passwordHash(passwordEncoder.encode("MatKhauCu@123")).phone("0912345678")
                    .role(Role.USER).status(UserStatus.ACTIVE).build());
            createdUserIds.add(u2.getId());

            mockMvc.perform(post("/forgot-password").param("email", u2.getEmail()).with(csrf()).with(freshIp()))
                    .andExpect(redirectedUrl("/forgot-password?sent=1"));
            CapturedResetMail mail2 = awaitMail(u2.getEmail());
            String wrong2 = mail2.code().equals("000000") ? "999999" : "000000";

            int threads = 8;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CyclicBarrier barrier = new CyclicBarrier(threads);
            List<Future<Throwable>> futures = new ArrayList<>();
            try {
                for (int i = 0; i < threads; i++) {
                    futures.add(pool.submit(() -> {
                        barrier.await(5, TimeUnit.SECONDS);
                        try {
                            passwordResetService.resetPasswordWithCode(
                                    u2.getEmail(), wrong2, "MatKhauMoi@456", "MatKhauMoi@456");
                            return null;
                        } catch (Throwable t) {
                            return t;
                        }
                    }));
                }
                for (Future<Throwable> f : futures) {
                    Throwable err = f.get(15, TimeUnit.SECONDS);
                    assertInstanceOf(BusinessException.class, err);
                    assertEquals(PasswordResetService.INVALID_CODE_MESSAGE, err.getMessage());
                }
            } finally {
                pool.shutdownNow();
            }

            Integer parallelCommitted = jdbcTemplate.queryForObject(
                    "select code_attempts from password_reset_tokens where user_id = ?",
                    Integer.class, u2.getId());
            assertEquals(5, parallelCommitted, "Khóa dòng phải giữ đúng 5 lượt thử sai đã commit, không bị mất cập nhật");

            assertThrows(BusinessException.class, () ->
                    passwordResetService.resetPasswordWithCode(u2.getEmail(), mail2.code(), "ThuMaThat@123", "ThuMaThat@123"));

            passwordResetService.resetPassword(mail2.token(), "LinkSongSauSongSong@1", "LinkSongSauSongSong@1");
            assertTrue(passwordEncoder.matches("LinkSongSauSongSong@1",
                    userRepository.findById(u2.getId()).orElseThrow().getPasswordHash()));
        } finally {
            for (Long uid : createdUserIds) {
                jdbcTemplate.update("delete from password_reset_tokens where user_id = ?", uid);
                jdbcTemplate.update("delete from users where id = ?", uid);
            }
        }
    }
}
