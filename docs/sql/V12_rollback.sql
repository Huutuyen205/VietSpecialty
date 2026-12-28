-- Hoàn tác migration V12 (chạy thủ công).
-- Liệt kê đầy đủ giá trị cũ của 30 sản phẩm mẫu (tỉnh cũ, origin_detail cũ, ảnh Unsplash cũ) từ DataInitializer trước V12.

-- 1. Hoàn tác tỉnh xuất xứ và origin_detail của 14 sản phẩm đổi tỉnh (chỉ khi đang mang giá trị mới của V12)
UPDATE products p
  JOIN provinces old_pr ON old_pr.slug = 'thai-nguyen'
  JOIN provinces new_pr ON new_pr.slug = 'tuyen-quang'
SET p.province_id = old_pr.id,
    p.origin_detail = IF(p.origin_detail = 'Mèo Vạc, Hà Giang (nay thuộc Tuyên Quang)', 'Làng nghề truyền thống Thái Nguyên', p.origin_detail)
WHERE p.slug = 'mat-ong-rung-hoa-bac-ha' AND p.province_id = new_pr.id;

UPDATE products p
  JOIN provinces old_pr ON old_pr.slug = 'thai-nguyen'
  JOIN provinces new_pr ON new_pr.slug = 'cao-bang'
SET p.province_id = old_pr.id,
    p.origin_detail = IF(p.origin_detail = 'Phia Đén, Cao Bằng', 'Làng nghề truyền thống Thái Nguyên', p.origin_detail)
WHERE p.slug = 'mien-dong-phia-den-cao-bang' AND p.province_id = new_pr.id;

UPDATE products p
  JOIN provinces old_pr ON old_pr.slug = 'thai-nguyen'
  JOIN provinces new_pr ON new_pr.slug = 'dien-bien'
SET p.province_id = old_pr.id,
    p.origin_detail = IF(p.origin_detail = 'Mường Thanh, Điện Biên', 'Làng nghề truyền thống Thái Nguyên', p.origin_detail)
WHERE p.slug = 'gao-nep-nuong-dien-bien' AND p.province_id = new_pr.id;

UPDATE products p
  JOIN provinces old_pr ON old_pr.slug = 'thai-nguyen'
  JOIN provinces new_pr ON new_pr.slug = 'hai-phong'
SET p.province_id = old_pr.id,
    p.origin_detail = IF(p.origin_detail = 'Hải Dương (nay thuộc Hải Phòng)', 'Làng nghề truyền thống Thái Nguyên', p.origin_detail)
WHERE p.slug = 'banh-dau-xanh-rong-vang' AND p.province_id = new_pr.id;

UPDATE products p
  JOIN provinces old_pr ON old_pr.slug = 'hue'
  JOIN provinces new_pr ON new_pr.slug = 'da-nang'
SET p.province_id = old_pr.id,
    p.origin_detail = IF(p.origin_detail = 'Nam Ô, Đà Nẵng', 'Làng nghề truyền thống Huế', p.origin_detail)
WHERE p.slug = 'nuoc-mam-nam-o-ca-com-than' AND p.province_id = new_pr.id;

UPDATE products p
  JOIN provinces old_pr ON old_pr.slug = 'hue'
  JOIN provinces new_pr ON new_pr.slug = 'ha-tinh'
SET p.province_id = old_pr.id,
    p.origin_detail = IF(p.origin_detail = 'Hà Tĩnh', 'Làng nghề truyền thống Huế', p.origin_detail)
WHERE p.slug = 'keo-cu-do-ha-tinh' AND p.province_id = new_pr.id;

UPDATE products p
  JOIN provinces old_pr ON old_pr.slug = 'hue'
  JOIN provinces new_pr ON new_pr.slug = 'thanh-hoa'
SET p.province_id = old_pr.id,
    p.origin_detail = IF(p.origin_detail = 'Thanh Hóa', 'Làng nghề truyền thống Huế', p.origin_detail)
WHERE p.slug = 'nem-chua-thanh-hoa' AND p.province_id = new_pr.id;

UPDATE products p
  JOIN provinces old_pr ON old_pr.slug = 'lam-dong'
  JOIN provinces new_pr ON new_pr.slug = 'dak-lak'
SET p.province_id = old_pr.id,
    p.origin_detail = IF(p.origin_detail = 'Đắk Lắk', 'Làng nghề truyền thống Lâm Đồng', p.origin_detail)
WHERE p.slug = 'hat-mac-ca-say-nut-vo' AND p.province_id = new_pr.id;

UPDATE products p
  JOIN provinces old_pr ON old_pr.slug = 'ca-mau'
  JOIN provinces new_pr ON new_pr.slug = 'vinh-long'
