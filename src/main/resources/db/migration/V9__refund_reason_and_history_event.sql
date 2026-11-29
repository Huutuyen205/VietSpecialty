-- Đợt 1 (hoàn tiền): lưu lý do người mua yêu cầu hoàn tiền và gắn loại sự kiện cho mốc lịch sử đơn.
-- Chỉ THÊM cột (NULL), không đổi dữ liệu cũ. Hoàn tác: docs/sql/V9_rollback.sql
ALTER TABLE orders
  ADD COLUMN refund_reason VARCHAR(500) NULL AFTER cancel_reason,
  ADD COLUMN refund_requested_at DATETIME NULL AFTER refund_reason;

ALTER TABLE order_status_history
  ADD COLUMN event_type VARCHAR(30) NULL AFTER note;
