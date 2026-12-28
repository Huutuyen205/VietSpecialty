-- Hoàn tác migration V11 (chạy thủ công).
ALTER TABLE password_reset_tokens
  DROP COLUMN code_attempts,
  DROP COLUMN code_expires_at,
  DROP COLUMN code_hash;
-- DELETE FROM flyway_schema_history WHERE version = '11';