SET p.province_id = old_pr.id,
    p.origin_detail = IF(p.origin_detail = 'Bến Tre (nay thuộc Vĩnh Long)', 'Làng nghề truyền thống Cà Mau', p.origin_detail)
WHERE p.slug IN ('keo-dua-sau-rieng-ben-tre', 'buoi-da-xanh-ben-tre') AND p.province_id = new_pr.id;

UPDATE products p
  JOIN provinces old_pr ON old_pr.slug = 'ca-mau'
  JOIN provinces new_pr ON new_pr.slug = 'can-tho'
SET p.province_id = old_pr.id,
    p.origin_detail = IF(p.origin_detail = 'Sóc Trăng (nay thuộc Cần Thơ)', 'Làng nghề truyền thống Cà Mau', p.origin_detail)
WHERE p.slug = 'banh-pia-soc-trang-dau-xanh' AND p.province_id = new_pr.id;

UPDATE products p
  JOIN provinces old_pr ON old_pr.slug = 'ca-mau'
  JOIN provinces new_pr ON new_pr.slug = 'an-giang'
SET p.province_id = old_pr.id,
    p.origin_detail = IF(p.origin_detail = 'Châu Đốc, An Giang', 'Làng nghề truyền thống Cà Mau', p.origin_detail)
WHERE p.slug = 'mam-ca-linh-chau-doc' AND p.province_id = new_pr.id;

UPDATE products p
  JOIN provinces old_pr ON old_pr.slug = 'ca-mau'
  JOIN provinces new_pr ON new_pr.slug = 'an-giang'
SET p.province_id = old_pr.id,
    p.origin_detail = IF(p.origin_detail = 'Phú Quốc, Kiên Giang (nay thuộc An Giang)', 'Làng nghề truyền thống Cà Mau', p.origin_detail)
WHERE p.slug = 'tieu-chin-phu-quoc' AND p.province_id = new_pr.id;

UPDATE products p
  JOIN provinces old_pr ON old_pr.slug = 'ca-mau'
  JOIN provinces new_pr ON new_pr.slug = 'tay-ninh'
SET p.province_id = old_pr.id,
    p.origin_detail = IF(p.origin_detail = 'Tây Ninh', 'Làng nghề truyền thống Cà Mau', p.origin_detail)
WHERE p.slug = 'muoi-tom-tay-ninh-thuong-hang' AND p.province_id = new_pr.id;

-- 2. Hoàn tác origin_detail của 16 sản phẩm giữ nguyên tỉnh
UPDATE products SET origin_detail = 'Làng nghề truyền thống Thái Nguyên' WHERE slug = 'tra-dinh-non-tan-cuong-thuong-hang' AND origin_detail = 'Tân Cương, Thái Nguyên';
UPDATE products SET origin_detail = 'Làng nghề truyền thống Sơn La'      WHERE slug = 'thit-trau-gac-bep-tay-bac'          AND origin_detail = 'Sơn La';
UPDATE products SET origin_detail = 'Làng nghề truyền thống Thái Nguyên' WHERE slug = 'lap-xuong-gac-bep-hun-khoi-mia'     AND origin_detail = 'Thái Nguyên';
UPDATE products SET origin_detail = 'Làng nghề truyền thống Hà Nội'      WHERE slug = 'com-moc-lang-vong-ha-noi'           AND origin_detail = 'Làng Vòng, Hà Nội';
UPDATE products SET origin_detail = 'Làng nghề truyền thống Hà Nội'      WHERE slug = 'toi-den-mot-nhanh-co-don'           AND origin_detail = 'Hà Nội';
UPDATE products SET origin_detail = 'Làng nghề truyền thống Sơn La'      WHERE slug = 'ruou-mo-rung-moc-chau'              AND origin_detail = 'Mộc Châu, Sơn La';
UPDATE products SET origin_detail = 'Làng nghề truyền thống Huế'         WHERE slug = 'me-xung-gion-co-do-hue'             AND origin_detail = 'Huế';
UPDATE products SET origin_detail = 'Làng nghề truyền thống Huế'         WHERE slug = 'tra-cung-dinh-hue-nhat-da-de-vuong' AND origin_detail = 'Huế';
UPDATE products SET origin_detail = 'Làng nghề truyền thống Huế'         WHERE slug = 'tom-chua-gia-truyen-co-do-hue'      AND origin_detail = 'Huế';
UPDATE products SET origin_detail = 'Làng nghề truyền thống Quảng Ngãi'  WHERE slug = 'toi-mo-coi-dao-ly-son'              AND origin_detail = 'Lý Sơn, Quảng Ngãi';
UPDATE products SET origin_detail = 'Làng nghề truyền thống Khánh Hòa'   WHERE slug = 'yen-sao-tinh-che-khanh-hoa'         AND origin_detail = 'Nha Trang, Khánh Hòa';
UPDATE products SET origin_detail = 'Làng nghề truyền thống Lâm Đồng'    WHERE slug = 'ca-phe-arabica-cau-dat'             AND origin_detail = 'Cầu Đất, Đà Lạt, Lâm Đồng';
UPDATE products SET origin_detail = 'Làng nghề truyền thống Cà Mau'      WHERE slug = 'tom-kho-sinh-thai-rach-goc'         AND origin_detail = 'Rạch Gốc, Cà Mau';
UPDATE products SET origin_detail = 'Làng nghề truyền thống Cà Mau'      WHERE slug = 'kho-ca-sac-ran-u-minh'              AND origin_detail = 'U Minh, Cà Mau';
UPDATE products SET origin_detail = 'Làng nghề truyền thống Đồng Tháp'   WHERE slug = 'ruou-sen-dong-thap-muoi'            AND origin_detail = 'Đồng Tháp Mười, Đồng Tháp';
UPDATE products SET origin_detail = 'Làng nghề truyền thống Đồng Tháp'   WHERE slug = 'xoai-cat-chu-say-deo'               AND origin_detail = 'Cao Lãnh, Đồng Tháp';

