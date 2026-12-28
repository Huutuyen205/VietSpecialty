package com.vietspecialty.config;

import com.vietspecialty.domain.entity.*;
import com.vietspecialty.domain.enums.*;
import com.vietspecialty.repository.*;
import com.vietspecialty.util.VietnameseTextUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
public class DataInitializer implements CommandLineRunner {

    private final UserRepository userRepository;
    private final ShopRepository shopRepository;
    private final CategoryRepository categoryRepository;
    private final ProvinceRepository provinceRepository;
    private final ProductRepository productRepository;
    private final ProductImageRepository productImageRepository;
    private final VoucherRepository voucherRepository;
    private final PasswordEncoder passwordEncoder;
    private final AppProperties appProperties;

    @Override
    @Transactional
    public void run(String... args) {
        initAdminAccount();
        initDemoAccountsAndSpecialties();
    }

    private void initAdminAccount() {
        String adminEmail = appProperties.getAdmin().getEmail();
        String adminPassword = appProperties.getAdmin().getPassword();

        if (!userRepository.existsByEmailIgnoreCase(adminEmail)) {
            User admin = User.builder()
                    .fullName("Quản trị viên VietSpecialty")
                    .email(adminEmail.toLowerCase().trim())
                    .passwordHash(passwordEncoder.encode(adminPassword))
                    .phone("0988888888")
                    .role(Role.ADMIN)
                    .status(UserStatus.ACTIVE)
                    .build();

            userRepository.save(admin);
            log.info("Initialized default Administrator account: {}", adminEmail);
        }
    }

    private void initDemoAccountsAndSpecialties() {
        if (productRepository.count() >= 10) {
            backfillMissingProductMetadata();
            log.info("Dữ liệu sản phẩm mẫu đã có sẵn ({} sản phẩm), đã đồng bộ searchText.", productRepository.count());
            return;
        }

        log.info("Bắt đầu khởi tạo dữ liệu mẫu 30 Đặc sản OCOP 3 miền...");

        // 1. Khởi tạo tài khoản demo
        String defaultPasswordHash = passwordEncoder.encode(resolveDemoPassword());

        getOrCreateUser("buyer@vietspecialty.vn", "Nguyễn Khách Mua Hàng", "0912345678", Role.USER, defaultPasswordHash);
        User sellerBac = getOrCreateUser("seller_bac@vietspecialty.vn", "Nguyễn Văn Đạt (Trà Tân Cương)", "0988111222", Role.SELLER, defaultPasswordHash);
        User sellerTrung = getOrCreateUser("seller_trung@vietspecialty.vn", "Lê Thị Thảo (Đặc Sản Huế)", "0988333444", Role.SELLER, defaultPasswordHash);
        User sellerNam = getOrCreateUser("seller_nam@vietspecialty.vn", "Trần Út Mười (Đặc Sản Nam Bộ)", "0988555666", Role.SELLER, defaultPasswordHash);

        Province thaiNguyen = requireProvince("thai-nguyen");
        Province hue = requireProvince("hue");
        Province caMau = requireProvince("ca-mau");

        // 2. Khởi tạo 3 Gian hàng tiêu biểu 3 miền
        Shop shopBac = getOrCreateShop(sellerBac, "HTX Trà Tân Cương Thái Nguyên", SeedProductCatalog.SHOP_BAC,
                "Chuyên cung cấp trà đinh nõn, trà búp Tân Cương OCOP 5 sao sao suốt thủ công gia truyền.",
                "https://images.unsplash.com/photo-1576092768241-dec231879fc3?w=500&auto=format&fit=crop&q=80",
                thaiNguyen, "Xóm Hồng Thái 2, Xã Tân Cương, TP Thái Nguyên");

        Shop shopTrung = getOrCreateShop(sellerTrung, "Đặc Sản Cố Đô Thiên Hương Huế", SeedProductCatalog.SHOP_TRUNG,
                "Gìn giữ tinh hoa ẩm thực cung đình Huế: mè xửng giòn, tôm chua gia truyền, trà cung đình tiến vua.",
                "https://images.unsplash.com/photo-1544816155-12df9643f363?w=500&auto=format&fit=crop&q=80",
                hue, "128 Chi Lăng, TP Huế");

        Shop shopNam = getOrCreateShop(sellerNam, "Đặc Sản Miền Tây Út Mười", SeedProductCatalog.SHOP_NAM,
                "Đậm đà hương vị phù sa sông nước Tây Nam Bộ: tôm khô Rạch Gốc, kẹo dừa Bến Tre, rượu sen Đồng Tháp.",
                "https://images.unsplash.com/photo-1596040033229-a9821ebd058d?w=500&auto=format&fit=crop&q=80",
                caMau, "Khóm 1, Thị trấn Rạch Gốc, Huyện Ngọc Hiển, Cà Mau");

        Map<String, Shop> shopsBySlug = Map.of(
                SeedProductCatalog.SHOP_BAC, shopBac,
                SeedProductCatalog.SHOP_TRUNG, shopTrung,
                SeedProductCatalog.SHOP_NAM, shopNam
        );
        Map<String, Province> provinceCache = new HashMap<>();
        Map<String, Category> categoryCache = new HashMap<>();

        // 3. Khởi tạo 30 Sản phẩm OCOP 3 miền từ danh mục chuẩn hóa dùng chung với V12
        for (SeedProductCatalog.SeedProductSpec spec : SeedProductCatalog.ALL) {
            Shop shop = shopsBySlug.get(spec.shopSlug());
            if (shop == null) {
                throw new IllegalStateException("Không tìm thấy gian hàng mẫu cho slug: " + spec.shopSlug());
            }
            Category category = categoryCache.computeIfAbsent(spec.categorySlug(), this::requireCategory);
            Province province = provinceCache.computeIfAbsent(spec.provinceSlug(), this::requireProvince);
            createProductWithImage(
                    shop,
                    category,
                    province,
                    spec.name(),
                    spec.slug(),
                    spec.price(),
                    spec.stock(),
                    spec.unit(),
                    spec.ocopRating(),
                    spec.originDetail(),
                    spec.shortDescription(),
                    spec.description(),
                    spec.imageUrl()
            );
        }

        // 4. Khởi tạo Vouchers mẫu
        initSampleVouchers(sellerBac, shopBac);

        log.info("Khởi tạo thành công 30 Đặc sản OCOP 3 miền và 3 gian hàng chính hãng!");
    }

