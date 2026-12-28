package com.vietspecialty.chat;

import com.vietspecialty.config.AppProperties;
import com.vietspecialty.domain.entity.Product;
import com.vietspecialty.domain.entity.Province;
import com.vietspecialty.domain.entity.Shop;
import com.vietspecialty.domain.entity.Voucher;
import com.vietspecialty.domain.enums.ChatIntent;
import com.vietspecialty.domain.enums.DiscountType;
import com.vietspecialty.domain.enums.VoucherScope;
import com.vietspecialty.service.ai.ChatCommerceTools;
import com.vietspecialty.service.ai.ChatGuardrails;
import com.vietspecialty.service.ai.ChatResponseVerifier;
import com.vietspecialty.service.ai.VietSpecialtyRagEngine;
import com.vietspecialty.service.impl.VoucherServiceImpl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ChatTrustworthinessUnitTest {

    private AppProperties customShippingProps() {
        AppProperties props = new AppProperties();
        props.getShipping().setStandardFee(new BigDecimal("45000"));
        props.getShipping().setExpressFee(new BigDecimal("75000"));
        props.getShipping().setFreeStandardThreshold(new BigDecimal("700000"));
        return props;
    }

    private Product productWithNullFields(Long id, String name, long price) {
        return Product.builder()
                .id(id).name(name).price(BigDecimal.valueOf(price)).unit("Hộp")
                .weightGram(null).ocopRating(null).shelfLife(null).storageInstructions(null)
                .originDetail(null).province(null).shop(null).stock(null)
                .shortDescription(null).description(null).build();
    }

    private Product productWithDetails(Long id, String name, long price, Long shopId, String provinceName, String shopName) {
        Province province = Province.builder().id(1).name(provinceName).slug("prov").build();
        Shop shop = Shop.builder().id(shopId).name(shopName).slug("shop-" + shopId).build();
        return Product.builder()
                .id(id).name(name).price(BigDecimal.valueOf(price)).unit("Hộp")
                .weightGram(250).ocopRating(5).shelfLife("6 tháng")
                .storageInstructions("Để ngăn mát tủ lạnh").originDetail("Xã Tân Cương")
                .province(province).shop(shop).stock(20).shortDescription("Đặc sản truyền thống").build();
    }

    private Voucher voucher(Long id, String code, VoucherScope scope, Long shopId, DiscountType type, long value, long minOrder, Long maxDiscount) {
        Shop shop = scope == VoucherScope.SHOP ? Shop.builder().id(shopId).name("HTX " + shopId).build() : null;
        return Voucher.builder()
                .id(id).code(code).name("Ưu đãi " + code).scope(scope).shop(shop)
                .discountType(type).discountValue(BigDecimal.valueOf(value))
                .minOrderValue(BigDecimal.valueOf(minOrder))
                .maxDiscount(maxDiscount != null ? BigDecimal.valueOf(maxDiscount) : null)
                .isActive(true).build();
    }

    // ---------------------------------------------------------------- Mục 1: Không bịa thông tin & không hardcode ship/voucher

    @Test
    @DisplayName("Mục 1: formatProductFullGroundTruth ghi rõ 'chưa có thông tin' khi trường sản phẩm null và gắn placeholder {{P<id>}}")
    void nullProductFieldsSayMissingInfoInGroundTruth() {
        VietSpecialtyRagEngine engine = new VietSpecialtyRagEngine(new AppProperties());
        Product p = productWithNullFields(12L, "Mật Ong Rừng Test Null", 320000);

        String gt = engine.formatProductFullGroundTruth(p);

        assertTrue(gt.contains("ID: P12 (dùng {{P12}})"), gt);
        assertTrue(gt.contains("Trọng lượng: chưa có thông tin"), gt);
        assertTrue(gt.contains("OCOP: chưa có thông tin"), gt);
        assertTrue(gt.contains("Xuất xứ: chưa có thông tin"), gt);
        assertTrue(gt.contains("Hạn sử dụng: chưa có thông tin"), gt);
        assertTrue(gt.contains("Cách bảo quản: chưa có thông tin"), gt);
        assertFalse(gt.contains("500g"), gt);
        assertFalse(gt.contains("4 sao"), gt);
        assertFalse(gt.contains("12 tháng"), gt);
        assertFalse(gt.contains("Bảo quản nơi khô ráo"), gt);
        assertFalse(gt.contains("Làng nghề"), gt);
        assertFalse(gt.contains("Việt Nam"), gt);
        assertFalse(gt.contains("HTX Đặc sản"), gt);
    }

    @Test
    @DisplayName("Mục 1: Các nhánh fallback theo từ khóa không bịa giá trị mặc định khi trường sản phẩm null")
    void nullProductFieldsSayMissingInfoInKeywordFallbacks() {
        VietSpecialtyRagEngine engine = new VietSpecialtyRagEngine(new AppProperties());
        Product p1 = productWithNullFields(1L, "Trà Shan Tuyết Test Null", 320000);
        Product p2 = productWithNullFields(2L, "Mật Ong Hoa Rừng Test Null", 210000);

        String deepDive = engine.synthesizeProductAttributeDeepDive(
                "Món này bảo quản thế nào, hạn sử dụng, trọng lượng, xuất xứ ra sao?", List.of(p1), List.of());
        String advice = engine.synthesizeContextualProductAdvice(
                "Tư vấn giúp mình trà", List.of(p1), new VietSpecialtyRagEngine.BudgetFilter(null, null), List.of());
        String comparison = engine.synthesizeProductComparison(List.of(p1, p2));

        for (String reply : List.of(deepDive, advice, comparison)) {
            assertTrue(reply.contains("chưa có thông tin"), reply);
            assertFalse(reply.contains("500g"), reply);
            assertFalse(reply.contains("4 sao"), reply);
            assertFalse(reply.contains("5⭐"), reply);
            assertFalse(reply.contains("12 tháng"), reply);
            assertFalse(reply.contains("Bảo quản nơi khô ráo"), reply);
            assertFalse(reply.contains("Làng nghề"), reply);
        }
    }

    @Test
    @DisplayName("Mục 1: Câu trả lời tiếng Anh fallback báo 'no information available' khi thuộc tính sản phẩm null")
    void englishFallbackSaysNoInformationAvailableForNullFields() {
        AppProperties props = new AppProperties();
        VietSpecialtyRagEngine engine = new VietSpecialtyRagEngine(props);
        ChatGuardrails guardrails = new ChatGuardrails(engine, new ChatCommerceTools(props));
        Product p = productWithNullFields(1L, "Shan Tuyet Tea Null", 320000);

        String en = guardrails.englishFallback(
                ChatIntent.PRODUCT_ADVICE,
                "What is the weight, shelf life, storage, origin and OCOP rating of this tea?",
                "fallback vi",
                List.of(p)
        );

        assertTrue(en.contains("no information available"), en);
        assertFalse(en.contains("500g"), en);
        assertFalse(en.contains("4 stars"), en);
        assertFalse(en.contains("12 months"), en);
    }

    @Test
    @DisplayName("Mục 1: System prompt, policy, voucher, tính phí dùng đúng AppProperties và voucher DB (không hardcode)")
    void shippingAndVouchersComeFromConfigAndDatabase() {
        AppProperties props = customShippingProps();
        VietSpecialtyRagEngine engine = new VietSpecialtyRagEngine(props);
        Product p = productWithNullFields(1L, "Trà Xanh Custom", 200000);
        List<Voucher> vouchers = List.of(
                voucher(1L, "SHOPCUSTOM15", VoucherScope.SHOP, 10L, DiscountType.FIXED, 15000, 160000, null),
                voucher(2L, "PLATCUSTOM40", VoucherScope.PLATFORM, null, DiscountType.FIXED, 40000, 320000, null)
        );

        String sysPrompt = engine.buildGroundedSystemPrompt(List.of(), List.of(p), vouchers);
        assertTrue(sysPrompt.contains("45.000₫") && sysPrompt.contains("75.000₫") && sysPrompt.contains("700.000₫"), sysPrompt);
        assertTrue(sysPrompt.contains("{{SHIP}}") && sysPrompt.contains("{{V:PLATCUSTOM40}}"), sysPrompt);
        assertTrue(sysPrompt.contains("chưa có thông tin") && sysPrompt.contains("no information available"), sysPrompt);
        assertFalse(sysPrompt.contains("30.000₫") || sysPrompt.contains("50.000₫") || sysPrompt.contains("500.000₫"), sysPrompt);

        String voucherReply = engine.synthesizeActiveVouchersResponse(
                "Có voucher nào không?", vouchers, List.of(), List.of(p), new ArrayList<>());
        assertTrue(voucherReply.contains("SHOPCUSTOM15") && voucherReply.contains("PLATCUSTOM40"), voucherReply);
        assertTrue(voucherReply.contains("700.000₫") && voucherReply.contains("45.000₫"), voucherReply);
        assertFalse(voucherReply.contains("TANCUONG10") || voucherReply.contains("VIETSPECIALTY") || voucherReply.contains("FREESHIP30"), voucherReply);
        assertFalse(voucherReply.contains("500.000₫") || voucherReply.contains("30.000₫"), voucherReply);

        String policyReply = engine.synthesizeDynamicPolicyResponse("Đơn 350k phí ship bao nhiêu?", List.of(), vouchers);
        assertTrue(policyReply.contains("45.000₫") && policyReply.contains("75.000₫") && policyReply.contains("700.000₫"), policyReply);
        assertFalse(policyReply.contains("30.000₫") || policyReply.contains("50.000₫") || policyReply.contains("500.000₫"), policyReply);

        String calcReply = engine.synthesizeQuantityAndShippingCalculation("Nếu lấy 2 hộp này tổng bao nhiêu?", p, vouchers);
        assertTrue(calcReply.contains("700.000₫") && calcReply.contains("45.000₫"), calcReply);
        assertFalse(calcReply.contains("500.000₫") || calcReply.contains("30.000₫"), calcReply);

        String oosReply = engine.buildOutOfScopeResponse(
                "Viết code Python", List.of(VietSpecialtyRagEngine.OutOfScopeCategory.CODING_TECH),
                List.of(p), vouchers, new ArrayList<>());
        assertTrue(oosReply.contains("700.000₫"), oosReply);
        assertFalse(oosReply.contains("500.000₫"), oosReply);
    }

    // ---------------------------------------------------------------- R2 Mục 1 & 2: Atomic placeholders + shared checkout discount + history sanitization

    @Test
    @DisplayName("R2 Mục 1: Dựng placeholder nguyên tử (có khoảng trắng bên trong), tính ship từng shop và thu thập Product cards")
    void verifierRendersAtomicPlaceholdersWithPerShopShippingAndSpaces() {
        AppProperties props = new AppProperties();
        ChatResponseVerifier verifier = new ChatResponseVerifier(new ChatCommerceTools(props));
        Product teaShopA = productWithDetails(12L, "Trà Sen", 150000, 10L, "Hà Nội", "HTX Shop A");
        Product candyShopB = productWithDetails(15L, "Kẹo Dừa Bến Tre", 85000, 20L, "Bến Tre", "HTX Shop B");
        List<Product> products = List.of(teaShopA, candyShopB);
        List<Voucher> vouchers = List.of(
                voucher(1L, "SAVE10", VoucherScope.PLATFORM, null, DiscountType.PERCENT, 10, 300000, 100000L)
        );
        var shipping = new VietSpecialtyRagEngine.ShippingPolicy(
                BigDecimal.valueOf(30000), BigDecimal.valueOf(50000), BigDecimal.valueOf(500000));

        // 2 hộp Trà Sen (300k, shop A -> ship 30k) + 1 hộp Kẹo Dừa (85k, shop B -> ship 30k) = goods 385k, ship 60k, SAVE10 38.5k, total 406.5k
        String templateReply = """
                Với mức giá dưới 400k, bạn có thể chọn {{ P12 }} hoặc {{P15}}.
                Chi tiết đơn: {{ TOTAL: P12x2 + P15x1 | V: SAVE10 }}.
                Trạng thái freeship cho 2 hộp trà: {{ FREESHIP_GAP: P12x2 }}.
                Ưu đãi hiện có: {{ V: SAVE10 }}. Chính sách vận chuyển: {{ SHIP }}.
                """;

        var res = verifier.verifyAndRender(templateReply, "Gợi ý quà dưới 400k", List.of(), products, vouchers, shipping, false);
        assertTrue(res.valid(), "Placeholder nguyên tử hợp lệ bị từ chối: " + res.reason());

        String out = res.renderedReply();
        assertFalse(out.contains("{{"), out);
        assertTrue(out.contains("**Trà Sen** (150.000₫ / Hộp)"), out);
        assertTrue(out.contains("**Kẹo Dừa Bến Tre** (85.000₫ / Hộp)"), out);
        assertTrue(out.contains("tiền hàng 385.000₫"), out);
        assertTrue(out.contains("phí ship tiêu chuẩn 60.000₫ (2 gian hàng)"), out);
        assertTrue(out.contains("giảm mã `SAVE10` 38.500₫"), out);
        assertTrue(out.contains("tổng cộng **406.500₫**"), out);
        assertTrue(out.contains("còn thiếu 200.000₫ để đạt ngưỡng miễn phí vận chuyển tiêu chuẩn 500.000₫"), out);
        assertTrue(out.contains("phí ship tiêu chuẩn 30.000₫/kiện, giao hỏa tốc 50.000₫/kiện"), out);
        assertEquals(List.of(teaShopA, candyShopB), res.referencedProducts());
    }

    @Test
    @DisplayName("R2 Mục 1: Giảm giá dùng chung công thức checkout (chặn không vượt tiền hàng, không trừ vào phí ship, làm tròn HALF_UP)")
    void voucherDiscountMatchesCheckoutCapAndHalfUpRoundingInBothVerifierAndKeywordCalc() {
        AppProperties props = new AppProperties();
        VietSpecialtyRagEngine ragEngine = new VietSpecialtyRagEngine(props);
        ChatResponseVerifier verifier = new ChatResponseVerifier(new ChatCommerceTools(props));

        // BIG200 giảm 200k trên hàng 150k + ship 30k -> giảm tối đa 150k (tiền hàng = 0), tổng cần thanh toán = 30.000₫ (phí ship)
        Product tea = productWithDetails(1L, "Trà Sen", 150000, 10L, "Hà Nội", "HTX Trà");
        Voucher big200 = voucher(1L, "BIG200", VoucherScope.PLATFORM, null, DiscountType.FIXED, 200000, 0, null);
        var shipping = new VietSpecialtyRagEngine.ShippingPolicy(
                BigDecimal.valueOf(30000), BigDecimal.valueOf(50000), BigDecimal.valueOf(500000));

        assertEquals(BigDecimal.valueOf(150000), VoucherServiceImpl.computeDiscount(big200, BigDecimal.valueOf(150000)));

        var verRes = verifier.verifyAndRender("Chi tiết: {{TOTAL:P1|V:BIG200}}", "tính 1 hộp", List.of(), List.of(tea), List.of(big200), shipping, false);
        assertTrue(verRes.valid(), verRes.reason());
        assertTrue(verRes.renderedReply().contains("giảm mã `BIG200` 150.000₫"), verRes.renderedReply());
        assertTrue(verRes.renderedReply().contains("tổng cộng **30.000₫**"), verRes.renderedReply());

        String keywordCalc = ragEngine.synthesizeQuantityAndShippingCalculation("Nếu lấy 1 hộp áp mã BIG200 tổng bao nhiêu?", tea, List.of(big200));
        assertTrue(keywordCalc.contains("giảm ngay **150.000₫**"), keywordCalc);
        assertTrue(keywordCalc.contains("Tổng thanh toán thực tế sau khi áp mã `BIG200`: 30.000₫"), keywordCalc);
        assertFalse(keywordCalc.contains("giảm ngay **200.000₫**"), keywordCalc);

        // Kiểm tra làm tròn HALF_UP (15% trên 333đ = 49.95 -> 50đ, khác FLOOR = 49đ) trên cả helper, verifier và keyword calc
        Product tiny = productWithDetails(2L, "Mẫu Thử Trà", 333, 10L, "Hà Nội", "HTX Trà");
        Voucher pct15 = voucher(2L, "PCT15", VoucherScope.PLATFORM, null, DiscountType.PERCENT, 15, 0, null);
        assertEquals(BigDecimal.valueOf(50), VoucherServiceImpl.computeDiscount(pct15, BigDecimal.valueOf(333)));

        var halfUpVer = verifier.verifyAndRender("Chi tiết: {{TOTAL:P2|V:PCT15}}", "tính 1 hộp", List.of(), List.of(tiny), List.of(pct15), shipping, false);
        assertTrue(halfUpVer.valid(), halfUpVer.reason());
        assertTrue(halfUpVer.renderedReply().contains("giảm mã `PCT15` 50₫"), halfUpVer.renderedReply());
        assertTrue(halfUpVer.renderedReply().contains("tổng cộng **30.283₫**"), halfUpVer.renderedReply());

        String halfUpKw = ragEngine.synthesizeQuantityAndShippingCalculation("Nếu lấy 1 hộp áp mã PCT15 tổng bao nhiêu?", tiny, List.of(pct15));
        assertTrue(halfUpKw.contains("giảm ngay **50₫**"), halfUpKw);
        assertTrue(halfUpKw.contains("Tổng thanh toán thực tế sau khi áp mã `PCT15`: 30.283₫"), halfUpKw);

        // R3 Mục 11: {{FREESHIP_GAP}} nhiều gian hàng phải tách rõ mức thiếu theo từng gian hàng, không gộp tổng
        Product teaA = productWithDetails(11L, "Trà Sen", 150000, 10L, "Hà Nội", "HTX Trà A");
        Product teaB = productWithDetails(12L, "Trà Sen Tây Hồ", 250000, 20L, "Hà Nội", "HTX Trà B");
        var multiGap = verifier.verifyAndRender("Ngưỡng freeship: {{FREESHIP_GAP:P11x2+P12x1}}.", "tính freeship",
                List.of(), List.of(teaA, teaB), List.of(), shipping, false);
        assertTrue(multiGap.valid(), multiGap.reason());
        assertTrue(multiGap.renderedReply().contains("HTX Trà A: còn thiếu 200.000₫"), multiGap.renderedReply());
        assertTrue(multiGap.renderedReply().contains("HTX Trà B: còn thiếu 250.000₫"), multiGap.renderedReply());
        assertFalse(multiGap.renderedReply().contains("đã đạt ngưỡng"), multiGap.renderedReply());

        // Khôi phục assertion độc lập: gợi ý voucher ngưỡng kế tiếp trong keyword calc KHÔNG gợi ý voucher của shop khác
        Voucher shopBNext = voucher(3L, "SHOPB50", VoucherScope.SHOP, teaB.getShop().getId(), DiscountType.FIXED, 50000, 350000, null);
        String nextThresholdCalc = ragEngine.synthesizeQuantityAndShippingCalculation("Mua 2 hộp tổng bao nhiêu?", teaA, List.of(shopBNext));
        assertFalse(nextThresholdCalc.contains("SHOPB50"), "Không được gợi ý voucher của shop khác để mua thêm: " + nextThresholdCalc);
    }

    @Test
    @DisplayName("R2 Mục 2: sanitizeBotHistoryForModel thay số tiền nguyên vẹn thành [giá] (không cắt ngang 330.000₫) và không biến tên sàn VietSpecialty thành voucher")
    void sanitizeBotHistoryReplacesWholeMoneyAndPreservesBrandName() {
        ChatResponseVerifier verifier = new ChatResponseVerifier(new ChatCommerceTools(new AppProperties()));
        Voucher brandNamedVoucher = voucher(1L, "VIETSPECIALTY", VoucherScope.PLATFORM, null, DiscountType.FIXED, 50000, 300000, null);

        String botTurn = "Chào bạn đến với sàn VietSpecialty! Món **Bưởi Da Xanh** giá 85.000₫, còn thiếu 330.000₫ (tổng 1.730.000₫). Bạn có thể dùng mã `VIETSPECIALTY` hoặc VIETSPECIALTY.";
        String sanitized = verifier.sanitizeBotHistoryForModel(botTurn, List.of(brandNamedVoucher));

        assertTrue(sanitized.contains("sàn VietSpecialty!"), "Không được biến tên thương hiệu thành voucher: " + sanitized);
        assertTrue(sanitized.contains("Bưởi Da Xanh"), sanitized);
        assertFalse(sanitized.contains("85.000"), sanitized);
        assertFalse(sanitized.contains("330.000"), sanitized);
        assertFalse(sanitized.contains("1.730.000"), sanitized);
        assertFalse(sanitized.contains("3[giá]") || sanitized.contains("1.7[giá]"), "Không được cắt ngang chữ số: " + sanitized);
        assertFalse(sanitized.contains("VIETSPECIALTY"), sanitized);
    }

    @Test
    @DisplayName("R2 Mục 1 & m7: Xử lý an toàn ID cực lớn (không ném NumberFormatException), giữ dấu '+' thừa và chạy nhanh với chuỗi nhiều số")
    void handlesOversizedIdsMalformedExpressionsAndLongInputsSafely() {
        ChatResponseVerifier verifier = new ChatResponseVerifier(new ChatCommerceTools(new AppProperties()));
        Product tea = productWithDetails(1L, "Trà Sen", 150000, 10L, "Hà Nội", "HTX Trà");
        var shipping = new VietSpecialtyRagEngine.ShippingPolicy(
                BigDecimal.valueOf(30000), BigDecimal.valueOf(50000), BigDecimal.valueOf(500000));

        assertFalse(verifier.verifyAndRender("{{P999999999999999999999999}}", "hi", List.of(), List.of(tea), List.of(), shipping, false).valid());
        assertFalse(verifier.verifyAndRender("{{TOTAL:P1+}}", "hi", List.of(), List.of(tea), List.of(), shipping, false).valid());
        assertFalse(verifier.verifyAndRender("1{{SHIP}}", "hi", List.of(), List.of(tea), List.of(), shipping, false).valid());
        assertFalse(verifier.verifyAndRender("{P1} và [P1]", "hi", List.of(), List.of(tea), List.of(), shipping, false).valid());

        StringBuilder many = new StringBuilder();
        for (int i = 13; many.length() < 490; i++) many.append(i).append("x ");
        long t0 = System.currentTimeMillis();
        var res = verifier.verifyAndRender("Mình gợi ý {{P1}} cho bạn.", many.toString(), List.of(), List.of(tea), List.of(), shipping, false);
        assertTrue(res.valid(), res.reason());
        assertTrue(System.currentTimeMillis() - t0 < 500);
    }

    // ---------------------------------------------------------------- Mục 5: Model mặc định gemini-3.8-flash

    @Test
    @DisplayName("Mục 5: application.yml và AppProperties mặc định dùng gemini-3.8-flash thay vì gemini-1.5-flash")
    void defaultModelIsGemini38Flash() throws Exception {
        AppProperties props = new AppProperties();
        assertEquals("gemini-3.8-flash", props.getAi().getGemini().getModel());

        String yml = Files.readString(Path.of("src/main/resources/application.yml"), StandardCharsets.UTF_8);
        assertTrue(yml.contains("${GEMINI_MODEL:gemini-3.8-flash}"), "application.yml phải mặc định gemini-3.8-flash");
        assertFalse(yml.contains("gemini-1.5-flash"), "Không còn tham chiếu gemini-1.5-flash đã ngừng hoạt động");
    }
}
