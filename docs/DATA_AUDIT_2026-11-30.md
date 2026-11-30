# Rà soát dữ liệu (Đợt 4) - 30/11/2026

Chỉ ĐỌC. Chưa sửa/xóa gì trong CSDL. Mọi thay đổi chờ chủ dự án chọn, script ở `docs/sql/data_cleanup_proposal.sql`.

## 1. Ảnh sản phẩm (BUG-06)
Nguyên nhân: 30/32 sản phẩm dùng ảnh stock Unsplash gán thủ công theo từ khóa, không kiểm khớp món. 2 sản phẩm do QA tạo có file ảnh hỏng.

| Sản phẩm | Vấn đề | Đề xuất |
|---|---|---|
| 77 Kẹo Cu Đơ Hà Tĩnh | Ảnh là bánh cupcake (QA xác nhận) | Thay ảnh kẹo cu đơ thật |
| 83 Mắm Cá Linh Châu Đốc | Dùng chung ảnh với 71 Tôm Chua (`photo-1563379091339`) | Ảnh mắm cá linh thật |
| 71 Tôm Chua Huế | Chung ảnh với 83 | Ảnh tôm chua thật |
| 84 Muối Tôm Tây Ninh | Chung ảnh với 72 Nước Mắm Nam Ô (`photo-1589302168068`) | Ảnh muối tôm thật |
| 72 Nước Mắm Nam Ô | Chung ảnh với 84 | Ảnh chai nước mắm |
| 73 Tỏi Mồ Côi Lý Sơn | Chung ảnh với 65 Tỏi Đen (`photo-1615485290382`); QA thấy là bông cải | Ảnh tỏi mồ côi thật |
| 65 Tỏi Đen | Chung ảnh với 73 | Ảnh tỏi đen thật |
| 68 Rượu Mơ / 85 Rượu Sen | Chung ảnh (`photo-1510812431401`) | Mỗi loại một ảnh |
| 351 Trà Shan Tuyết Test 2 | File `uploads/products/b282c00b-....jpg` chỉ 23 byte (ảnh hỏng) | Ẩn (xem mục 2) |
| 349 Trà Shan Tuyết Đã Sửa | File 25 byte (hỏng); đã HIDDEN | Giữ ẩn |

Chưa kiểm khớp nội dung của các ảnh còn lại (cần nhìn từng ảnh). Không tự lấy ảnh có bản quyền: cần anh/chị cung cấp ảnh hoặc cho phép dùng ảnh placeholder tạm (`/images/demo/placeholder.svg`) cho các sản phẩm sai ảnh.

## 2. Dữ liệu rác
- Sản phẩm: `351 Trà Shan Tuyết Test 2` (ACTIVE, đã bán 1, thuộc shop 77) đang hiện công khai; `349 ... Đã Sửa` đã HIDDEN.
- Tài khoản (đều role USER, ACTIVE, **0 đơn hàng**): 894 `test_e223c402@vietspecialty.vn`, 895 `xss_test_1@example.com`, 896 `duplicate_test_1794968151@example.com`, 897 `plus84_84f28f@vietspecialty.vn`, 898 `user_test_2c1b02@vietspecialty.vn`, 900 `dinh_dang_sai@com`, 901 `user@com`, 902 `user_test_980d52@vietspecialty.vn`, 9469 `qa3011@example.com`.
- Không đụng: admin (1), buyer/seller demo (140-143), `huutuyen123tc@gmail.com` (354, có vẻ là tài khoản thật).
- Email sai định dạng (`user@com`, `dinh_dang_sai@com`) là do chặn đăng ký mới chỉ có từ BUG-09; hai tài khoản này tạo trước đó.

## 3. Số "Đã bán" không khớp doanh thu
Nguyên nhân: `DataInitializer` gán `sold_count` ngẫu nhiên 15-99 cho mỗi sản phẩm lúc seed; `sold_count` chỉ tăng thật khi đơn được giao.

| Shop | Tổng "đã bán" hiển thị | Số lượng thực đã giao | Doanh thu đã giao |
|---|---|---|---|
| 77 HTX Trà Tân Cương | 511 | 4 | 2.811.957₫ |
| 78 Đặc Sản Cố Đô Huế | 624 | 0 | 0₫ |
| 79 Đặc Sản Miền Tây | 667 | 0 | 0₫ |

Đề xuất: đặt lại `sold_count` bằng số lượng thực trong đơn DELIVERED (script có sao lưu + hoàn tác), và đổi seed về 0 (cùng cách đã làm với đánh giá).
