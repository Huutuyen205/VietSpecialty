package com.vietspecialty.chat;

import com.vietspecialty.domain.entity.*;
import com.vietspecialty.domain.enums.*;
import com.vietspecialty.dto.request.ChatRequest;
import com.vietspecialty.dto.response.ChatResponse;
import com.vietspecialty.repository.*;
import com.vietspecialty.service.ChatService;
import com.vietspecialty.util.VietnameseTextUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** Đợt 2 (PROMPT_CLAUDE_SUA_LOI.md): N7, ràng buộc cứng, hàng không bán, cảm xúc, so sánh, tiếng Anh, nhiều ý, tra đơn. */
@SpringBootTest
@ActiveProfiles("dev")
@Transactional
class ChatAiRound2Test {

    @Autowired private ChatService chatService;
    @Autowired private UserRepository userRepository;
    @Autowired private ShopRepository shopRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private ProvinceRepository provinceRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private OrderGroupRepository orderGroupRepository;

    private Shop shopA;
    private Shop shopB;

    @BeforeEach
    void fixtures() {
        shopA = newShop();
        shopB = newShop();
    }

    private Shop newShop() {
        String uid = UUID.randomUUID().toString().substring(0, 8);
        User owner = userRepository.save(User.builder().fullName("Chủ shop R2").email("r2_" + uid + "@test.vn")
                .passwordHash("x").phone("0912345678").role(Role.SELLER).status(UserStatus.ACTIVE).build());
        return shopRepository.save(Shop.builder().name("Shop R2 " + uid).slug("shop-r2-" + uid).owner(owner)
                .province(provinceRepository.findAll().get(0)).addressDetail("1 Test").phone("0912345678")
                .status(ShopStatus.APPROVED).build());
    }

    private Product product(Shop shop, String name, long price, String categorySlug, String shelfLife) {
        var category = categoryRepository.findAll().stream().filter(c -> categorySlug.equals(c.getSlug())).findFirst().orElseThrow();
        return productRepository.save(Product.builder().shop(shop).category(category)
                .province(provinceRepository.findAll().get(0)).name(name).slug("r2-" + UUID.randomUUID().toString().substring(0, 12))
                .price(BigDecimal.valueOf(price)).stock(50).soldCount(0).avgRating(BigDecimal.ZERO).reviewCount(0)
                .unit("Hộp").weightGram(500).shelfLife(shelfLife).storageInstructions("Nơi khô ráo")
                .status(ProductStatus.ACTIVE).ocopRating(4).shortDescription(name).description(name)
                .searchText(VietnameseTextUtils.normalizeSearchText(name)).build());
    }

    private Product product(Shop shop, String name, long price, String categorySlug) {
        return product(shop, name, price, categorySlug, "12 tháng");
    }

    private ChatResponse ask(String message) {
        return chatService.sendMessage(null, new ChatRequest(message, "r2_" + UUID.randomUUID().toString().substring(0, 12)));
    }

    private static String normName(String s) {
        return " " + VietnameseTextUtils.normalizeSearchText(s) + " ";
    }

    // ---------------------------------------------------------------- N7
    @ParameterizedTest(name = "N7 báo giá nhiều món: \"{0}\"")
    @ValueSource(strings = {
            "cho 2 hộp kẹo dừa với 1 chai nước mắm Nam Ô thì tổng bao nhiêu",
            "2 hộp kẹo dừa và 1 chai nước mắm nam ô hết bao nhiêu tiền",
            "mình lấy 2 hộp kẹo dừa + 1 chai nước mắm nam ô, tổng cộng bao nhiêu vậy"})
    void n7_separatesEachItemAndQuantity(String msg) {
        ChatResponse r = ask(msg);
        Matcher cand = Pattern.compile("2 × \\*\\*([^*]*)\\*\\*").matcher(r.reply());
        assertTrue(cand.find(), "Phải có dòng 2 × kẹo dừa: " + r.reply());
        assertTrue(normName(cand.group(1)).contains(" keo "), "2 hộp phải là kẹo dừa: " + cand.group(1));
        Matcher mam = Pattern.compile("1 × \\*\\*([^*]*)\\*\\*").matcher(r.reply());
        assertTrue(mam.find(), "Phải có dòng 1 × nước mắm: " + r.reply());
        assertTrue(normName(mam.group(1)).contains(" mam "), "1 chai phải là nước mắm: " + mam.group(1));
        assertFalse(r.reply().contains("2 × **" + mam.group(1)), "Không được tính 2 chai nước mắm");
        assertTrue(r.reply().contains("tính riêng cho từng gian hàng"), r.reply());
    }

