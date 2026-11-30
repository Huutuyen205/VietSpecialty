# Quên mật khẩu bằng email (Đợt 5)

## Luồng
1. `/forgot-password`: nhập email → luôn hiện cùng một thông báo ("Nếu email đã đăng ký...") dù email có tồn tại hay không.
2. Nếu tài khoản tồn tại và đang hoạt động: tạo token ngẫu nhiên 256 bit, **chỉ lưu SHA-256** trong bảng `password_reset_tokens` (migration V10), hiệu lực 30 phút, dùng một lần; gửi link `APP_BASE_URL/reset-password?token=...`.
3. `/reset-password?token=...`: nhập mật khẩu mới (8-64 ký tự). Thành công: đổi mật khẩu, vô hiệu mọi token, hủy mọi phiên đăng nhập của tài khoản, chuyển tới `/login?reset=1`.

## Chống lạm dụng
- Không lộ email tồn tại: cùng phản hồi cho mọi email (kể cả tài khoản bị khóa, email rác); email gửi bất đồng bộ nên thời gian phản hồi cũng không phân biệt.
- Tối đa 3 yêu cầu/giờ cho mỗi tài khoản, 10 yêu cầu/giờ cho mỗi IP (bộ nhớ, đặt lại khi khởi động lại ứng dụng).
- Yêu cầu mới vô hiệu token cũ. Khóa dòng token khi đặt lại để hai yêu cầu song song chỉ một thành công.
- Trang đặt lại có `<meta name="referrer" content="no-referrer">` để token trong URL không bị gửi qua header Referer.
- Link dựng từ `APP_BASE_URL` (cấu hình), không dùng header Host của yêu cầu.

## Gắn SMTP (làm sau)
Dự án **chưa có thư viện gửi mail** (theo quyết định không thêm thư viện). Hiện dùng `LoggingPasswordResetMailer`: không gửi email, chỉ ghi cảnh báo.
Khi sẵn sàng:
1. Thêm `spring-boot-starter-mail` vào `pom.xml` và cấu hình `spring.mail.*` (host, port, username, password) bằng biến môi trường trong `.env`.
2. Tạo một bean implement `com.vietspecialty.service.mail.PasswordResetMailer` (dùng `JavaMailSender`); `PasswordResetService` tự dùng bean đó thay cho bộ gửi mặc định.
3. Đặt `APP_BASE_URL` về địa chỉ thật (https).

Phát triển cục bộ khi chưa có SMTP: đặt `PASSWORD_RESET_LOG_LINKS=true` để link hiện trong log (mặc định tắt, không bật ở môi trường thật).

## Hoàn tác CSDL
`docs/sql/V10_rollback.sql` (xóa bảng `password_reset_tokens`).
