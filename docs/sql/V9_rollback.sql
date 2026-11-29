-- Hoàn tác migration V9 (chạy thủ công; mất dữ liệu lý do hoàn tiền đã lưu trong 3 cột này).
ALTER TABLE order_status_history DROP COLUMN event_type;
ALTER TABLE orders DROP COLUMN refund_requested_at, DROP COLUMN refund_reason;
-- Sau đó xóa dòng V9 khỏi bảng lịch sử Flyway để migration có thể chạy lại:
-- DELETE FROM flyway_schema_history WHERE version = '9';
