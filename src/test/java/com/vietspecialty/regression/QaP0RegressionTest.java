package com.vietspecialty.regression;

import com.vietspecialty.domain.entity.*;
import com.vietspecialty.domain.enums.*;
import com.vietspecialty.dto.request.ChatRequest;
import com.vietspecialty.dto.response.ChatResponse;
import com.vietspecialty.repository.*;
import com.vietspecialty.security.CustomUserDetails;
import com.vietspecialty.service.AnalyticsService;
import com.vietspecialty.service.ChatService;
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
import java.util.UUID;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Hồi quy cho các lỗi P0 trong BAO_CAO_QA_VietSpecialty.md (BUG-01, BUG-03). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
class QaP0RegressionTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ChatService chatService;
    @Autowired private AnalyticsService analyticsService;
    @Autowired private UserRepository userRepository;
    @Autowired private ShopRepository shopRepository;
    @Autowired private ProvinceRepository provinceRepository;
    @Autowired private OrderGroupRepository orderGroupRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private EntityManager entityManager;

    private User newUser(String prefix, Role role) {
        return userRepository.save(User.builder()
                .fullName("User " + prefix)
                .email(prefix + "_" + UUID.randomUUID().toString().substring(0, 8) + "@vietspecialty.vn")
                .passwordHash("hashed")
                .phone("0912345678")
                .role(role)
                .status(UserStatus.ACTIVE)
                .build());
    }

    @Test
    @DisplayName("BUG-01: chatKey của tài khoản không làm chat chết với khách / tài khoản khác và không lộ lịch sử")
    void chatKeySurvivesSessionChange() throws Exception {
        User buyer = newUser("chat_b", Role.USER);
        User seller = newUser("chat_s", Role.SELLER);
        String key = "chat_regress_" + UUID.randomUUID().toString().substring(0, 8);

        ChatResponse first = chatService.sendMessage(buyer.getId(), new ChatRequest("xin chào", key));
        assertEquals(key, first.chatKey());

        // Khách dùng lại khóa của người mua: không lỗi, được cấp khóa mới
        ChatResponse asGuest = chatService.sendMessage(null, new ChatRequest("xin chào", key));
        assertNotNull(asGuest.reply());
        assertNotEquals(key, asGuest.chatKey());

        // Tài khoản khác cũng vậy
        ChatResponse asSeller = chatService.sendMessage(seller.getId(), new ChatRequest("xin chào", key));
        assertNotEquals(key, asSeller.chatKey());

        // History: khách -> 401, người khác -> 403 (widget tự xoay khóa), chủ nhận đúng lịch sử
        mockMvc.perform(get("/api/chat/history").param("chatKey", key))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/chat/history").param("chatKey", key).with(user(new CustomUserDetails(seller))))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/chat/history").param("chatKey", key).with(user(new CustomUserDetails(buyer))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(2)));
    }

    @Test
    @DisplayName("BUG-03: đơn đã hoàn tiền (REFUNDED) không được tính vào doanh thu shop / sàn")
    void refundedOrderIsNotRevenue() {
        User seller = newUser("rev_s", Role.SELLER);
        User buyer = newUser("rev_b", Role.USER);
        String uid = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Shop shop = shopRepository.save(Shop.builder()
                .name("Shop rev " + uid).slug("shop-rev-" + uid.toLowerCase())
                .owner(seller).province(provinceRepository.findAll().get(0))
                .addressDetail("1 Test").phone("0912345678").status(ShopStatus.APPROVED).build());
        OrderGroup group = orderGroupRepository.save(OrderGroup.builder()
                .code("VSG-REV-" + uid).user(buyer).paymentMethod(PaymentMethod.COD)
                .itemsSubtotal(new BigDecimal("850000")).shippingTotal(BigDecimal.ZERO)
                .grandTotal(new BigDecimal("850000")).paymentStatus(OrderGroupPaymentStatus.PAID).build());

        BigDecimal platformBefore = analyticsService.getAdminDashboardSummary().totalRevenue();
        saveDelivered(group, buyer, shop, "VS-REV-A-" + uid, "450000", OrderPaymentStatus.PAID);
        saveDelivered(group, buyer, shop, "VS-REV-B-" + uid, "850000", OrderPaymentStatus.REFUNDED);
        entityManager.flush();
        entityManager.clear();

        assertEquals(0, new BigDecimal("450000")
                .compareTo(analyticsService.getSellerDashboardSummary(shop.getId()).totalRevenue()));
        assertEquals(0, platformBefore.add(new BigDecimal("450000"))
                .compareTo(analyticsService.getAdminDashboardSummary().totalRevenue()));
    }

    private void saveDelivered(OrderGroup g, User buyer, Shop shop, String code, String amount, OrderPaymentStatus pay) {
        orderRepository.save(Order.builder()
                .code(code).orderGroup(g).user(buyer).shop(shop)
                .receiverName("Khách").receiverPhone("0912345678").shippingAddress("Hà Nội")
                .shippingMethod(ShippingMethod.STANDARD)
                .itemsSubtotal(new BigDecimal(amount)).shippingFee(BigDecimal.ZERO)
                .totalAmount(new BigDecimal(amount))
                .paymentMethod(PaymentMethod.COD).paymentStatus(pay)
                .status(OrderStatus.DELIVERED).build());
    }
}