    String resolveDemoPassword() {
        String configured = appProperties.getDemoPassword();
        if (configured == null || configured.isBlank()) {
            log.warn("Chưa đặt DEMO_PASSWORD: tài khoản mẫu dùng mật khẩu ngẫu nhiên và không đăng nhập được.");
            return UUID.randomUUID().toString();
        }
        return configured.trim();
    }

    private void initSampleVouchers(User sellerBac, Shop shopBac) {
        if (!voucherRepository.existsByCodeIgnoreCase("VIETSPECIALTY")) {
            voucherRepository.save(Voucher.builder()
                    .code("VIETSPECIALTY")
                    .name("Khai xuân đắc lộc - Giảm 50.000đ toàn sàn")
                    .scope(VoucherScope.PLATFORM)
                    .discountType(DiscountType.FIXED)
                    .discountValue(BigDecimal.valueOf(50000))
                    .minOrderValue(BigDecimal.valueOf(300000))
                    .usageLimit(1000)
                    .perUserLimit(2)
                    .startAt(LocalDateTime.now())
                    .endAt(LocalDateTime.now().plusMonths(6))
                    .isActive(true)
                    .createdBy(sellerBac)
                    .build());
        }

        if (!voucherRepository.existsByCodeIgnoreCase("FREESHIP30")) {
            voucherRepository.save(Voucher.builder()
                    .code("FREESHIP30")
                    .name("Hỗ trợ phí vận chuyển đặc sản 30.000đ")
                    .scope(VoucherScope.PLATFORM)
                    .discountType(DiscountType.FIXED)
                    .discountValue(BigDecimal.valueOf(30000))
                    .minOrderValue(BigDecimal.valueOf(200000))
                    .usageLimit(1000)
                    .perUserLimit(3)
                    .startAt(LocalDateTime.now())
                    .endAt(LocalDateTime.now().plusMonths(6))
                    .isActive(true)
                    .createdBy(sellerBac)
                    .build());
        }

        if (!voucherRepository.existsByCodeIgnoreCase("TANCUONG10")) {
            voucherRepository.save(Voucher.builder()
                    .code("TANCUONG10")
                    .name("Ưu đãi 10% danh trà Thái Nguyên")
                    .scope(VoucherScope.SHOP)
                    .shop(shopBac)
                    .discountType(DiscountType.PERCENT)
                    .discountValue(BigDecimal.valueOf(10))
                    .maxDiscount(BigDecimal.valueOf(100000))
                    .minOrderValue(BigDecimal.valueOf(200000))
                    .usageLimit(200)
                    .perUserLimit(1)
                    .startAt(LocalDateTime.now())
                    .endAt(LocalDateTime.now().plusMonths(3))
                    .isActive(true)
                    .createdBy(sellerBac)
                    .build());
        }
    }

