-- BUG-06 / BUG-10: CHI DOC, khong sua du lieu. Chay thu cong tren MySQL de xem truoc khi quyet dinh.

-- 1) San pham co ten giong du lieu thu nghiem dang hien cong khai (BUG-10)
SELECT id, name, slug, status, shop_id FROM products
WHERE status = 'ACTIVE' AND (name LIKE '%Test%' OR name LIKE '%test%' OR slug LIKE '%test%');

-- 2) San pham khong co anh chinh hoac anh tro toi file khong ton tai (BUG-06; kiem tra file trong thu muc uploads/)
SELECT p.id, p.name, pi.image_url FROM products p
LEFT JOIN product_images pi ON pi.product_id = p.id AND pi.is_primary = 1
WHERE p.status = 'ACTIVE' AND (pi.id IS NULL OR pi.image_url IS NULL OR pi.image_url = '');

-- De xuat AN (khong xoa) neu dong y: chuyen status sang trang thai khong cong khai, co the hoan tac:
-- UPDATE products SET status = 'HIDDEN' WHERE id IN (<id cac san pham test>);
-- HOAN TAC: UPDATE products SET status = 'ACTIVE' WHERE id IN (<cung danh sach>);
