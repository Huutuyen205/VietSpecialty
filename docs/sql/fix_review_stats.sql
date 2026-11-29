-- BUG-02: đồng bộ products.avg_rating / review_count với các review VISIBLE thật.
-- KHÔNG tự chạy. Sao lưu trước. Chạy thủ công trên MySQL.
-- Sao lưu giá trị cũ để hoàn tác:
CREATE TABLE IF NOT EXISTS products_rating_backup AS
  SELECT id, avg_rating, review_count FROM products;

UPDATE products p
LEFT JOIN (
  SELECT product_id, COUNT(*) AS cnt, ROUND(AVG(rating), 1) AS av
  FROM reviews WHERE status = 'VISIBLE' GROUP BY product_id
) r ON r.product_id = p.id
SET p.review_count = COALESCE(r.cnt, 0),
    p.avg_rating   = COALESCE(r.av, 0.0);

-- HOÀN TÁC:
-- UPDATE products p JOIN products_rating_backup b ON b.id = p.id
--   SET p.avg_rating = b.avg_rating, p.review_count = b.review_count;
-- DROP TABLE products_rating_backup;
