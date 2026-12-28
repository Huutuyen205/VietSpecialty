package com.vietspecialty.chat;

import com.vietspecialty.domain.entity.*;
import com.vietspecialty.domain.enums.*;
import com.vietspecialty.dto.request.ChatRequest;
import com.vietspecialty.dto.response.ChatResponse;
import com.vietspecialty.repository.*;
import com.vietspecialty.service.ChatService;
import com.vietspecialty.service.ai.GeminiClient;
import com.vietspecialty.service.impl.ChatServiceImpl;
import com.vietspecialty.util.VietnameseTextUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Kiểm thử tích hợp (KHÔNG bọc @Transactional ở lớp test) để xác minh ranh giới giao dịch thật,
 * bảo mật dữ liệu đơn hàng/SĐT/tên-địa chỉ, placeholder nguyên tử, đua chatKey và tranh chấp sở hữu guest key.
 */
@SpringBootTest
@ActiveProfiles("dev")
class ChatTrustworthinessIntegrationTest {

    @Autowired private ChatService chatService;
    @Autowired private ChatServiceImpl chatServiceImpl;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private UserRepository userRepository;
    @Autowired private ShopRepository shopRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private ProvinceRepository provinceRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private VoucherRepository voucherRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private OrderGroupRepository orderGroupRepository;
    @Autowired private OrderItemRepository orderItemRepository;
    @Autowired private ChatConversationRepository chatConversationRepository;
    @Autowired private ChatMessageRepository chatMessageRepository;

    @MockitoBean
    private GeminiClient geminiClient;

    private final List<String> createdChatKeys = Collections.synchronizedList(new ArrayList<>());
    private final List<Long> createdVoucherIds = Collections.synchronizedList(new ArrayList<>());
    private final List<Long> createdOrderItemIds = Collections.synchronizedList(new ArrayList<>());
    private final List<Long> createdOrderIds = Collections.synchronizedList(new ArrayList<>());
    private final List<Long> createdOrderGroupIds = Collections.synchronizedList(new ArrayList<>());
    private final List<Long> createdProductIds = Collections.synchronizedList(new ArrayList<>());
    private final List<Long> createdShopIds = Collections.synchronizedList(new ArrayList<>());
    private final List<Long> createdUserIds = Collections.synchronizedList(new ArrayList<>());

    private Shop testShop;
    private User testBuyer;
    private Product detailedProduct;
    private Order testOrder;

    private void setSaveHooks(Runnable beforeLookup, Runnable afterMissingLookup) throws Exception {
        Method m = ChatServiceImpl.class.getDeclaredMethod("setSaveHooksForTesting", Runnable.class, Runnable.class);
        m.setAccessible(true);
        m.invoke(chatServiceImpl, beforeLookup, afterMissingLookup);
    }

    private int getSaveConflictRetryCount() throws Exception {
        Method m = ChatServiceImpl.class.getDeclaredMethod("getSaveConflictRetryCountForTesting");
        m.setAccessible(true);
        return (int) m.invoke(chatServiceImpl);
    }

