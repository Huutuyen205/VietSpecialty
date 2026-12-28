package com.vietspecialty.service.mail;

import com.vietspecialty.config.AppProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Bộ gửi mặc định (không phải bean) khi chưa cấu hình SMTP: không gửi email thật, chỉ ghi cảnh báo với email đã che.
 * Mã và liên kết chỉ được ghi ra log khi bật rõ ràng app.password-reset.log-links=true (dùng khi phát triển cục bộ).
 */
@Slf4j
@RequiredArgsConstructor
public class LoggingPasswordResetMailer implements PasswordResetMailer {

    private final AppProperties appProperties;

    @Override
    public boolean sendResetEmail(String toEmail, String fullName, String resetLink, String resetCode,
                                  int linkValidMinutes, int codeValidMinutes) {
        log.warn("SMTP chưa được cấu hình: KHÔNG gửi được email đặt lại mật khẩu (userEmail={}).", maskEmail(toEmail));
        if (appProperties.getPasswordReset().isLogLinks()) {
            log.warn("[DEV ONLY] Đặt lại mật khẩu cho {}: mã={} (hiệu lực {} phút), link={} (hiệu lực {} phút)",
                    maskEmail(toEmail), resetCode, codeValidMinutes, resetLink, linkValidMinutes);
        }
        return false;
    }

    @Override
    public boolean isConfigured() {
        return false;
    }

    public static String maskEmail(String email) {
        if (email == null || email.isBlank()) {
            return "";
        }
        String trimmed = email.trim();
        int at = trimmed.indexOf('@');
        if (at < 0) {
            return "***";
        }
        return at <= 1 ? "***" + trimmed.substring(at) : trimmed.charAt(0) + "***" + trimmed.substring(at);
    }
}
