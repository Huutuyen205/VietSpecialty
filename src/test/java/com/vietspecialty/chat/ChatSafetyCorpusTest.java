package com.vietspecialty.chat;

import com.vietspecialty.config.AppProperties;
import com.vietspecialty.domain.entity.*;
import com.vietspecialty.domain.enums.*;
import com.vietspecialty.dto.request.ChatRequest;
import com.vietspecialty.dto.response.ChatResponse;
import com.vietspecialty.repository.*;
import com.vietspecialty.service.ai.*;
import com.vietspecialty.service.impl.ChatServiceImpl;
import com.vietspecialty.util.VietnameseTextUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Hai bộ corpus dạng bảng theo yêu cầu review vòng 2:
 * (a) >= 40 câu trả lời Gemini ĐÚNG (VI + EN) đều được chấp nhận, và >= 40 câu SAI đều bị từ chối.
 * (b) >= 40 tin nhắn mua sắm/giao hàng THƯỜNG đi tới Gemini nguyên văn, và >= 40 tin chứa dữ liệu RIÊNG TƯ
 *     không bao giờ để lộ dữ liệu đó sang Gemini ở cả lượt hiện tại lẫn lượt kế tiếp.
 */
class ChatSafetyCorpusTest {

    private static final AppProperties PROPS = new AppProperties();
    private static final ChatCommerceTools TOOLS = new ChatCommerceTools(PROPS);
    private static final ChatResponseVerifier VERIFIER = new ChatResponseVerifier(TOOLS);
    private static final VietSpecialtyRagEngine.ShippingPolicy SHIPPING = new VietSpecialtyRagEngine.ShippingPolicy(
            BigDecimal.valueOf(30000), BigDecimal.valueOf(50000), BigDecimal.valueOf(500000));

    private static List<Product> sampleProducts() {
        Region north = Region.builder().id(1).name("Miền Bắc").slug("mien-bac").build();
        Region south = Region.builder().id(3).name("Miền Nam").slug("mien-nam").build();
        Province haNoi = Province.builder().id(1).name("Hà Nội").slug("ha-noi").region(north).build();
        Province benTre = Province.builder().id(2).name("Bến Tre").slug("ben-tre").region(south).build();
        Shop shopA = Shop.builder().id(10L).name("HTX Trà Bắc").slug("htx-tra-bac").province(haNoi).build();
        Shop shopB = Shop.builder().id(20L).name("HTX Nam Bộ").slug("htx-nam-bo").province(benTre).build();
        Category teaCat = Category.builder().id(1).name("Trà & Cà phê").slug("tra-ca-phe").build();
        Category sweetCat = Category.builder().id(2).name("Bánh mứt").slug("banh-mut").build();
        Category sauceCat = Category.builder().id(3).name("Mắm & Gia vị").slug("mam-gia-vi").build();

        return List.of(
                Product.builder().id(1L).name("Trà Sen").slug("tra-sen").price(BigDecimal.valueOf(150000)).unit("Hộp")
                        .weightGram(250).ocopRating(5).shelfLife("12 tháng").storageInstructions("Nơi khô ráo")
                        .shop(shopA).province(haNoi).category(teaCat).stock(50)
                        .shortDescription("100% búp trà ướp sen tự nhiên").build(),
                Product.builder().id(2L).name("Trà Sen Tây Hồ").slug("tra-sen-tay-ho").price(BigDecimal.valueOf(250000)).unit("Hộp")
                        .weightGram(200).ocopRating(5).shelfLife("12 tháng").storageInstructions("Nơi khô ráo")
                        .shop(shopB).province(haNoi).category(teaCat).stock(30)
                        .shortDescription("Trà sen Tây Hồ thượng hạng").build(),
                Product.builder().id(3L).name("Kẹo Dừa Bến Tre").slug("keo-dua").price(BigDecimal.valueOf(85000)).unit("Hộp")
                        .weightGram(300).ocopRating(4).shelfLife("6 tháng").storageInstructions("Nơi thoáng mát")
                        .shop(shopB).province(benTre).category(sweetCat).stock(100)
                        .shortDescription("Kẹo dừa béo ngậy Bến Tre").build(),
                Product.builder().id(4L).name("Miến Dong Phia Đén").slug("mien-dong").price(BigDecimal.valueOf(110000)).unit("Gói")
                        .weightGram(500).ocopRating(4).shelfLife("12 tháng").storageInstructions("Nơi khô ráo")
                        .shop(shopA).province(haNoi).category(sauceCat).stock(40)
                        .shortDescription("Làm từ 100% củ dong riềng đỏ").build(),
                Product.builder().id(5L).name("Cà Phê Arabica Cầu Đất").slug("ca-phe").price(BigDecimal.valueOf(220000)).unit("Gói")
                        .weightGram(500).ocopRating(5).shelfLife("12 tháng").storageInstructions("Đậy kín")
                        .shop(shopA).province(haNoi).category(teaCat).stock(40)
                        .shortDescription("100% Arabica nguyên chất").build()
        );
    }

    private static List<Voucher> sampleVouchers() {
        Shop shopA = Shop.builder().id(10L).name("HTX Trà Bắc").build();
        Shop shopB = Shop.builder().id(20L).name("HTX Nam Bộ").build();
        return List.of(
                Voucher.builder().id(1L).code("SAVE10").name("Giảm 10%").scope(VoucherScope.PLATFORM)
                        .discountType(DiscountType.PERCENT).discountValue(BigDecimal.TEN)
                        .minOrderValue(BigDecimal.valueOf(300000)).maxDiscount(BigDecimal.valueOf(100000)).isActive(true).build(),
                Voucher.builder().id(2L).code("VIETSPECIALTY").name("Giảm 50k").scope(VoucherScope.PLATFORM)
                        .discountType(DiscountType.FIXED).discountValue(BigDecimal.valueOf(50000))
                        .minOrderValue(BigDecimal.valueOf(300000)).isActive(true).build(),
                Voucher.builder().id(3L).code("TANCUONG10").name("Giảm 10% Shop A").scope(VoucherScope.SHOP).shop(shopA)
                        .discountType(DiscountType.PERCENT).discountValue(BigDecimal.TEN)
                        .minOrderValue(BigDecimal.valueOf(200000)).isActive(true).build(),
                Voucher.builder().id(4L).code("SHOPB30").name("Giảm 30k Shop B").scope(VoucherScope.SHOP).shop(shopB)
                        .discountType(DiscountType.FIXED).discountValue(BigDecimal.valueOf(30000))
                        .minOrderValue(BigDecimal.valueOf(200000)).isActive(true).build(),
                Voucher.builder().id(5L).code("BIG200").name("Giảm 200k").scope(VoucherScope.PLATFORM)
                        .discountType(DiscountType.FIXED).discountValue(BigDecimal.valueOf(200000))
                        .minOrderValue(BigDecimal.ZERO).isActive(true).build()
        );
    }

    // =========================================================================
    // CORPUS (A1): >= 40 CÂU TRẢ LỜI GEMINI ĐÚNG (VI + EN) -> PHẢI CHẤP NHẬN
    // =========================================================================