    @BeforeEach
    void setUp() throws Exception {
        reset(geminiClient);
        setSaveHooks(null, null);
        when(geminiClient.isEnabled()).thenReturn(true);

        // Luôn có cả chữ số ('26') lẫn chữ cái ('A') để mã đơn hợp lệ mà không tạo chuỗi 8 chữ số thuần giống SĐT
        String uid = "26A" + UUID.randomUUID().toString().replace("-", "").substring(0, 5).toUpperCase();
        Province province = provinceRepository.findAll().get(0);
        Category teaCategory = categoryRepository.findAll().stream()
                .filter(c -> "tra-ca-phe".equals(c.getSlug()))
                .findFirst()
                .orElseGet(() -> categoryRepository.findAll().get(0));

        User seller = userRepository.save(User.builder()
                .fullName("Chủ Shop Trust " + uid).email("trust_seller_" + uid + "@test.vn")
                .passwordHash("x").phone("0988001122").role(Role.SELLER).status(UserStatus.ACTIVE).build());
        createdUserIds.add(seller.getId());

        testShop = shopRepository.save(Shop.builder()
                .name("HTX Trust " + uid).slug("htx-trust-" + uid.toLowerCase()).owner(seller)
                .province(province).addressDetail("Số 10 Tân Cương").phone("0988001122")
                .status(ShopStatus.APPROVED).build());
        createdShopIds.add(testShop.getId());

        detailedProduct = productRepository.save(Product.builder()
                .shop(testShop).category(teaCategory).province(province)
                .name("Trà Trust Thượng Hạng " + uid).slug("tra-trust-" + uid.toLowerCase())
                .price(BigDecimal.valueOf(850000)).stock(30).soldCount(5)
                .avgRating(BigDecimal.valueOf(4.8)).reviewCount(5).unit("Hộp").weightGram(250)
                .originDetail("Đồi trà Tân Cương").shelfLife("10 tháng")
                .storageInstructions("Đậy kín trong hộp thiếc").ocopRating(5).status(ProductStatus.ACTIVE)
                .shortDescription("Trà thượng hạng kiểm thử").description("Mô tả chi tiết trà thượng hạng kiểm thử")
                .searchText(VietnameseTextUtils.normalizeSearchText("Trà Trust Thượng Hạng " + uid)).build());
        createdProductIds.add(detailedProduct.getId());

        testBuyer = userRepository.save(User.builder()
                .fullName("Trần Thị Bảo Mật").email("trust_buyer_" + uid + "@test.vn")
                .passwordHash("x").phone("0912345678").role(Role.USER).status(UserStatus.ACTIVE).build());
        createdUserIds.add(testBuyer.getId());

        OrderGroup group = orderGroupRepository.save(OrderGroup.builder()
                .code("VSG-TR-" + uid).user(testBuyer).paymentMethod(PaymentMethod.COD)
                .itemsSubtotal(BigDecimal.valueOf(850000)).shippingTotal(BigDecimal.ZERO)
                .grandTotal(BigDecimal.valueOf(850000)).paymentStatus(OrderGroupPaymentStatus.UNPAID).build());
        createdOrderGroupIds.add(group.getId());

        testOrder = orderRepository.save(Order.builder()
                .code("VS" + "261225" + uid.substring(2)).orderGroup(group).user(testBuyer).shop(testShop)
                .receiverName("Trần Thị Bảo Mật").receiverPhone("0912345678")
                .shippingAddress("99 Đường Tuyệt Mật, Quận Hoàn Kiếm, Hà Nội")
                .shippingMethod(ShippingMethod.STANDARD).itemsSubtotal(BigDecimal.valueOf(850000))
                .shippingFee(BigDecimal.ZERO).totalAmount(BigDecimal.valueOf(850000))
                .paymentMethod(PaymentMethod.COD).paymentStatus(OrderPaymentStatus.UNPAID)
                .status(OrderStatus.SHIPPING).carrierName("Viettel Post").trackingCode("VTP-TRUST-" + uid).build());
        createdOrderIds.add(testOrder.getId());

        OrderItem item = orderItemRepository.save(OrderItem.builder()
                .order(testOrder).product(detailedProduct).productName(detailedProduct.getName())
                .unit(detailedProduct.getUnit()).unitPrice(detailedProduct.getPrice())
                .quantity(1).lineTotal(detailedProduct.getPrice()).build());
        createdOrderItemIds.add(item.getId());
    }

