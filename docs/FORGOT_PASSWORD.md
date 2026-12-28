# Quên mật khẩu bằng email (Liên kết & Mã xác nhận 6 chữ số)

## Luồng hoạt động
1. **Yêu cầu đặt lại (`GET/POST /forgot-password`)**:
   - Người dùng nhập email đăng ký → hệ thống luôn chuyển hướng tới `/forgot-password?sent=1` cho mọi địa chỉ email (email được điền sẵn vào biểu mẫu qua Flash Attribute của phiên, không bao giờ gắn lên URL).
   - Nếu chưa cấu hình máy chủ SMTP (`MAIL_USERNAME` / `MAIL_PASSWORD` để trống), trang hiển thị thông báo trung thực rằng hệ thống chưa thiết lập chức năng gửi email (chỉ phụ thuộc cấu hình, không phụ thuộc tài khoản có tồn tại hay không).
2. **Cấp và gửi email đặt lại**:
   - Khi tài khoản tồn tại và đang hoạt động (`ACTIVE`): vô hiệu mọi mã/liên kết cũ chưa dùng của tài khoản, sinh đồng thời trên cùng một dòng `password_reset_tokens` (migration `V10` + `V11`):
     - **Token liên kết ngẫu nhiên 256 bit**: chỉ lưu băm **SHA-256** (`token_hash`), có hiệu lực **30 phút** (`app.password-reset.token-ttl-minutes`).
     - **Mã xác nhận 6 chữ số** (`SecureRandom`, giữ nguyên các chữ số `0` ở đầu): lưu băm bằng **`PasswordEncoder` (BCrypt)** (`code_hash`), có hiệu lực **10 phút** (`app.password-reset.code-ttl-minutes`).
   - Gửi bất đồng bộ **một email UTF-8 tiếng Việt** (gồm cả phần `text/plain` và `text/html`, tên người nhận được HTML-escape) chứa cả mã 6 chữ số, liên kết `APP_BASE_URL/reset-password?token=...`, thời hạn hiệu lực của từng cách và lưu ý bỏ qua nếu không yêu cầu.
3. **Đặt lại mật khẩu bằng một trong hai cách**:
   - **Cách 1 — Nhập mã 6 chữ số (`POST /reset-password/code`)** ngay trên trang `/forgot-password?sent=1`: nhập email, mã 6 chữ số (`inputmode="numeric"`, `autocomplete="one-time-code"`) và mật khẩu mới (8–64 ký tự). Khi báo lỗi, biểu mẫu giữ lại email nhưng không bao giờ giữ lại mật khẩu.
   - **Cách 2 — Mở liên kết (`GET/POST /reset-password?token=...`)**: nhập mật khẩu mới (8–64 ký tự).
   - **Khi thành công (cả hai cách dùng chung một hàm xử lý)**: cập nhật mật khẩu mới, vô hiệu toàn bộ dòng token/mã của tài khoản (dùng mã sẽ làm liên kết hết hiệu lực và ngược lại), hủy mọi phiên đăng nhập hiện hành của tài khoản (`SessionInvalidator`), chuyển hướng tới `/login?reset=1`.

## Chống lạm dụng & Bảo mật
- **Không lộ sự tồn tại của tài khoản & chống dò thời gian**:
  - Cùng một phản hồi và cùng thông báo lỗi cho mã sai, mã hết hạn, vượt quá số lần thử, email không tồn tại và tài khoản bị khóa.
  - Mọi yêu cầu `requestReset` đều thực hiện đúng 1 phép băm `PasswordEncoder.encode` trước khi tra cứu người dùng; mọi lượt xác minh mã `resetPasswordWithCode` (sau khi qua bước kiểm tra quy tắc mật khẩu) đều thực hiện đúng 1 phép so khớp `PasswordEncoder.matches` (dùng băm giả `dummyCodeHash` khi không có dòng mã hợp lệ).
