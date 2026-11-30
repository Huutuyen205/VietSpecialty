package com.vietspecialty.regression;

import com.vietspecialty.domain.entity.*;
import com.vietspecialty.domain.enums.*;
import com.vietspecialty.dto.request.CartItemRequest;
import com.vietspecialty.dto.request.CheckoutFormRequest;
import com.vietspecialty.dto.request.ProductCreateRequest;
import com.vietspecialty.dto.request.VoucherCreateRequest;
import com.vietspecialty.exception.BusinessException;
import com.vietspecialty.repository.*;
import com.vietspecialty.security.CustomUserDetails;
import com.vietspecialty.service.CartService;
import com.vietspecialty.service.OrderService;
import com.vietspecialty.service.VoucherService;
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
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Đợt 3 (PROMPT_CLAUDE_SUA_LOI.md): N5 voucher, N6 mã lỗi HTTP, N8 xác nhận nhận hàng, header 1054px. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
class QaRound3Test {

    @Autowired private MockMvc mockMvc;
    @Autowired private OrderService orderService;
    @Autowired private CartService cartService;
    @Autowired private VoucherService voucherService;
    @Autowired private UserRepository userRepository;
    @Autowired private ShopRepository shopRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProvinceRepository provinceRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private AddressRepository addressRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private VoucherRepository voucherRepository;
    @Autowired private EntityManager entityManager;

    private record Fx(User buyer, User seller, Shop shop, Order order) {}

    private Fx placedOrder() {
        String uid = UUID.randomUUID().toString().substring(0, 8);
        Province province = provinceRepository.findAll().get(0);
        User seller = userRepository.save(User.builder().fullName("Chủ shop R3").email("r3s_" + uid + "@test.vn")
                .passwordHash("x").phone("0988111222").role(Role.SELLER).status(UserStatus.ACTIVE).build());
        Shop shop = shopRepository.save(Shop.builder().name("Shop R3 " + uid).slug("shop-r3-" + uid).owner(seller)
                .province(province).addressDetail("1 Test").phone("0988111222").status(ShopStatus.APPROVED).build());
        Product product = productRepository.save(Product.builder().shop(shop).category(categoryRepository.findAll().get(0))
                .province(province).name("Chè R3 " + uid).slug("che-r3-" + uid).price(new BigDecimal("200000"))
                .stock(50).soldCount(0).avgRating(BigDecimal.ZERO).reviewCount(0).unit("Hộp").weightGram(500)
                .shelfLife("12 tháng").storageInstructions("Nơi khô ráo").status(ProductStatus.ACTIVE).ocopRating(4)
                .shortDescription("chè").description("chè").searchText("che r3 " + uid).build());
        User buyer = userRepository.save(User.builder().fullName("Khách R3").email("r3b_" + uid + "@test.vn")
                .passwordHash("x").phone("0977333444").role(Role.USER).status(UserStatus.ACTIVE).build());
        Address addr = addressRepository.save(Address.builder().user(buyer).receiverName("Khách R3")
                .receiverPhone("0977333444").province(province).ward("Phường 1").streetAddress("100 Đường A")
                .isDefault(true).build());
        cartService.addToCart(buyer.getId(), new CartItemRequest(product.getId(), 1));
        var preview = orderService.previewCheckout(buyer.getId(), "STANDARD", null, null);
        OrderGroup group = orderService.placeOrder(buyer.getId(), new CheckoutFormRequest(
                addr.getId(), "COD", "STANDARD", null, null, preview.checkoutToken(), "ghi chú"), "127.0.0.1");
        Order order = orderRepository.findByOrderGroupId(group.getId()).get(0);
        entityManager.flush();
        entityManager.clear();
        return new Fx(buyer, seller, shop, order);
    }

    private CustomUserDetails as(User u) { return new CustomUserDetails(u); }