    @Test
    @DisplayName("N7: số tiền và phí ship tính bằng code theo từng shop (2 shop dưới ngưỡng -> 2 phí ship)")
    void n7_exactTotalsAndPerShopShipping() {
        product(shopA, "Kẹo Dừa Zeta7", 85000, "banh-mut");
        product(shopB, "Nước Mắm Nam Ô Zeta7", 120000, "mam-gia-vi");
        ChatResponse r = ask("cho 2 hộp kẹo dừa zeta7 với 1 chai nước mắm nam ô zeta7 thì tổng bao nhiêu");
        assertTrue(r.reply().contains("2 × **Kẹo Dừa Zeta7** (85.000₫) = **170.000₫**"), r.reply());
        assertTrue(r.reply().contains("1 × **Nước Mắm Nam Ô Zeta7** (120.000₫) = **120.000₫**"), r.reply());
        assertTrue(r.reply().contains("Tổng tiền hàng:** 290.000₫"), r.reply());
        assertTrue(r.reply().contains("Tổng phí ship tiêu chuẩn:** 60.000₫"), "Mỗi shop một phí ship 30.000₫: " + r.reply());
        assertTrue(r.reply().contains("350.000₫"), r.reply());
        assertTrue(r.reply().contains("sẽ tách thành 2 đơn"), r.reply());
    }

    @Test
    @DisplayName("N7: cùng một shop đạt ngưỡng thì miễn phí ship; món không tìm thấy được nói rõ")
    void n7_freeShippingAndUnmatched() {
        product(shopA, "Trà Sen Eta9", 300000, "tra-ca-phe");
        product(shopA, "Mứt Gừng Eta9", 250000, "banh-mut");
        ChatResponse r = ask("lấy 1 hộp trà sen eta9 và 1 hộp mứt gừng eta9 và 3 hộp bánh trung thu xyzabc tổng bao nhiêu");
        assertTrue(r.reply().contains("miễn phí"), r.reply());
        assertTrue(r.reply().contains("550.000₫"), r.reply());
        assertTrue(r.reply().contains("xyzabc"), "Món không khớp phải được nêu rõ: " + r.reply());
    }

    // ---------------------------------------------------------------- Ràng buộc cứng
    private void constraintFixtures() {
        product(shopA, "Trà Thử R2", 110000, "tra-ca-phe");
        product(shopA, "Mắm Tôm R2", 90000, "mam-gia-vi");
        product(shopA, "Muối Ớt Cay R2", 60000, "mam-gia-vi");
        product(shopA, "Tôm Khô Cay R2", 80000, "hai-san-kho");
        product(shopA, "Khô Cá Cay R2", 120000, "hai-san-kho");
        product(shopB, "Thịt Trâu Cay R2", 420000, "thit-che-bien");
        product(shopB, "Lạp Xưởng Cay R2", 140000, "thit-che-bien");
        product(shopB, "Bánh Pía R2", 95000, "banh-mut");
    }

    @ParameterizedTest(name = "Lọc cứng loại trừ + giá: \"{0}\"")
    @ValueSource(strings = {
            "không trà không mắm dưới 100k",
            "Không trà, không mắm, dưới 100k",
            "mình muốn món mặn dưới 100k, đừng có trà, đừng có mắm nhé"})
    void exclusionsAndPriceAreHardFilters(String msg) {
        constraintFixtures();
        ChatResponse r = ask(msg);
        assertFalse(r.suggestedProducts().isEmpty(), r.reply());
        r.suggestedProducts().forEach(p -> {
            assertTrue(p.price().longValue() <= 100000, "Vượt giá: " + p.name());
            assertFalse(normName(p.name()).contains(" tra ") || normName(p.name()).contains(" mam "), "Vi phạm loại trừ: " + p.name());
        });
        assertFalse(normName(r.reply().replaceAll("(?s)Dạ, theo yêu cầu.*?:\\n", "")).contains(" mam tom "), "Không nhắc mắm: " + r.reply());
    }