-- 3. Hoàn tác ảnh cũ (Unsplash seed gốc; hoặc '/uploads/products/<slug>.jpg' nếu CSDL trước đó đã gán theo nguon.csv)
UPDATE product_images pi JOIN products p ON p.id = pi.product_id
SET pi.image_url = CASE p.slug
  WHEN 'tra-dinh-non-tan-cuong-thuong-hang' THEN 'https://images.unsplash.com/photo-1576092768241-dec231879fc3?w=800&auto=format&fit=crop&q=80'
  WHEN 'thit-trau-gac-bep-tay-bac'          THEN 'https://images.unsplash.com/photo-1544025162-d76694265947?w=800&auto=format&fit=crop&q=80'
  WHEN 'mat-ong-rung-hoa-bac-ha'            THEN 'https://images.unsplash.com/photo-1587049352846-4a222e784d38?w=800&auto=format&fit=crop&q=80'
  WHEN 'mien-dong-phia-den-cao-bang'        THEN 'https://images.unsplash.com/photo-1569718212165-3a8278d5f624?w=800&auto=format&fit=crop&q=80'
  WHEN 'lap-xuong-gac-bep-hun-khoi-mia'     THEN 'https://images.unsplash.com/photo-1588168333986-5078d3ae3976?w=800&auto=format&fit=crop&q=80'
  WHEN 'com-moc-lang-vong-ha-noi'           THEN 'https://images.unsplash.com/photo-1563805042-7684c019e1cb?w=800&auto=format&fit=crop&q=80'
  WHEN 'toi-den-mot-nhanh-co-don'           THEN 'https://images.unsplash.com/photo-1615485290382-441e4d049cb5?w=800&auto=format&fit=crop&q=80'
  WHEN 'gao-nep-nuong-dien-bien'            THEN 'https://images.unsplash.com/photo-1586201375761-83865001e31c?w=800&auto=format&fit=crop&q=80'
  WHEN 'banh-dau-xanh-rong-vang'            THEN 'https://images.unsplash.com/photo-1509440159596-0249088772ff?w=800&auto=format&fit=crop&q=80'
  WHEN 'ruou-mo-rung-moc-chau'              THEN 'https://images.unsplash.com/photo-1510812431401-41d2bd2722f3?w=800&auto=format&fit=crop&q=80'
  WHEN 'me-xung-gion-co-do-hue'             THEN 'https://images.unsplash.com/photo-1544816155-12df9643f363?w=800&auto=format&fit=crop&q=80'
  WHEN 'tra-cung-dinh-hue-nhat-da-de-vuong' THEN 'https://images.unsplash.com/photo-1597481499750-3e6b22637e12?w=800&auto=format&fit=crop&q=80'
  WHEN 'tom-chua-gia-truyen-co-do-hue'      THEN 'https://images.unsplash.com/photo-1563379091339-03b21ab4a4f8?w=800&auto=format&fit=crop&q=80'
  WHEN 'nuoc-mam-nam-o-ca-com-than'         THEN 'https://images.unsplash.com/photo-1589302168068-964664d93dc0?w=800&auto=format&fit=crop&q=80'
  WHEN 'toi-mo-coi-dao-ly-son'              THEN 'https://images.unsplash.com/photo-1615485290382-441e4d049cb5?w=800&auto=format&fit=crop&q=80'
  WHEN 'yen-sao-tinh-che-khanh-hoa'         THEN 'https://images.unsplash.com/photo-1607623814075-e51df1bdc82f?w=800&auto=format&fit=crop&q=80'
  WHEN 'ca-phe-arabica-cau-dat'             THEN 'https://images.unsplash.com/photo-1559056199-641a0ac8b55e?w=800&auto=format&fit=crop&q=80'
  WHEN 'hat-mac-ca-say-nut-vo'              THEN 'https://images.unsplash.com/photo-1536591375315-1b8e7225d827?w=800&auto=format&fit=crop&q=80'
  WHEN 'keo-cu-do-ha-tinh'                  THEN 'https://images.unsplash.com/photo-1544816155-12df9643f363?w=800&auto=format&fit=crop&q=80'
  WHEN 'nem-chua-thanh-hoa'                 THEN 'https://images.unsplash.com/photo-1544025162-d76694265947?w=800&auto=format&fit=crop&q=80'
  WHEN 'tom-kho-sinh-thai-rach-goc'         THEN 'https://images.unsplash.com/photo-1534482421-64566f976cfa?w=800&auto=format&fit=crop&q=80'
  WHEN 'kho-ca-sac-ran-u-minh'              THEN 'https://images.unsplash.com/photo-1534482421-64566f976cfa?w=800&auto=format&fit=crop&q=80'
  WHEN 'keo-dua-sau-rieng-ben-tre'          THEN 'https://images.unsplash.com/photo-1509440159596-0249088772ff?w=800&auto=format&fit=crop&q=80'
  WHEN 'banh-pia-soc-trang-dau-xanh'        THEN 'https://images.unsplash.com/photo-1509440159596-0249088772ff?w=800&auto=format&fit=crop&q=80'
  WHEN 'mam-ca-linh-chau-doc'               THEN 'https://images.unsplash.com/photo-1563379091339-03b21ab4a4f8?w=800&auto=format&fit=crop&q=80'
  WHEN 'muoi-tom-tay-ninh-thuong-hang'      THEN 'https://images.unsplash.com/photo-1589302168068-964664d93dc0?w=800&auto=format&fit=crop&q=80'
  WHEN 'ruou-sen-dong-thap-muoi'            THEN 'https://images.unsplash.com/photo-1510812431401-41d2bd2722f3?w=800&auto=format&fit=crop&q=80'
  WHEN 'xoai-cat-chu-say-deo'               THEN 'https://images.unsplash.com/photo-1553279768-865429fa0078?w=800&auto=format&fit=crop&q=80'
  WHEN 'tieu-chin-phu-quoc'                 THEN 'https://images.unsplash.com/photo-1596040033229-a9821ebd058d?w=800&auto=format&fit=crop&q=80'
  WHEN 'buoi-da-xanh-ben-tre'               THEN 'https://images.unsplash.com/photo-1557800636-894a64c1696f?w=800&auto=format&fit=crop&q=80'
  ELSE pi.image_url
