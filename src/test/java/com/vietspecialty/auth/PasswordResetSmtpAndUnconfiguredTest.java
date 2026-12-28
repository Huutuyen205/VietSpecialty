package com.vietspecialty.auth;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.vietspecialty.config.AppProperties;
import com.vietspecialty.domain.entity.PasswordResetToken;
import com.vietspecialty.domain.entity.User;
import com.vietspecialty.domain.enums.Role;
import com.vietspecialty.domain.enums.UserStatus;
import com.vietspecialty.exception.BusinessException;
import com.vietspecialty.repository.PasswordResetTokenRepository;
import com.vietspecialty.repository.UserRepository;
import com.vietspecialty.security.SessionInvalidator;
import com.vietspecialty.service.PasswordResetService;
import com.vietspecialty.service.mail.LoggingPasswordResetMailer;
import com.vietspecialty.service.mail.OnSmtpCredentialsConfiguredCondition;
import com.vietspecialty.service.mail.PasswordResetMailer;
import com.vietspecialty.service.mail.SmtpPasswordResetMailer;
import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.io.*;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Kiểm thử khởi động ứng dụng khi thiếu MAIL_*, thông báo trung thực chưa cấu hình SMTP trên trang quên mật khẩu,
 * và kiểm thử SmtpPasswordResetMailer thật qua máy chủ SMTP giả lập bằng ServerSocket trong tiến trình (không kết nối mạng ngoài).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class PasswordResetSmtpAndUnconfiguredTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private PasswordResetService passwordResetService;
    @Autowired private ObjectProvider<PasswordResetMailer> mailerProvider;
    @Autowired private UserRepository userRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JdbcTemplate jdbcTemplate;

    private final List<Long> createdUserIds = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        for (Long uid : createdUserIds) {
            jdbcTemplate.update("delete from password_reset_tokens where user_id = ?", uid);
            jdbcTemplate.update("delete from users where id = ?", uid);
        }
        createdUserIds.clear();
    }

    @Test
    @DisplayName("Ứng dụng khởi động bình thường khi thiếu MAIL_*, không tạo bean SmtpPasswordResetMailer và báo rõ chưa cấu hình gửi email cho mọi tài khoản")
    void appStartsWithoutMailEnvAndShowsHonestUnconfiguredNoticeRegardlessOfAccountExistence() throws Exception {
        assertNull(mailerProvider.getIfAvailable(), "Không được tạo bean PasswordResetMailer khi MAIL_USERNAME/MAIL_PASSWORD rỗng");
        assertFalse(passwordResetService.isMailConfigured());

        User active = userRepository.save(User.builder()
                .fullName("Khách Không Có SMTP")
                .email("unconf_" + UUID.randomUUID().toString().substring(0, 8) + "@vietspecialty.vn")
                .passwordHash(passwordEncoder.encode("MatKhauCu@123"))
                .phone("0912345678").role(Role.USER).status(UserStatus.ACTIVE).build());
        createdUserIds.add(active.getId());

        // Trang /forgot-password ban đầu đã báo trung thực chưa cấu hình SMTP
        mockMvc.perform(get("/forgot-password"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("chưa được cấu hình máy chủ gửi email (SMTP)")));

        // Cả email có thật lẫn email không tồn tại sau khi gửi đều hiển thị cùng thông báo trung thực chưa cấu hình SMTP, KHÔNG hiện "bạn sẽ nhận được email"
        for (String email : List.of(active.getEmail(), "khong-ton-tai-smtp@vietspecialty.vn")) {
            String ip = "10.77." + ThreadLocalRandom.current().nextInt(1, 250) + "." + ThreadLocalRandom.current().nextInt(1, 250);
            var postRes = mockMvc.perform(post("/forgot-password")
                            .param("email", email)
                            .with(csrf())
                            .with(req -> {
                                req.setRemoteAddr(ip);
                                return req;
                            }))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrl("/forgot-password?sent=1"))
                    .andReturn();

            mockMvc.perform(get("/forgot-password").param("sent", "1").flashAttrs(postRes.getFlashMap()))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString("chưa được cấu hình máy chủ gửi email (SMTP)")))
                    .andExpect(content().string(not(containsString("bạn sẽ nhận được email"))))
                    .andExpect(content().string(containsString("value=\"" + email + "\"")));
        }
    }

    @Test
    @DisplayName("Điều kiện OnSmtpCredentialsConfiguredCondition chỉ bật khi cả username và password (sau khi bỏ khoảng trắng) đều khác rỗng")
    void conditionRequiresBothNonBlankUsernameAndPassword() {
        OnSmtpCredentialsConfiguredCondition condition = new OnSmtpCredentialsConfiguredCondition();

        assertFalse(matchesEnv(condition, "", ""));
        assertFalse(matchesEnv(condition, "shop@gmail.com", ""));
        assertFalse(matchesEnv(condition, "shop@gmail.com", "    "));
        assertFalse(matchesEnv(condition, "   ", "abcd efgh ijkl mnop"));
        assertTrue(matchesEnv(condition, "shop@gmail.com", "abcd efgh ijkl mnop"));
        assertTrue(matchesEnv(condition, "shop@gmail.com", "abcdefghijklmnop"));
    }

    @Test
    @DisplayName("Chống dò thời gian: mọi nhánh requestReset chạy đúng 1 encode; mọi nhánh thất bại resetPasswordWithCode chạy đúng 1 matches")
    @SuppressWarnings("unchecked")
    void constantPasswordEncoderOperationsOnAllRequestAndVerificationPaths() {
        PasswordEncoder delegate = new BCryptPasswordEncoder(4);
        AtomicInteger encodes = new AtomicInteger();
        AtomicInteger matches = new AtomicInteger();
        PasswordEncoder countingEncoder = new PasswordEncoder() {
            @Override
            public String encode(CharSequence rawPassword) {
                encodes.incrementAndGet();
                return delegate.encode(rawPassword);
            }

            @Override
            public boolean matches(CharSequence rawPassword, String encodedPassword) {
                matches.incrementAndGet();
                return delegate.matches(rawPassword, encodedPassword);
            }
        };

        PasswordResetTokenRepository tokenRepo = mock(PasswordResetTokenRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        SessionInvalidator sessionInvalidator = mock(SessionInvalidator.class);
        ObjectProvider<PasswordResetMailer> mailerObj = mock(ObjectProvider.class);
        when(mailerObj.getIfAvailable(any())).thenReturn((to, name, link, code, lMin, cMin) -> true);
        ObjectProvider<Executor> execObj = mock(ObjectProvider.class);
        when(execObj.getIfUnique()).thenReturn(Runnable::run);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenAnswer(inv -> new SimpleTransactionStatus());

        AppProperties props = new AppProperties();
        PasswordResetService svc = new PasswordResetService(
                tokenRepo, userRepo, countingEncoder, props, sessionInvalidator, mailerObj, execObj, txManager);

        User activeUser = User.builder().id(101L).email("active@x.vn").fullName("A").status(UserStatus.ACTIVE).build();
        User lockedUser = User.builder().id(102L).email("locked@x.vn").fullName("L").status(UserStatus.LOCKED).build();
        User rateLimitedUser = User.builder().id(103L).email("limited@x.vn").fullName("R").status(UserStatus.ACTIVE).build();

        when(userRepo.findByEmailIgnoreCase("active@x.vn")).thenReturn(Optional.of(activeUser));
        when(userRepo.findByEmailIgnoreCase("locked@x.vn")).thenReturn(Optional.of(lockedUser));
        when(userRepo.findByEmailIgnoreCase("limited@x.vn")).thenReturn(Optional.of(rateLimitedUser));
        when(userRepo.findByEmailIgnoreCase("unknown@x.vn")).thenReturn(Optional.empty());
        when(tokenRepo.countByUserIdAndCreatedAtAfter(anyLong(), any())).thenAnswer(inv ->
                Long.valueOf(103L).equals(inv.getArgument(0)) ? 3L : 0L);

        // 1. Mọi nhánh requestReset (email rỗng, không tồn tại, bị khóa, vượt hạn mức, hợp lệ) đều chạy đúng 1 phép encode
        for (String reqEmail : List.of("", "unknown@x.vn", "locked@x.vn", "limited@x.vn", "active@x.vn")) {
            encodes.set(0);
            matches.set(0);
            svc.requestReset(reqEmail);
            assertEquals(1, encodes.get(), "requestReset phải chạy đúng 1 encode cho: " + reqEmail);
            assertEquals(0, matches.get());
        }

        // 2. Sai quy tắc mật khẩu -> chặn trước khi kiểm tra mã (0 encode, 0 matches)
        encodes.set(0);
        matches.set(0);
        assertThrows(BusinessException.class, () -> svc.resetPasswordWithCode("active@x.vn", "123456", "short", "short"));
        assertEquals(0, encodes.get());
        assertEquals(0, matches.get());

        // 3. Mọi nhánh thất bại khi xác minh mã đều chạy đúng 1 phép matches
        String realHash = delegate.encode("654321");
        PasswordResetToken usableRow = PasswordResetToken.builder()
                .id(1L).user(activeUser).tokenHash("h1").codeHash(realHash)
                .expiresAt(LocalDateTime.now().plusMinutes(20))
                .codeExpiresAt(LocalDateTime.now().plusMinutes(8))
                .codeAttempts(0).build();

        User expiredUser = User.builder().id(104L).email("expired@x.vn").status(UserStatus.ACTIVE).build();
        PasswordResetToken expiredCodeRow = PasswordResetToken.builder()
                .id(2L).user(expiredUser).tokenHash("h2").codeHash(realHash)
                .expiresAt(LocalDateTime.now().plusMinutes(20))
                .codeExpiresAt(LocalDateTime.now().minusSeconds(5))
                .codeAttempts(0).build();

        User exhaustedUser = User.builder().id(105L).email("exhausted@x.vn").status(UserStatus.ACTIVE).build();
        PasswordResetToken exhaustedRow = PasswordResetToken.builder()
                .id(3L).user(exhaustedUser).tokenHash("h3").codeHash(realHash)
                .expiresAt(LocalDateTime.now().plusMinutes(20))
                .codeExpiresAt(LocalDateTime.now().plusMinutes(8))
                .codeAttempts(5).build();

        when(userRepo.findByEmailIgnoreCase("expired@x.vn")).thenReturn(Optional.of(expiredUser));
        when(userRepo.findByEmailIgnoreCase("exhausted@x.vn")).thenReturn(Optional.of(exhaustedUser));
        when(tokenRepo.findActiveByUserIdForUpdate(101L)).thenReturn(List.of(usableRow));
        when(tokenRepo.findActiveByUserIdForUpdate(102L)).thenReturn(List.of());
        when(tokenRepo.findActiveByUserIdForUpdate(104L)).thenReturn(List.of(expiredCodeRow));
        when(tokenRepo.findActiveByUserIdForUpdate(105L)).thenReturn(List.of(exhaustedRow));

        for (String[] failCase : List.of(
                new String[]{"", "654321"},
                new String[]{"unknown@x.vn", "654321"},
                new String[]{"locked@x.vn", "654321"},
                new String[]{"expired@x.vn", "654321"},
                new String[]{"exhausted@x.vn", "654321"},
                new String[]{"active@x.vn", "000000"},
                new String[]{"active@x.vn", "abc"}
        )) {
            encodes.set(0);
            matches.set(0);
            BusinessException ex = assertThrows(BusinessException.class, () ->
                    svc.resetPasswordWithCode(failCase[0], failCase[1], "MatKhauMoi@456", "MatKhauMoi@456"));
            assertEquals(PasswordResetService.INVALID_CODE_MESSAGE, ex.getMessage());
            assertEquals(0, encodes.get());
            assertEquals(1, matches.get(), "resetPasswordWithCode thất bại phải chạy đúng 1 matches cho: " + failCase[0] + "/" + failCase[1]);
        }
    }

    @Test
    @DisplayName("SmtpPasswordResetMailer thật gửi qua fake SMTP ServerSocket cục bộ: chấp nhận mật khẩu ứng dụng Gmail có khoảng trắng, UTF-8, đủ 2 phần, mã, link, hạn, HTML-escape tên và không lộ dữ liệu trong log")
    void realSmtpMailerSendsMultipartUtf8EmailWithEscapedNameAndSpaceStrippedPasswordToLocalFakeServer() throws Exception {
        Logger smtpLogger = (Logger) LoggerFactory.getLogger(SmtpPasswordResetMailer.class);
        Logger fallbackLogger = (Logger) LoggerFactory.getLogger(LoggingPasswordResetMailer.class);
        ListAppender<ILoggingEvent> logAppender = new ListAppender<>();
        logAppender.start();
        smtpLogger.addAppender(logAppender);
        fallbackLogger.addAppender(logAppender);

        try (TinyFakeSmtpServer fakeSmtp = new TinyFakeSmtpServer()) {
            JavaMailSenderImpl sender = new JavaMailSenderImpl();
            sender.setHost("127.0.0.1");
            sender.setPort(fakeSmtp.port());
            sender.setDefaultEncoding("UTF-8");
            sender.setUsername("  noreply@vietspecialty.vn  ");
            // Mật khẩu ứng dụng Gmail có khoảng trắng
            sender.setPassword("abcd efgh ijkl mnop");
            Properties props = sender.getJavaMailProperties();
            props.put("mail.smtp.auth", "true");
            props.put("mail.smtp.starttls.enable", "false");
            props.put("mail.smtp.connectiontimeout", "5000");
            props.put("mail.smtp.timeout", "5000");
            props.put("mail.smtp.writetimeout", "5000");

            AppProperties appProps = new AppProperties();
            appProps.getPasswordReset().setFromName("VietSpecialty");

            SmtpPasswordResetMailer mailer = new SmtpPasswordResetMailer(sender, appProps);
            assertTrue(mailer.isConfigured());

            String toEmail = "khachhang.bimat@vietspecialty.vn";
            String dangerousName = "Nguyễn <script>alert(\"xss\")</script> & An";
            String resetLink = "https://vietspecialty.vn/reset-password?token=Tok_256Bit_Secret_XYZ";
            String resetCode = "007319";

            boolean sent = mailer.sendResetEmail(toEmail, dangerousName, resetLink, resetCode, 30, 10);
            assertTrue(sent, "Gửi qua fake SMTP ServerSocket phải thành công");

            // Cũng kiểm tra LoggingPasswordResetMailer ở chế độ mặc định (logLinks=false) không ghi lộ mã/link/email đầy đủ
            LoggingPasswordResetMailer fallback = new LoggingPasswordResetMailer(appProps);
            assertFalse(fallback.isConfigured());
            assertFalse(fallback.sendResetEmail(toEmail, dangerousName, resetLink, resetCode, 30, 10));

            FakeSmtpCapture captured = fakeSmtp.awaitMessage(5, TimeUnit.SECONDS);
            assertNotNull(captured, "Fake SMTP server phải nhận được bản tin");
            assertEquals("noreply@vietspecialty.vn", captured.authUsername());
            assertEquals("abcdefghijklmnop", captured.authPassword(), "Phải tự bỏ khoảng trắng trong mật khẩu ứng dụng Gmail");

            MimeMessage parsed = new MimeMessage(
                    Session.getInstance(new Properties()),
                    new ByteArrayInputStream(captured.rawMimeBytes())
            );

            // Tiêu đề tiếng Việt UTF-8 giải mã đầy đủ + From = MAIL_USERNAME kèm tên hiển thị
            assertEquals("[VietSpecialty] Mã xác nhận và liên kết đặt lại mật khẩu", parsed.getSubject());
            InternetAddress fromAddr = (InternetAddress) parsed.getFrom()[0];
            assertEquals("noreply@vietspecialty.vn", fromAddr.getAddress());
            assertEquals("VietSpecialty", fromAddr.getPersonal());
            assertEquals(toEmail, ((InternetAddress) parsed.getAllRecipients()[0]).getAddress());

            Map<String, String> parts = new HashMap<>();
            collectTextParts(parsed, parts);
            String plainPart = parts.get("text/plain");
            String htmlPart = parts.get("text/html");
            assertNotNull(plainPart, "Phải có phần text/plain");
            assertNotNull(htmlPart, "Phải có phần text/html");

            // Cả hai phần đều chứa mã 6 chữ số, liên kết, thời hạn riêng (10 phút & 30 phút) và lời nhắc bỏ qua nếu không yêu cầu
            for (String body : List.of(plainPart, htmlPart)) {
                assertTrue(body.contains(resetCode), "Thiếu mã 6 số trong nội dung mail: " + body);
                assertTrue(body.contains(resetLink), "Thiếu liên kết đặt lại trong nội dung mail: " + body);
                assertTrue(body.contains("10 phút"), "Thiếu thời hạn 10 phút của mã: " + body);
                assertTrue(body.contains("30 phút"), "Thiếu thời hạn 30 phút của liên kết: " + body);
                assertTrue(body.toLowerCase(Locale.ROOT).contains("bỏ qua email này"), "Thiếu câu nhắc bỏ qua nếu không yêu cầu: " + body);
            }

            // Phần HTML bắt buộc escape tên người dùng chứa thẻ <script> & ký tự đặc biệt, giữ đúng tiếng Việt UTF-8
            assertFalse(htmlPart.contains("<script>"), "HTML không được chứa thẻ <script> thô: " + htmlPart);
            assertTrue(htmlPart.contains("Nguyễn &lt;script&gt;alert(&quot;xss&quot;)&lt;/script&gt; &amp; An"), htmlPart);

            // Kiểm tra log tuyệt đối không chứa mã 6 số, liên kết, mật khẩu SMTP hay địa chỉ email đầy đủ
            for (ILoggingEvent ev : logAppender.list) {
                String msg = ev.getFormattedMessage();
                assertFalse(msg.contains(resetCode), "Log bị lộ mã 6 số: " + msg);
                assertFalse(msg.contains("Tok_256Bit_Secret_XYZ") || msg.contains(resetLink), "Log bị lộ liên kết đặt lại: " + msg);
                assertFalse(msg.contains("abcdefghijklmnop") || msg.contains("abcd efgh"), "Log bị lộ mật khẩu SMTP: " + msg);
                assertFalse(msg.contains(toEmail), "Log bị lộ địa chỉ email đầy đủ: " + msg);
            }
        } finally {
            smtpLogger.detachAppender(logAppender);
            fallbackLogger.detachAppender(logAppender);
            logAppender.stop();
        }
    }

    private static boolean matchesEnv(OnSmtpCredentialsConfiguredCondition condition, String user, String pass) {
        MockEnvironment env = new MockEnvironment()
                .withProperty("spring.mail.username", user)
                .withProperty("spring.mail.password", pass);
        ConditionContext ctx = mock(ConditionContext.class);
        when(ctx.getEnvironment()).thenReturn(env);
        return condition.matches(ctx, null);
    }

    private static void collectTextParts(Part part, Map<String, String> out) throws Exception {
        if (part.isMimeType("text/plain")) {
            out.put("text/plain", String.valueOf(part.getContent()));
        } else if (part.isMimeType("text/html")) {
            out.put("text/html", String.valueOf(part.getContent()));
        } else if (part.isMimeType("multipart/*")) {
            Multipart mp = (Multipart) part.getContent();
            for (int i = 0; i < mp.getCount(); i++) {
                BodyPart bp = mp.getBodyPart(i);
                collectTextParts(bp, out);
            }
        }
    }

    private record FakeSmtpCapture(String authUsername, String authPassword, byte[] rawMimeBytes) {}

    /** Máy chủ ESMTP tối giản chạy trên ServerSocket 127.0.0.1 trong cùng tiến trình để bắt AUTH và nội dung DATA. */
    private static final class TinyFakeSmtpServer implements AutoCloseable {
        private final ServerSocket serverSocket;
        private final ExecutorService executor = Executors.newSingleThreadExecutor();
        private final BlockingQueue<FakeSmtpCapture> captures = new LinkedBlockingQueue<>();

        TinyFakeSmtpServer() throws IOException {
            this.serverSocket = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
            executor.submit(this::acceptOne);
        }

        int port() {
            return serverSocket.getLocalPort();
        }

        FakeSmtpCapture awaitMessage(long timeout, TimeUnit unit) throws InterruptedException {
            return captures.poll(timeout, unit);
        }

        private void acceptOne() {
            try (Socket socket = serverSocket.accept()) {
                socket.setSoTimeout(5000);
                BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                BufferedWriter out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));

                writeLine(out, "220 127.0.0.1 ESMTP TinyFakeSmtp");
                String authUser = "";
                String authPass = "";
                ByteArrayOutputStream mimeBuf = new ByteArrayOutputStream();
                boolean inData = false;

                String line;
                while ((line = in.readLine()) != null) {
                    if (inData) {
                        if (".".equals(line)) {
                            inData = false;
                            writeLine(out, "250 2.0.0 OK");
                        } else {
                            String unstuffed = line.startsWith("..") ? line.substring(1) : line;
                            mimeBuf.write(unstuffed.getBytes(StandardCharsets.UTF_8));
                            mimeBuf.write("\r\n".getBytes(StandardCharsets.UTF_8));
                        }
                        continue;
                    }

                    String upper = line.toUpperCase(Locale.ROOT);
                    if (upper.startsWith("EHLO") || upper.startsWith("HELO")) {
                        writeLine(out, "250-127.0.0.1");
                        writeLine(out, "250-AUTH PLAIN LOGIN");
                        writeLine(out, "250 8BITMIME");
                    } else if (upper.startsWith("AUTH PLAIN")) {
                        String b64 = line.length() > 10 ? line.substring(10).trim() : "";
                        if (b64.isEmpty()) {
                            writeLine(out, "334 ");
                            b64 = in.readLine();
                        }
                        String decoded = new String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8);
                        String[] parts = decoded.split("\0", -1);
                        if (parts.length >= 3) {
                            authUser = parts[1];
                            authPass = parts[2];
                        }
                        writeLine(out, "235 2.7.0 Authentication successful");
                    } else if (upper.startsWith("AUTH LOGIN")) {
                        writeLine(out, "334 VXNlcm5hbWU6");
                        authUser = new String(Base64.getDecoder().decode(in.readLine().trim()), StandardCharsets.UTF_8);
                        writeLine(out, "334 UGFzc3dvcmQ6");
                        authPass = new String(Base64.getDecoder().decode(in.readLine().trim()), StandardCharsets.UTF_8);
                        writeLine(out, "235 2.7.0 Authentication successful");
                    } else if (upper.startsWith("MAIL FROM:") || upper.startsWith("RCPT TO:")) {
                        writeLine(out, "250 2.1.0 OK");
                    } else if (upper.equals("DATA")) {
                        inData = true;
                        writeLine(out, "354 End data with <CR><LF>.<CR><LF>");
                    } else if (upper.startsWith("QUIT")) {
                        writeLine(out, "221 2.0.0 Bye");
                        break;
                    } else {
                        writeLine(out, "250 OK");
                    }
                }
                captures.offer(new FakeSmtpCapture(authUser, authPass, mimeBuf.toByteArray()));
            } catch (Exception ignored) {
            }
        }

        private static void writeLine(BufferedWriter out, String s) throws IOException {
            out.write(s);
            out.write("\r\n");
            out.flush();
        }

        @Override
        public void close() throws IOException {
            executor.shutdownNow();
            serverSocket.close();
        }
    }
}
