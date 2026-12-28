package com.vietspecialty.service.mail;

import com.vietspecialty.config.AppProperties;
import jakarta.mail.internet.MimeMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Conditional;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * Bộ gửi email đặt lại mật khẩu qua SMTP (UTF-8 tiếng Việt, gồm cả phần plain-text và HTML).
 * Tự động loại bỏ khoảng trắng trong mật khẩu ứng dụng Gmail (ví dụ "abcd efgh ijkl mnop").
 */
@Slf4j
@Component
@Conditional(OnSmtpCredentialsConfiguredCondition.class)
public class SmtpPasswordResetMailer implements PasswordResetMailer {

    private static final String SUBJECT = "[VietSpecialty] Mã xác nhận và liên kết đặt lại mật khẩu";

    private final JavaMailSender mailSender;
    private final AppProperties appProperties;
    private final String fromEmail;

    public SmtpPasswordResetMailer(JavaMailSender mailSender, AppProperties appProperties) {
        this.mailSender = mailSender;
        this.appProperties = appProperties;
        String resolvedFrom = "";
        if (mailSender instanceof JavaMailSenderImpl impl) {
            String rawUser = impl.getUsername();
            if (rawUser != null) {
                resolvedFrom = rawUser.trim();
                impl.setUsername(resolvedFrom);
            }
            String rawPass = impl.getPassword();
            if (rawPass != null) {
                impl.setPassword(rawPass.replaceAll("\\s+", ""));
            }
        }
        this.fromEmail = resolvedFrom;
    }

    @Override
    public boolean sendResetEmail(String toEmail, String fullName, String resetLink, String resetCode,
                                  int linkValidMinutes, int codeValidMinutes) {
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());

            String fromName = appProperties.getPasswordReset().getFromName();
            if (fromName != null && !fromName.isBlank()) {
                helper.setFrom(fromEmail, fromName.trim());
            } else {
                helper.setFrom(fromEmail);
            }
            helper.setTo(toEmail);
            helper.setSubject(SUBJECT);

            String displayName = (fullName == null || fullName.isBlank()) ? "bạn" : fullName.trim();
            String plainText = buildPlainText(displayName, resetLink, resetCode, linkValidMinutes, codeValidMinutes);
            String htmlText = buildHtmlText(displayName, resetLink, resetCode, linkValidMinutes, codeValidMinutes);
            helper.setText(plainText, htmlText);

            mailSender.send(message);
            log.info("Đã gửi email đặt lại mật khẩu qua SMTP tới {}", LoggingPasswordResetMailer.maskEmail(toEmail));
            return true;
        } catch (Exception e) {
            // Tuyệt đối không ghi mã, liên kết, mật khẩu hay địa chỉ email đầy đủ ra log
            log.error("Không thể gửi email đặt lại mật khẩu qua SMTP tới {} ({})",
                    LoggingPasswordResetMailer.maskEmail(toEmail), e.getClass().getSimpleName());
            return false;
        }
    }

    private static String buildPlainText(String displayName, String resetLink, String resetCode,
                                         int linkValidMinutes, int codeValidMinutes) {
        return "Xin chào " + displayName + ",\n\n"
                + "VietSpecialty vừa nhận được yêu cầu đặt lại mật khẩu cho tài khoản của bạn.\n"
                + "Bạn có thể chọn một trong hai cách dưới đây (mỗi mã/liên kết chỉ dùng được một lần):\n\n"
                + "1. Nhập mã xác nhận 6 chữ số trên trang quên mật khẩu:\n"
                + "   Mã xác nhận: " + resetCode + " (có hiệu lực trong " + codeValidMinutes + " phút)\n\n"
                + "2. Hoặc mở trực tiếp liên kết đặt lại mật khẩu:\n"
                + "   " + resetLink + "\n"
                + "   (liên kết có hiệu lực trong " + linkValidMinutes + " phút)\n\n"
                + "Nếu bạn không yêu cầu đặt lại mật khẩu, vui lòng bỏ qua email này. "
                + "Mật khẩu hiện tại của bạn vẫn được giữ nguyên và an toàn.\n\n"
                + "Trân trọng,\n"
                + "Đội ngũ VietSpecialty";
    }

    private static String buildHtmlText(String displayName, String resetLink, String resetCode,
                                        int linkValidMinutes, int codeValidMinutes) {
        String safeName = escapeHtml(displayName);
        String safeCode = escapeHtml(resetCode);
        String safeLink = escapeHtml(resetLink);
        return "<!DOCTYPE html><html lang=\"vi\"><head><meta charset=\"UTF-8\"></head>"
                + "<body style=\"margin:0;padding:24px;background-color:#faf7f2;font-family:Arial,sans-serif;color:#1f2937;\">"
                + "<div style=\"max-width:560px;margin:0 auto;background:#ffffff;border:1px solid #e5e7eb;border-radius:14px;padding:28px;\">"
                + "<h2 style=\"margin:0 0 16px;color:#14532d;font-size:20px;\">Đặt lại mật khẩu VietSpecialty</h2>"
                + "<p style=\"font-size:14px;line-height:1.6;margin:0 0 14px;\">Xin chào <strong>" + safeName + "</strong>,</p>"
                + "<p style=\"font-size:14px;line-height:1.6;margin:0 0 16px;\">"
                + "Chúng tôi nhận được yêu cầu đặt lại mật khẩu cho tài khoản của bạn trên sàn đặc sản <strong>VietSpecialty</strong>. "
                + "Bạn có thể dùng <strong>mã xác nhận 6 chữ số</strong> hoặc bấm vào <strong>liên kết</strong> bên dưới (chỉ dùng một lần):</p>"
                + "<div style=\"background:#f0fdf4;border:1px dashed #16a34a;border-radius:12px;padding:16px;text-align:center;margin:0 0 18px;\">"
                + "<div style=\"font-size:12px;color:#166534;margin-bottom:6px;\">Mã xác nhận 6 chữ số (hiệu lực <strong>"
                + codeValidMinutes + " phút</strong>)</div>"
                + "<div style=\"font-size:28px;font-weight:700;letter-spacing:6px;color:#14532d;font-family:monospace;\">"
                + safeCode + "</div></div>"
                + "<p style=\"font-size:14px;line-height:1.6;margin:0 0 14px;\">"
                + "Hoặc bấm vào nút bên dưới để đặt lại bằng liên kết (hiệu lực <strong>" + linkValidMinutes + " phút</strong>):</p>"
                + "<p style=\"text-align:center;margin:0 0 18px;\">"
                + "<a href=\"" + safeLink + "\" style=\"display:inline-block;background:#15803d;color:#ffffff;"
                + "text-decoration:none;font-weight:600;font-size:14px;padding:11px 22px;border-radius:10px;\">"
                + "Đặt lại mật khẩu</a></p>"
                + "<p style=\"font-size:12px;color:#6b7280;word-break:break-all;margin:0 0 18px;\">"
                + "Liên kết trực tiếp: <a href=\"" + safeLink + "\" style=\"color:#15803d;\">" + safeLink + "</a></p>"
                + "<hr style=\"border:none;border-top:1px solid #e5e7eb;margin:18px 0;\">"
                + "<p style=\"font-size:12px;color:#6b7280;line-height:1.6;margin:0;\">"
                + "Nếu bạn không yêu cầu đặt lại mật khẩu, vui lòng bỏ qua email này — mật khẩu hiện tại của bạn vẫn an toàn và không có thay đổi nào được thực hiện.</p>"
                + "</div></body></html>";
    }

    static String escapeHtml(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length() + 16);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
