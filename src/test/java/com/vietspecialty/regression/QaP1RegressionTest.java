package com.vietspecialty.regression;

import com.vietspecialty.domain.entity.*;
import com.vietspecialty.domain.enums.*;
import com.vietspecialty.dto.request.RegisterRequest;
import com.vietspecialty.dto.response.RevenueStatResponse;
import com.vietspecialty.repository.*;
import com.vietspecialty.security.CustomUserDetails;
import com.vietspecialty.service.AnalyticsService;
import jakarta.persistence.EntityManager;
import jakarta.validation.Validation;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Hồi quy cho nhóm P1 trong BAO_CAO_QA_VietSpecialty.md (BUG-04, 07, 08, 09). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
class QaP1RegressionTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private AnalyticsService analyticsService;
    @Autowired private UserRepository userRepository;
    @Autowired private ShopRepository shopRepository;
    @Autowired private ProvinceRepository provinceRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private OrderGroupRepository orderGroupRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private EntityManager entityManager;

    private User newUser(Role role) {
        return userRepository.save(User.builder().fullName("User P1")
                .email("p1_" + UUID.randomUUID().toString().substring(0, 8) + "@vietspecialty.vn")
                .passwordHash("x").phone("0912345678").role(role).status(UserStatus.ACTIVE).build());
    }

    private Shop newShop(User owner) {
        String uid = UUID.randomUUID().toString().substring(0, 8);
        return shopRepository.save(Shop.builder().name("Shop P1 " + uid).slug("shop-p1-" + uid).owner(owner)
                .province(provinceRepository.findAll().get(0)).addressDetail("1 Test").phone("0912345678")
                .status(ShopStatus.APPROVED).build());
    }

    private Product newProduct(Shop shop, int reviewCount, String avg) {
        String uid = UUID.randomUUID().toString().substring(0, 8);
        return productRepository.save(Product.builder().shop(shop).category(categoryRepository.findAll().get(0))
                .province(provinceRepository.findAll().get(0)).name("Sản phẩm P1 " + uid).slug("sp-p1-" + uid)
                .price(new BigDecimal("100000")).stock(10).soldCount(0).avgRating(new BigDecimal(avg))
                .reviewCount(reviewCount).unit("Hộp").weightGram(500).shelfLife("12 tháng")
                .storageInstructions("Nơi khô ráo").status(ProductStatus.ACTIVE).ocopRating(4)
                .shortDescription("mô tả").description("mô tả").searchText("san pham p1 " + uid).build());
    }

    @Test
    @DisplayName("BUG-04: biểu đồ doanh thu tính theo NGÀY GIAO, không phải ngày tạo đơn")
    void dailyRevenueUsesDeliveredAt() {
        User seller = newUser(Role.SELLER);
        User buyer = newUser(Role.USER);
        Shop shop = newShop(seller);
        String uid = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        OrderGroup group = orderGroupRepository.save(OrderGroup.builder().code("VSG-P1-" + uid).user(buyer)
                .paymentMethod(PaymentMethod.COD).itemsSubtotal(new BigDecimal("300000")).shippingTotal(BigDecimal.ZERO)
                .grandTotal(new BigDecimal("300000")).paymentStatus(OrderGroupPaymentStatus.PAID).build());
        LocalDateTime deliveredAt = LocalDateTime.now().minusDays(3);
        orderRepository.save(Order.builder().code("VS-P1-" + uid).orderGroup(group).user(buyer).shop(shop)
                .receiverName("Khách").receiverPhone("0912345678").shippingAddress("Hà Nội")
                .shippingMethod(ShippingMethod.STANDARD).itemsSubtotal(new BigDecimal("300000"))
                .shippingFee(BigDecimal.ZERO).totalAmount(new BigDecimal("300000"))
                .paymentMethod(PaymentMethod.COD).paymentStatus(OrderPaymentStatus.PAID)
                .status(OrderStatus.DELIVERED).deliveredAt(deliveredAt).build());
        entityManager.flush();
        entityManager.clear();

        String label = deliveredAt.toLocalDate().format(DateTimeFormatter.ofPattern("dd/MM"));
        RevenueStatResponse bucket = analyticsService.getSellerDailyRevenue(shop.getId(), 7).stream()
                .filter(r -> r.label().equals(label)).findFirst().orElseThrow();
        assertEquals(0, new BigDecimal("300000").compareTo(bucket.revenue()), "Doanh thu phải nằm ở ngày giao " + label);
        String today = LocalDate.now().format(DateTimeFormatter.ofPattern("dd/MM"));
        RevenueStatResponse todayBucket = analyticsService.getSellerDailyRevenue(shop.getId(), 7).stream()
                .filter(r -> r.label().equals(today)).findFirst().orElseThrow();
        assertEquals(0, BigDecimal.ZERO.compareTo(todayBucket.revenue()), "Ngày tạo đơn không được tính doanh thu");
    }

    @Test
    @DisplayName("BUG-07: sản phẩm chưa có đánh giá hiện 'Chưa có đánh giá', không hiện điểm sao")
    void productWithoutReviewsShowsNoRating() throws Exception {
        Shop shop = newShop(newUser(Role.SELLER));
        Product p = newProduct(shop, 0, "5.0");
        entityManager.flush();
        entityManager.clear();
        mockMvc.perform(get("/products/" + p.getSlug()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Chưa có đánh giá")))
                .andExpect(content().string(not(containsString("0 lượt đánh giá thực tế"))));
    }

    @Test
    @DisplayName("BUG-07: điểm trung bình shop lấy từ đánh giá thật, null khi chưa có")
    void shopRatingIsRealOrNull() {
        Shop shop = newShop(newUser(Role.SELLER));
        newProduct(shop, 0, "5.0");
        entityManager.flush();
        assertNull(analyticsService.getSellerDashboardSummary(shop.getId()).avgRating());

        newProduct(shop, 10, "4.0");
        newProduct(shop, 30, "5.0");
        entityManager.flush();
        assertEquals(4.8, analyticsService.getSellerDashboardSummary(shop.getId()).avgRating(), 0.001);
    }

    @Test
    @DisplayName("BUG-08: header gắn danh sách yêu thích với chủ phiên (khách rỗng, đăng nhập có định danh)")
    void headerCarriesWishlistOwner() throws Exception {
        mockMvc.perform(get("/")).andExpect(status().isOk())
                .andExpect(content().string(containsString("data-wl-owner=\"guest\"")));
        User buyer = newUser(Role.USER);
        mockMvc.perform(get("/").with(user(new CustomUserDetails(buyer)))).andExpect(status().isOk())
                .andExpect(content().string(containsString("data-wl-owner=\"" + buyer.getEmail() + "\"")));
    }

    @Test
    @DisplayName("BUG-09: email thiếu tên miền cấp cao (user@com) bị từ chối khi đăng ký")
    void registerRejectsEmailWithoutTld() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            for (String bad : new String[]{"user@com", "dinh_dang_sai@com", "a@b", "@gmail.com", "a b@gmail.com"}) {
                assertTrue(validator.validate(register(bad)).stream().anyMatch(v -> v.getPropertyPath().toString().equals("email")),
                        "Phải từ chối: " + bad);
            }
            for (String ok : new String[]{"ten@gmail.com", "ten.ho+tag@vietspecialty.vn", "a_b-c@mail.co.uk"}) {
                assertTrue(validator.validate(register(ok)).stream().noneMatch(v -> v.getPropertyPath().toString().equals("email")),
                        "Phải chấp nhận: " + ok);
            }
        }
    }

    private RegisterRequest register(String email) {
        return new RegisterRequest("Nguyễn Văn A", email, "0912345678", "Matkhau@123", "Matkhau@123");
    }
}
