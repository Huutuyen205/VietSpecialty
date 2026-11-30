package com.vietspecialty.service.mail;

import com.vietspecialty.config.AppProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Bộ gửi mặc định (không phải bean) khi CHƯA có bean PasswordResetMailer nào / chưa cấu hình SMTP: không gửi email thật. Chỉ ghi cảnh báo (không kèm link/token).
 * Link chỉ được ghi ra log khi bật rõ ràng app.password-reset.log-links=true (dùng khi phát triển cục bộ).
 */
@Slf4j
@RequiredArgsConstructor
public class LoggingPasswordResetMailer implements PasswordResetMailer {

    private final AppProperties appProperties;

    @Override
    public boolean sendResetLink(String toEmail, String fullName, String resetLink, int validMinutes) {
        log.warn("SMTP chưa được cấu hình: KHÔNG gửi được email đặt lại mật khẩu (userEmail={}).", maskEmail(toEmail));
        if (appProperties.getPasswordReset().isLogLinks()) {
            log.warn("[DEV ONLY] Link đặt lại mật khẩu cho {} (hiệu lực {} phút): {}", maskEmail(toEmail), validMinutes, resetLink);
        }
        return false;
    }

    static String maskEmail(String email) {
        if (email == null) {
            return "";
        }
        int at = email.indexOf('@');
        return at <= 1 ? "***" + email.substring(Math.max(at, 0)) : email.charAt(0) + "***" + email.substring(at);
    }
}