- **Giới hạn thử sai và tốc độ**:
  - Tối đa **3 yêu cầu/giờ cho mỗi tài khoản** (`app.password-reset.max-requests-per-hour`).
  - Tối đa **10 yêu cầu gửi email/giờ cho mỗi IP** trên `POST /forgot-password`.
  - Tối đa **20 lượt gửi mã xác nhận/giờ cho mỗi IP** trên `POST /reset-password/code` (bộ đếm tách riêng với bộ đếm yêu cầu gửi email).
  - Tối đa **5 lần nhập sai cho mỗi mã 6 chữ số** (`app.password-reset.code-max-attempts`): kiểm tra quy tắc độ dài/khớp mật khẩu **trước** khi kiểm tra mã để lỗi gõ mật khẩu không làm mất lượt thử; khóa dòng CSDL (`PESSIMISTIC_WRITE`) và commit bộ đếm `code_attempts` ngay cả khi yêu cầu thất bại. Sau 5 lần sai, mã 6 số bị vô hiệu nhưng **liên kết 30 phút vẫn còn dùng được** để kẻ tấn công không thể phá hỏng liên kết của chủ tài khoản.
- **Bảo vệ nhật ký (Log) và Referer**:
  - Không bao giờ ghi mật khẩu, mã 6 chữ số, liên kết đặt lại hoặc địa chỉ email đầy đủ ra log (chỉ bật `[DEV ONLY]` khi cấu hình rõ `PASSWORD_RESET_LOG_LINKS=true` ở máy phát triển cục bộ).
  - Trang `/reset-password` gắn `<meta name="referrer" content="no-referrer">` và dựng liên kết từ `APP_BASE_URL`.

## Cấu hình biến môi trường SMTP (`MAIL_*`)
Khai báo các biến môi trường sau (chỉ dùng giá trị thật trên máy chủ/môi trường chạy, không lưu khóa thật vào mã nguồn):

```dotenv
APP_BASE_URL=https://your-domain.example
MAIL_HOST=smtp.gmail.com
MAIL_PORT=587
MAIL_USERNAME=your-account@gmail.com
MAIL_PASSWORD=xxxx xxxx xxxx xxxx
MAIL_FROM_NAME=VietSpecialty
```

- `SmtpPasswordResetMailer` chỉ tự động kích hoạt khi **cả `MAIL_USERNAME` và `MAIL_PASSWORD` đều khác rỗng**. Nếu để trống, ứng dụng vẫn khởi động bình thường với `LoggingPasswordResetMailer`.
- Hệ thống sử dụng xác thực SMTP (`mail.smtp.auth=true`), bắt buộc `STARTTLS` (`mail.smtp.starttls.required=true`) và giới hạn thời gian kết nối/đọc/ghi 10 giây.

## Cách tạo Mật khẩu ứng dụng (App Password) trên Gmail
Gmail không cho phép đăng nhập SMTP bằng mật khẩu tài khoản thông thường. Hãy tạo **Mật khẩu ứng dụng** theo các bước:
1. Đăng nhập tài khoản Google dùng để gửi thư, mở **Quản lý Tài khoản Google** (`https://myaccount.google.com`) → mục **Bảo mật (Security)**.
2. Bật **Xác minh 2 bước (2-Step Verification)** nếu chưa bật.
3. Trong mục **Xác minh 2 bước** (hoặc ô tìm kiếm của trang Tài khoản Google), chọn **Mật khẩu ứng dụng (App passwords)**.
4. Đặt tên ứng dụng (ví dụ: `VietSpecialty Mailer`) rồi bấm **Tạo (Create)**.
5. Google sẽ hiển thị mật khẩu 16 ký tự dạng `xxxx xxxx xxxx xxxx`. Sao chép giá trị này gán vào `MAIL_PASSWORD` (ứng dụng chấp nhận cả dạng giữ nguyên khoảng trắng lẫn dạng viết liền 16 ký tự) và đặt `MAIL_USERNAME` bằng địa chỉ Gmail tương ứng.

## Hoàn tác CSDL
- `docs/sql/V11_rollback.sql`: gỡ các cột `code_hash`, `code_expires_at`, `code_attempts` khỏi `password_reset_tokens`.
- `docs/sql/V10_rollback.sql`: xóa bảng `password_reset_tokens`.