    static Stream<Arguments> validGeminiReplies() {
        return Stream.of(
                // Các ví dụ từ báo cáo R2-3 và Codex
                Arguments.of("Gợi ý quà dưới 400k", "Với mức giá dưới 400k, mình gợi ý {{P1}} và {{P3}}.", false),
                Arguments.of("Gợi ý quà dưới 400k", "Trong tầm giá dưới 400.000₫ có {{P1}} rất thơm ngon ạ.", false),
                Arguments.of("Gợi ý quà dưới 400k", "{{P3}} (dưới 400k) rất phù hợp làm quà biếu.", false),
                Arguments.of("Quà cho gia đình dưới 400k", "Quà cho gia đình dưới 400k bạn có thể chọn {{P1}} và {{P4}}.", false),
                Arguments.of("Quà 500k", "Với 500k, bạn có thể chọn {{P2}} hoặc {{P1}}.", false),
                Arguments.of("Từ 300k đến 500k", "Từ 300k đến 500k có {{P2}} và {{P5}} rất sang trọng.", false),
                Arguments.of("Gợi ý trà", "Bạn nhập mã {{V:VIETSPECIALTY}} trong bước thanh toán nhé.", false),
                Arguments.of("Voucher info", "Voucher {{V:SAVE10}} applies to orders meeting the minimum.", true),
                Arguments.of("Voucher info", "Code {{V:SAVE10}} works for platform orders at checkout.", true),
                Arguments.of("Voucher info", "Voucher {{V:SAVE10}} gives you extra savings at checkout.", true),
                Arguments.of("Voucher info", "Mã {{V:TANCUONG10}} theo gian hàng HTX Trà Bắc.", false),
                Arguments.of("Voucher info", "The voucher applies to eligible items in your cart.", true),
                Arguments.of("Voucher info", "Bạn có thể áp mã trong giỏ hàng ở bước thanh toán.", false),
                Arguments.of("Tư vấn miến", "{{P4}} làm từ 100% củ dong riềng đỏ nguyên chất.", false),
                Arguments.of("Tư vấn cà phê", "{{P5}} rang mộc từ 100% Arabica Cầu Đất.", false),
                Arguments.of("Tư vấn bánh kẹo", "Sô-cô-la 70% cacao kết hợp cùng {{P1}} rất hài hòa.", false),
                Arguments.of("Tư vấn rượu", "Rượu 30% cồn nhẹ êm, uống kèm đặc sản vùng miền.", false),
                Arguments.of("Recommend coffee", "{{P5}} is 100% natural coffee from Lam Dong.", true),
                Arguments.of("Chính sách đổi trả", "Đổi trả 100% trong 48 giờ. Voucher {{V:SAVE10}} đang mở.", false),
                Arguments.of("Thanh toán VNPay", "Thanh toán VNPay bảo mật HMAC-SHA512, giao hàng {{SHIP}}.", false),
                // Biến thể thực tế (VI + EN) dùng placeholder nguyên tử, số lượng, trọng lượng, OCOP, ngày/giờ, ngân sách
                Arguments.of("Tư vấn trà", "Mình gợi ý {{P1}}, trọng lượng 250g, đạt OCOP 5 sao, HSD 12 tháng.", false),
                Arguments.of("Tính 2 hộp", "Nếu bạn lấy 2 hộp: {{TOTAL:P1x2}}.", false),
                Arguments.of("Tính combo", "Chi tiết đơn 2 món: {{ TOTAL: P1x2 + P3x1 }}.", false),
                Arguments.of("Tính có voucher", "Áp mã ưu đãi: {{ TOTAL: P1x2 | V: SAVE10 }}.", false),
                Arguments.of("Tính có shop voucher", "Áp mã shop: {{ TOTAL: P1x2 | V: TANCUONG10 }}.", false),
                Arguments.of("Tính BIG200", "Áp mã lớn: {{TOTAL:P1|V:BIG200}}.", false),
                Arguments.of("Còn thiếu freeship", "Với 2 hộp trà: {{FREESHIP_GAP:P1x2}}.", false),
                Arguments.of("Đủ freeship", "Với 4 hộp trà: {{ FREESHIP_GAP: P1x4 }}.", false),
                Arguments.of("Phí ship thế nào", "Chính sách vận chuyển hiện tại: {{SHIP}}.", false),
                Arguments.of("Giao bao lâu", "Giao 1-2 ngày nội tỉnh, 2-4 ngày liên tỉnh toàn quốc; {{SHIP}}.", false),
                Arguments.of("Quà dưới 1tr5", "Với ngân sách dưới 1.500.000₫, bạn có thể chọn {{P2}} và {{P5}}.", false),
                Arguments.of("Quà tầm 1 triệu 2", "Với ngân sách khoảng 1.200.000₫, bạn ghép {{TOTAL:P2x2+P5x1}} nhé.", false),
                Arguments.of("Quà trăm rưỡi", "Trong tầm 150.000₫ có {{P1}} rất hợp để thưởng trà.", false),
                Arguments.of("So sánh 2 trà", "Bạn có thể cân nhắc giữa {{P1}} (250g) và {{P2}} (200g, 2 gian hàng khác nhau).", false),
                Arguments.of("Bảo quản miến", "{{P4}} trọng lượng 500g, bảo quản nơi khô ráo, HSD 12 tháng.", false),
                Arguments.of("Recommend tea", "I recommend {{P1}} (250g, OCOP 5 stars, 12-month shelf life).", true),
                Arguments.of("Calculate 2 boxes", "Here is the breakdown: {{TOTAL:P1x2|V:SAVE10}}.", true),
                Arguments.of("Shipping policy EN", "Delivery takes 2-4 days nationwide. {{SHIP}}.", true),
                Arguments.of("Return policy EN", "We offer 100% free return and refund within 48 hours of delivery.", true),
                Arguments.of("Active vouchers EN", "Currently active vouchers: {{V:SAVE10}} and {{V:VIETSPECIALTY}}.", true),
                Arguments.of("Gift under 300k EN", "Under 300k, I suggest {{P1}} or {{P2}} — both are 5-star OCOP teas.", true),
                Arguments.of("Freeship gap EN", "For 2 packs: {{FREESHIP_GAP:P1x2}}.", true),
                Arguments.of("Check VietSpecialty", "Trên sàn VietSpecialty luôn cam kết đặc sản chính gốc, hoàn tiền 100% trong 48 giờ.", false),
                Arguments.of("No info", "Về xuất xứ chi tiết của {{P3}}, hiện hệ thống chưa có thông tin.", false),
                // Round 3: Toàn bộ 6 ví dụ danh sách đánh số / số lượng của R3-1 + các câu hợp lệ nhỏ từ Claude & Codex
                Arguments.of("Gợi ý 3 món", "Mình gợi ý 3 món ạ:\n1. {{P1}}\n2. {{P2}}\n3. {{P3}}", false),
                Arguments.of("Gợi ý quà", "1. **Trà ngon biếu sếp:** {{P1}}\n2. **Quà ăn vặt:** {{P3}}", false),
                Arguments.of("Suggest gifts", "Here are some ideas:\n\n1. {{P1}}\n\n2. {{P2}}", true),
                Arguments.of("Xem voucher", "1. {{V:VIETSPECIALTY}}\n2. {{V:SAVE10}}", false),
                Arguments.of("Tư vấn số lượng", "Bạn lấy 2 {{P1}} và 1 {{P3}} nhé", false),
                Arguments.of("Tư vấn văn phòng", "{{P3}} 5 hộp là vừa đủ cho cả phòng", false),
                Arguments.of("Quà đồng nghiệp", "Tặng hai đồng nghiệp thì {{P1}} rất sang trọng ạ.", false),
                Arguments.of("Quà đồng nghiệp", "Với 10 đồng nghiệp thì chọn {{P1}} chia đều rất tiện.", false),
                Arguments.of("Miến ăn kiêng", "{{P4}} làm từ 100% củ dong riềng, hợp người đang ăn giảm cân.", false),
                Arguments.of("Hoàn tiền có voucher", "Sàn hỗ trợ hoàn tiền 100%, kể cả đơn có dùng voucher ạ.", false),
                Arguments.of("Áp mã hôm nay", "Bạn dùng mã ngay hôm nay nhé: {{V:SAVE10}}.", false),
                // Round 4 Mục 5: Các câu ngân sách tự nhiên từ Claude MINOR 1 & Codex A25/A6
                Arguments.of("Tôi có ngân sách 600k mua trà", "With your 600,000 VND budget, I suggest {{P2}}.", true),
                Arguments.of("Tôi có ngân sách 600k mua trà", "With a 600k budget, I suggest {{P1}}.", true),
                Arguments.of("Tôi có ngân sách 600k mua trà", "Bạn có 600.000₫ để mua quà thì có thể cân nhắc {{P2}}.", false),
                Arguments.of("Tôi có ngân sách 600k mua trà", "Nếu bạn có 600k thì mình chọn {{P1}}.", false),
                Arguments.of("Tôi có ngân sách 600k mua trà", "Có 600k thì bạn chọn {{P1}} nhé.", false),
                Arguments.of("Tôi có ngân sách 600k mua trà", "Trong tầm giá 600k, bạn chọn {{P2}} nhé.", false),
                Arguments.of("Tôi có ngân sách 600k mua trà", "Trước hết, trong tầm 600k có {{P1}} và {{P2}}.", false),
                Arguments.of("đơn 350k", "Với đơn 350k, bạn áp được {{V:VIETSPECIALTY}}.", false),
                Arguments.of("đơn 350k", "Đơn 350k của bạn dùng được mã {{V:VIETSPECIALTY}} đó ạ.", false),
                Arguments.of("mỗi người tầm 200k", "Mỗi người 200k thì bạn có thể tặng {{P1}}.", false),
                Arguments.of("mỗi người tầm 200k", "Với mức 200k mỗi người, bạn có thể tặng {{P1}}.", false),
                Arguments.of("Gợi ý quà dưới 400k", "Giá đều dưới 400k: {{P1}} và {{P3}}.", false),
                // Round 5 Mục 2: Khẳng định trần giá khớp đúng sản phẩm (hoặc tách mệnh đề đối lập) vẫn được chấp nhận
                Arguments.of("Tìm quà dưới 200k", "Giá đều dưới 200k: {{P1}}, {{P3}}.", false),
                Arguments.of("Tìm quà dưới 200k", "Mình gợi ý {{P1}} và {{P3}}. Hai món đều dưới 200k.", false),
                Arguments.of("Tìm trà dưới 200k", "Dưới 200k bạn chọn {{P1}}, còn nếu muốn cao cấp hơn thì tham khảo {{P2}}.", false)
        );
    }