    private User getOrCreateUser(String email, String fullName, String phone, Role role, String passwordHash) {
        return userRepository.findByEmailIgnoreCase(email)
                .orElseGet(() -> userRepository.save(User.builder()
                        .email(email.toLowerCase().trim())
                        .fullName(fullName)
                        .phone(phone)
                        .role(role)
                        .passwordHash(passwordHash)
                        .status(UserStatus.ACTIVE)
                        .build()));
    }

    private Shop getOrCreateShop(User owner, String name, String slug, String description, String logoUrl, Province province, String address) {
        return shopRepository.findBySlug(slug)
                .orElseGet(() -> shopRepository.save(Shop.builder()
                        .name(name)
                        .slug(slug)
                        .owner(owner)
                        .description(description)
                        .logoUrl(logoUrl)
                        .province(province)
                        .addressDetail(address)
                        .phone(owner.getPhone())
                        .status(ShopStatus.APPROVED)
                        .build()));
    }

    Province requireProvince(String slug) {
        return provinceRepository.findBySlug(slug)
                .orElseThrow(() -> {
                    log.error("Không tìm thấy tỉnh/thành bắt buộc trong bảng provinces cho slug='{}'", slug);
                    return new IllegalStateException("Không tìm thấy tỉnh/thành trong bảng provinces cho slug: " + slug);
                });
    }

    Category requireCategory(String slug) {
        return categoryRepository.findBySlug(slug)
                .orElseThrow(() -> {
                    log.error("Không tìm thấy danh mục bắt buộc trong bảng categories cho slug='{}'", slug);
                    return new IllegalStateException("Không tìm thấy danh mục trong bảng categories cho slug: " + slug);
                });
    }

    private void createProductWithImage(Shop shop, Category category, Province province,
                                        String name, String slug, BigDecimal price, int stock,
                                        String unit, int ocopRating, String originDetail,
                                        String shortDesc, String desc, String imageUrl) {
        if (productRepository.findBySlugAndStatus(slug, ProductStatus.ACTIVE).isPresent()) {
            return;
        }

        String searchText = VietnameseTextUtils.toSearchableText(
                name,
                shortDesc,
                originDetail,
                province.getName(),
                category.getName()
        );

        Product product = Product.builder()
                .shop(shop)
                .category(category)
                .province(province)
                .name(name)
                .slug(slug)
                .price(price)
                .stock(stock)
                .soldCount(0) // số đã bán chỉ tăng khi đơn được giao (OrderServiceImpl)
                .avgRating(BigDecimal.ZERO) // điểm/lượt đánh giá chỉ được tính từ review thật (ReviewServiceImpl)
                .reviewCount(0)
                .unit(unit)
                .weightGram(500)
                .originDetail(originDetail)
                .shelfLife("12 tháng kể từ ngày sản xuất")
                .storageInstructions("Bảo quản nơi khô ráo, thoáng mát, tránh ánh nắng trực tiếp")
                .ocopRating(ocopRating)
                .status(ProductStatus.ACTIVE)
                .shortDescription(shortDesc)
                .description(desc)
                .searchText(searchText)
                .build();

        Product savedProduct = productRepository.save(product);

        ProductImage image = ProductImage.builder()
                .product(savedProduct)
                .imageUrl(imageUrl)
                .isPrimary(true)
                .sortOrder(0)
                .build();

        productImageRepository.save(image);
    }

    private void backfillMissingProductMetadata() {
        List<Product> products = productRepository.findAll();
        for (Product p : products) {
            boolean changed = false;
            String provName = p.getProvince() != null ? p.getProvince().getName() : "Việt Nam";
            String catName = p.getCategory() != null ? p.getCategory().getName() : "";
            if (p.getOriginDetail() == null || p.getOriginDetail().isBlank()) {
                p.setOriginDetail("Làng nghề truyền thống " + provName);
                changed = true;
            }
            if (p.getWeightGram() == null) {
                p.setWeightGram(500);
                changed = true;
            }
            if (p.getShelfLife() == null || p.getShelfLife().isBlank()) {
                p.setShelfLife("12 tháng kể từ ngày sản xuất");
                changed = true;
            }
            if (p.getStorageInstructions() == null || p.getStorageInstructions().isBlank()) {
                p.setStorageInstructions("Bảo quản nơi khô ráo, thoáng mát, tránh ánh nắng trực tiếp");
                changed = true;
            }
            if (p.getSearchText() == null || p.getSearchText().isBlank()) {
                p.setSearchText(VietnameseTextUtils.toSearchableText(
                        p.getName(), p.getShortDescription(), p.getOriginDetail(), provName, catName
                ));
                changed = true;
            }
            if (changed) {
                productRepository.save(p);
            }
        }
    }
}
