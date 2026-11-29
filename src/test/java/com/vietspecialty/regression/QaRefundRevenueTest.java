package com.vietspecialty.regression;

import com.vietspecialty.domain.entity.*;
import com.vietspecialty.domain.enums.*;
import com.vietspecialty.dto.request.CartItemRequest;
import com.vietspecialty.dto.request.CheckoutFormRequest;
import com.vietspecialty.dto.response.DashboardSummaryResponse;
import com.vietspecialty.repository.*;
import com.vietspecialty.security.CustomUserDetails;
import com.vietspecialty.service.AnalyticsService;
import com.vietspecialty.service.CartService;
import com.vietspecialty.service.OrderService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Page;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Đợt 1 (PROMPT_CLAUDE_SUA_LOI.md): hoàn tiền N1-N4 và doanh thu BUG-03. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
class QaRefundRevenueTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private OrderService orderService;
    @Autowired private CartService cartService;
    @Autowired private AnalyticsService analyticsService;
    @Autowired private UserRepository userRepository;
    @Autowired private ShopRepository shopRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProvinceRepository provinceRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private AddressRepository addressRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private EntityManager entityManager;

    private record Fx(User buyer, User seller, Shop shop, Order order) {}

    /** Đơn COD đã giao (DELIVERED + PAID), mỗi lần gọi một shop/seller/buyer mới. */
    private Fx deliveredOrder() {
        String uid = UUID.randomUUID().toString().substring(0, 8);
        Province province = provinceRepository.findAll().get(0);
        User seller = userRepository.save(User.builder().fullName("Chủ shop RF").email("rfs_" + uid + "@test.vn")
                .passwordHash("x").phone("0988111222").role(Role.SELLER).status(UserStatus.ACTIVE).build());
        Shop shop = shopRepository.save(Shop.builder().name("Shop RF " + uid).slug("shop-rf-" + uid).owner(seller)
                .province(province).addressDetail("1 Test").phone("0988111222").status(ShopStatus.APPROVED).build());
        Product product = productRepository.save(Product.builder().shop(shop).category(categoryRepository.findAll().get(0))
                .province(province).name("Chè RF " + uid).slug("che-rf-" + uid).price(new BigDecimal("200000"))
                .stock(50).soldCount(0).avgRating(BigDecimal.ZERO).reviewCount(0).unit("Hộp").weightGram(500)
                .shelfLife("12 tháng").storageInstructions("Nơi khô ráo").status(ProductStatus.ACTIVE).ocopRating(4)
                .shortDescription("chè").description("chè").searchText("che rf " + uid).build());
        User buyer = userRepository.save(User.builder().fullName("Khách RF").email("rfb_" + uid + "@test.vn")
                .passwordHash("x").phone("0977333444").role(Role.USER).status(UserStatus.ACTIVE).build());
        Address addr = addressRepository.save(Address.builder().user(buyer).receiverName("Khách RF")
                .receiverPhone("0977333444").province(province).ward("Phường 1").streetAddress("100 Đường A")
                .isDefault(true).build());
        cartService.addToCart(buyer.getId(), new CartItemRequest(product.getId(), 1));
        var preview = orderService.previewCheckout(buyer.getId(), "STANDARD", null, null);
        OrderGroup group = orderService.placeOrder(buyer.getId(), new CheckoutFormRequest(
                addr.getId(), "COD", "STANDARD", null, null, preview.checkoutToken(), "ghi chú"), "127.0.0.1");
        Order order = orderRepository.findByOrderGroupId(group.getId()).get(0);
        orderService.confirmSellerOrder(order.getId(), shop.getId());
        orderService.shipSellerOrder(order.getId(), shop.getId(), "Viettel Post", "VTP1");
        orderService.confirmOrderReceived(order.getId(), buyer.getId());
        entityManager.flush();
        entityManager.clear();
        return new Fx(buyer, seller, shop, orderRepository.findById(order.getId()).orElseThrow());
    }

    private CustomUserDetails as(User u) { return new CustomUserDetails(u); }

    private String page(String url, User u) throws Exception {
        return mockMvc.perform(get(url).with(user(as(u)))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private void requestRefund(Fx f, String reason) throws Exception {
        var req = post("/orders/" + f.order().getId() + "/refund-request").with(user(as(f.buyer()))).with(csrf());
        if (reason != null) {
            req = req.param("reason", reason);
        }
        mockMvc.perform(req);
        entityManager.flush();
        entityManager.clear();
    }

    private String refundReasonOf(Long orderId) {
        return (String) entityManager.createNativeQuery("select refund_reason from orders where id = ?1")
                .setParameter(1, orderId).getSingleResult();
    }

    private long refundEvents(Long orderId) {
        return ((Number) entityManager.createNativeQuery(
                "select count(*) from order_status_history where order_id = ?1 and event_type = 'REFUND_REQUESTED'")
                .setParameter(1, orderId).getSingleResult()).longValue();
    }

    // ---------------------------------------------------------------- N1
    @Test
    @DisplayName("N1: yêu cầu hoàn tiền bắt buộc có lý do; thiếu lý do thì không gửi")
    void refundRequestNeedsReason() throws Exception {
        Fx f = deliveredOrder();
        requestRefund(f, null);
        assertEquals(OrderPaymentStatus.PAID, orderRepository.findById(f.order().getId()).orElseThrow().getPaymentStatus());
        requestRefund(f, "   ");
        assertEquals(OrderPaymentStatus.PAID, orderRepository.findById(f.order().getId()).orElseThrow().getPaymentStatus());
        requestRefund(f, "ngắn");
        assertEquals(OrderPaymentStatus.PAID, orderRepository.findById(f.order().getId()).orElseThrow().getPaymentStatus());
    }

    @Test
    @DisplayName("N1: gửi hợp lệ lưu lý do, ghi một mốc 'yêu cầu hoàn tiền'; gửi lại không tạo bản trùng")
    void refundRequestStoresReasonAndRejectsDuplicates() throws Exception {
        Fx f = deliveredOrder();
        requestRefund(f, "Hàng bị mốc khi mở hộp");
        Order o = orderRepository.findById(f.order().getId()).orElseThrow();
        assertEquals(OrderPaymentStatus.REFUND_PENDING, o.getPaymentStatus());
        assertEquals("Hàng bị mốc khi mở hộp", refundReasonOf(o.getId()));
        assertEquals(1, refundEvents(o.getId()));

        requestRefund(f, "Gửi lại lần hai");
        requestRefund(f, "Gửi lại lần ba");
        assertEquals(1, refundEvents(o.getId()), "Không được ghi trùng mốc");
        assertEquals("Hàng bị mốc khi mở hộp", refundReasonOf(o.getId()), "Lý do đầu tiên không bị ghi đè");
    }

    @Test
    @DisplayName("N1: người khác không gửi được yêu cầu hoàn tiền cho đơn không phải của mình")
    void refundRequestOwnershipEnforced() throws Exception {
        Fx f = deliveredOrder();
        Fx other = deliveredOrder();
        mockMvc.perform(post("/orders/" + f.order().getId() + "/refund-request").param("reason", "Lý do hợp lệ ở đây")
                .with(user(as(other.buyer()))).with(csrf()));
        entityManager.flush();
        entityManager.clear();
        assertEquals(OrderPaymentStatus.PAID, orderRepository.findById(f.order().getId()).orElseThrow().getPaymentStatus());
    }

    @Test
    @DisplayName("N1: trang đơn có hộp xác nhận + ô lý do bắt buộc và hiện trạng thái yêu cầu sau khi gửi")
    void orderPageHasRefundModalAndStatus() throws Exception {
        Fx f = deliveredOrder();
        String before = page("/orders/" + f.order().getCode(), f.buyer());
        assertTrue(before.contains("name=\"reason\""), "Phải có ô nhập lý do");
        assertTrue(before.contains("required"), "Ô lý do phải bắt buộc");
        requestRefund(f, "Hàng bị mốc khi mở hộp");
        String after = page("/orders/" + f.order().getCode(), f.buyer());
        assertTrue(after.contains("Hàng bị mốc khi mở hộp"), "Trang đơn hiện lý do đã gửi");
        assertTrue(after.contains("Chờ hoàn tiền"));
        assertFalse(after.contains("action=\"/orders/" + f.order().getId() + "/refund-request\""), "Hết nút gửi lại");
    }

    // ---------------------------------------------------------------- N2
    @Test
    @DisplayName("N2: trạng thái thanh toán thống nhất ở trang đơn, người bán và admin: Chờ hoàn tiền / Đã hoàn tiền")
    void paymentStatusLabelsConsistent() throws Exception {
        Fx f = deliveredOrder();
        User admin = userRepository.save(User.builder().fullName("Admin RF").email("rfa_" + UUID.randomUUID().toString().substring(0, 8) + "@test.vn")
                .passwordHash("x").phone("0988111222").role(Role.ADMIN).status(UserStatus.ACTIVE).build());
        requestRefund(f, "Hàng bị mốc khi mở hộp");

        String buyerPage = page("/orders/" + f.order().getCode(), f.buyer());
        String sellerPage = page("/seller/orders/" + f.order().getCode(), f.seller());
        for (String html : new String[]{buyerPage, sellerPage}) {
            assertTrue(html.contains("Chờ hoàn tiền"), "Phải hiện Chờ hoàn tiền");
            assertFalse(html.contains("Chưa thanh toán"), "Không được hiện Chưa thanh toán cho đơn đã giao/chờ hoàn");
        }

        orderService.confirmRefund(f.order().getId(), admin.getId());
        entityManager.flush();
        entityManager.clear();
        buyerPage = page("/orders/" + f.order().getCode(), f.buyer());
        sellerPage = page("/seller/orders/" + f.order().getCode(), f.seller());
        for (String html : new String[]{buyerPage, sellerPage}) {
            assertTrue(html.contains("Đã hoàn tiền"), "Phải hiện Đã hoàn tiền");
            assertFalse(html.contains("Chưa thanh toán"));
        }
        assertTrue(page("/admin/refunds", admin).contains("Đã hoàn tiền"));
    }

    // ---------------------------------------------------------------- N3
    @Test
    @DisplayName("N3: /admin/refunds hiện lý do thật do người mua nhập, không phải 'Đơn hàng hủy sau khi thanh toán'")
    void adminRefundListShowsRealReason() throws Exception {
        Fx f = deliveredOrder();
        User admin = userRepository.save(User.builder().fullName("Admin RF").email("rfa_" + UUID.randomUUID().toString().substring(0, 8) + "@test.vn")
                .passwordHash("x").phone("0988111222").role(Role.ADMIN).status(UserStatus.ACTIVE).build());
        requestRefund(f, "Hàng bị mốc khi mở hộp");
        String html = page("/admin/refunds", admin);
        assertTrue(html.contains("Hàng bị mốc khi mở hộp"), "Phải hiện lý do thật");
        assertFalse(html.contains("Đơn hàng hủy sau khi thanh toán") && html.contains(f.order().getCode())
                && !html.contains("Hàng bị mốc khi mở hộp"));
    }

    // ---------------------------------------------------------------- N4
    @Test
    @DisplayName("N4: dòng thời gian tô sáng bước MỚI NHẤT, mốc hoàn tiền có nhãn riêng")
    void timelineHighlightsNewestWithRefundLabels() throws Exception {
        Fx f = deliveredOrder();
        User admin = userRepository.save(User.builder().fullName("Admin RF").email("rfa_" + UUID.randomUUID().toString().substring(0, 8) + "@test.vn")
                .passwordHash("x").phone("0988111222").role(Role.ADMIN).status(UserStatus.ACTIVE).build());
        requestRefund(f, "Hàng bị mốc khi mở hộp");
        String html = page("/orders/" + f.order().getCode(), f.buyer());
        assertEquals("Yêu cầu hoàn tiền", labelOfHighlightedStep(html));

        orderService.confirmRefund(f.order().getId(), admin.getId());
        entityManager.flush();
        entityManager.clear();
        html = page("/orders/" + f.order().getCode(), f.buyer());
        assertEquals("Đã hoàn tiền", labelOfHighlightedStep(html));
    }

    /** Nhãn của mốc đang được tô sáng (ring-primary-100) trong khối "Hành trình đơn hàng". */
    private String labelOfHighlightedStep(String html) {
        int timeline = html.indexOf("Hành trình đơn hàng");
        int ring = html.indexOf("ring-primary-100", timeline);
        assertTrue(ring > 0, "Phải có mốc được tô sáng");
        int labelStart = html.indexOf("font-bold text-ink\">", ring) + "font-bold text-ink\">".length();
        return html.substring(labelStart, html.indexOf("</span>", labelStart)).trim();
    }

    // ---------------------------------------------------------------- BUG-03
    @Test
    @DisplayName("BUG-03: doanh thu, số đơn, trung bình, bảng chi tiết dùng chung một điều kiện; đơn chờ hoàn là 'tạm giữ'")
    void revenueSharedFilterAndHeldRevenue() throws Exception {
        Fx paid = deliveredOrder();
        // thêm 2 đơn DELIVERED cùng shop với trạng thái thanh toán khác nhau bằng cách sửa trực tiếp dữ liệu thử
        Shop shop = paid.shop();
        Order pending = cloneDelivered(paid, OrderPaymentStatus.REFUND_PENDING);
        Order refunded = cloneDelivered(paid, OrderPaymentStatus.REFUNDED);
        entityManager.flush();
        entityManager.clear();

        DashboardSummaryResponse s = analyticsService.getSellerDashboardSummary(shop.getId());
        BigDecimal each = paid.order().getTotalAmount();
        assertEquals(0, each.compareTo(s.totalRevenue()), "Chỉ đơn PAID tính doanh thu");
        assertEquals(1L, s.revenueOrders());
        assertEquals(0, pending.getTotalAmount().compareTo(s.heldRevenue()), "Đơn chờ hoàn là tạm giữ");

        var result = mockMvc.perform(get("/seller/revenue").with(user(as(paid.seller())))).andExpect(status().isOk()).andReturn();
        @SuppressWarnings("unchecked")
        Page<com.vietspecialty.dto.response.OrderSummaryResponse> table =
                (Page<com.vietspecialty.dto.response.OrderSummaryResponse>) result.getModelAndView().getModel().get("deliveredOrders");
        assertEquals(1, table.getTotalElements(), "Bảng chỉ liệt kê đơn tính doanh thu");
        assertEquals(paid.order().getCode(), table.getContent().get(0).code());
        assertEquals(0, each.compareTo((BigDecimal) result.getModelAndView().getModel().get("avgOrderValue")));
        String html = result.getResponse().getContentAsString();
        assertTrue(html.contains("Tạm giữ"), "Có mục tạm giữ chờ hoàn tiền");
        assertFalse(html.contains(refunded.getCode()) || html.contains(pending.getCode()));

        // CSV cũng cùng điều kiện
        String csv = mockMvc.perform(get("/seller/revenue/export").with(user(as(paid.seller())))).andReturn()
                .getResponse().getContentAsString();
        assertTrue(csv.contains(paid.order().getCode()));
        assertFalse(csv.contains(pending.getCode()) || csv.contains(refunded.getCode()));
    }

    private Order cloneDelivered(Fx base, OrderPaymentStatus payment) {
        Order src = orderRepository.findById(base.order().getId()).orElseThrow();
        Order copy = orderRepository.save(Order.builder()
                .code("VS-RF-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase())
                .orderGroup(src.getOrderGroup()).user(src.getUser()).shop(src.getShop())
                .receiverName("Khách").receiverPhone("0912345678").shippingAddress("Hà Nội")
                .shippingMethod(ShippingMethod.STANDARD).itemsSubtotal(new BigDecimal("300000"))
                .shippingFee(BigDecimal.ZERO).totalAmount(new BigDecimal("300000"))
                .paymentMethod(PaymentMethod.COD).paymentStatus(payment).status(OrderStatus.DELIVERED)
                .deliveredAt(java.time.LocalDateTime.now()).build());
        return copy;
    }

    @Test
    @DisplayName("BUG-03: admin dashboard và biểu đồ dùng cùng điều kiện loại đơn chờ hoàn/đã hoàn")
    void adminRevenueUsesSameFilter() {
        Fx paid = deliveredOrder();
        BigDecimal before = analyticsService.getAdminDashboardSummary().totalRevenue();
        BigDecimal heldBefore = analyticsService.getAdminDashboardSummary().heldRevenue();
        cloneDelivered(paid, OrderPaymentStatus.REFUND_PENDING);
        cloneDelivered(paid, OrderPaymentStatus.REFUNDED);
        entityManager.flush();
        entityManager.clear();
        var after = analyticsService.getAdminDashboardSummary();
        assertEquals(0, before.compareTo(after.totalRevenue()), "Đơn chờ hoàn/đã hoàn không làm tăng doanh thu sàn");
        assertEquals(0, heldBefore.add(new BigDecimal("300000")).compareTo(after.heldRevenue()));
        String today = java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("dd/MM"));
        var bucket = analyticsService.getSellerDailyRevenue(paid.shop().getId(), 7).stream()
                .filter(r -> r.label().equals(today)).findFirst().orElseThrow();
        assertEquals(0, paid.order().getTotalAmount().compareTo(bucket.revenue()), "Biểu đồ chỉ tính đơn PAID");
    }
}
