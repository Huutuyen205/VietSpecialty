package com.vietspecialty.chat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.vietspecialty.config.AppProperties;
import com.vietspecialty.domain.entity.*;
import com.vietspecialty.domain.enums.*;
import com.vietspecialty.dto.request.ChatRequest;
import com.vietspecialty.service.ai.*;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Bộ test hồi quy các phát hiện từ review vòng 1 & vòng 2 (Codex + Claude).
 */
class ReviewRound1ReproductionTest {

    private final AppProperties props = new AppProperties();
    private final VietSpecialtyRagEngine ragEngine = new VietSpecialtyRagEngine(props);
    private final ChatCommerceTools commerceTools = new ChatCommerceTools(props);
    private final ChatPrivacyDetector privacyDetector = new ChatPrivacyDetector();
    private final ChatGuardrails guardrails = new ChatGuardrails(ragEngine, commerceTools, privacyDetector);

    // ---------------------------------------------------------------- B1 / R2-4: Privacy detector

    @ParameterizedTest(name = "B1 nhận diện SĐT mọi định dạng kể cả dính chữ/ngoặc vuông/số lượng cạnh bên: \"{0}\"")
    @ValueSource(strings = {
            "0912 - 345 - 678",
            "0912  345  678",
            "(0912) 345 678",
            "0912/345/678",
            "0912,345,678",
            "0912_345_678",
            "0912\u00A0345\u00A0678",
            "0912\u2013345\u2013678",
            "zalo 912345678",
            "+84 (0) 912 345 678",
            "０９１２３４５６７８",
            "Tư vấn trà 0912345678 300k",
            "Tư vấn trà 0912345678, 20 hộp",
            "Tư vấn trà 0912 [345] 678",
            "912345678",
            "0912345678nhé",
            "sđt mình là 912345678",
            "0084912345678",
            "0912·345·678",
            "0912|345|678"
    })
    void privacyDetectorCatchesAllPhoneFormats(String input) {
        assertTrue(privacyDetector.containsPhoneLikeRun(input), "Phải bắt được chuỗi số nhạy cảm trong: " + input);
        assertTrue(privacyDetector.containsSensitiveDigitsOrCodes(input), input);
    }

    @ParameterizedTest(name = "B1 nhận diện mã đơn tách tiền tố, tách hậu tố, mã trần yyMMdd+6 và vận đơn: \"{0}\"")
    @ValueSource(strings = {
            "Tư vấn trà cho mã VS 261110X9Y8Z7",
            "Tư vấn trà VS 26 1110 X9Y8Z7",
            "VS 261225ABCDEF",
            "VS_261225ABCDEF",
            "VS.261225.ABCDEF",
            "đơn 261225ABCDEF của mình",
            "261225 ABCDEF",
            "Where is order VS 261225ABCDEF?",
            "GHN123456789 tới đâu rồi",
            "VTP-99887766 đang ở đâu"
    })
    void privacyDetectorCatchesSplitBareAndCarrierCodes(String input) {
        assertTrue(privacyDetector.containsOrderOrTrackingCode(input), "Phải bắt được mã đơn/vận đơn: " + input);
        assertTrue(privacyDetector.containsSensitiveDigitsOrCodes(input), input);
    }

    @Test
    @DisplayName("R2-4: 'What is the best 500g tea?' không phải mã vận đơn; ngân sách/số lượng/tỉnh/gia đình giữ nguyên vẹn")
    void ordinaryShoppingAndDeliveryQuestionsAreNotFlaggedOrRedacted() {
        assertFalse(privacyDetector.containsOrderOrTrackingCode("What is the best 500g tea?"));
        assertFalse(privacyDetector.containsSensitiveDigitsOrCodes("What is the best 500g tea?"));

        Set<String> provinces = Set.of("can tho", "hai phong", "quang ninh", "ho chi minh");
        Set<String> catalog = Set.of("keo", "dua", "banh", "pia", "me", "xung", "tom", "chua", "tra");
        for (String msg : List.of(
                "ship cho Cần Thơ bao lâu",
                "gửi cho Hải Phòng mấy ngày",
                "ship cho Quảng Ninh",
                "Ship to Ho Chi Minh City?",
                "Can you ship to New York?",
                "Quà từ 300.000 - 500.000",
                "quà từ 1.000.000 - 2.000.000 cho sếp",
                "Quà tầm 200.000-300.000 thôi",
                "Tư vấn trà từ 150k đến 300k cho mẹ",
                "Gợi ý từ 100k tới 200k nhé",
                "Quà cho Mẹ Chồng dưới 500k",
                "Quà biếu cho Bà Ngoại",
                "Gift for My Boss",
                "gift for Vietnamese New Year",
                "2 Kẹo Dừa, 1 Bánh Pía, 3 trà",
                "Mua 2 Mè Xửng, 1 Tôm Chua",
                "giao tới 63 tỉnh thành không",
                "tới 20 người ăn thì mua gì",
                "gợi ý từ 3 đến 5 đặc sản"
        )) {
            assertFalse(privacyDetector.containsSensitiveDigitsOrCodes(msg), "Không được coi là số/mã nhạy cảm: " + msg);
            assertEquals(msg, privacyDetector.redactNamesAndAddresses(msg, provinces, catalog),
                    "Tin mua sắm/giao hàng thường phải giữ nguyên văn: " + msg);
        }
    }