    @AfterEach
    void tearDown() throws Exception {
        setSaveHooks(null, null);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            for (String key : createdChatKeys) {
                chatConversationRepository.findBasicByChatKey(key).ifPresent(conv -> {
                    List<ChatMessage> msgs = chatMessageRepository.findByConversationIdOrderByCreatedAtAsc(conv.getId());
                    chatMessageRepository.deleteAll(msgs);
                    chatConversationRepository.delete(conv);
                });
            }
            createdVoucherIds.forEach(id -> voucherRepository.findById(id).ifPresent(voucherRepository::delete));
            createdOrderItemIds.forEach(id -> orderItemRepository.findById(id).ifPresent(orderItemRepository::delete));
            createdOrderIds.forEach(id -> orderRepository.findById(id).ifPresent(orderRepository::delete));
            createdOrderGroupIds.forEach(id -> orderGroupRepository.findById(id).ifPresent(orderGroupRepository::delete));
            createdProductIds.forEach(id -> productRepository.findById(id).ifPresent(productRepository::delete));
            createdShopIds.forEach(id -> shopRepository.findById(id).ifPresent(shopRepository::delete));
            createdUserIds.forEach(id -> userRepository.findById(id).ifPresent(userRepository::delete));
        });
        createdChatKeys.clear();
        createdVoucherIds.clear();
        createdOrderItemIds.clear();
        createdOrderIds.clear();
        createdOrderGroupIds.clear();
        createdProductIds.clear();
        createdShopIds.clear();
        createdUserIds.clear();
    }

    private String newChatKey() {
        String key = "tr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        createdChatKeys.add(key);
        return key;
    }

    // ---------------------------------------------------------------- Mục 2, B1, B5, Minor 11: Tra đơn, xác minh SĐT, lọc PII

    @Test
    @DisplayName("Mục 2 & B5 & Minor 11: Tra đơn tiếng Anh bằng code; che tên đầy đủ khi xác minh SĐT; hỗ trợ mã trần yyMMdd+6; KHÔNG gọi Gemini")
    void englishOrderLookupPhoneVerificationAndBareCode() {
        ChatResponse guestReal = chatService.sendMessage(null,
                new ChatRequest("Please check my order " + testOrder.getCode(), newChatKey()));
        ChatResponse guestFake = chatService.sendMessage(null,
                new ChatRequest("Please check my order VS-NOT-EXIST-9999", newChatKey()));

        assertEquals(ChatIntent.ORDER_LOOKUP, guestReal.intent());
        assertEquals(ChatIntent.ORDER_LOOKUP, guestFake.intent());
        assertTrue(guestReal.reply().contains("verify"), guestReal.reply());
        assertFalse(guestReal.reply().contains("Tuyệt Mật"), guestReal.reply());
        assertFalse(guestReal.reply().contains("0912345678"), guestReal.reply());
        assertFalse(guestReal.reply().contains("Trần Thị Bảo Mật"), guestReal.reply());
        assertFalse(guestReal.reply().contains(testOrder.getTrackingCode()), guestReal.reply());
        assertEquals(guestReal.reply().replace(testOrder.getCode(), "X"), guestFake.reply().replace("VS-NOT-EXIST-9999", "X"));

        // B5: số dài hơn chứa số đúng -> không xác minh
        ChatResponse wrongLongerPhone = chatService.sendMessage(null,
                new ChatRequest("Check order " + testOrder.getCode() + " 09123456789", newChatKey()));
        assertTrue(wrongLongerPhone.reply().contains("verify"), wrongLongerPhone.reply());
        assertFalse(wrongLongerPhone.reply().contains(testOrder.getTrackingCode()), wrongLongerPhone.reply());

        // B5: +84 sau mã đơn -> xác minh thành công, che SĐT & TÊN ĐẦY ĐỦ, ẩn địa chỉ
        ChatResponse plus84Verified = chatService.sendMessage(null,
                new ChatRequest("Track my order " + testOrder.getCode() + " +84 912 345 678", newChatKey()));
        assertEquals(ChatIntent.ORDER_LOOKUP, plus84Verified.intent());
        assertTrue(plus84Verified.reply().contains("Shipping"), plus84Verified.reply());
        assertTrue(plus84Verified.reply().contains(testOrder.getTrackingCode()), plus84Verified.reply());
        assertTrue(plus84Verified.reply().contains("***"), plus84Verified.reply());
        assertFalse(plus84Verified.reply().contains("0912345678"), plus84Verified.reply());
        assertFalse(plus84Verified.reply().contains("Trần Thị Bảo Mật"), "Không được lộ tên đầy đủ khi chỉ xác minh SĐT");
        assertFalse(plus84Verified.reply().contains("Tuyệt Mật"), plus84Verified.reply());

        // Minor 11: Mã trần yyMMdd+6 (bỏ tiền tố VS) kèm SĐT -> tự thêm tiền tố VS và tra ra đơn
        String bareCode = testOrder.getCode().substring(2);
        ChatResponse bareLookup = chatService.sendMessage(null,
                new ChatRequest(bareCode + " 0912345678", newChatKey()));
        assertEquals(ChatIntent.ORDER_LOOKUP, bareLookup.intent());
        assertTrue(bareLookup.reply().contains(testOrder.getTrackingCode()), bareLookup.reply());

        // Chủ đơn đăng nhập hỏi tiếng Anh -> thấy đầy đủ (kể cả tên sản phẩm trong đơn)
        ChatResponse ownerEn = chatService.sendMessage(testBuyer.getId(),
                new ChatRequest("Where is my order " + testOrder.getCode() + "?", newChatKey()));
        assertEquals(ChatIntent.ORDER_LOOKUP, ownerEn.intent());
        assertTrue(ownerEn.reply().contains("Shipping") && ownerEn.reply().contains("99 Đường Tuyệt Mật")
                && ownerEn.reply().contains(detailedProduct.getName()), ownerEn.reply());

        // R3 Mục 1-3: Mã đơn chuẩn production (VS + 6 số ngày + 6 ký tự) tách khoảng trắng kèm SĐT + SĐT có dấu chấm đều tra cứu & xác minh đúng
        Order prodShapeOrder = orderRepository.save(Order.builder()
                .orderGroup(testOrder.getOrderGroup()).code("VS261217F3K8A2")
                .user(testBuyer).shop(testShop)
                .receiverName("Trần Thị Bảo Mật").receiverPhone("0987654321")
                .shippingAddress("99 Đường Tuyệt Mật").itemsSubtotal(BigDecimal.valueOf(850000))
                .shippingFee(BigDecimal.valueOf(30000))
                .totalAmount(BigDecimal.valueOf(880000)).paymentMethod(PaymentMethod.COD)
                .paymentStatus(OrderPaymentStatus.UNPAID).status(OrderStatus.SHIPPING)
                .carrierName("GHN").trackingCode("GHN-PROD-261217").build());
        createdOrderIds.add(prodShapeOrder.getId());

        ChatResponse splitSpaceVerify = chatService.sendMessage(null,
                new ChatRequest("VS 261217 F3K8A2 0987654321", newChatKey()));
        assertEquals(ChatIntent.ORDER_LOOKUP, splitSpaceVerify.intent());
        assertTrue(splitSpaceVerify.reply().contains("GHN-PROD-261217"), splitSpaceVerify.reply());

        ChatResponse halfCompactVerify = chatService.sendMessage(null,
                new ChatRequest("VS261217 F3K8A2 0987654321", newChatKey()));
        assertEquals(ChatIntent.ORDER_LOOKUP, halfCompactVerify.intent());
        assertTrue(halfCompactVerify.reply().contains("GHN-PROD-261217"), halfCompactVerify.reply());

        ChatResponse dottedVerify = chatService.sendMessage(null,
                new ChatRequest("VS 261217 F3K8A2 +84.987.654.321", newChatKey()));
        assertEquals(ChatIntent.ORDER_LOOKUP, dottedVerify.intent());
        assertTrue(dottedVerify.reply().contains("GHN-PROD-261217"), dottedVerify.reply());

        verify(geminiClient, never()).generateMultiTurnContent(any(), any(), any());
    }

    @Test
    @DisplayName("Khôi phục kiểm tra bảo mật: Lượt tra đơn của chủ đơn (địa chỉ/tên đầy đủ) & lượt mua sắm kèm SĐT không bao giờ lọt sang Gemini")
    @SuppressWarnings("unchecked")
    void ownerOrderLookupAndMixedShoppingPhoneNeverLeakToGemini() {
        String ownerKey = newChatKey();
        String atomicReply = "Mình gợi ý {{P" + detailedProduct.getId() + "}} rất hợp làm quà biếu.";
        when(geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString())).thenReturn(atomicReply);

        // 1. Chủ đơn tra cứu đơn hàng (trả về đủ địa chỉ + tên + SĐT), sau đó hỏi mua sắm -> không lọt dữ liệu đơn vào lịch sử Gemini
        ChatResponse ownerOrder = chatService.sendMessage(testBuyer.getId(),
                new ChatRequest("Kiểm tra đơn hàng " + testOrder.getCode() + " giúp mình", ownerKey));
        assertTrue(ownerOrder.reply().contains("99 Đường Tuyệt Mật") && ownerOrder.reply().contains("Trần Thị Bảo Mật"));
        verify(geminiClient, never()).generateMultiTurnContent(any(), any(), any());

        ChatResponse afterOwner = chatService.sendMessage(testBuyer.getId(),
                new ChatRequest("Tư vấn giúp mình " + detailedProduct.getName(), ownerKey));
        assertTrue(afterOwner.reply().contains(detailedProduct.getName()) && afterOwner.reply().contains("850.000₫"));

        ArgumentCaptor<String> sys1 = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<List<Map<String, String>>> hist1 = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<String> usr1 = ArgumentCaptor.forClass(String.class);
        verify(geminiClient, times(1)).generateMultiTurnContent(sys1.capture(), hist1.capture(), usr1.capture());
        String payload1 = sys1.getValue() + "\n" + hist1.getValue() + "\n" + usr1.getValue();
        for (String secret : List.of(testOrder.getCode(), testOrder.getTrackingCode(), "0912345678", "99 Đường Tuyệt Mật", "Trần Thị Bảo Mật")) {
            assertFalse(payload1.contains(secret), "Lộ '" + secret + "' sang Gemini sau lượt chủ đơn tra cứu");
        }

        // 2. Tin nhắn mua sắm thường kèm SĐT -> không gọi Gemini ở lượt 1, và bị loại ở lịch sử lượt 2
        reset(geminiClient);
        when(geminiClient.isEnabled()).thenReturn(true);
        when(geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString())).thenReturn(atomicReply);
        String mixedKey = newChatKey();
        chatService.sendMessage(null, new ChatRequest("Tư vấn trà " + detailedProduct.getName() + " 0912345678 300k", mixedKey));
        verify(geminiClient, never()).generateMultiTurnContent(any(), any(), any());

        chatService.sendMessage(null, new ChatRequest("Món này bảo quản thế nào?", mixedKey));
        ArgumentCaptor<List<Map<String, String>>> hist2 = ArgumentCaptor.forClass(List.class);
        verify(geminiClient, times(1)).generateMultiTurnContent(anyString(), hist2.capture(), anyString());
        assertFalse(hist2.getValue().toString().contains("0912345678"), "Lượt mua sắm kèm SĐT phải bị loại khỏi lịch sử Gemini");
    }

    @Test
    @DisplayName("R2-4: Follow-up khi đang chờ xác minh (kể cả '912345678' và 'mình đặt sđt 0912345678 ạ') xử lý cục bộ; tên/địa chỉ được ẩn [đã ẩn] rồi vẫn gọi Gemini")
    @SuppressWarnings("unchecked")
    void pendingPhoneFollowUpsHandledLocallyAndNameAddressRedactedToGemini() {
        String chatKey = newChatKey();
        String atomicShipReply = "Chính sách giao hàng: {{SHIP}}.";
        when(geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString())).thenReturn(atomicShipReply);

        // Lượt 1: Chờ xác minh
        ChatResponse t1 = chatService.sendMessage(null, new ChatRequest("Track my order " + testOrder.getCode(), chatKey));
        assertEquals(ChatIntent.ORDER_LOOKUP, t1.intent());

        // Lượt 2: Khách gửi SĐT sai (9 chữ số) -> xử lý cục bộ ORDER_LOOKUP, trả lời rõ chưa xác minh, không gửi Gemini
        ChatResponse t2Wrong = chatService.sendMessage(null, new ChatRequest("999888777", chatKey));
        assertEquals(ChatIntent.ORDER_LOOKUP, t2Wrong.intent());
        assertTrue(t2Wrong.reply().contains("verify"), t2Wrong.reply());
        assertFalse(t2Wrong.reply().contains(testOrder.getTrackingCode()));

        // Lượt 3: Khách gửi '912345678' khớp SĐT người nhận 0912345678 (thiếu số 0 đầu) -> xử lý cục bộ & xác minh thành công
        ChatResponse t2Match = chatService.sendMessage(null, new ChatRequest("912345678", chatKey));
        assertEquals(ChatIntent.ORDER_LOOKUP, t2Match.intent());
        assertTrue(t2Match.reply().contains(testOrder.getTrackingCode()), t2Match.reply());

        // Lượt 4 (hội thoại mới): Follow-up bằng SĐT quốc tế có dấu chấm "+84.912.345.678", SĐT 9 số có dấu chấm "912.345.678" và câu có chữ "mình đặt sđt 0912345678 ạ"
        String dottedKey = newChatKey();
        chatService.sendMessage(null, new ChatRequest("Track my order " + testOrder.getCode(), dottedKey));
        ChatResponse dottedFollowUp = chatService.sendMessage(null, new ChatRequest("+84.912.345.678", dottedKey));
        assertEquals(ChatIntent.ORDER_LOOKUP, dottedFollowUp.intent());
        assertTrue(dottedFollowUp.reply().contains(testOrder.getTrackingCode()), dottedFollowUp.reply());

        String nineDottedKey = newChatKey();
        chatService.sendMessage(null, new ChatRequest("Track my order " + testOrder.getCode(), nineDottedKey));
        ChatResponse nineDottedFollowUp = chatService.sendMessage(null, new ChatRequest("912.345.678", nineDottedKey));
        assertEquals(ChatIntent.ORDER_LOOKUP, nineDottedFollowUp.intent());
        assertTrue(nineDottedFollowUp.reply().contains(testOrder.getTrackingCode()), nineDottedFollowUp.reply());

        String phraseKey = newChatKey();
        chatService.sendMessage(null, new ChatRequest("Track my order " + testOrder.getCode(), phraseKey));
        ChatResponse t3 = chatService.sendMessage(null, new ChatRequest("mình đặt sđt 0912345678 ạ", phraseKey));
        assertEquals(ChatIntent.ORDER_LOOKUP, t3.intent());
        assertTrue(t3.reply().contains(testOrder.getTrackingCode()), t3.reply());
        verify(geminiClient, never()).generateMultiTurnContent(any(), any(), any());

        // Lượt 4: Tên + địa chỉ đường phố -> KHÔNG chặn lượt, thay bằng "[đã ẩn]" rồi tiếp tục gọi Gemini
        ChatResponse t4 = chatService.sendMessage(null,
                new ChatRequest("Phí ship đến 12 Lê Lợi cho Nguyễn Văn An bao nhiêu?", chatKey));
        assertTrue(t4.reply().contains("30.000₫") && t4.reply().contains("500.000₫"), t4.reply());

        ArgumentCaptor<List<Map<String, String>>> histCaptor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<String> userCaptor = ArgumentCaptor.forClass(String.class);
        verify(geminiClient, times(1)).generateMultiTurnContent(anyString(), histCaptor.capture(), userCaptor.capture());

        assertTrue(histCaptor.getValue().isEmpty(), "Các lượt ORDER_LOOKUP 1..3 phải bị loại khỏi lịch sử Gemini");
        assertTrue(userCaptor.getValue().contains("[đã ẩn]"), userCaptor.getValue());
        assertFalse(userCaptor.getValue().contains("12 Lê Lợi") || userCaptor.getValue().contains("Nguyễn Văn An"), userCaptor.getValue());
    }

    // ---------------------------------------------------------------- Mục 3 & B2: Giao dịch, ép va chạm & tranh chấp guest key

    @Test
    @DisplayName("Mục 3: KHÔNG có giao dịch DB hoạt động trong lúc gọi Gemini và không lỗi lazy loading sau khi đóng phiên")
    void noActiveTransactionDuringGeminiCallAndNoLazyLoadingFailure() {
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());

        String chatKey = newChatKey();
        AtomicBoolean llmInvoked = new AtomicBoolean(false);
        AtomicBoolean txActiveDuringLlm = new AtomicBoolean(true);
        String atomicReply = "Mình giới thiệu {{P" + detailedProduct.getId() + "}} từ HTX.";

        when(geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString())).thenAnswer(invocation -> {
            llmInvoked.set(true);
            txActiveDuringLlm.set(TransactionSynchronizationManager.isActualTransactionActive());
            return atomicReply;
        });

        ChatResponse response = chatService.sendMessage(null,
                new ChatRequest("Tư vấn giúp mình " + detailedProduct.getName(), chatKey));

        assertTrue(llmInvoked.get());
        assertFalse(txActiveDuringLlm.get(), "KHÔNG được giữ transaction/kết nối DB trong lúc gọi Gemini");
        assertTrue(response.reply().contains(detailedProduct.getName()) && response.reply().contains("850.000₫"));
        assertFalse(response.suggestedProducts().isEmpty());

        ChatConversation savedConv = chatConversationRepository.findBasicByChatKey(chatKey).orElseThrow();
        assertEquals(2, chatMessageRepository.findByConversationIdOrderByCreatedAtAsc(savedConv.getId()).size());
    }

    @Test
    @DisplayName("Mục 3 & B7: Ép va chạm thực sự giữa 2 tin nhắn đầu tiên trên cùng chatKey mới, chứng minh barrier & retry")
    void twoConcurrentFirstMessagesForceCollisionAndRetry() throws Exception {
        String racingKey = newChatKey();
        when(geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString())).thenReturn(null);

        CountDownLatch bothSawMissing = new CountDownLatch(2);
        AtomicBoolean barrierMet = new AtomicBoolean(false);
        setSaveHooks(null, () -> {
            bothSawMissing.countDown();
            try {
                if (bothSawMissing.await(5, TimeUnit.SECONDS)) {
                    barrierMet.set(true);
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        });

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<ChatResponse> f1 = pool.submit(() -> chatService.sendMessage(null, new ChatRequest("xin chào", racingKey)));
            Future<ChatResponse> f2 = pool.submit(() -> chatService.sendMessage(null, new ChatRequest("alo shop", racingKey)));

            ChatResponse r1 = f1.get(15, TimeUnit.SECONDS);
            ChatResponse r2 = f2.get(15, TimeUnit.SECONDS);

            assertTrue(barrierMet.get(), "Hai luồng phải cùng gặp nhau tại barrier sau missing lookup");
            assertEquals(racingKey, r1.chatKey());
            assertEquals(racingKey, r2.chatKey());
            assertTrue(getSaveConflictRetryCount() >= 1, "Phải xảy ra va chạm insert và retry ít nhất 1 lần");

            ChatConversation conv = chatConversationRepository.findBasicByChatKey(racingKey).orElseThrow();
            List<ChatMessage> msgs = chatMessageRepository.findByConversationIdOrderByCreatedAtAsc(conv.getId());
            assertEquals(4, msgs.size());
            List<String> userContents = msgs.stream().filter(m -> m.getRole() == ChatRole.USER).map(ChatMessage::getContent).toList();
            assertTrue(userContents.contains("xin chào") && userContents.contains("alo shop"));
        } finally {
            setSaveHooks(null, null);
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("B2: Hai tài khoản đăng nhập A và B đua cùng lúc vào 1 guest chatKey có sẵn — chứng minh barrier và cô lập tuyệt đối")
    void twoAuthenticatedUsersRacingOnExistingGuestKeyAreIsolated() throws Exception {
        String uid = "26" + UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
        User userA = userRepository.save(User.builder()
                .fullName("Người Dùng A").email("race_a_" + uid + "@test.vn").passwordHash("x")
                .phone("0901112223").role(Role.USER).status(UserStatus.ACTIVE).build());
        User userB = userRepository.save(User.builder()
                .fullName("Người Dùng B").email("race_b_" + uid + "@test.vn").passwordHash("x")
                .phone("0904445556").role(Role.USER).status(UserStatus.ACTIVE).build());
        createdUserIds.add(userA.getId());
        createdUserIds.add(userB.getId());

        String guestKey = newChatKey();
        assertEquals(guestKey, chatService.sendMessage(null, new ChatRequest("xin chào", guestKey)).chatKey());

        CountDownLatch bothEnteringSave = new CountDownLatch(2);
        AtomicBoolean barrierMet = new AtomicBoolean(false);
        setSaveHooks(() -> {
            bothEnteringSave.countDown();
            try {
                if (bothEnteringSave.await(5, TimeUnit.SECONDS)) {
                    barrierMet.set(true);
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }, null);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<ChatResponse> fA = pool.submit(() -> chatService.sendMessage(userA.getId(), new ChatRequest("xin chào từ A", guestKey)));
            Future<ChatResponse> fB = pool.submit(() -> chatService.sendMessage(userB.getId(), new ChatRequest("xin chào từ B", guestKey)));

            ChatResponse rA = fA.get(15, TimeUnit.SECONDS);
            ChatResponse rB = fB.get(15, TimeUnit.SECONDS);
            createdChatKeys.add(rA.chatKey());
            createdChatKeys.add(rB.chatKey());

            assertTrue(barrierMet.get(), "User A và User B phải cùng gặp nhau tại barrier trước bước khóa dòng");
            assertNotEquals(rA.chatKey(), rB.chatKey());
            assertTrue(rA.chatKey().equals(guestKey) || rB.chatKey().equals(guestKey));

            ChatConversation convA = chatConversationRepository.findBasicByChatKey(rA.chatKey()).orElseThrow();
            ChatConversation convB = chatConversationRepository.findBasicByChatKey(rB.chatKey()).orElseThrow();
            assertEquals(userA.getId(), convA.getUser().getId());
            assertEquals(userB.getId(), convB.getUser().getId());

            List<String> msgsA = chatMessageRepository.findByConversationIdOrderByCreatedAtAsc(convA.getId())
                    .stream().map(ChatMessage::getContent).toList();
            List<String> msgsB = chatMessageRepository.findByConversationIdOrderByCreatedAtAsc(convB.getId())
                    .stream().map(ChatMessage::getContent).toList();
            assertTrue(msgsA.contains("xin chào từ A") && !msgsA.contains("xin chào từ B"));
            assertTrue(msgsB.contains("xin chào từ B") && !msgsB.contains("xin chào từ A"));
        } finally {
            setSaveHooks(null, null);
            pool.shutdownNow();
        }
    }

    // ---------------------------------------------------------------- R2 Mục 1 & 2: Placeholder nguyên tử + structured facts

    @Test
    @DisplayName("R2 Mục 1 & 2: ChatServiceImpl gửi structured facts (không gửi bản nháp văn xuôi), dựng placeholder nguyên tử và từ chối tiền/mã thô")
    void serviceSendsStructuredFactsRendersAtomicPlaceholdersAndRejectsRawClaims() {
        long pid = detailedProduct.getId();
        String validAtomicReply = "Gợi ý chuẩn cho bạn: {{P" + pid + "}}. Chính sách giao hàng: {{SHIP}}.";
        when(geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString())).thenReturn(validAtomicReply);

        ChatResponse accepted = chatService.sendMessage(null,
                new ChatRequest("Tư vấn giúp mình " + detailedProduct.getName(), newChatKey()));
        assertTrue(accepted.reply().contains(detailedProduct.getName()) && accepted.reply().contains("850.000₫") && accepted.reply().contains("500.000₫"), accepted.reply());
        assertFalse(accepted.reply().contains("{{"), accepted.reply());
        assertTrue(accepted.suggestedProducts().stream().anyMatch(p -> p.id().equals(pid)));

        ArgumentCaptor<String> userPromptCaptor = ArgumentCaptor.forClass(String.class);
        verify(geminiClient, times(1)).generateMultiTurnContent(anyString(), anyList(), userPromptCaptor.capture());
        assertTrue(userPromptCaptor.getValue().contains("[NGỮ CẢNH HỆ THỐNG]"), userPromptCaptor.getValue());
        assertTrue(userPromptCaptor.getValue().contains("P" + pid), userPromptCaptor.getValue());
        assertFalse(userPromptCaptor.getValue().contains("BẢN NHÁP THAM KHẢO"), "Không được gửi bản nháp văn xuôi sang Gemini");

        // Tiền thô -> từ chối
        when(geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString()))
                .thenReturn("Món {{P" + pid + "}} đang giảm còn 199.000₫!");
        ChatResponse rejectedPrice = chatService.sendMessage(null,
                new ChatRequest("Tư vấn giúp mình " + detailedProduct.getName(), newChatKey()));
        assertFalse(rejectedPrice.reply().contains("199.000₫"), rejectedPrice.reply());
        assertTrue(rejectedPrice.reply().contains("850.000₫"), rejectedPrice.reply());

        // Placeholder tách rời kiểu cũ {{P<id>.price}} -> từ chối
        when(geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString()))
                .thenReturn("Món {{P" + pid + ".name}} giá {{P" + pid + ".price}}.");
        ChatResponse rejectedSplit = chatService.sendMessage(null,
                new ChatRequest("Tư vấn giúp mình " + detailedProduct.getName(), newChatKey()));
        assertFalse(rejectedSplit.reply().contains("{{"), rejectedSplit.reply());

        // Khôi phục assertion độc lập: service fallback riêng cho mã voucher giả và riêng cho ID sản phẩm không tồn tại
        when(geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString()))
                .thenReturn("Bạn áp mã {{V:FAKE99}} khi mua {{P" + pid + "}} nhé.");
        ChatResponse rejectedFakeVoucher = chatService.sendMessage(null,
                new ChatRequest("Tư vấn giúp mình " + detailedProduct.getName(), newChatKey()));
        assertFalse(rejectedFakeVoucher.reply().contains("FAKE99"), rejectedFakeVoucher.reply());
        assertFalse(rejectedFakeVoucher.reply().contains("{{"), rejectedFakeVoucher.reply());
        assertTrue(rejectedFakeVoucher.reply().contains("850.000₫"), rejectedFakeVoucher.reply());

        when(geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString()))
                .thenReturn("Mình gợi ý sản phẩm {{P999999}} cho bạn.");
        ChatResponse rejectedUnknownProduct = chatService.sendMessage(null,
                new ChatRequest("Tư vấn giúp mình " + detailedProduct.getName(), newChatKey()));
        assertFalse(rejectedUnknownProduct.reply().contains("P999999"), rejectedUnknownProduct.reply());
        assertFalse(rejectedUnknownProduct.reply().contains("{{"), rejectedUnknownProduct.reply());
        assertTrue(rejectedUnknownProduct.reply().contains(detailedProduct.getName()), rejectedUnknownProduct.reply());
    }

    // ---------------------------------------------------------------- B6: Voucher startAt tương lai & Mục 1: null fields

    @Test
    @DisplayName("B6: Voucher có startAt trong tương lai không được trả về là đang hoạt động trong chat")
    void futureStartAtVoucherIsExcludedFromChat() {
        String code = "FUTURE26" + UUID.randomUUID().toString().substring(0, 4).toUpperCase();
        Voucher future = voucherRepository.save(Voucher.builder()
                .code(code).name("Mã tương lai chưa mở").scope(VoucherScope.PLATFORM)
                .discountType(DiscountType.FIXED).discountValue(BigDecimal.valueOf(50000))
                .minOrderValue(BigDecimal.valueOf(200000)).usageLimit(100).usedCount(0)
                .perUserLimit(1).isActive(true).createdBy(testBuyer)
                .startAt(LocalDateTime.now().plusDays(1)).endAt(LocalDateTime.now().plusDays(7)).build());
        createdVoucherIds.add(future.getId());

        when(geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString())).thenReturn(null);
        ChatResponse res = chatService.sendMessage(null,
                new ChatRequest("Trên sàn đang có mã giảm giá nào không?", newChatKey()));
        assertFalse(res.reply().contains(code), res.reply());
    }

    @Test
    @DisplayName("Mục 1: Sản phẩm có các trường null trong DB hiển thị 'chưa có thông tin' trong cả systemPrompt và câu trả lời fallback")
    void nullProductFieldsInDbProduceMissingInfoInSystemPromptAndFallback() {
        String uid = "26A" + UUID.randomUUID().toString().replace("-", "").substring(0, 5).toUpperCase();
        Province province = provinceRepository.findAll().get(0);
        Category category = categoryRepository.findAll().get(0);
        Product sparseProduct = productRepository.save(Product.builder()
                .shop(testShop).category(category).province(province)
                .name("Mật Ong NullField " + uid).slug("mat-ong-null-" + uid.toLowerCase())
                .price(BigDecimal.valueOf(240000)).stock(15).soldCount(0)
                .avgRating(BigDecimal.ZERO).reviewCount(0).unit("Chai")
                .weightGram(null).originDetail(null).shelfLife(null)
                .storageInstructions(null).ocopRating(null).status(ProductStatus.ACTIVE)
                .shortDescription(null).description(null)
                .searchText(VietnameseTextUtils.normalizeSearchText("Mật Ong NullField " + uid)).build());
        createdProductIds.add(sparseProduct.getId());

        when(geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString())).thenReturn(null);
        ChatResponse res = chatService.sendMessage(null,
                new ChatRequest(sparseProduct.getName() + " bảo quản thế nào và hạn sử dụng bao lâu?", newChatKey()));

        ArgumentCaptor<String> sysCaptor = ArgumentCaptor.forClass(String.class);
        verify(geminiClient, times(1)).generateMultiTurnContent(sysCaptor.capture(), anyList(), anyString());

        String productLine = Arrays.stream(sysCaptor.getValue().split("\\r?\\n"))
                .filter(l -> l.contains(sparseProduct.getName())).findFirst().orElseThrow();
        assertTrue(productLine.contains("Trọng lượng: chưa có thông tin") && productLine.contains("OCOP: chưa có thông tin")
                && productLine.contains("Hạn sử dụng: chưa có thông tin") && productLine.contains("Cách bảo quản: chưa có thông tin"), productLine);
        assertFalse(productLine.contains("500g") || productLine.contains("4 sao") || productLine.contains("12 tháng"), productLine);
        assertTrue(res.reply().contains("chưa có thông tin"), res.reply());
        assertFalse(res.reply().contains("500g") || res.reply().contains("4 sao") || res.reply().contains("12 tháng"), res.reply());
    }
}