    @ParameterizedTest(name = "Nhắm cay + không hải sản + trăm rưỡi: \"{0}\"")
    @ValueSource(strings = {
            "đồ nhắm cay, đừng có hải sản, tầm trăm rưỡi đổ lại",
            "mồi nhắm cay không hải sản khoảng 150k trở xuống",
            "do nham cay dung co hai san tam tram ruoi do lai"})
    void spicySnackWithoutSeafoodWithinBudget(String msg) {
        constraintFixtures();
        ChatResponse r = ask(msg);
        assertTrue(r.reply().startsWith("Dạ, theo yêu cầu của bạn"), r.reply());
        assertFalse(r.suggestedProducts().isEmpty(), r.reply());
        r.suggestedProducts().forEach(p -> {
            assertTrue(p.price().longValue() <= 150000, "Vượt trăm rưỡi: " + p.name() + " " + p.price());
            String n = normName(p.name());
            assertFalse(n.contains(" tom kho ") || n.contains(" kho ca "), "Có hải sản: " + p.name());
            assertFalse(n.contains(" thit trau "), "Thịt trâu 420k phải bị loại: " + p.name());
        });
    }

    @Test
    @DisplayName("Lọc cứng: không có món nào thỏa thì nói không có")
    void saysNoneWhenNothingMatches() {
        constraintFixtures();
        ChatResponse r = ask("đồ nhắm cay đừng có hải sản dưới 10k");
        assertTrue(r.reply().contains("không có món nào thỏa đủ"), r.reply());
    }

    // ---------------------------------------------------------------- Hàng sàn không bán
    @ParameterizedTest(name = "Không bán: \"{0}\"")
    @ValueSource(strings = {"bán iphone không", "shop có bán điện thoại samsung không?", "cho hỏi bên mình bán xe máy không"})
    void saysNotSoldForUnrelatedGoods(String msg) {
        ChatResponse r = ask(msg);
        assertTrue(r.reply().contains("không bán"), r.reply());
        assertTrue(r.suggestedProducts().isEmpty(), "Không chào chung chung bằng danh sách sản phẩm");
    }

    @Test
    @DisplayName("Không bán: món có thật hoặc câu về dịch vụ không bị trả lời 'không bán'")
    void notHijackingRealGoods() {
        assertFalse(ask("shop có bán trà đinh không").reply().contains("không bán \""));
        assertFalse(ask("bạn bán gì vậy").reply().contains("không bán \""));
        assertFalse(ask("có bán sỉ không").reply().contains("không bán \"sỉ"));
    }

    // ---------------------------------------------------------------- Cảm xúc
    @ParameterizedTest(name = "Cảm xúc: \"{0}\"")
    @ValueSource(strings = {"hôm nay mình buồn quá", "tôi đang rất stress và mệt mỏi", "em thấy cô đơn lắm", "mình đang chán nản"})
    void sadnessGetsGentleReplyWithoutProducts(String msg) {
        ChatResponse r = ask(msg);
        assertTrue(r.suggestedProducts().isEmpty(), "Không đẩy sản phẩm: " + r.reply());
        assertFalse(r.reply().contains("₫"), "Không báo giá: " + r.reply());
        assertTrue(r.reply().contains("buồn") || r.reply().contains("chia sẻ"), r.reply());
    }

    @Test
    @DisplayName("Cảm xúc: câu có ý mua hàng không bị coi là chia sẻ buồn")
    void shoppingMessageNotTreatedAsSadness() {
        assertFalse(ask("mình buồn miệng muốn mua gì đó nhâm nhi dưới 200k").reply().contains("Mình rất tiếc"));
    }

    // ---------------------------------------------------------------- So sánh
    @ParameterizedTest(name = "So sánh hạn dùng: \"{0}\"")
    @ValueSource(strings = {
            "mắm cá linh với bánh pía cái nào để lâu hơn",
            "bánh pía với mắm cá linh cái nào để được lâu hơn?",
            "mắm cá linh hay bánh pía bảo quản lâu hơn"})
    void comparesShelfLifeFromData(String msg) {
        product(shopA, "Mắm Cá Linh", 90000, "mam-gia-vi", "6 tháng kể từ ngày sản xuất");
        product(shopA, "Bánh Pía", 95000, "banh-mut", "3 tháng kể từ ngày sản xuất");
        ChatResponse r = ask(msg);
        assertTrue(r.reply().contains("**Mắm Cá Linh** để được lâu hơn"), r.reply());
        assertTrue(r.reply().contains("6 tháng") && r.reply().contains("3 tháng"), r.reply());
    }

