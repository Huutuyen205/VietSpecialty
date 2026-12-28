package com.vietspecialty.catalog;

import com.vietspecialty.config.DataInitializer;
import com.vietspecialty.config.SeedProductCatalog;
import com.vietspecialty.domain.entity.*;
import com.vietspecialty.domain.enums.*;
import com.vietspecialty.dto.request.ProductFilterRequest;
import com.vietspecialty.dto.response.ProductCardResponse;
import com.vietspecialty.repository.*;
import com.vietspecialty.service.ProductService;
import com.vietspecialty.util.VietnameseTextUtils;
import db.migration.V12__fix_seed_product_data_and_images;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.*;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
class SeedProductAndV12MigrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProvinceRepository provinceRepository;
    @Autowired private ProductService productService;
    @Autowired private DataInitializer dataInitializer;
    @Autowired private UserRepository userRepository;
    @Autowired private OrderGroupRepository orderGroupRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private OrderItemRepository orderItemRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private DataSource dataSource;
    @Autowired private EntityManager entityManager;

    private record ProductSnapshot(
            String slug,
            Integer provinceId,
            String provinceSlug,
            String originDetail,
            String searchText,
            String primaryImageUrl,
            BigDecimal price,
            Integer ocopRating
    ) {}

    @Test
    @DisplayName("Seed mới & Flyway V12: đủ 30 sản phẩm ảnh /images/products/<slug>.jpg, đúng 34 tỉnh, tìm theo tỉnh mới thấy và tỉnh cũ không thấy, sai slug tỉnh báo lỗi rõ")
    void freshSeedHasVerifiedPathsCorrectProvincesAndSearchableText() throws Exception {
        Integer v12Applied = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '12' AND success = 1",
                Integer.class);
        assertEquals(1, v12Applied, "Flyway phải ghi nhận migration V12 thành công");

        Map<String, String> expectedChangedProvinces = Map.ofEntries(
                Map.entry("mat-ong-rung-hoa-bac-ha", "Tuyên Quang"),
                Map.entry("mien-dong-phia-den-cao-bang", "Cao Bằng"),
                Map.entry("gao-nep-nuong-dien-bien", "Điện Biên"),
                Map.entry("banh-dau-xanh-rong-vang", "Hải Phòng"),
                Map.entry("nuoc-mam-nam-o-ca-com-than", "Đà Nẵng"),
                Map.entry("keo-cu-do-ha-tinh", "Hà Tĩnh"),
                Map.entry("nem-chua-thanh-hoa", "Thanh Hóa"),
                Map.entry("hat-mac-ca-say-nut-vo", "Đắk Lắk"),
                Map.entry("keo-dua-sau-rieng-ben-tre", "Vĩnh Long"),
                Map.entry("buoi-da-xanh-ben-tre", "Vĩnh Long"),
                Map.entry("banh-pia-soc-trang-dau-xanh", "Cần Thơ"),
                Map.entry("mam-ca-linh-chau-doc", "An Giang"),
                Map.entry("tieu-chin-phu-quoc", "An Giang"),
                Map.entry("muoi-tom-tay-ninh-thuong-hang", "Tây Ninh")
        );

        for (SeedProductCatalog.SeedProductSpec spec : SeedProductCatalog.ALL) {
            Product p = productRepository.findBySlugAndStatus(spec.slug(), ProductStatus.ACTIVE)
                    .orElseThrow(() -> new AssertionError("Thiếu sản phẩm mẫu: " + spec.slug()));
            assertEquals(spec.provinceSlug(), p.getProvince().getSlug(), "Sai tỉnh cho: " + spec.slug());
            if (expectedChangedProvinces.containsKey(spec.slug())) {
                assertEquals(expectedChangedProvinces.get(spec.slug()), p.getProvince().getName());
            }
            assertEquals(spec.originDetail(), p.getOriginDetail(), "Sai origin_detail cho: " + spec.slug());
            assertFalse(p.getOriginDetail().startsWith("Làng nghề truyền thống "),
                    "Không được tự bịa 'Làng nghề truyền thống' cho: " + spec.slug());
            assertFalse(p.getImages().isEmpty(), "Phải có ảnh cho: " + spec.slug());
            assertEquals("/images/products/" + spec.slug() + ".jpg", p.getImages().get(0).getImageUrl());
        }

        // Tìm theo tỉnh mới phải thấy, tìm theo tỉnh sai cũ không được thấy
        assertSearchContains("Vĩnh Long", "keo-dua-sau-rieng-ben-tre", true);
        assertSearchContains("Vĩnh Long", "buoi-da-xanh-ben-tre", true);
        assertSearchContains("Cà Mau", "keo-dua-sau-rieng-ben-tre", false);
        assertSearchContains("Cà Mau", "banh-pia-soc-trang-dau-xanh", false);
        assertSearchContains("Cà Mau", "tieu-chin-phu-quoc", false);
        assertSearchContains("Cà Mau", "muoi-tom-tay-ninh-thuong-hang", false);

        assertSearchContains("Tuyên Quang", "mat-ong-rung-hoa-bac-ha", true);
        assertSearchContains("Hải Phòng", "banh-dau-xanh-rong-vang", true);
        assertSearchContains("Thái Nguyên", "mat-ong-rung-hoa-bac-ha", false);
        assertSearchContains("Thái Nguyên", "banh-dau-xanh-rong-vang", false);

        assertSearchContains("Đắk Lắk", "hat-mac-ca-say-nut-vo", true);
        assertSearchContains("Lâm Đồng", "hat-mac-ca-say-nut-vo", false);

        assertSearchContains("Đà Nẵng", "nuoc-mam-nam-o-ca-com-than", true);
        assertSearchContains("Huế", "nuoc-mam-nam-o-ca-com-than", false);

        // Slug tỉnh không tồn tại trong seed phải ném lỗi rõ ràng thay vì âm thầm lấy tỉnh đầu tiên
        Method requireProvince = DataInitializer.class.getDeclaredMethod("requireProvince", String.class);
        requireProvince.setAccessible(true);
        InvocationTargetException ex = assertThrows(InvocationTargetException.class,
                () -> requireProvince.invoke(dataInitializer, "tinh-khong-ton-tai-xyz"));
        assertInstanceOf(IllegalStateException.class, ex.getCause());
    }

    @Test
    @DisplayName("Đủ 30 tệp ảnh <slug>.jpg trên classpath, không còn URL sản phẩm mẫu trỏ Unsplash, và trang nguồn ảnh công khai từ chân trang")
    void allThirtySeedSlugsHaveClasspathJpgNoUnsplashAndPublicPhotoCredits() throws Exception {
        assertEquals(30, SeedProductCatalog.ALL.size());

        for (SeedProductCatalog.SeedProductSpec spec : SeedProductCatalog.ALL) {
            String expectedUrl = spec.imageUrl();
            assertEquals("/images/products/" + spec.slug() + ".jpg", expectedUrl);
            assertFalse(expectedUrl.toLowerCase(Locale.ROOT).contains("unsplash"),
                    "URL ảnh sản phẩm mẫu không được trỏ Unsplash: " + spec.slug());

            ClassPathResource jpgResource = new ClassPathResource("static/images/products/" + spec.slug() + ".jpg");
            assertTrue(jpgResource.exists(), "Thiếu tệp ảnh trên classpath cho slug: " + spec.slug());
            byte[] bytes = jpgResource.getInputStream().readAllBytes();
            assertTrue(bytes.length > 1024, "Tệp ảnh quá nhỏ hoặc rỗng cho slug: " + spec.slug());
            assertEquals((byte) 0xFF, bytes[0], "Sai JPEG SOI byte 0 cho: " + spec.slug());
            assertEquals((byte) 0xD8, bytes[1], "Sai JPEG SOI byte 1 cho: " + spec.slug());

            mockMvc.perform(get(expectedUrl))
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith("image/jpeg"));

            Product product = productRepository.findBySlugAndStatus(spec.slug(), ProductStatus.ACTIVE).orElseThrow();
            for (ProductImage img : product.getImages()) {
                assertFalse(img.getImageUrl().toLowerCase(Locale.ROOT).contains("unsplash"),
                        "DB product_images không được còn link Unsplash cho: " + spec.slug());
            }
        }

        // Trang nguồn ảnh sản phẩm công khai (không cần đăng nhập) và có liên kết ở chân trang
        String creditsHtml = mockMvc.perform(get("/images/products/nguon-anh.html"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/html"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(creditsHtml.contains("Nguồn ảnh sản phẩm"),
                "Trang /images/products/nguon-anh.html phải hiển thị đúng tiếng Việt UTF-8");

        mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/images/products/nguon-anh.html")))
                .andExpect(content().string(containsString("Nguồn ảnh sản phẩm")));
    }

    @Test
    @DisplayName("Migration V12 trên CSDL dữ liệu cũ (gồm cả Unsplash lẫn /uploads/products/<slug>.jpg) cho kết quả giống hệt 100% với CSDL seed mới")
    void v12OnLegacySeedDatabaseMatchesFreshSeedIdentically() throws Exception {
        Map<String, ProductSnapshot> freshSnapshots = captureSnapshots();
        assertEquals(30, freshSnapshots.size());

        Map<String, Province> provincesBySlug = new HashMap<>();
        provinceRepository.findAll().forEach(pr -> provincesBySlug.put(pr.getSlug(), pr));

        // Đưa toàn bộ 30 sản phẩm về đúng trạng thái dữ liệu cũ trước V12 (nửa dùng Unsplash, nửa dùng /uploads/products/<slug>.jpg)
        int idx = 0;
        for (SeedProductCatalog.SeedProductSpec spec : SeedProductCatalog.ALL) {
            Province oldProv = provincesBySlug.get(spec.oldProvinceSlug());
            assertNotNull(oldProv);
            String oldOrigin = spec.oldGeneratedOriginDetail();
            Product p = productRepository.findBySlugAndStatus(spec.slug(), ProductStatus.ACTIVE).orElseThrow();
            String oldSearch = VietnameseTextUtils.toSearchableText(
                    p.getName(), p.getShortDescription(), oldOrigin, oldProv.getName(), p.getCategory().getName());
            String legacyImg = (idx++ % 2 == 0) ? spec.oldUnsplashUrl() : spec.legacyUploadImageUrl();

            jdbcTemplate.update(
                    "UPDATE products SET province_id = ?, origin_detail = ?, search_text = ? WHERE id = ?",
                    oldProv.getId(), oldOrigin, oldSearch, p.getId());
            jdbcTemplate.update(
                    "UPDATE product_images SET image_url = ? WHERE product_id = ?",
                    legacyImg, p.getId());
        }
        entityManager.flush();
        entityManager.clear();

        // Chạy V12 trên cùng kết nối giao dịch hiện hành
        Connection txConn = org.springframework.jdbc.datasource.DataSourceUtils.getConnection(dataSource);
        V12__fix_seed_product_data_and_images.migrateConnection(txConn);
        entityManager.clear();

        Map<String, ProductSnapshot> migratedSnapshots = captureSnapshots();
        assertEquals(freshSnapshots, migratedSnapshots,
                "CSDL cũ sau khi chạy V12 phải đồng nhất tuyệt đối với CSDL seed mới cho cả 30 sản phẩm");
    }

    @Test
    @DisplayName("Chốt bảo vệ V12: giữ nguyên ảnh/tỉnh/origin_detail người bán đã tự sửa; cập nhật đúng order_items mang ảnh Unsplash hoặc /uploads/products/<slug>.jpg")
    void v12PreservesSellerEditsAndUpdatesGuardedOrderItemsOnly() throws Exception {
        Map<String, Province> provincesBySlug = new HashMap<>();
        provinceRepository.findAll().forEach(pr -> provincesBySlug.put(pr.getSlug(), pr));

        // 1. Sản phẩm A (keo-dua-sau-rieng-ben-tre): người bán đã đổi cả tỉnh, origin_detail và tải ảnh UUID riêng -> cả 3 phải giữ nguyên
        Product keoDua = productRepository.findBySlugAndStatus("keo-dua-sau-rieng-ben-tre", ProductStatus.ACTIVE).orElseThrow();
        Province dongThap = provincesBySlug.get("dong-thap");
        String sellerCustomImg = "/uploads/products/8a7b6c5d-seller-upload.png";
        String sellerCustomOrigin = "Cơ sở Kẹo Dừa Bà Hai, Mỏ Cày";
        jdbcTemplate.update("UPDATE products SET province_id = ?, origin_detail = ? WHERE id = ?",
                dongThap.getId(), sellerCustomOrigin, keoDua.getId());
        jdbcTemplate.update("UPDATE product_images SET image_url = ? WHERE product_id = ?",
                sellerCustomImg, keoDua.getId());

        // 2. Sản phẩm B (hat-mac-ca-say-nut-vo): ảnh Cloudinary + origin_detail tự sửa, nhưng tỉnh vẫn là tỉnh sai cũ (lam-dong)
        Product macCa = productRepository.findBySlugAndStatus("hat-mac-ca-say-nut-vo", ProductStatus.ACTIVE).orElseThrow();
        Province lamDong = provincesBySlug.get("lam-dong");
        String cloudinaryImg = "https://res.cloudinary.com/demo/image/upload/v1/products/macca-custom.jpg";
        String macCaSellerOrigin = "Nông trại Krông Năng";
        jdbcTemplate.update("UPDATE products SET province_id = ?, origin_detail = ? WHERE id = ?",
                lamDong.getId(), macCaSellerOrigin, macCa.getId());
        jdbcTemplate.update("UPDATE product_images SET image_url = ? WHERE product_id = ?",
                cloudinaryImg, macCa.getId());

        // 3. Sản phẩm C (banh-dau-xanh-rong-vang): đường dẫn /uploads/products/<slug-khac>.jpg KHÔNG trùng slug chính nó -> phải giữ nguyên
        Product banhDauXanh = productRepository.findBySlugAndStatus("banh-dau-xanh-rong-vang", ProductStatus.ACTIVE).orElseThrow();
        String otherSlugUpload = "/uploads/products/keo-cu-do-ha-tinh.jpg";
        jdbcTemplate.update("UPDATE product_images SET image_url = ? WHERE product_id = ?",
                otherSlugUpload, banhDauXanh.getId());

        // 4. Sản phẩm D (keo-cu-do-ha-tinh): đường dẫn /uploads/products/keo-cu-do-ha-tinh.jpg đúng slug chính nó -> phải đổi sang /images/products/keo-cu-do-ha-tinh.jpg
        Product cuDo = productRepository.findBySlugAndStatus("keo-cu-do-ha-tinh", ProductStatus.ACTIVE).orElseThrow();
        jdbcTemplate.update("UPDATE product_images SET image_url = ? WHERE product_id = ?",
                "/uploads/products/keo-cu-do-ha-tinh.jpg", cuDo.getId());

        // 5. Kiểm tra order_items.product_image_url với đủ 4 trường hợp
        User buyer = userRepository.save(User.builder()
                .fullName("Buyer V12 OrderItem")
                .email("v12_oi_" + UUID.randomUUID().toString().substring(0, 8) + "@vietspecialty.vn")
                .passwordHash(passwordEncoder.encode("Password123@"))
                .phone("0912345678").role(Role.USER).status(UserStatus.ACTIVE).build());
        OrderGroup group = orderGroupRepository.save(OrderGroup.builder()
                .code("VG" + UUID.randomUUID().toString().substring(0, 10).toUpperCase())
                .user(buyer).paymentMethod(PaymentMethod.COD).paymentStatus(OrderGroupPaymentStatus.NOT_REQUIRED)
                .itemsSubtotal(BigDecimal.valueOf(300000)).grandTotal(BigDecimal.valueOf(300000)).build());
        Order order = orderRepository.save(Order.builder()
                .code("VS" + UUID.randomUUID().toString().substring(0, 10).toUpperCase())
                .orderGroup(group).user(buyer).shop(cuDo.getShop())
                .receiverName("Nguyễn A").receiverPhone("0912345678").shippingAddress("123 Lê Lợi, Huế")
                .shippingMethod(ShippingMethod.STANDARD).itemsSubtotal(BigDecimal.valueOf(300000))
                .totalAmount(BigDecimal.valueOf(300000)).paymentMethod(PaymentMethod.COD)
                .paymentStatus(OrderPaymentStatus.UNPAID).status(OrderStatus.DELIVERED).build());

        OrderItem oiUnsplash = orderItemRepository.save(OrderItem.builder()
                .order(order).product(cuDo).productName(cuDo.getName())
                .productImageUrl("https://images.unsplash.com/photo-1599785209707-a456fc1337bb?w=800")
                .unit("Hộp").unitPrice(BigDecimal.valueOf(55000)).quantity(1).lineTotal(BigDecimal.valueOf(55000)).build());
        OrderItem oiOwnSlugUpload = orderItemRepository.save(OrderItem.builder()
                .order(order).product(cuDo).productName(cuDo.getName())
                .productImageUrl("/uploads/products/keo-cu-do-ha-tinh.jpg")
                .unit("Hộp").unitPrice(BigDecimal.valueOf(55000)).quantity(1).lineTotal(BigDecimal.valueOf(55000)).build());
        OrderItem oiSellerUuid = orderItemRepository.save(OrderItem.builder()
                .order(order).product(keoDua).productName(keoDua.getName())
                .productImageUrl(sellerCustomImg)
                .unit("Hộp").unitPrice(BigDecimal.valueOf(40000)).quantity(1).lineTotal(BigDecimal.valueOf(40000)).build());
        OrderItem oiCloudinary = orderItemRepository.save(OrderItem.builder()
                .order(order).product(macCa).productName(macCa.getName())
                .productImageUrl(cloudinaryImg)
                .unit("Hộp").unitPrice(BigDecimal.valueOf(165000)).quantity(1).lineTotal(BigDecimal.valueOf(165000)).build());

        entityManager.flush();
        entityManager.clear();

        Connection txConn = org.springframework.jdbc.datasource.DataSourceUtils.getConnection(dataSource);
        V12__fix_seed_product_data_and_images.migrateConnection(txConn);
        entityManager.clear();

        // Kiểm tra A: giữ nguyên cả 3 trường người bán đã sửa
        Product keoDuaAfter = productRepository.findById(keoDua.getId()).orElseThrow();
        assertEquals("dong-thap", keoDuaAfter.getProvince().getSlug());
        assertEquals(sellerCustomOrigin, keoDuaAfter.getOriginDetail());
        assertEquals(sellerCustomImg, keoDuaAfter.getImages().get(0).getImageUrl());

        // Kiểm tra B: giữ ảnh Cloudinary & origin_detail người bán, nhưng đổi tỉnh sang dak-lak và cập nhật search_text
        Product macCaAfter = productRepository.findById(macCa.getId()).orElseThrow();
        assertEquals("dak-lak", macCaAfter.getProvince().getSlug());
        assertEquals(macCaSellerOrigin, macCaAfter.getOriginDetail());
        assertEquals(cloudinaryImg, macCaAfter.getImages().get(0).getImageUrl());
        assertTrue(macCaAfter.getSearchText().contains("dak lak"));
        assertTrue(macCaAfter.getSearchText().contains("krong nang"));
        assertFalse(macCaAfter.getSearchText().contains("lam dong"));

        // Kiểm tra C & D
        Product banhDauXanhAfter = productRepository.findById(banhDauXanh.getId()).orElseThrow();
        assertEquals(otherSlugUpload, banhDauXanhAfter.getImages().get(0).getImageUrl());
        Product cuDoAfter = productRepository.findById(cuDo.getId()).orElseThrow();
        assertEquals("/images/products/keo-cu-do-ha-tinh.jpg", cuDoAfter.getImages().get(0).getImageUrl());

        // Kiểm tra order_items
        assertEquals("/images/products/keo-cu-do-ha-tinh.jpg",
                orderItemRepository.findById(oiUnsplash.getId()).orElseThrow().getProductImageUrl());
        assertEquals("/images/products/keo-cu-do-ha-tinh.jpg",
                orderItemRepository.findById(oiOwnSlugUpload.getId()).orElseThrow().getProductImageUrl());
        assertEquals(sellerCustomImg,
                orderItemRepository.findById(oiSellerUuid.getId()).orElseThrow().getProductImageUrl());
        assertEquals(cloudinaryImg,
                orderItemRepository.findById(oiCloudinary.getId()).orElseThrow().getProductImageUrl());
    }

    private Map<String, ProductSnapshot> captureSnapshots() {
        Map<String, ProductSnapshot> map = new LinkedHashMap<>();
        for (SeedProductCatalog.SeedProductSpec spec : SeedProductCatalog.ALL) {
            Product p = productRepository.findBySlugAndStatus(spec.slug(), ProductStatus.ACTIVE).orElseThrow();
            map.put(spec.slug(), new ProductSnapshot(
                    p.getSlug(),
                    p.getProvince().getId(),
                    p.getProvince().getSlug(),
                    p.getOriginDetail(),
                    p.getSearchText(),
                    p.getImages().get(0).getImageUrl(),
                    p.getPrice(),
                    p.getOcopRating()
            ));
        }
        return map;
    }

    private void assertSearchContains(String keyword, String expectedSlug, boolean shouldContain) {
        ProductFilterRequest req = new ProductFilterRequest(
                keyword, null, null, null, null, null, null, null, null, null, null, null, "newest", 0, 48);
        List<String> slugs = productService.searchProducts(req).getContent().stream()
                .map(ProductCardResponse::slug)
                .toList();
        if (shouldContain) {
            assertTrue(slugs.contains(expectedSlug),
                    "Tìm kiếm '" + keyword + "' phải thấy '" + expectedSlug + "', thực tế: " + slugs);
        } else {
            assertFalse(slugs.contains(expectedSlug),
                    "Tìm kiếm '" + keyword + "' KHÔNG được thấy '" + expectedSlug + "', thực tế: " + slugs);
        }
    }
}
