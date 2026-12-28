package db.migration;

import com.vietspecialty.config.SeedProductCatalog;
import com.vietspecialty.util.VietnameseTextUtils;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * V12: Chuẩn hóa ảnh (/images/products/<slug>.jpg), tỉnh/thành (34 tỉnh), nơi xuất xứ (origin_detail),
 * search_text và ảnh chụp trong order_items cho 30 sản phẩm mẫu trên các CSDL đã tồn tại.
 * - Khớp sản phẩm theo slug (không phụ thuộc id).
 * - Có chốt bảo vệ để giữ nguyên mọi trường mà người bán đã tự chỉnh sửa.
 * - Dùng trực tiếp VietnameseTextUtils.toSearchableText để đồng bộ tuyệt đối với DataInitializer.
 */
public class V12__fix_seed_product_data_and_images extends BaseJavaMigration {

    private record ProvinceRow(int id, String name, String slug) {}

    @Override
    public void migrate(Context context) throws Exception {
        migrateConnection(context.getConnection());
    }

    public static void migrateConnection(Connection conn) throws SQLException {
        Map<String, ProvinceRow> provincesBySlug = loadProvinces(conn);
        if (provincesBySlug.isEmpty()) {
            throw new IllegalStateException("Bảng provinces trống khi chạy migration V12");
        }

        String selectProductSql = """
                SELECT p.id, p.name, p.short_description, p.origin_detail, p.province_id,
                       pr.slug AS province_slug, pr.name AS province_name,
                       c.name AS category_name
                FROM products p
                JOIN provinces pr ON pr.id = p.province_id
                JOIN categories c ON c.id = p.category_id
                WHERE p.slug = ?
                """;
        String updateProductSql = """
                UPDATE products
                SET province_id = ?, origin_detail = ?, search_text = ?
                WHERE id = ?
                """;
        String selectImagesSql = "SELECT id, image_url FROM product_images WHERE product_id = ?";
        String updateImageSql = "UPDATE product_images SET image_url = ? WHERE id = ?";
        String selectOrderItemsSql = "SELECT id, product_image_url FROM order_items WHERE product_id = ?";
        String updateOrderItemSql = "UPDATE order_items SET product_image_url = ? WHERE id = ?";

        try (PreparedStatement selectProduct = conn.prepareStatement(selectProductSql);
             PreparedStatement updateProduct = conn.prepareStatement(updateProductSql);
             PreparedStatement selectImages = conn.prepareStatement(selectImagesSql);
             PreparedStatement updateImage = conn.prepareStatement(updateImageSql);
             PreparedStatement selectOrderItems = conn.prepareStatement(selectOrderItemsSql);
             PreparedStatement updateOrderItem = conn.prepareStatement(updateOrderItemSql)) {

            for (SeedProductCatalog.SeedProductSpec spec : SeedProductCatalog.ALL) {
                ProvinceRow targetProvince = provincesBySlug.get(spec.provinceSlug());
                if (targetProvince == null) {
                    throw new IllegalStateException("Không tìm thấy tỉnh/thành trong bảng provinces cho slug: " + spec.provinceSlug());
                }

                selectProduct.setString(1, spec.slug());
                long productId;
                String currentName;
                String currentShortDesc;
                String currentOriginDetail;
                int currentProvinceId;
                String currentProvinceSlug;
                String currentProvinceName;
                String currentCategoryName;

                try (ResultSet rs = selectProduct.executeQuery()) {
                    if (!rs.next()) {
                        // CSDL mới tinh: Flyway chạy trước DataInitializer nên chưa có dòng sản phẩm
                        continue;
                    }
                    productId = rs.getLong("id");
                    currentName = rs.getString("name");
                    currentShortDesc = rs.getString("short_description");
                    currentOriginDetail = rs.getString("origin_detail");
                    currentProvinceId = rs.getInt("province_id");
                    currentProvinceSlug = rs.getString("province_slug");
                    currentProvinceName = rs.getString("province_name");
                    currentCategoryName = rs.getString("category_name");
                }

                int effectiveProvinceId = currentProvinceId;
                String effectiveProvinceName = currentProvinceName;
                boolean provinceChanged = false;
                if (!spec.oldProvinceSlug().equals(spec.provinceSlug())
                        && spec.oldProvinceSlug().equals(currentProvinceSlug)) {
                    effectiveProvinceId = targetProvince.id();
                    effectiveProvinceName = targetProvince.name();
                    provinceChanged = true;
                }

                String effectiveOriginDetail = currentOriginDetail;
                boolean originChanged = false;
                if (Objects.equals(currentOriginDetail, spec.oldGeneratedOriginDetail())) {
                    effectiveOriginDetail = spec.originDetail();
                    originChanged = true;
                }

                if (provinceChanged || originChanged) {
                    String recomputedSearchText = VietnameseTextUtils.toSearchableText(
                            currentName,
                            currentShortDesc,
                            effectiveOriginDetail,
                            effectiveProvinceName,
                            currentCategoryName
                    );
                    updateProduct.setInt(1, effectiveProvinceId);
                    updateProduct.setString(2, effectiveOriginDetail);
                    updateProduct.setString(3, recomputedSearchText);
                    updateProduct.setLong(4, productId);
                    updateProduct.executeUpdate();
                }

                String targetImageUrl = spec.imageUrl();

                selectImages.setLong(1, productId);
                try (ResultSet imgRs = selectImages.executeQuery()) {
                    while (imgRs.next()) {
                        long imageId = imgRs.getLong("id");
                        String currentImageUrl = imgRs.getString("image_url");
                        if (SeedProductCatalog.isReplaceableSeedImageUrl(currentImageUrl, spec.slug())) {
                            updateImage.setString(1, targetImageUrl);
                            updateImage.setLong(2, imageId);
                            updateImage.executeUpdate();
                        }
                    }
                }

                selectOrderItems.setLong(1, productId);
                try (ResultSet oiRs = selectOrderItems.executeQuery()) {
                    while (oiRs.next()) {
                        long orderItemId = oiRs.getLong("id");
                        String currentOrderImg = oiRs.getString("product_image_url");
                        if (SeedProductCatalog.isReplaceableSeedImageUrl(currentOrderImg, spec.slug())) {
                            updateOrderItem.setString(1, targetImageUrl);
                            updateOrderItem.setLong(2, orderItemId);
                            updateOrderItem.executeUpdate();
                        }
                    }
                }
            }
        }
    }

    private static Map<String, ProvinceRow> loadProvinces(Connection conn) throws SQLException {
        Map<String, ProvinceRow> map = new HashMap<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT id, name, slug FROM provinces");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                ProvinceRow row = new ProvinceRow(rs.getInt("id"), rs.getString("name"), rs.getString("slug"));
                map.put(row.slug(), row);
            }
        }
        return map;
    }
}
