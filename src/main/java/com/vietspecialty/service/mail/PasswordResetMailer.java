package com.vietspecialty.service.mail;

/** Cổng gửi email đặt lại mật khẩu (gồm cả liên kết và mã xác nhận 6 chữ số). */
@FunctionalInterface
public interface PasswordResetMailer {

    /** @return true nếu email đã được giao cho máy chủ mail; false nếu chưa gửi được/chưa cấu hình. */
    boolean sendResetEmail(String toEmail, String fullName, String resetLink, String resetCode,
                           int linkValidMinutes, int codeValidMinutes);

    /** Bộ gửi email thật đã được cấu hình hay chưa (chỉ phụ thuộc cấu hình hệ thống, không phụ thuộc tài khoản). */
    default boolean isConfigured() {
        return true;
    }
}
