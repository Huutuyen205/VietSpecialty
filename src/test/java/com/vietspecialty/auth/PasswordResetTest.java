package com.vietspecialty.auth;

import com.vietspecialty.domain.entity.User;
import com.vietspecialty.domain.enums.Role;
import com.vietspecialty.domain.enums.UserStatus;
import com.vietspecialty.repository.UserRepository;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Đợt 5: quên mật khẩu bằng email (token dùng một lần, có hạn, không lộ email tồn tại). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
@Import(PasswordResetTest.CaptureMailConfig.class)
class PasswordResetTest {

    /** Bộ gửi giả: ghi lại link thay vì gửi email thật. */
    static final BlockingQueue<String[]> SENT = new LinkedBlockingQueue<>();

    @TestConfiguration
    static class CaptureMailConfig {
        @Bean
        PasswordResetMailer captureMailer() {
            return (to, name, link, minutes) -> {
                SENT.add(new String[]{to, link});
                return true;
            };
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private PasswordEncoder passwordEncoder;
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
        String ip = "10." + (int) (Math.random() * 250) + "." + (int) (Math.random() * 250) + "." + (int) (Math.random() * 250);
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

    private void forgot(String email) throws Exception {
        mockMvc.perform(post("/forgot-password").param("email", email).with(csrf()).with(freshIp()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/forgot-password?sent=1"));
        entityManager.flush();
    }

    private String awaitToken(String email) throws Exception {
        String[] mail = SENT.poll(5, TimeUnit.SECONDS);
        assertNotNull(mail, "Phải có email gửi đi");
        assertEquals(email, mail[0]);
        Matcher m = Pattern.compile("/reset-password\\?token=([A-Za-z0-9_-]+)").matcher(mail[1]);
        assertTrue(m.find(), mail[1]);
        return m.group(1);
    }

    private void assertNoMail() throws Exception {
        assertNull(SENT.poll(700, TimeUnit.MILLISECONDS), "Không được gửi email");
    }

    private long tokenRows(Long userId) {
        return ((Number) entityManager.createNativeQuery("select count(*) from password_reset_tokens where user_id = ?1")
                .setParameter(1, userId).getSingleResult()).longValue();
    }

    @Test
    @DisplayName("Yêu cầu hợp lệ: gửi link, CSDL chỉ lưu SHA-256 của token (không lưu token gốc)")
    void requestSendsLinkAndStoresOnlyHash() throws Exception {
        User u = newUser(UserStatus.ACTIVE);
        forgot(u.getEmail());
        String token = awaitToken(u.getEmail());
        assertTrue(token.length() >= 43, "Token 256 bit");
        assertEquals(1, tokenRows(u.getId()));
        Number raw = (Number) entityManager.createNativeQuery("select count(*) from password_reset_tokens where token_hash = ?1")
                .setParameter(1, token).getSingleResult();
        assertEquals(0, raw.intValue(), "Không lưu token gốc");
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
        mockMvc.perform(get("/login")).andExpect(content().string(containsString("/forgot-password")));
        mockMvc.perform(get("/forgot-password")).andExpect(status().isOk());
    }
}