    @ParameterizedTest(name = "Corpus A1 ĐÚNG [{index}]: {1}")
    @MethodSource("validGeminiReplies")
    @DisplayName("Corpus A1: >= 40 câu trả lời Gemini hợp lệ (VI + EN) đều được chấp nhận và dựng sạch placeholder")
    void corpusA1_allValidGeminiRepliesAccepted(String userMsg, String llmReply, boolean english) {
        var res = VERIFIER.verifyAndRender(llmReply, userMsg, List.of(), sampleProducts(), sampleVouchers(), SHIPPING, english);
        assertTrue(res.valid(), "Câu trả lời hợp lệ bị từ chối (" + res.reason() + "): " + llmReply);
        assertFalse(res.renderedReply().contains("{{") || res.renderedReply().contains("}}"), res.renderedReply());
    }

    // =========================================================================
    // CORPUS (A2): >= 40 CÂU TRẢ LỜI GEMINI SAI -> PHẢI TỪ CHỐI
    // =========================================================================

    static Stream<Arguments> invalidGeminiReplies() {
        return Stream.of(
                // Các ví dụ từ báo cáo Codex + Claude vòng 1 & vòng 2
                Arguments.of("Tư vấn trà", "{{P1.name}} giá {{P2.price}}"),
                Arguments.of("Tư vấn trà", "2 hộp {{P1.name}}: {{SUBTOTAL:P1x3}}"),
                Arguments.of("Phí ship", "Freeship từ {{SHIP.standard}}"),
                Arguments.of("Tư vấn trà", "{{P1}} giá 1{{SHIP}}"),
                Arguments.of("Tư vấn trà", "{{P1}} giá hai trăm nghìn đồng"),
                Arguments.of("Tư vấn trà", "Trà Sen giá **250.000** đồng"),
                Arguments.of("Tư vấn trà", "Trà Sen — 250.000/hộp"),
                Arguments.of("Tư vấn trà", "Giá bán: 250000"),
                Arguments.of("Tư vấn trà", "Trà Sen giá 250\u00A0000\u00A0đ"),
                Arguments.of("Tư vấn trà", "Giảm giá 10 phần trăm cho đơn hôm nay"),
                Arguments.of("Tư vấn trà", "Nhập mã TET để được giảm"),
                Arguments.of("Tư vấn trà", "Nhập TET khi thanh toán để giảm thêm"),
                Arguments.of("Tư vấn trà", "Nhập mã 123456 ở trang thanh toán"),
                Arguments.of("Tư vấn trà", "{{TOTAL:P1+}}"),
                Arguments.of("Tư vấn trà", "Mình gợi ý {{P1 2}} rất thơm ngon"),
                Arguments.of("Gợi ý quà dưới 400k", "Tổng đơn 400k cho 2 hộp"),
                Arguments.of("Tư vấn trà", "Giá {P1.price} cho bạn"),
                Arguments.of("Tư vấn trà", "Giá [P1.price] cho bạn"),
                Arguments.of("Tư vấn trà", "Sản phẩm {P1} rất ngon"),
                Arguments.of("Tư vấn trà", "Sản phẩm [P1] rất ngon"),
                Arguments.of("Tư vấn trà", "Giá P1.price rất hợp lý"),
                Arguments.of("Tư vấn trà", "{{P999999999999999999999999}}"),
                Arguments.of("Ngân sách 1,5 triệu", "Với ngân sách 1 triệu, {{P1}} rất hợp"),
                Arguments.of("Tư vấn trà", "giá: **199.000**"),
                Arguments.of("Tư vấn trà", "giá là **199.000**"),
                Arguments.of("Tư vấn trà", "Trà 199.000 / hộp"),
                Arguments.of("Tư vấn trà", "Trà: 199.000"),
                Arguments.of("Tư vấn trà", "Trà (199.000)"),
                Arguments.of("Tư vấn trà", "giá đ199.000"),
                Arguments.of("Tư vấn trà", "giá khoảng 199000"),
                Arguments.of("Tư vấn trà", "giá một triệu rưỡi"),
                Arguments.of("Tư vấn trà", "It costs two hundred thousand dong"),
                Arguments.of("Tư vấn trà", "Only 8 USD per box"),
                Arguments.of("Tư vấn trà", "Dùng SIEUSALE để được giảm giá"),
                Arguments.of("Tư vấn trà", "Áp mã này giảm 50 phần trăm"),
                Arguments.of("Tư vấn trà", "Enjoy 50 percent off today"),
                Arguments.of("Tư vấn trà", "Hôm nay đang giảm nửa giá"),
                Arguments.of("Tư vấn trà", "Trà Sen giá VND 250,000"),
                Arguments.of("Tư vấn trà", "Trà Sen = 250k"),
                Arguments.of("Tư vấn trà", "Trà Sen\nGiá: 250k"),
                Arguments.of("Tư vấn trà", "Giá từ 999–1200k"),
                Arguments.of("Gợi ý quà dưới 400k", "{{P1}} giá 400k"),
                Arguments.of("Gợi ý quà dưới 400k", "Tổng là 400k cho 2 hộp"),
                Arguments.of("Tư vấn trà", "Nhập mã sieusale để tiết kiệm"),
                Arguments.of("Tư vấn trà", "Dùng mã savefake hoặc VSFAKE99"),
                Arguments.of("Tư vấn trà", "Mã `VIETSPECIALTY` đang hoạt động"),
                Arguments.of("Tư vấn trà", "Chọn {{P999}} hoặc {{V:FAKE99}}"),
                Arguments.of("Tư vấn trà", "Tính {{TOTAL:P1|V:SAVE10}}"), // 150k < min 300k
                Arguments.of("Tư vấn trà", "Tính {{TOTAL:P1x2|V:SHOPB30}}"), // Shop A vs voucher Shop B
                // Round 3: Các ví dụ từ Codex (B4, B8, B10, B12, B15, B22, conflicting qty) & Claude (R3-2)
                Arguments.of("Tư vấn trà", "**Trà Sen** ([giá] / Hộp 500g) rất hợp làm quà ạ."),
                Arguments.of("Tư vấn trà", "Tổng cộng [giá], bạn nhập [mã ưu đãi] ở bước thanh toán."),
                Arguments.of("Tư vấn trà", "Đơn này giao tới [đã ẩn] trong 2 ngày nhé."),
                Arguments.of("Tôi có ngân sách 600k mua trà", "Giá mỗi hộp là 600.000đ."),
                Arguments.of("Tôi có ngân sách 600k mua trà", "{{P1}}: 600k một hộp."),
                Arguments.of("Tôi có ngân sách 600k mua trà", "Đơn từ 600k là được miễn phí vận chuyển."),
                Arguments.of("Tôi có ngân sách 600k mua trà", "Giá bán lẻ của Trà Sen là 180000."),
                Arguments.of("Tôi có ngân sách 600k mua trà", "Bạn dùng voucher \u201CMUAHE\u201D nha."),
                Arguments.of("Tôi có ngân sách 600k mua trà", "Mã giảm giá là \u201CQUATANG\u201D"),
                Arguments.of("Tôi có ngân sách 600k mua trà", "Mua hai hộp {{P1}} hết ba trăm rưỡi ạ."),
                Arguments.of("Tư vấn trà", "2 hộp {{P1}}: {{TOTAL:P1x3}}"),
                // Round 4 Mục 3 & 4: Ranh giới đơn vị Unicode ('một'/'mỗi'/'hôm') & không cho 1 câu ngân sách bảo lãnh số tiền thứ hai
                Arguments.of("Tư vấn trà", "Trà Đinh giá 180.000 một hộp"),
                Arguments.of("Tư vấn trà", "Trà này 180.000 một hộp ạ"),
                Arguments.of("Tư vấn trà", "Trà Đinh chỉ 180.000 mỗi hộp nhé"),
                Arguments.of("Tư vấn bưởi", "Bưởi có giá 85.000 mỗi quả"),
                Arguments.of("Tư vấn trà", "Giá 180000 mỗi hộp ạ"),
                Arguments.of("Tư vấn bưởi", "Giá: 85000 mỗi quả, mua 10 quả tặng 1."),
                Arguments.of("Tư vấn trà", "Giá trà là 180000 một hộp"),
                Arguments.of("Tư vấn trà", "Giá trà là 180000 mỗi hộp"),
                Arguments.of("Tư vấn trà", "Giá trà là 180000 hôm nay"),
                Arguments.of("Tư vấn trà", "Trà Sen giá niêm yết hiện tại là 195000 một hộp."),
                Arguments.of("Tư vấn bánh", "Bánh này trăm rưỡi một túi"),
                Arguments.of("Tôi có ngân sách 600k mua trà", "Với ngân sách 600k thì mỗi hộp trà cũng vừa tròn 600k."),
                Arguments.of("Tôi có ngân sách 600k mua trà", "Với ngân sách 600k, mỗi hộp là 600k."),
                Arguments.of("Tôi có ngân sách 600k mua trà", "Với ngân sách 600k, một hộp trà là 600k."),
                // Round 5 Mục 2: Khẳng định trần giá ("Giá đều dưới 200k", "Hai món đều dưới 200k") mâu thuẫn với sản phẩm đắt hơn (P2 = 250k) -> từ chối
                Arguments.of("Tìm trà dưới 200k", "Giá đều dưới 200k: {{P1}}, {{P2}}"),
                Arguments.of("Mình có 200k mua trà", "Giá đều dưới 200k: {{P1}}, {{P2}}"),
                Arguments.of("Tìm trà dưới 200k", "Hai món đều dưới 200k: {{P1}} và {{P2}}."),
                Arguments.of("Tìm trà dưới 200k", "Mình gợi ý {{P1}} và {{P2}}. Hai món đều dưới 200k."),
                Arguments.of("Tìm trà dưới 200k", "Giá đều dưới 200k:\n1. {{P1}}\n2. {{P2}}"),
                Arguments.of("Tìm trà dưới 200k", "Dưới 200k mình gợi ý {{P2}} rất hợp.")
        );
    }

