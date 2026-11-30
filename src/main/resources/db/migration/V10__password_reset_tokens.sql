-- Đợt 5: quên mật khẩu. Chỉ THÊM bảng mới; không lưu token gốc, chỉ lưu SHA-256 của token.
-- Hoàn tác: docs/sql/V10_rollback.sql
CREATE TABLE password_reset_tokens (
  id          BIGINT       NOT NULL AUTO_INCREMENT,
  user_id     BIGINT       NOT NULL,
  token_hash  CHAR(64)     NOT NULL,
  expires_at  DATETIME     NOT NULL,
  used_at     DATETIME     NULL,
  created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_prt_token_hash (token_hash),
  KEY idx_prt_user_created (user_id, created_at),
  CONSTRAINT fk_prt_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