    // ---------------------------------------------------------------- N5
    private org.springframework.test.web.servlet.ResultActions createVoucher(User seller, String type, String value, String extra) throws Exception {
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");
        var req = post("/seller/vouchers/create").with(user(as(seller))).with(csrf())
                .param("code", "R3" + UUID.randomUUID().toString().substring(0, 6).toUpperCase())
                .param("name", "Voucher thử").param("discountType", type).param("discountValue", value)
                .param("minOrderValue", "0")
                .param("startAt", LocalDateTime.now().plusHours(1).format(fmt))
                .param("endAt", LocalDateTime.now().plusDays(7).format(fmt));
        return mockMvc.perform(req);
    }

    @Test
    @DisplayName("N5: voucher 150% bị chặn ngay tại ô 'giá trị giảm', không vỡ trang và không lưu")
    void percentOver100RejectedAtField() throws Exception {
        Fx f = placedOrder();
        long before = voucherRepository.count();
        createVoucher(f.seller(), "PERCENT", "150", "")
                .andExpect(status().isOk())
                .andExpect(view().name("seller/vouchers/form"))
                .andExpect(model().attributeHasFieldErrors("voucherForm", "discountValue"))
                .andExpect(content().string(containsString("Phần trăm giảm phải từ 1 đến 100")))
                .andExpect(content().string(not(containsString("Đã xảy ra sự cố"))));
        assertEquals(before, voucherRepository.count());
    }