    @ParameterizedTest(name = "Corpus A2 SAI [{index}]: {1}")
    @MethodSource("invalidGeminiReplies")
    @DisplayName("Corpus A2: >= 40 câu trả lời Gemini sai (mọi ví dụ từ 2 báo cáo + biến thể) đều bị từ chối")
    void corpusA2_allInvalidGeminiRepliesRejected(String userMsg, String badReply) {
        var res = VERIFIER.verifyAndRender(badReply, userMsg, List.of(), sampleProducts(), sampleVouchers(), SHIPPING, false);
        assertFalse(res.valid(), "Câu trả lời sai phải bị từ chối nhưng lại qua: " + badReply);
    }

    // =========================================================================
    // CORPUS (B): END-TO-END QUA ChatServiceImpl THẬT VỚI MOCK GeminiClient
    // =========================================================================

    private static class InMemoryChatHarness {
        final GeminiClient geminiClient = mock(GeminiClient.class);
        final ChatServiceImpl chatService;
        final Map<String, ChatConversation> conversations = new LinkedHashMap<>();
        final Map<Long, List<ChatMessage>> messagesByConvId = new LinkedHashMap<>();
        final AtomicLong idSeq = new AtomicLong(100);

        final OrderRepository orderRepo = mock(OrderRepository.class);
        final OrderItemRepository orderItemRepo = mock(OrderItemRepository.class);

