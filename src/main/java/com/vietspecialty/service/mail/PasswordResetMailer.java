package com.vietspecialty.service.mail;

/** Cổng gửi email đặt lại mật khẩu. Gắn bộ gửi SMTP thật bằng cách khai báo một bean implement interface này. */
public interface PasswordResetMailer {

    /** @return true nếu email đã được giao cho máy chủ mail; false nếu chưa gửi được/chưa cấu hình. */
    boolean sendResetLink(String toEmail, String fullName, String resetLink, int validMinutes);
}