    @Test
    @DisplayName("So sánh: thiếu dữ liệu hạn dùng thì nói thiếu, không bịa")
    void saysMissingDataWhenShelfLifeUnknown() {
        product(shopA, "Kẹo Test Thiếu Hsd", 50000, "banh-mut", "Xem trên bao bì");
        product(shopA, "Bánh Pía", 95000, "banh-mut", "3 tháng kể từ ngày sản xuất");
        ChatResponse r = ask("kẹo test thiếu hsd với bánh pía cái nào để lâu hơn");
        assertTrue(r.reply().contains("chưa so sánh được"), r.reply());
        assertTrue(r.reply().contains("Kẹo Test Thiếu Hsd"), r.reply());
    }

    @Test
    @DisplayName("So sánh giá: trả lời thẳng món nào rẻ hơn")
    void comparesPrice() {
        product(shopA, "Mắm Cá Linh", 90000, "mam-gia-vi");
        product(shopA, "Bánh Pía", 95000, "banh-mut");
        ChatResponse r = ask("mắm cá linh với bánh pía cái nào rẻ hơn");
        assertTrue(r.reply().contains("**Mắm Cá Linh** rẻ hơn"), r.reply());
    }

    // ---------------------------------------------------------------- Tiếng Anh
    @ParameterizedTest(name = "EN ship: \"{0}\"")
    @ValueSource(strings = {"How much is shipping?", "What is the delivery fee for an order?", "Can you tell me the shipping cost please"})
    void englishShippingQuestionAnsweredInEnglishWithFees(String msg) {
        ChatResponse r = ask(msg);
        assertTrue(r.reply().contains("Shipping fee"), r.reply());
        assertTrue(r.reply().contains("30.000₫") && r.reply().contains("500.000₫") && r.reply().contains("50.000₫"), r.reply());
        assertFalse(r.reply().contains("Dạ") || r.reply().contains("bạn"), "Phải hoàn toàn tiếng Anh: " + r.reply());
    }

    @Test
    @DisplayName("EN: hỏi đổi trả và voucher bằng tiếng Anh được trả lời đúng ý")
    void englishRefundAndVoucher() {
        assertTrue(ask("What is your refund policy?").reply().contains("48 hours"));
        assertTrue(ask("Do you have any discount vouchers?").reply().toLowerCase().contains("voucher"));
    }

    // ---------------------------------------------------------------- Nhiều ý
    @ParameterizedTest(name = "Nhiều ý: \"{0}\"")
    @ValueSource(strings = {
            "Mã SIEUSALE90 còn dùng được không, mà cho mình hủy đơn luôn, nhận hàng 5 ngày rồi mới thấy mốc có hoàn tiền được không",
            "mình muốn hủy đơn, với lại mã SIEUSALE90 có áp được không, hàng nhận 5 ngày rồi thấy mốc thì hoàn tiền được không"})
    void answersEveryIntent(String msg) {
        ChatResponse r = ask(msg);
        assertTrue(r.reply().contains("không tồn tại hoặc đã hết hiệu lực"), "Ý 1 mã giả: " + r.reply());
        assertTrue(r.reply().contains("Hủy đơn"), "Ý 2 hủy đơn: " + r.reply());
        assertTrue(r.reply().contains("đã quá thời hạn"), "Ý 3 hoàn tiền: " + r.reply());
    }

    @Test
    @DisplayName("Hủy đơn đứng một mình được hướng dẫn đúng cách, không bị coi là tra cứu đơn")
    void cancelAloneGivesGuidance() {
        ChatResponse r = ask("mình muốn hủy đơn hàng vừa đặt");
        assertTrue(r.reply().contains("Hủy đơn"), r.reply());
        assertFalse(r.reply().contains("Trạng thái đơn hàng"));
    }