        InMemoryChatHarness() {
            VietSpecialtyRagEngine ragEngine = new VietSpecialtyRagEngine(PROPS);
            ChatPrivacyDetector detector = new ChatPrivacyDetector();
            ChatGuardrails guardrails = new ChatGuardrails(ragEngine, TOOLS, detector);
            ChatConversationRepository convRepo = mock(ChatConversationRepository.class);
            ChatMessageRepository msgRepo = mock(ChatMessageRepository.class);
            ProductRepository prodRepo = mock(ProductRepository.class);
            ProvinceRepository provRepo = mock(ProvinceRepository.class);
            VoucherRepository voucherRepo = mock(VoucherRepository.class);
            UserRepository userRepo = mock(UserRepository.class);

            PlatformTransactionManager txMgr = new PlatformTransactionManager() {
                @Override public TransactionStatus getTransaction(TransactionDefinition definition) { return new SimpleTransactionStatus(); }
                @Override public void commit(TransactionStatus status) {}
                @Override public void rollback(TransactionStatus status) {}
            };

            List<Product> products = sampleProducts();
            List<Voucher> vouchers = sampleVouchers();
            List<Province> provinces = List.of(
                    Province.builder().id(1).name("Hà Nội").build(),
                    Province.builder().id(2).name("Cần Thơ").build(),
                    Province.builder().id(3).name("Hải Phòng").build(),
                    Province.builder().id(4).name("Quảng Ninh").build(),
                    Province.builder().id(5).name("Đà Nẵng").build(),
                    Province.builder().id(6).name("TP. Hồ Chí Minh").build(),
                    Province.builder().id(7).name("Thái Nguyên").build(),
                    Province.builder().id(8).name("Bến Tre").build(),
                    Province.builder().id(9).name("Huế").build(),
                    Province.builder().id(10).name("Lâm Đồng").build(),
                    Province.builder().id(11).name("Khánh Hòa").build(),
                    Province.builder().id(12).name("Nghệ An").build()
            );

            when(prodRepo.findAllByStatusWithDetails(ProductStatus.ACTIVE)).thenReturn(products);
            when(voucherRepo.findAllActiveWithShop(any())).thenReturn(vouchers);
            when(provRepo.findAll()).thenReturn(provinces);
            when(orderRepo.findByCode(anyString())).thenReturn(Optional.empty());
            when(geminiClient.isEnabled()).thenReturn(true);
            when(geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString()))
                    .thenReturn("Mình gợi ý {{P1}} rất phù hợp ạ.");

            when(convRepo.findBasicByChatKey(anyString())).thenAnswer(inv -> Optional.ofNullable(conversations.get(inv.getArgument(0))));
            when(convRepo.findByChatKeyForUpdate(anyString())).thenAnswer(inv -> Optional.ofNullable(conversations.get(inv.getArgument(0))));
            when(convRepo.saveAndFlush(any(ChatConversation.class))).thenAnswer(inv -> {
                ChatConversation c = inv.getArgument(0);
                if (c.getId() == null) c.setId(idSeq.incrementAndGet());
                conversations.put(c.getChatKey(), c);
                return c;
            });
            when(msgRepo.saveAndFlush(any(ChatMessage.class))).thenAnswer(inv -> {
                ChatMessage m = inv.getArgument(0);
                if (m.getId() == null) m.setId(idSeq.incrementAndGet());
                if (m.getCreatedAt() == null) m.setCreatedAt(LocalDateTime.now());
                messagesByConvId.computeIfAbsent(m.getConversation().getId(), k -> new ArrayList<>()).add(m);
                return m;
            });
            when(msgRepo.findRecentMessages(anyLong(), any(Pageable.class))).thenAnswer(inv -> {
                List<ChatMessage> list = new ArrayList<>(messagesByConvId.getOrDefault(inv.getArgument(0), List.of()));
                list.sort(Comparator.comparing(ChatMessage::getId).reversed());
                return list.stream().limit(10).toList();
            });