END
WHERE pi.image_url = CONCAT('/images/products/', p.slug, '.jpg');

UPDATE order_items oi
  JOIN products p ON p.id = oi.product_id
  JOIN product_images pi_old ON pi_old.product_id = p.id AND pi_old.is_primary = 1
SET oi.product_image_url = pi_old.image_url
WHERE oi.product_image_url = CONCAT('/images/products/', p.slug, '.jpg');

-- 4. Để tính lại search_text sau khi hoàn tác: đặt search_text = NULL cho 30 sản phẩm mẫu rồi khởi động lại ứng dụng (DataInitializer.backfillMissingProductMetadata sẽ đồng bộ lại).
-- UPDATE products SET search_text = NULL WHERE slug IN ('tra-dinh-non-tan-cuong-thuong-hang','thit-trau-gac-bep-tay-bac','mat-ong-rung-hoa-bac-ha','mien-dong-phia-den-cao-bang','lap-xuong-gac-bep-hun-khoi-mia','com-moc-lang-vong-ha-noi','toi-den-mot-nhanh-co-don','gao-nep-nuong-dien-bien','banh-dau-xanh-rong-vang','ruou-mo-rung-moc-chau','me-xung-gion-co-do-hue','tra-cung-dinh-hue-nhat-da-de-vuong','tom-chua-gia-truyen-co-do-hue','nuoc-mam-nam-o-ca-com-than','toi-mo-coi-dao-ly-son','yen-sao-tinh-che-khanh-hoa','ca-phe-arabica-cau-dat','hat-mac-ca-say-nut-vo','keo-cu-do-ha-tinh','nem-chua-thanh-hoa','tom-kho-sinh-thai-rach-goc','kho-ca-sac-ran-u-minh','keo-dua-sau-rieng-ben-tre','banh-pia-soc-trang-dau-xanh','mam-ca-linh-chau-doc','muoi-tom-tay-ninh-thuong-hang','ruou-sen-dong-thap-muoi','xoai-cat-chu-say-deo','tieu-chin-phu-quoc','buoi-da-xanh-ben-tre');
-- DELETE FROM flyway_schema_history WHERE version = '12';