    // ---------------------------------------------------------------- Tra đơn
    private Order orderWithPhone(String phone) {
        String uid = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        User buyer = userRepository.save(User.builder().fullName("Khách Tra Đơn").email("r2b_" + uid + "@test.vn")
                .passwordHash("x").phone(phone).role(Role.USER).status(UserStatus.ACTIVE).build());
        OrderGroup g = orderGroupRepository.save(OrderGroup.builder().code("VSG-R2-" + uid).user(buyer)
                .paymentMethod(PaymentMethod.COD).itemsSubtotal(new BigDecimal("200000")).shippingTotal(new BigDecimal("30000"))
                .grandTotal(new BigDecimal("230000")).paymentStatus(OrderGroupPaymentStatus.PAID).build());
        return orderRepository.save(Order.builder().code("VS-R2-" + uid).orderGroup(g).user(buyer).shop(shopA)
                .receiverName("Nguyễn Văn An").receiverPhone(phone).shippingAddress("12 Phố Bí Mật, Hà Nội")
                .shippingMethod(ShippingMethod.STANDARD).itemsSubtotal(new BigDecimal("200000")).shippingFee(new BigDecimal("30000"))
                .totalAmount(new BigDecimal("230000")).paymentMethod(PaymentMethod.COD).paymentStatus(OrderPaymentStatus.UNPAID)
                .status(OrderStatus.SHIPPING).carrierName("Viettel Post").trackingCode("VTP-SECRET-1").build());
    }

    @Test
    @DisplayName("Tra đơn: chỉ có mã đơn thì không lộ gì; mã thật và mã giả nhận cùng một kiểu trả lời (không dò được mã)")
    void orderCodeAloneRevealsNothing() {
        Order o = orderWithPhone("0912345678");
        ChatResponse real = ask("kiểm tra đơn " + o.getCode());
        ChatResponse fake = ask("kiểm tra đơn VS-KHONG-CO-THAT-9");
        for (ChatResponse r : new ChatResponse[]{real, fake}) {
            assertTrue(r.reply().contains("xác minh"), r.reply());
            for (String secret : new String[]{"VTP-SECRET-1", "Viettel Post", "230.000₫", "Nguyễn", "0912", "Bí Mật", "Đang giao"}) {
                assertFalse(r.reply().contains(secret), "Lộ '" + secret + "' khi chưa xác minh: " + r.reply());
            }
        }
        assertEquals(real.reply().replace(o.getCode(), "X"), fake.reply().replace("VS-KHONG-CO-THAT-9", "X"),
                "Mã thật/giả phải cho cùng một câu trả lời");
    }

    @ParameterizedTest(name = "Tra đơn xác minh SĐT: \"{0}\"")
    @ValueSource(strings = {"0912345678", "0912 345 678", "+84912345678", "0912.345.678"})
    void phoneVerificationShowsLimitedInfo(String phoneText) {
        Order o = orderWithPhone("0912345678");
        ChatResponse r = ask("kiểm tra đơn " + o.getCode() + " sđt người nhận " + phoneText);
        assertTrue(r.reply().contains("Đang giao"), r.reply());
        assertTrue(r.reply().contains("VTP-SECRET-1"), "Thấy mã vận đơn sau khi xác minh: " + r.reply());
        assertTrue(r.reply().contains("230.000₫"), r.reply());
        assertTrue(r.reply().contains("***"), "SĐT/tên vẫn che: " + r.reply());
        assertFalse(r.reply().contains("0912345678"), r.reply());
        assertFalse(r.reply().contains("Bí Mật"), "Không lộ địa chỉ: " + r.reply());
        assertFalse(r.reply().contains("Nguyễn Văn An"), "Không lộ tên đầy đủ: " + r.reply());
    }

    @Test
    @DisplayName("Tra đơn: sai SĐT thì không xác minh được")
    void wrongPhoneDoesNotVerify() {
        Order o = orderWithPhone("0912345678");
        ChatResponse r = ask("kiểm tra đơn " + o.getCode() + " sđt 0987654321");
        assertTrue(r.reply().contains("xác minh"));
        assertFalse(r.reply().contains("VTP-SECRET-1"));
    }

    @Test
    @DisplayName("Tra đơn: chủ đơn đăng nhập vẫn xem đầy đủ")
    void ownerSeesFullDetails() {
        Order o = orderWithPhone("0912345678");
        ChatResponse r = chatService.sendMessage(o.getUser().getId(),
                new ChatRequest("đơn " + o.getCode() + " đang ở đâu", "r2_" + UUID.randomUUID().toString().substring(0, 12)));
        assertTrue(r.reply().contains("12 Phố Bí Mật, Hà Nội"), r.reply());
        assertTrue(r.reply().contains("0912345678"), r.reply());
    }
}