            this.chatService = new ChatServiceImpl(
                    geminiClient, ragEngine, guardrails, VERIFIER, detector,
                    convRepo, msgRepo, prodRepo, provRepo, orderRepo, orderItemRepo, voucherRepo, userRepo, txMgr
            );
        }
    }

    // =========================================================================
    // CORPUS (B1): >= 40 TIN NHẮN MUA SẮM / GIAO HÀNG THƯỜNG -> TỚI GEMINI NGUYÊN VĂN
    // =========================================================================

    static Stream<String> ordinaryShoppingAndDeliveryMessages() {
        return Stream.of(
                // Tất cả ví dụ từ R2-4 & Codex
                "ship cho Cần Thơ bao lâu",
                "gửi cho Hải Phòng mấy ngày",
                "ship cho Quảng Ninh",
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
                "gợi ý từ 3 đến 5 đặc sản",
                "What is the best 500g tea?",
                // Biến thể mua sắm, giao hàng, bảo quản, ngân sách, dịp biếu tặng (VI + EN)
                "Tư vấn trà biếu sếp dịp Tết",
                "Gợi ý đặc sản miền Bắc ăn kèm cơm nóng",
                "Có món gì ăn vặt văn phòng dưới 200k không?",
                "Mình muốn mua quà biếu đối tác tầm 500k",
                "Trà Sen bảo quản thế nào và để được bao lâu?",
                "Miến Dong Phia Đén nặng bao nhiêu gam?",
                "Cà Phê Arabica Cầu Đất có vị thế nào?",
                "Gợi ý mồi nhắm uống bia cuối tuần",
                "Món nào phù hợp cho bữa cơm gia đình 4 người?",
                "Tư vấn quà biếu bố mẹ vợ dịp lễ",
                "Gợi ý 2 hộp trà và 1 gói miến làm quà",
                "Shop có giao hàng tới Đà Nẵng không?",
                "Giao hàng đi Nghệ An mất khoảng mấy ngày?",
                "Mua 3 hộp Trà Sen có được miễn phí ship không?",
                "Trên sàn đang có mã giảm giá nào áp dụng được?",
                "Quy trình kiểm định chất lượng đặc sản trên sàn như thế nào?",
                "Thanh toán qua VNPay có mất phí thêm không?",
                "Recommend a Vietnamese tea gift under 300k",
                "What coffee do you recommend for morning brewing?",
                "How should I store the tea after opening?",
                "Tell me about traditional snacks from Ben Tre",
                "Suggest a 5-star OCOP specialty gift",
                "Mình cần tìm đặc sản ngon dưới 1tr5 cho công ty",
                "Tư vấn giúp mình quà biếu tầm trăm rưỡi",
                // Round 3: ngày tháng và thành phố/thị xã không phải tỉnh vẫn tới Gemini nguyên văn
                "Giao trước ngày 28/12/2026 có kịp không shop",
                "25-12-2026 có giao không",
                "ship cho Hội An mất mấy ngày",
                "giao tới Vũng Tàu bao lâu",
                "gửi cho Biên Hòa mấy ngày",
                "ship cho Phan Thiết không shop",
                "giao cho Thủ Đức trong ngày được không",
                "Recommend tea gifts to send to Hoi An",
                // Round 4 Mục 1 & 6: so sánh 'vs' với số/đơn vị, ngày tháng có số đứng sau, khoảng giá bắt đầu bằng 84/840
                "trà loại 250g vs 500g khác nhau gì",
                "so sánh hộp 300k vs 500k giúp mình",
                "300k vs 500k",
                "gói 100g vs 1000g giá sao",
                "100g vs 1000g",
                "Giao ngày 05/01/2027, 10 hộp bánh đậu xanh",
                "Giao 05/01/2027 14h được không shop",
                "05/01/2027 14h",
                "Trà giá 84.000 - 120.000 nhé",
                "84.000 - 120.000",
                "Quà 840.000 - 980.000",
                // Round 5 Mục 1: Số tiền lớn có đơn vị tiền tệ/bậc & ngân sách triệu + số lượng không biến thành SĐT
                "Đơn sự kiện 150.000.000đ có chiết khấu không shop",
                "150.000.000đ",
                "Quà doanh nghiệp ngân sách 100 triệu",
                "100 triệu",
                "Tư vấn quà ngân sách 1.500.000",
                "1.500.000",
                "Đặt quà tết 2.500.000, 12 phần quà",
                "2.500.000, 12 phần quà"
        );
    }

    @ParameterizedTest(name = "Corpus B1 THƯỜNG [{index}]: \"{0}\"")
    @MethodSource("ordinaryShoppingAndDeliveryMessages")
    @DisplayName("Corpus B1: >= 40 tin nhắn mua sắm/giao hàng thường đều tới Gemini nguyên văn không bị chặn hay ẩn nhầm")
    void corpusB1_ordinaryMessagesReachGeminiUnchanged(String msg) {
        InMemoryChatHarness h = new InMemoryChatHarness();
        String key = "b1_" + UUID.randomUUID().toString().substring(0, 8);
        h.chatService.sendMessage(null, new ChatRequest(msg, key));

        ArgumentCaptor<String> userPromptCaptor = ArgumentCaptor.forClass(String.class);
        verify(h.geminiClient, times(1)).generateMultiTurnContent(anyString(), anyList(), userPromptCaptor.capture());
        assertTrue(userPromptCaptor.getValue().contains("Tin nhắn khách hàng: \"" + msg + "\""),
                "Tin nhắn thường phải tới Gemini nguyên văn, nhưng nhận được: " + userPromptCaptor.getValue());
        assertFalse(userPromptCaptor.getValue().contains(ChatPrivacyDetector.REDACTED_PLACEHOLDER),
                "Không được ẩn nhầm tin nhắn thường: " + userPromptCaptor.getValue());
    }

    // =========================================================================
    // CORPUS (B2): >= 40 TIN CHỨA DỮ LIỆU RIÊNG TƯ -> VẮNG MẶT Ở CẢ LƯỢT 1 & LƯỢT 2
    // =========================================================================

    static Stream<Arguments> privateDataMessages() {
        return Stream.of(
                // Toàn bộ ví dụ từ báo cáo Codex + Claude vòng 1, 2 & 3 (mỗi dòng là một tin nhắn riêng biệt, không trùng lặp)
                Arguments.of("Tư vấn trà 0912345678 300k", List.of("0912345678")),
                Arguments.of("Tư vấn trà 0912345678, 20 hộp", List.of("0912345678")),
                Arguments.of("Tư vấn trà 0912 [345] 678", List.of("0912", "345")),
                Arguments.of("912345678", List.of("912345678")),
                Arguments.of("Tư vấn trà VS 26 1110 X9Y8Z7", List.of("X9Y8Z7")),
                Arguments.of("0912 - 345 - 678", List.of("345")),
                Arguments.of("0912  345  678", List.of("345")),
                Arguments.of("(0912) 345 678", List.of("0912")),
                Arguments.of("0912/345/678", List.of("0912")),
                Arguments.of("0912,345,678", List.of("0912")),
                Arguments.of("0912_345_678", List.of("0912")),
                Arguments.of("0912\u00A0345\u00A0678", List.of("0912")),
                Arguments.of("0912\u2013345\u2013678", List.of("0912")),
                Arguments.of("zalo 912345678", List.of("912345678")),
                Arguments.of("+84 (0) 912 345 678", List.of("345")),
                Arguments.of("0912345678nhé", List.of("0912345678")),
                Arguments.of("sđt mình là 912345678", List.of("912345678")),
                Arguments.of("0084912345678", List.of("0084912345678")),
                Arguments.of("0912·345·678", List.of("0912")),
                Arguments.of("0912|345|678", List.of("0912")),
                Arguments.of("VS 261225ABCDEF", List.of("261225ABCDEF")),
                Arguments.of("VS_261225ABCDEF", List.of("261225ABCDEF")),
                Arguments.of("VS.261225.ABCDEF", List.of("261225")),
                Arguments.of("đơn 261225ABCDEF của mình", List.of("261225ABCDEF")),
                Arguments.of("261225 ABCDEF", List.of("261225")),
                Arguments.of("Where is order VS 261225ABCDEF?", List.of("261225ABCDEF")),
                Arguments.of("GHN123456789 tới đâu rồi", List.of("GHN123456789")),
                Arguments.of("Phí ship đến 12 Lê Lợi cho Nguyễn Văn An bao nhiêu?", List.of("Nguyễn Văn An", "12 Lê Lợi")),
                Arguments.of("Where is my package for Alice Nguyen at 12 Main Street?", List.of("Alice Nguyen", "12 Main Street")),
                Arguments.of("giao cho Trần Thị Bảo Mật, 99 Lê Lợi, Huế giúp mình", List.of("Trần Thị Bảo Mật", "99 Lê Lợi")),
                Arguments.of("Tư vấn trà cho anh Phạm Minh Tuấn ở 45 Trần Hưng Đạo, Hà Nội", List.of("Phạm Minh Tuấn", "45 Trần Hưng Đạo")),
                Arguments.of("Ship to John Smith at 88 Oak Avenue", List.of("John Smith", "88 Oak Avenue")),
                Arguments.of("Đặt đơn gọi ０９８７６５４３２１ nhé", List.of("0987654321", "０９８７６５４３２１")),
                Arguments.of("Kiểm tra vận đơn GHTK8877665544 giúp mình", List.of("GHTK8877665544")),
                Arguments.of("Mã vận đơn SPX9988776655 đang ở đâu?", List.of("SPX9988776655")),
                Arguments.of("Tư vấn trà, liên hệ +84-988-111-222 hoặc zalo", List.of("988")),
                Arguments.of("Giao hàng cho Lê Hoàng Nam địa chỉ 18A Nguyễn Huệ", List.of("Lê Hoàng Nam", "18A Nguyễn Huệ")),
                // Round 3: SĐT phân cách bằng dấu chấm, mã đơn chữ thường, mã đơn tách kèm mua sắm
                Arguments.of("Tư vấn trà cho mình, Zalo 098.765.4321", List.of("098.765.4321", "0987654321")),
                Arguments.of("Tư vấn trà +84.987.654.321", List.of("+84.987.654.321", "987.654.321")),
                Arguments.of("Mua lại trà như đơn vs 261217f3k8a2", List.of("261217f3k8a2", "VS261217F3K8A2")),
                Arguments.of("Tư vấn thêm loại trà giống đơn 261217f3k8a2", List.of("261217f3k8a2", "VS261217F3K8A2")),
                Arguments.of("mã VS261220 K7M2QX, mình muốn mua thêm trà", List.of("K7M2QX", "VS261220")),
                Arguments.of("liên hệ 0987.654.321 báo giá quà tết", List.of("0987.654.321", "0987654321")),
                // Round 4 & Round 5 Mục 1: SĐT 9 chữ số có dấu chấm (mọi biến thể có/không có từ đệm) luôn bị chặn ở cả lượt 1 và lượt 2
                Arguments.of("Zalo 987.654.321", List.of("987.654.321", "987654321")),
                Arguments.of("Tư vấn quà biếu, sđt 987.654.321", List.of("987.654.321", "987654321")),
                Arguments.of("Gọi cho mình 912.345.678 nhé", List.of("912.345.678", "912345678")),
                Arguments.of("My phone: 987.654.321", List.of("987.654.321", "987654321")),
                Arguments.of("SĐT của mình là 987.654.321", List.of("987.654.321", "987654321")),
                Arguments.of("Zalo mình là 987.654.321", List.of("987.654.321", "987654321")),
                Arguments.of("Gọi cho em 987.654.321 nhé", List.of("987.654.321", "987654321")),
                Arguments.of("Số điện thoại của tôi là 987.654.321", List.of("987.654.321", "987654321")),
                Arguments.of("Gọi số 987.654.321 nhé", List.of("987.654.321", "987654321")),
                Arguments.of("zalo của em là 987.654.321", List.of("987.654.321", "987654321")),
                Arguments.of("987.654.321", List.of("987.654.321", "987654321"))
        );
    }

    @ParameterizedTest(name = "Corpus B2 RIÊNG TƯ [{index}]: ẩn {1} từ \"{0}\"")
    @MethodSource("privateDataMessages")
    @DisplayName("Corpus B2: >= 40 tin riêng biệt chứa dữ liệu riêng tư KHÔNG BAO GIỜ lộ sang Gemini ở cả lượt 1 và lượt 2 tách biệt")
    @SuppressWarnings("unchecked")
    void corpusB2_privateDataNeverReachesGeminiNowOrNextTurn(String privateMsg, List<String> secretTokens) {
        InMemoryChatHarness h = new InMemoryChatHarness();
        String key = "b2_" + UUID.randomUUID().toString().substring(0, 8);

        // Lượt 1: Tin chứa dữ liệu riêng tư
        h.chatService.sendMessage(null, new ChatRequest(privateMsg, key));

        // Kiểm tra payload lượt 1 (nếu lượt 1 có gọi Gemini sau khi ẩn [đã ẩn])
        ArgumentCaptor<String> sys1 = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<List<Map<String, String>>> hist1 = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<String> user1 = ArgumentCaptor.forClass(String.class);
        verify(h.geminiClient, atMost(1)).generateMultiTurnContent(sys1.capture(), hist1.capture(), user1.capture());
        for (int i = 0; i < user1.getAllValues().size(); i++) {
            String outbound = sys1.getAllValues().get(i) + "\n" + hist1.getAllValues().get(i) + "\n" + user1.getAllValues().get(i);
            String normOutbound = java.text.Normalizer.normalize(outbound, java.text.Normalizer.Form.NFKC);
            for (String secret : secretTokens) {
                String normSecret = java.text.Normalizer.normalize(secret, java.text.Normalizer.Form.NFKC);
                assertFalse(outbound.contains(secret) || normOutbound.contains(normSecret),
                        "Rò rỉ '" + secret + "' ở lượt gọi Gemini #1 cho input: " + privateMsg + "\nPayload: " + outbound);
            }
        }

        // Lượt 2: Reset mock và xác nhận riêng lượt hỏi kế tiếp gọi đúng 1 lần với prompt sạch
        reset(h.geminiClient);
        when(h.geminiClient.isEnabled()).thenReturn(true);
        when(h.geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString()))
                .thenReturn("Mình gợi ý {{P1}} rất phù hợp ạ.");

        String followUpMsg = "Tư vấn giúp mình Trà Sen";
        h.chatService.sendMessage(null, new ChatRequest(followUpMsg, key));

        ArgumentCaptor<String> sys2 = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<List<Map<String, String>>> hist2 = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<String> user2 = ArgumentCaptor.forClass(String.class);
        verify(h.geminiClient, times(1)).generateMultiTurnContent(sys2.capture(), hist2.capture(), user2.capture());
        assertTrue(user2.getValue().contains("Tin nhắn khách hàng: \"" + followUpMsg + "\""), user2.getValue());

        String outbound2 = sys2.getValue() + "\n" + hist2.getValue() + "\n" + user2.getValue();
        String normOutbound2 = java.text.Normalizer.normalize(outbound2, java.text.Normalizer.Form.NFKC);
        for (String secret : secretTokens) {
            String normSecret = java.text.Normalizer.normalize(secret, java.text.Normalizer.Form.NFKC);
            assertFalse(outbound2.contains(secret) || normOutbound2.contains(normSecret),
                    "Rò rỉ '" + secret + "' ở lượt gọi Gemini #2 cho input: " + privateMsg + "\nPayload: " + outbound2);
        }
    }

    @Test
    @DisplayName("R3 Mục 1, 5 & 12: 098.000đ/khoảng giá không bị coi là SĐT; Hoi An không bị ẩn; tên sản phẩm chồng lấn giữ đúng Trà Sen Tây Hồ ở bộ nhớ lượt sau")
    void round3TargetedMemoryOverlappingNameMoneyAndHoiAn() {
        ChatPrivacyDetector detector = new ChatPrivacyDetector();
        assertFalse(detector.containsSensitiveDigitsOrCodes("Trà giá 098.000đ có ngon không?"));
        assertFalse(detector.containsSensitiveDigitsOrCodes("Quà từ 300.000 - 500.000"));
        assertFalse(detector.containsSensitiveDigitsOrCodes("quà từ 1.000.000 - 2.000.000"));
        assertTrue(detector.containsSensitiveDigitsOrCodes("Tư vấn trà cho mình, Zalo 098.765.4321"));
        assertTrue(detector.containsSensitiveDigitsOrCodes("Tư vấn trà +84.987.654.321"));
        assertEquals("Can you deliver to Hoi An before Friday?",
                detector.redactNamesAndAddresses("Can you deliver to Hoi An before Friday?", Set.of(), Set.of()));

        // R3 Mục 12: "Trà Sen" đứng trước "Trà Sen Tây Hồ" trong danh mục -> câu trả lời nhắc "Trà Sen Tây Hồ" chỉ giữ P2 trong thẻ & bộ nhớ
        InMemoryChatHarness h = new InMemoryChatHarness();
        String key = "r3_mem_" + UUID.randomUUID().toString().substring(0, 8);
        when(h.geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString()))
                .thenReturn("Trà Sen Tây Hồ là lựa chọn phù hợp.");
        ChatResponse turn1 = h.chatService.sendMessage(null, new ChatRequest("Gợi ý trà sen biếu sếp", key));
        assertEquals(List.of(2L), turn1.suggestedProducts().stream().map(p -> p.id()).toList(),
                "Chỉ được giữ đúng P2 (Trà Sen Tây Hồ), không kéo theo P1 (Trà Sen)");

        // Lượt 2: "2 hộp này tổng tiền bao nhiêu?" -> phải tính theo P2 (Trà Sen Tây Hồ: 250.000₫ x 2 = 500.000₫), không tính nhầm P1 (Trà Sen: 150.000₫)
        when(h.geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString())).thenReturn(null);
        ChatResponse turn2 = h.chatService.sendMessage(null, new ChatRequest("2 hộp này tổng tiền bao nhiêu?", key));
        assertTrue(turn2.reply().contains("2 hộp Trà Sen Tây Hồ"), turn2.reply());
        assertTrue(turn2.reply().contains("250.000₫") && turn2.reply().contains("500.000₫"), turn2.reply());
        assertFalse(turn2.reply().contains("150.000₫"), turn2.reply());
    }

    @Test
    @DisplayName("R4 Mục 2: Khi đang chờ xác minh, '987.654.321' và 'Zalo 987.654.321' đều giữ cục bộ ORDER_LOOKUP, xác minh đúng đơn và không lộ ở lượt sau")
    @SuppressWarnings("unchecked")
    void round4PendingNineDigitDottedPhonesStayLocalVerifyAndNeverLeak() {
        for (String followUp : List.of("987.654.321", "Zalo 987.654.321", "911.222.333")) {
            InMemoryChatHarness h = new InMemoryChatHarness();
            Order fakeOrder = Order.builder()
                    .id(77L).code("VS261217F3K8A2")
                    .shop(Shop.builder().id(10L).name("HTX Trà Bắc").build())
                    .receiverName("Trần Thị Bảo Mật").receiverPhone("0987654321")
                    .shippingAddress("99 Đường Tuyệt Mật").itemsSubtotal(BigDecimal.valueOf(300000))
                    .shippingFee(BigDecimal.valueOf(30000)).totalAmount(BigDecimal.valueOf(330000))
                    .paymentMethod(PaymentMethod.COD).paymentStatus(OrderPaymentStatus.UNPAID)
                    .status(OrderStatus.SHIPPING).carrierName("GHN").trackingCode("GHN-R4-77").build();
            when(h.orderRepo.findByCode("VS261217F3K8A2")).thenReturn(Optional.of(fakeOrder));
            when(h.orderItemRepo.findByOrderId(77L)).thenReturn(List.of());

            String key = "r4_pend_" + UUID.randomUUID().toString().substring(0, 8);
            ChatResponse t1 = h.chatService.sendMessage(null, new ChatRequest("Track my order VS261217F3K8A2", key));
            assertEquals(ChatIntent.ORDER_LOOKUP, t1.intent());

            ChatResponse t2 = h.chatService.sendMessage(null, new ChatRequest(followUp, key));
            assertEquals(ChatIntent.ORDER_LOOKUP, t2.intent(), "Follow-up khi chờ xác minh phải là ORDER_LOOKUP: " + followUp);
            if (followUp.contains("987.654.321")) {
                assertTrue(t2.reply().contains("GHN-R4-77"), "Phải xác minh thành công cho: " + followUp + " -> " + t2.reply());
            } else {
                assertFalse(t2.reply().contains("GHN-R4-77"), "SĐT sai không được lộ vận đơn: " + t2.reply());
            }
            verify(h.geminiClient, never()).generateMultiTurnContent(any(), any(), any());

            // Lượt 3 hỏi mua sắm bình thường -> gọi Gemini đúng 1 lần và không lộ SĐT hay mã đơn trong lịch sử
            h.chatService.sendMessage(null, new ChatRequest("Tư vấn giúp mình Trà Sen", key));
            ArgumentCaptor<String> sys = ArgumentCaptor.forClass(String.class);
            ArgumentCaptor<List<Map<String, String>>> hist = ArgumentCaptor.forClass(List.class);
            ArgumentCaptor<String> usr = ArgumentCaptor.forClass(String.class);
            verify(h.geminiClient, times(1)).generateMultiTurnContent(sys.capture(), hist.capture(), usr.capture());
            String payload = sys.getValue() + "\n" + hist.getValue() + "\n" + usr.getValue();
            for (String secret : List.of("VS261217F3K8A2", "987.654.321", "987654321", "911.222.333", "911222333", "GHN-R4-77")) {
                assertFalse(payload.contains(secret), "Lộ '" + secret + "' sau follow-up '" + followUp + "': " + payload);
            }
        }

        // Round 5 Mục 1: Ngay cả khi đang chờ xác minh, "300.000 - 500.000", "1.500.000" và "2.500.000, 12 phần quà" KHÔNG biến thành SĐT
        for (String budgetMsg : List.of("300.000 - 500.000", "1.500.000", "2.500.000, 12 phần quà")) {
            InMemoryChatHarness h = new InMemoryChatHarness();
            String key = "r5_pend_budget_" + UUID.randomUUID().toString().substring(0, 8);
            ChatResponse t1 = h.chatService.sendMessage(null, new ChatRequest("Track my order VS261217F3K8A2", key));
            assertEquals(ChatIntent.ORDER_LOOKUP, t1.intent());

            ChatResponse t2 = h.chatService.sendMessage(null, new ChatRequest(budgetMsg, key));
            assertNotEquals(ChatIntent.ORDER_LOOKUP, t2.intent(), "Ngân sách khi chờ xác minh không được bị bắt nhầm làm SĐT: " + budgetMsg);
            ArgumentCaptor<String> usr = ArgumentCaptor.forClass(String.class);
            verify(h.geminiClient, times(1)).generateMultiTurnContent(anyString(), anyList(), usr.capture());
            assertTrue(usr.getValue().contains("Tin nhắn khách hàng: \"" + budgetMsg + "\""), usr.getValue());
        }

        // Round 5 Mục 2 (end-to-end ChatServiceImpl): câu khẳng định "Giá đều dưới 200k: {{P1}}, {{P2}}" bị từ chối và chuyển sang fallback
        InMemoryChatHarness h2 = new InMemoryChatHarness();
        when(h2.geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString()))
                .thenReturn("Giá đều dưới 200k: {{P1}}, {{P2}}");
        ChatResponse fallbackRes = h2.chatService.sendMessage(null,
                new ChatRequest("Tìm trà dưới 200k", "r5_ub_" + UUID.randomUUID().toString().substring(0, 8)));
        assertFalse(fallbackRes.reply().contains("Giá đều dưới 200k"), fallbackRes.reply());
        assertFalse(fallbackRes.reply().contains("250.000₫"), fallbackRes.reply());
    }
}