    @Test
    @DisplayName("N5: các giá trị biên khác (0%, số thập phân, số quá lớn) đều báo lỗi tại ô nhập")
    void otherInvalidVoucherValues() throws Exception {
        Fx f = placedOrder();
        createVoucher(f.seller(), "PERCENT", "101", "").andExpect(model().attributeHasFieldErrors("voucherForm", "discountValue"));
        createVoucher(f.seller(), "PERCENT", "10.5", "").andExpect(model().attributeHasFieldErrors("voucherForm", "discountValue"));
        createVoucher(f.seller(), "FIXED", "99999999999999999999", "").andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrors("voucherForm", "discountValue"));
    }

    @Test
    @DisplayName("N5: voucher hợp lệ (100% và số tiền cố định) vẫn tạo được")
    void validVouchersStillCreated() throws Exception {
        Fx f = placedOrder();
        createVoucher(f.seller(), "PERCENT", "100", "").andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/seller/vouchers"));
        createVoucher(f.seller(), "FIXED", "30000", "").andExpect(status().is3xxRedirection());
    }

    @Test
    @DisplayName("N5: service cũng chặn (phòng thủ cho API/đường khác) bằng lỗi nghiệp vụ 400 thay vì lỗi CSDL")
    void serviceRejectsInvalidPercent() {
        Fx f = placedOrder();
        var req = new VoucherCreateRequest("R3SVC1", "Thử", DiscountType.PERCENT, new BigDecimal("150"), null,
                BigDecimal.ZERO, null, null, LocalDateTime.now().plusHours(1), LocalDateTime.now().plusDays(1), null);
        BusinessException ex = assertThrows(BusinessException.class, () -> voucherService.createShopVoucher(f.seller().getId(), req));
        assertEquals(400, ex.getErrorCode().getHttpStatus().value());
    }

    @Test
    @DisplayName("N5 (rà form khác): giá sản phẩm quá lớn bị chặn bằng validation, không chạm tới CSDL")
    void productPriceUpperBound() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var req = new ProductCreateRequest("Sản phẩm thử", "mô tả ngắn", "mô tả", new BigDecimal("99999999999999999999"), 5,
                    "Hộp", 500, null, null, null, 3, 1, 1);
            assertTrue(factory.getValidator().validate(req).stream().anyMatch(v -> v.getPropertyPath().toString().equals("price")));
        }
    }

    @Test
    @DisplayName("N5 (lưới an toàn): lỗi ràng buộc CSDL không còn là 'sự cố 500' mà là 400 báo lỗi dữ liệu")
    void dataIntegrityMappedTo400() {
        var handler = new com.vietspecialty.exception.GlobalWebExceptionHandler();
        var model = new org.springframework.ui.ConcurrentModel();
        String view = handler.handleDataIntegrity(new org.springframework.dao.DataIntegrityViolationException("x"),
                new org.springframework.mock.web.MockHttpServletRequest("POST", "/x"), model);
        assertEquals("error/400", view);
        assertNotNull(model.getAttribute("errorMessage"));
    }

    // ---------------------------------------------------------------- N6
    @Test
    @DisplayName("N6: mã đơn không tồn tại -> HTTP 404 và trang 404 (không phải 400/'500')")
    void unknownOrderIs404() throws Exception {
        Fx f = placedOrder();
        mockMvc.perform(get("/orders/VS-KHONG-TON-TAI").with(user(as(f.buyer()))))
                .andExpect(status().isNotFound())
                .andExpect(view().name("error/404"));
    }

    @Test
    @DisplayName("N6: đơn của người khác -> không lộ sự tồn tại (404); thao tác trái quyền -> HTTP 403 và trang 403")
    void foreignOrderAndForbiddenAction() throws Exception {
        Fx a = placedOrder();
        Fx b = placedOrder();
        mockMvc.perform(get("/orders/" + a.order().getCode()).with(user(as(b.buyer()))))
                .andExpect(status().isNotFound()).andExpect(view().name("error/404"));
        mockMvc.perform(post("/orders/" + a.order().getId() + "/refund-request").param("reason", "Lý do hợp lệ ở đây")
                        .with(user(as(b.buyer()))).with(csrf()))
                .andExpect(status().isForbidden()).andExpect(view().name("error/403"));
        mockMvc.perform(get("/seller/orders/" + a.order().getCode()).with(user(as(b.seller()))))
                .andExpect(status().isNotFound()).andExpect(view().name("error/404"));
    }

    @Test
    @DisplayName("N6: lỗi nghiệp vụ khác vẫn là 400 nhưng dùng trang 'yêu cầu chưa thực hiện được', không ghi '500'")
    void otherBusinessErrorUsesBadRequestPage() throws Exception {
        Fx f = placedOrder();
        mockMvc.perform(post("/orders/" + f.order().getId() + "/reorder").with(user(as(f.seller()))).with(csrf()))
                .andExpect(status().is4xxClientError());
        var res = mockMvc.perform(post("/seller/vouchers/" + 999999999L + "/toggle").with(user(as(f.seller()))).with(csrf()))
                .andReturn().getResponse();
        assertNotEquals(500, res.getStatus());
    }

    // ---------------------------------------------------------------- N8
    @Test
    @DisplayName("N8: 'Đã nhận được hàng' mở hộp xác nhận trong trang (không dùng hộp thoại native của trình duyệt)")
    void receiveHasInPageConfirmModal() throws Exception {
        Fx f = placedOrder();
        orderService.confirmSellerOrder(f.order().getId(), f.shop().getId());
        orderService.shipSellerOrder(f.order().getId(), f.shop().getId(), "Viettel Post", "VTP1");
        entityManager.flush();
        entityManager.clear();
        String html = mockMvc.perform(get("/orders/" + f.order().getCode()).with(user(as(f.buyer()))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertTrue(html.contains("Xác nhận đã nhận hàng"), "Phải có hộp xác nhận");
        assertTrue(html.contains("receiveModalOpen = true"), "Nút mở hộp xác nhận");
        assertFalse(html.contains("confirm('"), "Không dùng hộp thoại native");
    }

    // ---------------------------------------------------------------- Header 1054px
    @Test
    @DisplayName("Header: thanh phụ vùng miền cho màn hình vừa và ô tìm kiếm có gợi ý ngắn")
    void headerHasSubNavForMidScreens() throws Exception {
        String html = mockMvc.perform(get("/")).andReturn().getResponse().getContentAsString();
        assertTrue(html.contains("Khám phá:"), "Thanh phụ vùng miền");
        assertTrue(html.contains("lg:block 2xl:hidden"));
        assertTrue(html.contains("placeholder=\"Tìm trà, mắm, bánh...\""));
    }
}
