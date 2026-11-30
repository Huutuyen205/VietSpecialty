-- ĐỀ XUẤT - KHÔNG TỰ CHẠY. Từng khối độc lập; chạy khối nào anh/chị đã duyệt. Có sao lưu + hoàn tác.

-- A) Ẩn (không xóa) sản phẩm test đang hiện công khai
-- UPDATE products SET status = 'HIDDEN' WHERE id = 351;
-- HOÀN TÁC: UPDATE products SET status = 'ACTIVE' WHERE id = 351;

-- B) Đặt lại sold_count bằng số lượng thực đã giao
-- CREATE TABLE IF NOT EXISTS products_sold_backup AS SELECT id, sold_count FROM products;
-- UPDATE products p
--   LEFT JOIN (SELECT oi.product_id, SUM(oi.quantity) q FROM order_items oi
--              JOIN orders o ON o.id = oi.order_id WHERE o.status = 'DELIVERED' GROUP BY oi.product_id) d
--     ON d.product_id = p.id
--   SET p.sold_count = COALESCE(d.q, 0);
-- HOÀN TÁC: UPDATE products p JOIN products_sold_backup b ON b.id = p.id SET p.sold_count = b.sold_count;
--           DROP TABLE products_sold_backup;

-- C) Tài khoản test chưa có đơn: KHÓA (đảo ngược được) thay vì xóa. Xem giá trị enum trạng thái đang dùng trước khi chạy.
-- SELECT DISTINCT status FROM users;
-- UPDATE users SET status = 'LOCKED' WHERE id IN (894,895,896,897,898,900,901,902,9469);
-- HOÀN TÁC: UPDATE users SET status = 'ACTIVE' WHERE id IN (894,895,896,897,898,900,901,902,9469);
--   (Muốn XÓA hẳn: chỉ sau khi chủ dự án đồng ý; các tài khoản này không có đơn hàng nhưng có thể có giỏ hàng/yêu thích/đánh giá liên kết.)

-- D) Ảnh sai: đặt ảnh tạm (placeholder) cho sản phẩm sai ảnh, chờ ảnh thật
-- CREATE TABLE IF NOT EXISTS product_images_backup AS SELECT * FROM product_images;
-- UPDATE product_images SET image_url = '/images/demo/placeholder.svg'
--   WHERE is_primary = 1 AND product_id IN (77, 83, 71, 84, 72, 73, 65);
-- HOÀN TÁC: UPDATE product_images pi JOIN product_images_backup b ON b.id = pi.id SET pi.image_url = b.image_url;
