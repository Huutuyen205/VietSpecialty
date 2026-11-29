package com.vietspecialty.regression;

import com.vietspecialty.domain.entity.*;
import com.vietspecialty.domain.enums.*;
import com.vietspecialty.dto.request.CartItemRequest;
import com.vietspecialty.dto.request.CheckoutFormRequest;
import com.vietspecialty.dto.request.ProductFilterRequest;
import com.vietspecialty.dto.request.ReviewCreateRequest;
import com.vietspecialty.dto.response.OrderDetailResponse;
import com.vietspecialty.repository.*;
import com.vietspecialty.security.CustomUserDetails;
import com.vietspecialty.service.CartService;
import com.vietspecialty.service.OrderService;
import com.vietspecialty.service.ProductService;
import com.vietspecialty.service.ReviewService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Hồi quy cho nhóm P2 trong BAO_CAO_QA_VietSpecialty.md (BUG-11, 13, 15, 16, 18, 19). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
class QaP2RegressionTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private OrderService orderService;
    @Autowired private CartService cartService;
    @Autowired private ReviewService reviewService;
    @Autowired private ProductService productService;
    @Autowired private UserRepository userRepository;
    @Autowired private ShopRepository shopRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProvinceRepository provinceRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private AddressRepository addressRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private EntityManager entityManager;

    private record Fixture(User buyer, User seller, Shop shop, Product product, OrderGroup group, Order order) {}

    private Product product(Shop shop, String name, String description) {
        String uid = UUID.randomUUID().toString().substring(0, 8);
        return productRepository.save(Product.builder().shop(shop).category(categoryRepository.findAll().get(0))
                .province(provinceRepository.findAll().get(0)).name(name).slug("p2-" + uid)
                .price(new BigDecimal("200000")).stock(50).soldCount(0).avgRating(BigDecimal.ZERO).reviewCount(0)
                .unit("Hộp").weightGram(500).shelfLife("12 tháng").storageInstructions("Nơi khô ráo")
                .status(ProductStatus.ACTIVE).ocopRating(4).shortDescription(description).description(description)
                .searchText(com.vietspecialty.util.VietnameseTextUtils.toSearchableText(name, description)).build());
    }

    private Fixture orderFixture() {
        String uid = UUID.randomUUID().toString().substring(0, 8);
        Province province = provinceRepository.findAll().get(0);
        User seller = userRepository.save(User.builder().fullName("Chủ shop P2").email("p2s_" + uid + "@test.vn")
                .passwordHash("x").phone("0988111222").role(Role.SELLER).status(UserStatus.ACTIVE).build());
        Shop shop = shopRepository.save(Shop.builder().name("Shop P2 " + uid).slug("shop-p2-" + uid).owner(seller)
                .province(province).addressDetail("1 Test").phone("0988111222").status(ShopStatus.APPROVED).build());
        Product product = product(shop, "Chè Móc Câu P2 " + uid, "Chè thơm");
        User buyer = userRepository.save(User.builder().fullName("Khách P2").email("p2b_" + uid + "@test.vn")
                .passwordHash("x").phone("0977333444").role(Role.USER).status(UserStatus.ACTIVE).build());
        Address addr = addressRepository.save(Address.builder().user(buyer).receiverName("Khách P2")
                .receiverPhone("0977333444").province(province).ward("Phường 1").streetAddress("100 Đường A")
                .isDefault(true).build());
        cartService.addToCart(buyer.getId(), new CartItemRequest(product.getId(), 1));
        var preview = orderService.previewCheckout(buyer.getId(), "STANDARD", null, null);
        OrderGroup group = orderService.placeOrder(buyer.getId(), new CheckoutFormRequest(
                addr.getId(), "COD", "STANDARD", null, null, preview.checkoutToken(), "ghi chú"), "127.0.0.1");
        Order order = orderRepository.findByOrderGroupId(group.getId()).get(0);
        return new Fixture(buyer, seller, shop, product, group, order);
    }

    @Test
    @DisplayName("BUG-11: trang đặt hàng thành công hiện trạng thái tiếng Việt, không hiện mã thô PENDING_CONFIRM")
    void orderSuccessShowsLocalizedStatus() throws Exception {
        Fixture f = orderFixture();
        entityManager.flush();
        entityManager.clear();
        mockMvc.perform(get("/checkout/success").param("groupCode", f.group().getCode())
                        .with(user(new CustomUserDetails(f.buyer()))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(OrderStatus.PENDING_CONFIRM.getDescription())))
                .andExpect(content().string(not(containsString("PENDING_CONFIRM"))));
    }

    @Test
    @DisplayName("BUG-15: lý do hủy đơn đã chọn xuất hiện trong hành trình đơn")
    void cancelReasonAppearsInJourney() {
        Fixture f = orderFixture();
        orderService.cancelOrder(f.order().getId(), f.buyer().getId(), "Đặt nhầm sản phẩm");
        entityManager.flush();
        entityManager.clear();
        OrderDetailResponse detail = orderService.getOrderDetail(f.order().getCode(), f.buyer().getId());
        assertTrue(detail.histories().stream().anyMatch(h -> h.note() != null && h.note().contains("Lý do: Đặt nhầm sản phẩm")),
                "Hành trình phải có lý do hủy: " + detail.histories());
    }

    @Test
    @DisplayName("BUG-19: đã đánh giá một dòng đơn thì nút 'Đánh giá' biến mất; gửi lần hai bị từ chối")
    void reviewButtonHiddenAfterReview() throws Exception {
        Fixture f = orderFixture();
        orderService.confirmSellerOrder(f.order().getId(), f.shop().getId());
        orderService.shipSellerOrder(f.order().getId(), f.shop().getId(), "Viettel Post", "VTP1");
        orderService.confirmOrderReceived(f.order().getId(), f.buyer().getId());
        entityManager.flush();
        entityManager.clear();

        OrderDetailResponse before = orderService.getOrderDetail(f.order().getCode(), f.buyer().getId());
        Long itemId = before.items().get(0).id();
        assertFalse(before.items().get(0).hasReviewed());
        var page = mockMvc.perform(get("/orders/" + f.order().getCode()).with(user(new CustomUserDetails(f.buyer()))))
                .andExpect(status().isOk());
        page.andExpect(content().string(containsString("Đánh giá")));
        page.andExpect(content().string(not(containsString("Bạn đã đánh giá sản phẩm này"))));

        reviewService.createReview(f.buyer().getId(), new ReviewCreateRequest(itemId, 5, "Rất ngon, đóng gói kỹ"));
        entityManager.flush();
        entityManager.clear();

        OrderDetailResponse after = orderService.getOrderDetail(f.order().getCode(), f.buyer().getId());
        assertTrue(after.items().get(0).hasReviewed());
        mockMvc.perform(get("/orders/" + f.order().getCode()).with(user(new CustomUserDetails(f.buyer()))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Bạn đã đánh giá sản phẩm này")));
        assertThrows(RuntimeException.class,
                () -> reviewService.createReview(f.buyer().getId(), new ReviewCreateRequest(itemId, 4, "Đánh giá lần hai")));
    }

    @Test
    @DisplayName("BUG-16: từ khóa ngắn khớp nguyên từ, 'non' không khớp nhầm 'nông'; từ dài vẫn khớp tiền tố")
    void searchMatchesWholeWords() {
        Fixture f = orderFixture();
        Shop shop = f.shop();
        Product tea = product(shop, "Trà Đinh Non Thượng Hạng", "Búp trà non hái tay");
        Product salt = product(shop, "Muối Tôm Tây Ninh", "Đặc sản nông sản miền Nam, đậm đà");
        entityManager.flush();
        entityManager.clear();

        List<String> names = search(shop.getId(), "Dinh Non");
        assertTrue(names.contains(tea.getName()), names.toString());
        assertFalse(names.contains(salt.getName()), "Muối tôm chỉ chứa 'nông' không được khớp 'non': " + names);

        // gõ dở từ dài vẫn tìm được (tiền tố), không dấu vẫn tìm được
        assertTrue(search(shop.getId(), "dinh").contains(tea.getName()));
        assertTrue(search(shop.getId(), "thuong hang").contains(tea.getName()));
        assertTrue(search(shop.getId(), "muoi tom").contains(salt.getName()));
    }

    private List<String> search(Long shopId, String keyword) {
        return productService.searchProducts(new ProductFilterRequest(
                keyword, null, null, null, null, null, null, null, null, null, null, shopId, "newest", 0, 50))
                .getContent().stream().map(p -> p.name()).toList();
    }

    @Test
    @DisplayName("BUG-18: tiêu đề trang không lặp hậu tố '— VietSpecialty' (trang đăng nhập dùng layout decorate)")
    void titleHasSuffixOnlyOnce() throws Exception {
        String html = mockMvc.perform(get("/login")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String title = html.replaceAll("(?s).*<title>(.*?)</title>.*", "$1");
        assertEquals(1, title.split("VietSpecialty", -1).length - 1, "Tiêu đề: " + title);
    }

    @Test
    @DisplayName("BUG-18: tiêu đề lớn của trang kết quả không dính hậu tố '— VietSpecialty'")
    void productsHeadingWithoutSuffix() throws Exception {
        String html = mockMvc.perform(get("/products").param("keyword", "tra")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String h1 = html.replaceAll("(?s).*<h1[^>]*>(.*?)</h1>.*", "$1");
        assertFalse(h1.contains("VietSpecialty"), "H1: " + h1);
    }

    @Test
    @DisplayName("BUG-12: layout kênh người bán và admin nạp font Be Vietnam Pro/Lora (hỗ trợ dấu tiếng Việt)")
    void sellerAndAdminLayoutsLoadVietnameseFonts() throws Exception {
        Fixture f = orderFixture();
        entityManager.flush();
        entityManager.clear();
        mockMvc.perform(get("/seller/dashboard").with(user(new CustomUserDetails(f.seller()))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("family=Be+Vietnam+Pro")));
        User admin = userRepository.save(User.builder().fullName("Admin P2")
                .email("p2a_" + UUID.randomUUID().toString().substring(0, 8) + "@test.vn")
                .passwordHash("x").phone("0988111222").role(Role.ADMIN).status(UserStatus.ACTIVE).build());
        mockMvc.perform(get("/admin/refunds").with(user(new CustomUserDetails(admin))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("family=Be+Vietnam+Pro")));
    }

    @Test
    @DisplayName("BUG-13: tiền hiển thị thống nhất dấu chấm nghìn và ký hiệu ₫ (không 350,000₫ hay 'đ')")
    void moneyFormatConsistent() throws Exception {
        Fixture f = orderFixture();
        orderService.confirmSellerOrder(f.order().getId(), f.shop().getId());
        entityManager.flush();
        entityManager.clear();
        String html = mockMvc.perform(get("/seller/orders/" + f.order().getCode())
                        .with(user(new CustomUserDetails(f.seller()))))
                .andReturn().getResponse().getContentAsString();
        assertFalse(java.util.regex.Pattern.compile("\\d,\\d{3}₫").matcher(html).find(), "Còn dạng 350,000₫");
        assertTrue(html.contains("200.000₫"), "Phải có 200.000₫");
    }
}
