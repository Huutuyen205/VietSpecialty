package com.vietspecialty.payment;

import com.vietspecialty.domain.entity.*;
import com.vietspecialty.domain.enums.*;
import com.vietspecialty.dto.request.CartItemRequest;
import com.vietspecialty.dto.response.CheckoutPreviewResponse;
import com.vietspecialty.repository.*;
import com.vietspecialty.security.CustomUserDetails;
import com.vietspecialty.service.CartService;
import com.vietspecialty.service.OrderService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
class VnpaySandboxPaymentTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private OrderService orderService;
    @Autowired private CartService cartService;
    @Autowired private UserRepository userRepository;
    @Autowired private AddressRepository addressRepository;
    @Autowired private ProvinceRepository provinceRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private ShopRepository shopRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private OrderGroupRepository orderGroupRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private EntityManager entityManager;

    private record Fixture(User buyer, User otherUser, Address address, Product product) {}

    private Fixture createFixture() {
        String uid = UUID.randomUUID().toString().substring(0, 8);
        Province province = provinceRepository.findAll().get(0);
        Category category = categoryRepository.findAll().get(0);
        Shop shop = shopRepository.findAll().stream()
                .filter(s -> s.getStatus() == ShopStatus.APPROVED)
                .findFirst().orElseThrow();

        User buyer = userRepository.save(User.builder()
                .fullName("Buyer Sandbox " + uid)
                .email("sb_" + uid + "@vietspecialty.vn")
                .passwordHash(passwordEncoder.encode("Password123@"))
                .phone("0912345678")
                .role(Role.USER)
                .status(UserStatus.ACTIVE)
                .build());

        User otherUser = userRepository.save(User.builder()
                .fullName("Other User " + uid)
                .email("other_" + uid + "@vietspecialty.vn")
                .passwordHash(passwordEncoder.encode("Password123@"))
                .phone("0912999888")
                .role(Role.USER)
                .status(UserStatus.ACTIVE)
                .build());

        Address address = addressRepository.save(Address.builder()
                .user(buyer)
                .receiverName("Người Nhận " + uid)
                .receiverPhone("0912345678")
                .province(province)
                .ward("Phường 1")
                .streetAddress("123 Đường Test")
                .isDefault(true)
                .build());

        Product product = productRepository.save(Product.builder()
                .shop(shop)
                .category(category)
                .province(province)
                .name("Đặc sản QR " + uid)
                .slug("dac-san-qr-" + uid)
                .price(new BigDecimal("220000"))
                .stock(20)
                .soldCount(0)
                .avgRating(BigDecimal.ZERO)
                .reviewCount(0)
                .unit("Hộp 500g")
                .weightGram(500)
                .shelfLife("12 tháng")
                .storageInstructions("Nơi khô ráo")
                .status(ProductStatus.ACTIVE)
                .shortDescription("Đặc sản thử nghiệm QR")
                .description("Đặc sản thử nghiệm QR")
                .searchText("dac san qr " + uid)
                .build());

        return new Fixture(buyer, otherUser, address, product);
    }

    @Test
    @DisplayName("Đặt hàng VNPAY từ giao diện chuyển sang cổng Sandbox QR nội bộ, bảo vệ chủ sở hữu và xác nhận thành công đúng chữ ký")
    void sandboxPaymentSuccessFlow() throws Exception {
        Fixture fx = createFixture();
        CustomUserDetails buyerDetails = new CustomUserDetails(fx.buyer());
        CustomUserDetails otherDetails = new CustomUserDetails(fx.otherUser());

        cartService.addToCart(fx.buyer().getId(), new CartItemRequest(fx.product().getId(), 1));
        CheckoutPreviewResponse preview = orderService.previewCheckout(fx.buyer().getId(), "STANDARD", null, null);

        MvcResult placeRes = mockMvc.perform(post("/checkout/place-order")
                        .with(user(buyerDetails))
                        .with(csrf())
                        .param("addressId", String.valueOf(fx.address().getId()))
                        .param("paymentMethod", "VNPAY")
                        .param("shippingMethod", "STANDARD")
                        .param("checkoutToken", preview.checkoutToken())
                        .param("sandboxGateway", "true"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", startsWith("/payment/vnpay/sandbox?groupCode=")))
                .andReturn();

        String sandboxUrl = placeRes.getResponse().getRedirectedUrl();
        assertNotNull(sandboxUrl);
        String groupCode = sandboxUrl.substring(sandboxUrl.indexOf("groupCode=") + "groupCode=".length());
        long expectedVnd = preview.grandTotal().longValue();

        // Chủ đơn truy cập cổng Sandbox thấy đúng mã nhóm, số tiền cần tạo QR và KHÔNG có form chỉnh sửa tài khoản ngân hàng
        mockMvc.perform(get(sandboxUrl).with(user(buyerDetails)))
                .andExpect(status().isOk())
                .andExpect(view().name("web/vnpay-sandbox"))
                .andExpect(content().string(containsString(groupCode)))
                .andExpect(content().string(containsString("data-amount=\"" + expectedVnd + "\"")))
                .andExpect(content().string(not(containsString("sandboxAccountNo"))))
                .andExpect(content().string(not(containsString("sandboxBankCode"))));

        // Người dùng khác truy cập bị chặn 403
        mockMvc.perform(get(sandboxUrl).with(user(otherDetails)))
                .andExpect(status().isForbidden());

        // Xác nhận thanh toán Sandbox -> dùng bankCode cấu hình trên server, tạo redirect có chữ ký HMAC-SHA512 hợp lệ
        MvcResult completeRes = mockMvc.perform(post("/payment/vnpay/sandbox/complete")
                        .with(user(buyerDetails))
                        .with(csrf())
                        .param("groupCode", groupCode)
                        .param("action", "SUCCESS"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", startsWith("/payment/vnpay/return?")))
                .andReturn();

        String returnUrl = completeRes.getResponse().getRedirectedUrl();
        assertNotNull(returnUrl);
        assertTrue(returnUrl.contains("vnp_ResponseCode=00"));
        assertTrue(returnUrl.contains("vnp_BankCode="));
        assertTrue(returnUrl.contains("vnp_SecureHash="));

        mockMvc.perform(get(returnUrl).with(user(buyerDetails)))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/checkout/success?groupCode=" + groupCode));

        entityManager.flush();
        entityManager.clear();

        OrderGroup updatedGroup = orderGroupRepository.findByCode(groupCode).orElseThrow();
        assertEquals(OrderGroupPaymentStatus.PAID, updatedGroup.getPaymentStatus());
        Order childOrder = orderRepository.findByOrderGroupId(updatedGroup.getId()).get(0);
        assertEquals(OrderStatus.PENDING_CONFIRM, childOrder.getStatus());
        assertEquals(OrderPaymentStatus.PAID, childOrder.getPaymentStatus());
    }

    @Test
    @DisplayName("Hủy giao dịch tại cổng Sandbox QR trả về mã 24 và hiển thị trang thanh toán chưa thành công")
    void sandboxPaymentCancelFlow() throws Exception {
        Fixture fx = createFixture();
        CustomUserDetails buyerDetails = new CustomUserDetails(fx.buyer());

        cartService.addToCart(fx.buyer().getId(), new CartItemRequest(fx.product().getId(), 1));
        CheckoutPreviewResponse preview = orderService.previewCheckout(fx.buyer().getId(), "STANDARD", null, null);

        MvcResult placeRes = mockMvc.perform(post("/checkout/place-order")
                        .with(user(buyerDetails))
                        .with(csrf())
                        .param("addressId", String.valueOf(fx.address().getId()))
                        .param("paymentMethod", "VNPAY")
                        .param("shippingMethod", "STANDARD")
                        .param("checkoutToken", preview.checkoutToken())
                        .param("sandboxGateway", "true"))
                .andExpect(status().is3xxRedirection())
                .andReturn();

        String sandboxUrl = placeRes.getResponse().getRedirectedUrl();
        String groupCode = sandboxUrl.substring(sandboxUrl.indexOf("groupCode=") + "groupCode=".length());

        MvcResult cancelRes = mockMvc.perform(post("/payment/vnpay/sandbox/complete")
                        .with(user(buyerDetails))
                        .with(csrf())
                        .param("groupCode", groupCode)
                        .param("action", "CANCEL"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", startsWith("/payment/vnpay/return?")))
                .andReturn();

        String returnUrl = cancelRes.getResponse().getRedirectedUrl();
        assertNotNull(returnUrl);
        assertTrue(returnUrl.contains("vnp_ResponseCode=24"));

        mockMvc.perform(get(returnUrl).with(user(buyerDetails)))
                .andExpect(status().isOk())
                .andExpect(view().name("web/payment-failed"));

        entityManager.flush();
        entityManager.clear();

        OrderGroup failedGroup = orderGroupRepository.findByCode(groupCode).orElseThrow();
        assertEquals(OrderGroupPaymentStatus.FAILED, failedGroup.getPaymentStatus());
    }

    @Test
    @DisplayName("Trình duyệt thật (Accept: text/html) gửi /checkout/place-order không cần sandboxGateway param vẫn về cổng Sandbox QR")
    void browserAcceptTextHtmlRoutesToLocalSandbox() throws Exception {
        Fixture fx = createFixture();
        CustomUserDetails buyerDetails = new CustomUserDetails(fx.buyer());

        cartService.addToCart(fx.buyer().getId(), new CartItemRequest(fx.product().getId(), 1));
        CheckoutPreviewResponse preview = orderService.previewCheckout(fx.buyer().getId(), "STANDARD", null, null);

        mockMvc.perform(post("/checkout/place-order")
                        .with(user(buyerDetails))
                        .with(csrf())
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .param("addressId", String.valueOf(fx.address().getId()))
                        .param("paymentMethod", "VNPAY")
                        .param("shippingMethod", "STANDARD")
                        .param("checkoutToken", preview.checkoutToken()))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", startsWith("/payment/vnpay/sandbox?groupCode=")));
    }
}