    // ---------------------------------------------------------------- B5: Exact whole-candidate phone verification

    @Test
    @DisplayName("B5: Xác minh SĐT so khớp nguyên vẹn: từ chối số dài, chấp nhận +84 sau mã đơn và tách số lượng đứng sau")
    void phoneVerificationRequiresWholeCandidateEqualityAndSeparatesTrailingQuantity() {
        assertFalse(privacyDetector.matchesReceiverPhone("VS261110X9Y8Z7 09123456789", "0912345678"));
        assertTrue(privacyDetector.matchesReceiverPhone("VS261110X9Y8Z7 +84 912 345 678", "0912345678"));
        assertTrue(privacyDetector.matchesReceiverPhone("VS261110X9Y8Z7 (0912) 345 678", "0912345678"));
        assertTrue(privacyDetector.matchesReceiverPhone("+84 (0) 912 345 678", "0912345678"));
        assertTrue(privacyDetector.matchesReceiverPhone("0912345678, 2 hộp", "0912345678"),
                "Số lượng '2 hộp' đứng sau không được ghép vào SĐT");
    }

    // ---------------------------------------------------------------- B3 / M7: Stalled response body + cancellation proof

    @Test
    @DisplayName("B3/M7: Giới hạn tổng thời gian hủy hẳn request đang treo body sau header và đóng kết nối ổn định kể cả khi máy tải cao")
    void totalTimeoutCancelsStalledResponseBodyAndDisconnectsStream() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        java.util.concurrent.atomic.AtomicBoolean stallMode = new java.util.concurrent.atomic.AtomicBoolean(false);
        CountDownLatch headersFlushed = new CountDownLatch(1);
        CountDownLatch clientDisconnected = new CountDownLatch(1);
        server.createContext("/", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            if (!stallMode.get()) {
                byte[] warm = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"warm\"}]}}]}"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, warm.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(warm);
                }
                return;
            }
            exchange.sendResponseHeaders(200, 20000);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write('{');
                os.flush();
                headersFlushed.countDown();
                // Treo body tới ~14 giây nếu không bị hủy; ghi từng byte để bắt chính xác thời điểm socket bị đóng
                for (int i = 0; i < 140; i++) {
                    Thread.sleep(100);
                    os.write(' ');
                    os.flush();
                }
            } catch (IOException ioe) {
                clientDisconnected.countDown();
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try {
            AppProperties p = new AppProperties();
            p.getAi().getGemini().setApiKey("AIzaSyDummyKey12345678901234567890");
            p.getAi().getGemini().setModel("stalled-body-model");
            GeminiClient client = new GeminiClient(p, new ObjectMapper());

            var setBaseUrl = GeminiClient.class.getDeclaredMethod("setApiBaseUrlForTesting", String.class);
            setBaseUrl.setAccessible(true);
            setBaseUrl.invoke(client, "http://127.0.0.1:" + server.getAddress().getPort());

            var setTotalTimeout = GeminiClient.class.getDeclaredMethod("setTotalTimeoutOverrideForTesting", Duration.class);
            setTotalTimeout.setAccessible(true);

            // Làm nóng HttpClient, ObjectMapper và HttpServer trước để loại bỏ độ trễ khởi tạo khi chạy song song nhiều shard
            setTotalTimeout.invoke(client, Duration.ofSeconds(10));
            assertEquals("warm", client.generateMultiTurnContent("sys", List.of(), "warmup"));

            stallMode.set(true);
            setTotalTimeout.invoke(client, Duration.ofMillis(2200));

            long startMs = System.currentTimeMillis();
            String result = client.generateMultiTurnContent("sys", List.of(), "hello");
            long elapsedMs = System.currentTimeMillis() - startMs;

            assertNull(result);
            assertTrue(headersFlushed.await(3, TimeUnit.SECONDS), "Server phải đã gửi header trước khi treo body");
            assertTrue(clientDisconnected.await(4, TimeUnit.SECONDS), "future.cancel(true) phải đóng luồng kết nối bị treo");
            assertTrue(elapsedMs < 6000,
                    "Tổng thời gian phải bị chặn rõ ràng dưới mức treo 14000ms của server (ngân sách 2200ms), nhưng mất " + elapsedMs + "ms");
        } finally {
            server.stop(0);
        }
    }

    // ---------------------------------------------------------------- B4 / M6 & Minor 9: English policy & heuristics

    @ParameterizedTest(name = "B4/M6 câu hỏi chính sách tiếng Anh không bị nhầm tra đơn: \"{0}\"")
    @ValueSource(strings = {
            "What is the shipping fee when ordering tea?",
            "How long is delivery after ordering?",
            "I ordered tea, what is the refund policy?",
            "What is the shipping fee for my order?",
            "What payment methods can I use for my order?",
            "Do you have a voucher for my order?",
            "Can I get a refund for my order?",
            "How can I return my order if it is damaged?",
            "Can I change the address of my order?"
    })
    void englishPolicyQuestionsWithOrderWordsReturnPolicyNotOrderLookup(String msg) {
        Voucher v = Voucher.builder()
                .id(1L).code("SAVE10").name("Save 10%").scope(VoucherScope.PLATFORM)
                .discountType(DiscountType.PERCENT).discountValue(BigDecimal.TEN)
                .minOrderValue(BigDecimal.valueOf(200000)).isActive(true).build();

        var guardRes = guardrails.evaluate(msg, List.of(), List.of(v));
        assertTrue(guardRes.isPresent(), "Câu hỏi chính sách tiếng Anh phải được englishAnswer xử lý: " + msg);
        assertEquals(ChatIntent.POLICY, guardRes.get().intent(), msg);
        assertTrue(guardRes.get().english(), msg);
    }

    // ---------------------------------------------------------------- B6 & R2 Section 5: Grounded answers accuracy

    @Test
    @DisplayName("B6 & R2-5: Không gán nhãn OCOP hàng loạt ở mọi nhánh (quà biếu, sức khỏe, Shopee out-of-scope, hàng không bán, hàng tươi)")
    void noBlanketOcopClaimAcrossAllBranches() {
        Product nullOcop = Product.builder()
                .id(1L).name("Trà Cổ Thụ Chưa OCOP").price(BigDecimal.valueOf(300000))
                .unit("Hộp").ocopRating(null).shortDescription("Trà rừng tự nhiên").build();

        String giftReply = ragEngine.synthesizeContextualProductAdvice(
                "Gợi ý quà biếu sếp", List.of(nullOcop),
                new VietSpecialtyRagEngine.BudgetFilter(null, null), List.of());
        assertFalse(giftReply.contains("OCOP 4-5 sao"), giftReply);

        String oosShopee = ragEngine.buildOutOfScopeResponse(
                "Shopee", List.of(VietSpecialtyRagEngine.OutOfScopeCategory.COMPETITOR_PLATFORM),
                List.of(nullOcop), List.of(), new ArrayList<>());
        assertFalse(oosShopee.contains("OCOP 3-5 sao") || oosShopee.contains("nông sản OCOP"), oosShopee);

        String unavailable = ragEngine.synthesizeUnavailableSpecialtyResponse(
                "Phở bò tươi", "có phở bò không", List.of(nullOcop), new ArrayList<>());
        assertFalse(unavailable.contains("đạt chuẩn OCOP"), unavailable);

        var unsold = guardrails.evaluate("bán iPhone không?", List.of(nullOcop), List.of());
        assertTrue(unsold.isPresent());
        assertFalse(unsold.get().reply().contains("đạt chuẩn OCOP"), unsold.get().reply());

        var fresh = guardrails.evaluate("có sầu riêng tươi không?", List.of(nullOcop), List.of());
        assertTrue(fresh.isPresent());
        assertFalse(fresh.get().reply().contains("đạt chuẩn OCOP"), fresh.get().reply());
    }

    @Test
    @DisplayName("B6: Thịt trâu không dính mẹo trà; không bịa Nam Ô/bạc hà; VNPay chưa thanh toán không ghi COD; Membership không gắn mác ship")
    void groundedRepliesAreFactualAcrossStoragePairingPaymentAndVouchers() {
        Product trau = Product.builder()
                .id(1L).name("Thịt Trâu Gác Bếp Tây Bắc").price(BigDecimal.valueOf(420000))
                .unit("Gói").storageInstructions("Bảo quản ngăn đông tủ lạnh -18°C").shelfLife("6 tháng").build();
        String storageReply = ragEngine.synthesizeProductAttributeDeepDive("Thịt trâu gác bếp bảo quản thế nào?", List.of(trau), List.of());
        assertTrue(storageReply.contains("ngăn đông"), storageReply);
        assertFalse(storageReply.toLowerCase().contains("túi trà"), storageReply);

        Product phuQuoc = Product.builder().id(2L).name("Nước Mắm Phú Quốc 40 Độ Đạm").price(BigDecimal.valueOf(180000)).unit("Chai").build();
        String vegReply = ragEngine.synthesizeContextualProductAdvice("ăn gì chấm rau muống luộc", List.of(phuQuoc),
                new VietSpecialtyRagEngine.BudgetFilter(null, null), List.of());
        assertFalse(vegReply.contains("Nam Ô") || vegReply.contains("12 tháng"), vegReply);

        Product dakLak = Product.builder().id(3L).name("Mật Ong Hoa Cà Phê Đắk Lắk").price(BigDecimal.valueOf(220000)).unit("Chai").build();
        String healthReply = ragEngine.synthesizeContextualProductAdvice("món gì tốt cho sức khỏe", List.of(dakLak),
                new VietSpecialtyRagEngine.BudgetFilter(null, null), List.of());
        assertFalse(healthReply.toLowerCase().contains("bạc hà") || healthReply.contains("quy trình OCOP"), healthReply);

        Shop shop = Shop.builder().id(1L).name("HTX Trà").build();
        User buyer = User.builder().id(9L).fullName("Khách A").role(Role.USER).build();
        Order unpaidVnpay = Order.builder()
                .id(1L).code("VS261225VNPAY1").user(buyer).shop(shop)
                .receiverName("Khách A").receiverPhone("0912345678").shippingAddress("123 Hà Nội")
                .totalAmount(BigDecimal.valueOf(300000)).paymentMethod(PaymentMethod.VNPAY)
                .paymentStatus(OrderPaymentStatus.UNPAID).status(OrderStatus.PENDING_PAYMENT).build();
        assertFalse(ragEngine.buildPrivacyAwareOrderResponse(unpaidVnpay, buyer, List.of(), false).contains("COD"));
        assertFalse(ragEngine.buildPrivacyAwareOrderResponse(unpaidVnpay, buyer, List.of(), true).contains("COD"));

        // Codex R2-5: Voucher "MEMBERSHIP10" / "Membership" KHÔNG được gắn mác ưu đãi phí ship
        Voucher membership = Voucher.builder().id(22L).code("MEMBERSHIP10").name("Ưu đãi Membership 10%")
                .scope(VoucherScope.PLATFORM).discountType(DiscountType.PERCENT)
                .discountValue(BigDecimal.TEN).minOrderValue(BigDecimal.valueOf(300000)).isActive(true).build();
        String policy = ragEngine.synthesizeDynamicPolicyResponse("Phí ship bao nhiêu?", List.of(), List.of(membership));
        assertFalse(policy.contains("Ưu đãi phí ship hiện có"), policy);
    }

    // ---------------------------------------------------------------- B7 & Minor 9: Validation, English heuristics, parser logs

    @Test
    @DisplayName("B7 & Minor 9: chatKey <= 36; 'minh can check gia tra' & 'shop oi check giup voucher' là tiếng Việt; 'store the tea' tìm đúng trà")
    void validationEnglishHeuristicsAndTeaLookup() {
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        assertFalse(validator.validate(new ChatRequest("xin chào", "k".repeat(37))).isEmpty());

        assertFalse(guardrails.wantsEnglish("minh can check gia tra"));
        assertFalse(guardrails.wantsEnglish("shop oi check giup voucher"));

        Product yenSao = Product.builder().id(1L).name("Yến Sào Khánh Hòa").price(BigDecimal.valueOf(900000)).unit("Hộp").build();
        Product tea = Product.builder().id(2L).name("Trà Đinh Tân Cương").price(BigDecimal.valueOf(300000)).unit("Hộp").build();

        String storeGift = guardrails.englishFallback(ChatIntent.PRODUCT_ADVICE, "Recommend a gift from your store", "vi", List.of(tea));
        assertTrue(storeGift.startsWith("Sure!"), storeGift);

        List<Product> teaHits = ragEngine.findExplicitlyMentionedProducts("How should I store the tea?", List.of(yenSao, tea));
        assertEquals(List.of(tea), teaHits, "'How should I store the tea?' phải khớp đúng sản phẩm trà");
    }

    @Test
    @DisplayName("B7: Lỗi parse JSON từ Gemini không ghi lại token thô từ đầu ra mô hình vào log")
    void malformedJsonParserLogDoesNotEchoRawModelTokens() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(GeminiClient.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            GeminiClient client = new GeminiClient(new AppProperties(), new ObjectMapper());
            var extract = GeminiClient.class.getDeclaredMethod("extractResponseText", String.class);
            extract.setAccessible(true);
            assertNull(extract.invoke(client, "NguyenVanAnSecretToken"));
            assertFalse(appender.list.stream().anyMatch(ev -> ev.getFormattedMessage().contains("NguyenVanAnSecretToken")));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
