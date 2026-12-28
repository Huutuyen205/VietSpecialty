-- Bổ sung mã xác nhận 6 chữ số (lưu BCrypt hash, hạn riêng, đếm số lần thử sai) gắn cùng dòng với token link.
-- Hoàn tác: docs/sql/V11_rollback.sql
ALTER TABLE password_reset_tokens
  ADD COLUMN code_hash       VARCHAR(100) NULL AFTER token_hash,
  ADD COLUMN code_expires_at DATETIME     NULL AFTER expires_at,
  ADD COLUMN code_attempts   INT          NOT NULL DEFAULT 0 AFTER code_expires_at;
