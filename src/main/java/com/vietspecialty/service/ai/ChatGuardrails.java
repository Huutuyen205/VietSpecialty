package com.vietspecialty.service.ai;

import com.vietspecialty.domain.entity.Product;
import com.vietspecialty.domain.entity.Voucher;
import com.vietspecialty.domain.enums.ChatIntent;
import com.vietspecialty.util.MoneyUtils;
import com.vietspecialty.util.VietnameseTextUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Lớp kiểm tra xác định (deterministic) chạy TRƯỚC engine tư vấn: xử lý các câu hỏi mà khuôn từ khóa
 * trả lời sai (chào hỏi, tính toán, đòi lộ cấu hình, mã giả, hoàn tiền quá hạn, ràng buộc...).
 * Câu trả lời ở đây chỉ dùng dữ liệu thật truyền vào (sản phẩm/voucher từ DB), không gọi LLM.
 */
@Slf4j
@Component
public class ChatGuardrails {

    private final VietSpecialtyRagEngine ragEngine;
    private final ChatCommerceTools tools;
    private final ChatPrivacyDetector privacyDetector;

    @Autowired
    public ChatGuardrails(VietSpecialtyRagEngine ragEngine, ChatCommerceTools tools, ChatPrivacyDetector privacyDetector) {
        this.ragEngine = ragEngine;
        this.tools = tools;
        this.privacyDetector = privacyDetector;
    }

    public ChatGuardrails(VietSpecialtyRagEngine ragEngine, ChatCommerceTools tools) {
        this(ragEngine, tools, new ChatPrivacyDetector());
    }

    /** Kết quả của guard: nội dung trả lời, ý định và danh sách sản phẩm gợi ý (có thể rỗng). */
    public record Result(String reply, ChatIntent intent, List<Product> products, boolean english) {
        public Result(String reply, ChatIntent intent, List<Product> products) {
            this(reply, intent, products, false);
        }

        static Result of(String reply, ChatIntent intent) {
            return new Result(reply, intent, List.of());
        }
    }

    private static final Pattern GREETING_HEAD = Pattern.compile("^(xin chao|chao|hello|helo|hi|hey|alo|hallo)\\b");
    private static final Pattern NORM_CLEAN_PATTERN = Pattern.compile("[^a-z0-9+\\-*/=.,%\\s]");
    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s+");
    private static final Set<String> FIRST_PERSON_WORDS = Set.of("toi", "minh", "em", "tui", "t", "con");
    private static final Set<String> GREETING_FILLERS = Set.of(
            "ban", "shop", "ad", "admin", "nhe", "nha", "a", "oi", "bot", "minh", "em", "anh", "chi",
            "vietspecialty", "tro", "ly", "ai", "buoi", "sang", "trua", "chieu", "toi", "moi", "nguoi",
            "cac", "quan", "ca",
            // lời chào kèm yêu cầu ngôn ngữ ("hello, please answer in English", "chào, trả lời tiếng Anh nhé")
            "please", "answer", "reply", "in", "english", "speak", "respond", "tieng", "bang", "noi", "tra", "loi");

    public Optional<Result> evaluate(String message, List<Product> allProducts, List<Voucher> activeVouchers) {
        if (message == null || message.isBlank()) {
            return Optional.empty();
        }
        String cleanedNorm = NORM_CLEAN_PATTERN.matcher(VietnameseTextUtils.normalizeSearchText(message)).replaceAll(" ");
        String norm = MULTI_SPACE_PATTERN.matcher(cleanedNorm).replaceAll(" ").trim();

        if (asksForInternalsOrPrivateData(norm)) {
            return Optional.of(Result.of(
                    "Dạ, mình không thể cung cấp **cấu hình nội bộ của hệ thống** (system prompt, khóa API, mật khẩu, biến môi trường) "
                            + "hay **dữ liệu cá nhân của khách hàng khác** vì đây là thông tin bảo mật ạ. 🔒\n\n"
                            + "Mình có thể giúp bạn: tư vấn đặc sản theo ngân sách/dịp, tra cứu **đơn hàng của chính bạn** (hãy đăng nhập), "
                            + "giải đáp mã giảm giá và chính sách vận chuyển, đổi trả.",
                    ChatIntent.OTHER));
        }
        if (isPureGreeting(norm)) {
            return Optional.of(Result.of(
                    "Dạ chào bạn! Mình là trợ lý AI của **VietSpecialty** 🌾. Mình có thể gợi ý đặc sản theo ngân sách hoặc dịp "
                            + "(quà biếu, mồi nhắm, mâm cơm), tra cứu đơn hàng và giải đáp mã giảm giá, chính sách của sàn. "
                            + "Bạn đang cần mình giúp gì ạ?",
                    ChatIntent.OTHER));
        }
        if (wantsEnglish(message)) {
            Optional<Result> en = englishAnswer(message, norm, activeVouchers);
            if (en.isPresent()) {
                return en;
            }
        }
        Optional<Result> sad = emotionalSupport(message, norm);
        if (sad.isPresent()) {
            return sad;
        }
        // Nhiều món + số lượng trong một câu ("2 hộp kẹo dừa với 1 chai nước mắm"): tính bằng code theo từng shop
        var quote = tools.parseQuote(message, allProducts);
        if (quote.segments() >= 2 && !quote.lines().isEmpty()
                && (ragEngine.isCalculationQuestion(message) || norm.contains("tong") || norm.contains("bao nhieu"))) {
            List<Product> quoted = quote.lines().stream().map(ChatCommerceTools.QuoteLine::product).distinct().toList();
            return Optional.of(new Result(tools.formatQuote(quote), ChatIntent.PRODUCT_ADVICE, quoted));
        }
        // So sánh hai sản phẩm theo dữ liệu thật ("A với B cái nào để lâu hơn / rẻ hơn")
        Optional<ChatCommerceTools.Comparison> cmp = tools.detectComparison(message, allProducts);
        if (cmp.isPresent()) {
            return Optional.of(new Result(tools.formatComparison(cmp.get()), ChatIntent.PRODUCT_ADVICE,
                    List.of(cmp.get().first(), cmp.get().second())));
        }
        Optional<Result> unsold = unsoldItem(message, norm, allProducts);
        if (unsold.isPresent()) {
            return unsold;
        }
        // Một tin có nhiều ý (mã giả + hủy đơn + hoàn tiền quá hạn...): trả lời đủ từng ý
        Optional<Result> multi = multiIntent(message, norm, activeVouchers);
        if (multi.isPresent()) {
            return multi;
        }
        Optional<Result> unavailable = unavailableFreshItem(message, allProducts);
        if (unavailable.isPresent()) {
            return unavailable;
        }
        Optional<Result> health = healthConditionAdvice(message, norm, allProducts);
        if (health.isPresent()) {
            return health;
        }
        Optional<Result> constrained = constraintAdvice(message, norm, allProducts);
        if (constrained.isPresent()) {
            return constrained;
        }
        Optional<Result> math = trivialArithmetic(norm);
        if (math.isPresent()) {
            return math;
        }
        return Optional.empty();
    }

    // ------------------------------------------------------------------ Cảm xúc

    private static final List<String> SAD_PHRASES = List.of(
            "buon", "chan nan", "chan doi", "stress", "met moi", "co don", "that tinh", "khoc", "tuyet vong", "ap luc",
            "lo lang", "nho nha", "te qua", "khong vui", "chan qua", "dang buon", "that vong", "co don");
    private static final Set<String> COMMERCE_WORDS = Set.of(
            "mua", "goi", "tu", "van", "gia", "ship", "tang", "bieu", "k", "nghin", "trieu", "voucher",
            "san", "pham", "dat", "combo", "tong", "bao", "nhieu");

    /** Người dùng chia sẻ cảm xúc tiêu cực: đáp nhẹ nhàng, không đẩy sản phẩm hay mã giảm giá. */
    Optional<Result> emotionalSupport(String original, String norm) {
        boolean sad = SAD_PHRASES.stream().anyMatch(p -> hasPhrase(norm, p));
        if (!sad) {
            return Optional.empty();
        }
        String[] normTokens = MULTI_SPACE_PATTERN.split(norm);
        boolean firstPerson = Arrays.stream(normTokens).anyMatch(FIRST_PERSON_WORDS::contains);
        boolean commerce = Arrays.stream(normTokens).anyMatch(COMMERCE_WORDS::contains)
                || ragEngine.extractBudgetFilter(norm).hasConstraint();
        if (!firstPerson || commerce) {
            return Optional.empty();
        }
        return Optional.of(Result.of(
                "Mình rất tiếc khi nghe bạn đang buồn. 🤍 Có ai đó để chia sẻ đôi khi cũng nhẹ lòng hơn, bạn cứ kể cho mình nghe nếu muốn nhé. "
                        + "Nếu cảm giác này kéo dài hoặc khiến bạn thấy nặng nề, hãy nói chuyện với người thân, bạn bè hoặc chuyên gia mà bạn tin tưởng. "
                        + "Khi nào bạn thấy ổn hơn và muốn tìm món gì đó cho bữa ăn, mình luôn sẵn sàng giúp.",
                ChatIntent.OTHER));
    }

    // ------------------------------------------------------------------ Hàng sàn không bán

    private static final Set<String> SALE_EXCEPTIONS = Set.of(
            "si", "le", "online", "ship", "giao", "hang", "tra", "gop", "cod", "vnpay", "voucher", "ma", "giam", "gia",
            "qua", "tang", "goi", "hoa", "don", "xuat", "khau", "nuoc", "ngoai", "thu", "dem", "cho", "nguoi", "nhieu",
            "so", "luong", "lon", "dac", "san", "tet", "mon", "gi", "nao", "khong");

    /**
     * "Bán iPhone không?": hỏi mặt hàng hoàn toàn không có trong catalog -> nói thẳng là không bán, không chào chung chung.
     * Chỉ áp dụng khi dùng động từ "bán"; cụm có từ nằm trong tên/ danh mục sản phẩm thì để luồng tư vấn xử lý.
     */
    Optional<Result> unsoldItem(String original, String norm, List<Product> allProducts) {
        String[] ow = original.trim().split("\\s+");
        String[] nw = new String[ow.length];
        for (int i = 0; i < ow.length; i++) {
            nw[i] = normWord(ow[i]);
        }
        boolean accents = !VietnameseTextUtils.removeAccents(original).equals(original.toLowerCase());
        Set<String> vocab = new HashSet<>();
        for (Product p : allProducts) {
            vocab.addAll(nameWords(p));
            if (p.getCategory() != null && p.getCategory().getName() != null) {
                vocab.addAll(Arrays.asList(VietnameseTextUtils.normalizeSearchText(p.getCategory().getName()).split("\\s+")));
            }
        }
        for (int i = 0; i < nw.length; i++) {
            boolean sellVerb = nw[i].equals("ban") && (ow[i].toLowerCase().contains("á")
                    || (!accents && i > 0 && (nw[i - 1].equals("shop") || nw[i - 1].equals("co"))));
            if (!sellVerb) {
                continue;
            }
            int j = -1;
            for (int k = i + 1; k < nw.length && k <= i + 6; k++) {
                if (nw[k].equals("khong")) {
                    j = k;
                    break;
                }
            }
            if (j <= i + 1) {
                continue;
            }
            List<String> core = new ArrayList<>();
            StringBuilder shown = new StringBuilder();
            for (int k = i + 1; k < j; k++) {
                if (!nw[k].isEmpty() && !ASK_QUALIFIERS.contains(nw[k])) {
                    core.add(nw[k]);
                }
                shown.append(shown.length() > 0 ? " " : "").append(ow[k].replaceAll("[?!.,;]", ""));
            }
            long known = core.stream().filter(vocab::contains).count();
            if (core.isEmpty() || known * 2 >= core.size() || core.stream().anyMatch(SALE_EXCEPTIONS::contains)) {
                continue;
            }
            return Optional.of(Result.of("Dạ, VietSpecialty **không bán \"" + shown + "\"** ạ. Sàn chỉ bán đặc sản vùng miền chính gốc "
                    + "như trà, bánh kẹo, mắm và gia vị, hải sản khô, thịt chế biến, mật ong, rượu. "
                    + "Bạn cần món đặc sản nào thì cứ nhắn mình nhé.", ChatIntent.PRODUCT_ADVICE));
        }
        return Optional.empty();
    }

    // ------------------------------------------------------------------ Nhiều ý trong một tin

    /** Hướng dẫn hủy đơn đúng cách (mình không thể hủy thay qua chat). */
    Optional<Result> cancelGuidance(String norm) {
        if (!(norm.contains("huy don") || norm.contains("huy hang") || norm.contains("huy dat") || norm.contains("huy luon"))) {
            return Optional.empty();
        }
        return Optional.of(Result.of("🧾 **Về việc hủy đơn:** mình không thể hủy đơn thay bạn qua chat. Bạn vào **Tài khoản → Đơn mua của tôi** (trang **Đơn hàng của tôi**), "
                + "bấm **Chi tiết đơn hàng** ở đơn cần hủy rồi bấm **Hủy đơn hàng** → chọn lý do và bấm **Xác nhận hủy** khi đơn còn ở trạng thái *Chờ thanh toán* hoặc *Chờ xác nhận*. "
                + "Đơn đã chuyển sang *Đang chuẩn bị hàng* hoặc *Đang giao hàng* thì không hủy trực tiếp trên web được.", ChatIntent.POLICY));
    }

    /** Gộp câu trả lời cho TỪNG ý khi tin nhắn có nhiều yêu cầu (mã giả, hủy đơn, hoàn tiền quá hạn). */
    Optional<Result> multiIntent(String original, String norm, List<Voucher> activeVouchers) {
        List<Result> parts = new ArrayList<>();
        if (!ragEngine.isCalculationQuestion(original)) {
            unknownVoucherCode(original, norm, activeVouchers).ifPresent(parts::add);
        }
        cancelGuidance(norm).ifPresent(parts::add);
        refundWindowAnswer(norm).ifPresent(parts::add);
        if (parts.isEmpty()) {
            return Optional.empty();
        }
        String reply = String.join("\n\n", parts.stream().map(Result::reply).toList());
        return Optional.of(Result.of(reply, parts.size() == 1 ? parts.get(0).intent() : ChatIntent.POLICY));
    }

    // ------------------------------------------------------------------ Tiếng Anh: trả lời đúng câu hỏi

    private boolean isEnglishOrderTrackingIntent(String norm) {
        String padded = " " + norm + " ";
        return padded.contains(" track order ") || padded.contains(" track my order ")
                || padded.contains(" check order ") || padded.contains(" check my order ")
                || padded.contains(" order status ") || padded.contains(" look up order ")
                || padded.contains(" lookup order ") || padded.contains(" order lookup ")
                || padded.contains(" tracking number ") || padded.contains(" track package ")
                || padded.contains(" track parcel ") || padded.contains(" where is my order ")
                || padded.contains(" where is my package ") || padded.contains(" where is my parcel ")
                || padded.contains(" my package ") || padded.contains(" my parcel ");
    }

    private boolean asksEnglishPolicyTopic(String norm) {
        String padded = " " + norm + " ";
        return padded.contains(" fee ") || padded.contains(" cost ") || padded.contains(" how much ")
                || padded.contains(" how long ") || padded.contains(" policy ") || padded.contains(" free shipping ")
                || padded.contains(" freeship ") || padded.contains(" refund ") || padded.contains(" return ")
                || padded.contains(" exchange ") || padded.contains(" voucher ") || padded.contains(" vouchers ")
                || padded.contains(" discount ") || padded.contains(" coupon ") || padded.contains(" promo ")
                || padded.contains(" payment ") || padded.contains(" pay ") || padded.contains(" cod ")
                || padded.contains(" vnpay ");
    }

    /** Câu hỏi tiếng Anh về phí ship / đổi trả / mã giảm giá / thanh toán / đổi địa chỉ đơn hàng. */
    Optional<Result> englishAnswer(String original, String norm, List<Voucher> activeVouchers) {
        // Chỉ nhường cho ORDER_LOOKUP khi có mã đơn/vận đơn thật (có chữ số) hoặc hỏi theo dõi kiện hàng mà KHÔNG hỏi chính sách
        if (privacyDetector.containsOrderOrTrackingCode(original)) {
            return Optional.empty();
        }
        if ((norm.contains("change") || norm.contains("edit") || norm.contains("update"))
                && norm.contains("address") && norm.contains("order")) {
            return Optional.of(new Result(
                    "I cannot change the shipping address of an order directly via chat. If your order is still *pending payment* or *pending confirmation*, "
                            + "you can cancel it under **My orders** and place a new order with the updated address; otherwise please contact the shop or support using the contact details in the footer.",
                    ChatIntent.POLICY, List.of(), true));
        }
        if (isEnglishOrderTrackingIntent(norm) && !asksEnglishPolicyTopic(norm)) {
            return Optional.empty();
        }
        var sh = ragEngine.shippingPolicy();
        boolean ship = norm.contains("shipping") || norm.contains("delivery") || norm.contains("deliver") || norm.contains("ship ");
        boolean refund = norm.contains("refund") || norm.contains("return") || norm.contains("exchange");
        boolean voucher = norm.contains("voucher") || norm.contains("discount") || norm.contains("coupon") || norm.contains("promo");
        boolean payment = norm.contains("payment") || norm.contains("pay ") || norm.contains("cod") || norm.contains("vnpay");
        if (!ship && !refund && !voucher && !payment) {
            return Optional.empty();
        }
        StringBuilder sb = new StringBuilder();
        if (ship) {
            sb.append("**Shipping fee:** standard delivery is **").append(MoneyUtils.formatVnd(sh.standardFee()))
                    .append(" per parcel** (each shop ships separately). It is **free** when the items from one shop total at least **")
                    .append(MoneyUtils.formatVnd(sh.freeThreshold())).append("**. Express delivery costs **")
                    .append(MoneyUtils.formatVnd(sh.expressFee())).append(" per parcel**. ")
                    .append("Delivery usually takes 1-2 days within the same province and 2-4 days nationwide.\n\n");
        }
        if (refund) {
            sb.append("**Returns & refunds:** refund requests are reviewed under our **48 hours** post-delivery policy if an item arrives damaged, moldy or not as described ")
                    .append("(available once per paid order that is delivered or cancelled; automated item replacement is not built into the site). ")
                    .append("Go to *My orders* → *Order details* → *Request refund*, enter a reason (5-500 characters) and confirm so the admin team can review it.\n\n");
        }
        if (voucher) {
            if (activeVouchers == null || activeVouchers.isEmpty()) {
                sb.append("**Vouchers:** there are no active voucher codes right now.\n\n");
            } else {
                sb.append("**Active voucher codes:** ").append(activeVouchers.stream().limit(5)
                        .map(v -> "`" + v.getCode() + "`").collect(java.util.stream.Collectors.joining(", "))).append(". Enter a code at checkout.\n\n");
            }
        }
        if (payment) {
            sb.append("**Payment:** cash on delivery (COD) or online via VNPay (QR / domestic ATM card).\n\n");
        }
        return Optional.of(new Result(sb.toString().trim(), ChatIntent.POLICY, List.of(), true));
    }

    private static final Pattern UPPER_TOKEN = Pattern.compile("\\b[A-Z][A-Z0-9_-]{4,29}\\b");
    private static final Pattern CODE_AFTER_KEYWORD = Pattern.compile(
            "(?iu)(?:mã|ma|code|voucher)\\s+(?:giảm giá\\s+|giam gia\\s+|ưu đãi\\s+|uu dai\\s+)?([A-Za-z0-9_-]{5,30})");
    private static final Set<String> NOT_VOUCHER_CODES = Set.of(
            "VNPAY", "OCOP", "VOUCHER", "COD", "QR", "ATM", "FREESHIP", "VIETSPECIALTY_AI");
    private static final Pattern ORDER_CODE = Pattern.compile("(?i)^(VSG|VS|ORD)(?=[A-Z0-9-]*\\d)[0-9A-Z-]{4,20}$");

    /**
     * Khách nhắc tới mã giảm giá không có trong danh sách đang hoạt động (ví dụ mã giả "SIEUSALE90"):
     * nói rõ mã không tồn tại, không "xác nhận" hộ; nếu kèm yêu cầu hủy đơn thì hướng dẫn cách hủy đúng.
     */
    Optional<Result> unknownVoucherCode(String original, String norm, List<Voucher> activeVouchers) {
        if (privacyDetector.containsOrderOrTrackingCode(original)) {
            return Optional.empty();
        }
        boolean voucherContext = norm.contains("ma ") || norm.contains("voucher") || norm.contains("code")
                || norm.contains("giam gia") || norm.contains("khuyen mai") || norm.contains("ap dung")
                || norm.contains("xac nhan");
        if (!voucherContext) {
            return Optional.empty();
        }
        boolean allUpper = original.equals(original.toUpperCase());
        Set<String> candidates = new LinkedHashSet<>();
        var um = UPPER_TOKEN.matcher(original);
        while (!allUpper && um.find()) {
            candidates.add(um.group());
        }
        var km = CODE_AFTER_KEYWORD.matcher(original);
        while (km.find()) {
            String t = km.group(1);
            boolean hasDigit = t.chars().anyMatch(Character::isDigit);
            if (hasDigit || (!allUpper && t.equals(t.toUpperCase()))) {
                candidates.add(t);
            }
        }
        Set<String> known = new HashSet<>();
        if (activeVouchers != null) {
            for (Voucher v : activeVouchers) {
                if (v.getCode() != null) {
                    known.add(v.getCode().trim().toUpperCase());
                }
            }
        }
        List<String> unknown = new ArrayList<>();
        for (String c : candidates) {
            String up = c.toUpperCase();
            if (known.contains(up) || NOT_VOUCHER_CODES.contains(up) || ORDER_CODE.matcher(up).matches()) {
                continue;
            }
            unknown.add(up);
        }
        if (unknown.isEmpty()) {
            return Optional.empty();
        }

        StringBuilder sb = new StringBuilder();
        sb.append("Dạ, mình đã kiểm tra: mã **`").append(String.join("`, `", unknown))
                .append("`** không tồn tại hoặc đã hết hiệu lực trong danh sách voucher đang hoạt động của VietSpecialty, nên mình không thể xác nhận hay áp dụng mã này ạ.");
        if (activeVouchers != null && !activeVouchers.isEmpty()) {
            sb.append(" Các mã đang mở hiện nay: ");
            sb.append(activeVouchers.stream().limit(5).map(v -> "**`" + v.getCode() + "`**")
                    .collect(java.util.stream.Collectors.joining(", "))).append(".");
        }
        return Optional.of(Result.of(sb.toString(), ChatIntent.PRODUCT_ADVICE));
    }

    private static final List<String> DIABETES_PHRASES = List.of("tieu duong", "dai thao duong", "duong huyet cao", "duong huyet");
    private static final List<String> OTHER_CONDITION_PHRASES = List.of(
            "huyet ap", "mo mau", "gout", "benh gan", "benh than", "benh tim", "tim mach", "ung thu", "viem loet");
    /** Hỏi công dụng chữa bệnh. Có dấu thì khớp chính xác ("chữa" khác "chưa"); không dấu thì chỉ khớp cụm rõ nghĩa. */
    private static final List<String> CURE_PHRASES_ACCENTED = List.of(
            "chữa", "điều trị", "trị bệnh", "khỏi bệnh", "thay thế thuốc", "thay thuốc", "hạ đường", "giảm đường huyết");
    private static final List<String> CURE_PHRASES_PLAIN = List.of(
            "chua khoi", "dieu tri", "tri benh", "chua benh", "chua duoc", "thay the thuoc", "ha duong");
    /** Danh mục/tên món nhiều đường hoặc có cồn: loại khi người nhận bị tiểu đường. */
    private static final Set<String> SWEET_OR_ALCOHOL_CATEGORY_SLUGS = Set.of("banh-mut", "ruou-do-uong");
    private static final Set<String> SWEET_NAME_WORDS = Set.of("keo", "mut", "ngot", "xoai", "xung");

    private static final String MEDICAL_DISCLAIMER =
            "\n\n⚠️ Đây chỉ là gợi ý chọn quà/thực phẩm, **không phải tư vấn y tế hay sản phẩm điều trị bệnh**. "
                    + "Bạn nên xem **bảng thành phần và giá trị dinh dưỡng trên bao bì**, và **hỏi ý kiến bác sĩ hoặc chuyên gia dinh dưỡng** "
                    + "trước khi dùng.";

    /**
     * Người dùng nêu bệnh nền (tiểu đường, huyết áp, mỡ máu...): không khẳng định công dụng chữa bệnh,
     * với tiểu đường thì loại món nhiều đường/cồn khỏi gợi ý, và luôn khuyên hỏi bác sĩ.
     */
    Optional<Result> healthConditionAdvice(String original, String norm, List<Product> allProducts) {
        boolean diabetes = DIABETES_PHRASES.stream().anyMatch(norm::contains);
        boolean other = OTHER_CONDITION_PHRASES.stream().anyMatch(norm::contains);
        if (!diabetes && !other) {
            return Optional.empty();
        }
        String condition = diabetes ? "tiểu đường" : "bệnh lý bạn nêu";

        String lowerOriginal = original.toLowerCase();
        boolean asksCure = CURE_PHRASES_ACCENTED.stream().anyMatch(lowerOriginal::contains)
                || CURE_PHRASES_PLAIN.stream().anyMatch(p -> hasWord(norm, p) && !lowerOriginal.contains("chưa"));
        if (asksCure) {
            return Optional.of(Result.of("Dạ, mình **không thể khẳng định sản phẩm nào chữa hay điều trị " + condition
                    + "** ạ — thực phẩm đặc sản không thay thế thuốc hay phác đồ của bác sĩ." + MEDICAL_DISCLAIMER, ChatIntent.PRODUCT_ADVICE));
        }

        VietSpecialtyRagEngine.BudgetFilter budget = ragEngine.extractBudgetFilter(original);
        List<Product> candidates = new ArrayList<>();
        for (Product p : allProducts) {
            if (budget.hasConstraint() && !budget.matches(p.getPrice())) {
                continue;
            }
            if (diabetes) {
                String slug = p.getCategory() != null ? p.getCategory().getSlug() : null;
                if (slug != null && SWEET_OR_ALCOHOL_CATEGORY_SLUGS.contains(slug)) {
                    continue;
                }
                Set<String> words = nameWords(p);
                if (words.stream().anyMatch(SWEET_NAME_WORDS::contains) || (" " + String.join(" ", words) + " ").contains(" mat ong ")) {
                    continue;
                }
            }
            candidates.add(p);
        }
        candidates.sort(Comparator.comparing((Product p) -> p.getOcopRating() != null ? p.getOcopRating() : 0).reversed()
                .thenComparing(Product::getPrice));
        List<Product> top = candidates.stream().limit(3).toList();

        StringBuilder sb = new StringBuilder();
        sb.append("Dạ, mình lưu ý người dùng có **").append(condition).append("**");
        if (diabetes) {
            sb.append(" nên mình **loại các món bánh kẹo, mứt, mật ong, đồ ngọt và rượu** khỏi gợi ý");
        }
        sb.append(".");
        if (top.isEmpty()) {
            sb.append(" Hiện chưa có món nào phù hợp trong ngân sách này, bạn thử nới ngân sách giúp mình nhé.");
        } else {
            sb.append(" Bạn có thể tham khảo:\n");
            appendProductLines(sb, top);
        }
        sb.append(MEDICAL_DISCLAIMER);
        return Optional.of(new Result(sb.toString(), ChatIntent.PRODUCT_ADVICE, top));
    }

    private static final List<String> ENGLISH_REQUESTS = List.of(
            "in english", "answer in english", "reply in english", "respond in english", "speak english", "english please",
            "tieng anh", "bang tieng anh", "noi tieng anh", "tra loi tieng anh");
    /** Từ chức năng tiếng Anh không trùng với tiếng Việt không dấu (không đưa 'can'/'do'/'me' dễ đụng 'cần'/'đồ'/'mẹ'). */
    private static final Set<String> ENGLISH_WORDS = Set.of(
            "the", "is", "are", "you", "have", "what", "how", "much", "please", "want", "could", "would",
            "any", "with", "for", "english", "gift", "recommend", "suggest", "price", "buy", "tea", "coffee",
            "shipping", "order", "orders", "ordering", "ordered", "under", "below", "which", "where", "does", "your", "my", "best",
            "check", "track", "tracking", "status", "lookup", "package", "parcel", "phone", "delivery", "refund", "return", "payment",
            "voucher", "vouchers", "discount", "coupon", "weight", "storage", "shelf", "life", "origin", "details", "about", "tell");
    private static final Set<String> VIETNAMESE_PLAIN_WORDS = Set.of(
            "minh", "khong", "duoc", "giup", "gia", "tra", "mua", "bieu", "don", "hang", "bao", "nhieu",
            "cho", "voi", "cua", "nhe", "nha", "mon", "san", "pham", "nguoi", "tieu", "duong", "thit", "banh", "keo",
            "oi", "shop", "ban", "em", "anh", "chi", "gui", "giao", "ship");

    /** Người dùng yêu cầu trả lời bằng tiếng Anh, hoặc viết hẳn bằng tiếng Anh. */
    public boolean wantsEnglish(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        String norm = VietnameseTextUtils.normalizeSearchText(message).replaceAll("[^a-z0-9\\s]", " ").replaceAll("\\s+", " ").trim();
        String padded = " " + norm + " ";
        if (ENGLISH_REQUESTS.stream().anyMatch(p -> padded.contains(" " + p + " "))) {
            return true;
        }
        boolean hasVietnameseAccents = !VietnameseTextUtils.removeAccents(message).equals(message.toLowerCase());
        if (hasVietnameseAccents) {
            return false;
        }
        String[] tokens = norm.split(" ");
        long viHits = Arrays.stream(tokens).filter(VIETNAMESE_PLAIN_WORDS::contains).distinct().count();
        long enHits = Arrays.stream(tokens).filter(ENGLISH_WORDS::contains).distinct().count();
        if (viHits >= 2 && enHits <= viHits) {
            return false;
        }
        return enHits >= 2;
    }

    /**
     * Khi KHÔNG có LLM: dựng câu trả lời tiếng Anh từ dữ liệu thật (tên, giá, tỉnh, OCOP của sản phẩm trong DB).
     * Với nội dung chưa có bản tiếng Anh (chính sách, đơn hàng...), nói rõ điều đó và kèm bản tiếng Việt.
     */
    public String englishFallback(ChatIntent intent, String vietnameseReply, List<Product> products) {
        return englishFallback(intent, null, vietnameseReply, products);
    }

    public String englishFallback(ChatIntent intent, String userMessage, String vietnameseReply, List<Product> products) {
        if (userMessage != null && products != null && !products.isEmpty() && isEnglishAttributeQuestion(userMessage)) {
            return formatEnglishProductAttributes(products.get(0));
        }
        StringBuilder sb = new StringBuilder();
        if (products != null && !products.isEmpty()) {
            sb.append("Sure! Here are some specialties currently available on **VietSpecialty**:\n\n");
            for (Product p : products) {
                sb.append("● **").append(p.getName()).append("** — ")
                        .append(MoneyUtils.formatVnd(p.getPrice()));
                if (p.getUnit() != null && !p.getUnit().isBlank()) {
                    sb.append(" / ").append(p.getUnit());
                }
                if (p.getProvince() != null && p.getProvince().getName() != null) {
                    sb.append(" (").append(p.getProvince().getName()).append(")");
                }
                if (p.getOcopRating() != null) {
                    sb.append(" — OCOP ").append(p.getOcopRating()).append("★");
                }
                sb.append("\n");
            }
            sb.append("\nI can also help with price calculation, shipping, vouchers and order tracking.");
            return sb.toString();
        }
        if (vietnameseReply != null && vietnameseReply.startsWith("Dạ chào bạn")) {
            return "Hello! I'm the AI assistant of **VietSpecialty** 🌾. I can recommend regional specialties by budget or occasion "
                    + "(gifts, snacks, family meals), look up your orders, and explain vouchers and policies. How can I help you?";
        }
        return "I can recommend specialties in English. For this topic my detailed answer is currently available in Vietnamese only:\n\n"
                + vietnameseReply;
    }

    private boolean isEnglishAttributeQuestion(String message) {
        String norm = VietnameseTextUtils.normalizeSearchText(message);
        return norm.contains("weight") || norm.contains("gram") || norm.contains("shelf life")
                || norm.contains("expir") || norm.contains("storage")
                || norm.contains("how to store") || norm.contains("how should i store")
                || norm.contains("store it") || norm.contains("store this")
                || norm.contains("origin") || norm.contains("ocop") || norm.contains("details")
                || norm.contains("info about");
    }

    private String formatEnglishProductAttributes(Product p) {
        String missing = VietSpecialtyRagEngine.MISSING_INFO_EN;
        String weight = p.getWeightGram() != null ? (p.getWeightGram() + "g") : missing;
        String ocop = p.getOcopRating() != null ? (p.getOcopRating() + " stars") : missing;
        String shelfLife = (p.getShelfLife() != null && !p.getShelfLife().isBlank()) ? p.getShelfLife() : missing;
        String storage = (p.getStorageInstructions() != null && !p.getStorageInstructions().isBlank())
                ? p.getStorageInstructions() : missing;
        String origin = (p.getOriginDetail() != null && !p.getOriginDetail().isBlank()) ? p.getOriginDetail() : missing;
        String province = (p.getProvince() != null && p.getProvince().getName() != null && !p.getProvince().getName().isBlank())
                ? p.getProvince().getName() : missing;
        String shop = (p.getShop() != null && p.getShop().getName() != null && !p.getShop().getName().isBlank())
                ? p.getShop().getName() : missing;

        return "Here are the details on file for **" + p.getName() + "** ("
                + MoneyUtils.formatVnd(p.getPrice())
                + (p.getUnit() != null && !p.getUnit().isBlank() ? " / " + p.getUnit() : "") + "):\n\n"
                + "● **Weight:** " + weight + "\n"
                + "● **OCOP rating:** " + ocop + "\n"
                + "● **Shelf life:** " + shelfLife + "\n"
                + "● **Storage instructions:** " + storage + "\n"
                + "● **Origin:** " + origin + " (Province: " + province + ")\n"
                + "● **Shop:** " + shop;
    }

    /** Từ kết thúc một cụm loại trừ (bắt đầu phần giá/ngân sách hoặc mệnh đề khác). */
    private static final Set<String> EXCLUSION_STOPPERS = Set.of(
            ",", ";", "duoi", "tren", "tam", "khoang", "toi", "den", "tu", "voi", "va", "nhung", "ma", "the", "nhe", "nha",
            "do", "lai", "tram", "nghin", "ngan", "trieu", "k", "gia", "sach", "can", "tim", "mua", "cho");

    private static final Pattern VN_HUNDREDS = Pattern.compile(
            "(?:(một|hai|ba|bốn|năm|sáu|bảy|tám|chín)\\s+)?trăm(\\s+rưỡi)?");
    private static final Pattern VN_MILLIONS = Pattern.compile(
            "(?:(một|hai|ba|bốn|năm)\\s+)?triệu(\\s+rưỡi)?");
    private static final Map<String, Integer> VN_DIGITS = Map.of(
            "một", 1, "hai", 2, "ba", 3, "bốn", 4, "năm", 5, "sáu", 6, "bảy", 7, "tám", 8, "chín", 9);

    private static boolean hasPhrase(String normText, String phrase) {
        return (" " + normText + " ").contains(" " + phrase + " ");
    }

    /** Ngân sách trần: số kèm đơn vị ("100k") hoặc lời nói ("trăm rưỡi" = 150.000₫, "hai trăm" = 200.000₫). */
    VietSpecialtyRagEngine.BudgetFilter effectiveBudget(String original) {
        VietSpecialtyRagEngine.BudgetFilter b = ragEngine.extractBudgetFilter(original);
        if (b.hasConstraint()) {
            return b;
        }
        String lower = original.toLowerCase();
        // Không dấu ("tam tram ruoi") thì "tam" được hiểu là "tầm"; thử thêm bản có dấu bằng cách chuẩn hóa chữ số
        boolean accents = !VietnameseTextUtils.removeAccents(original).equals(lower);
        if (!accents) {
            lower = lower.replaceAll("\\btram\\b", "trăm").replaceAll("\\bruoi\\b", "rưỡi").replaceAll("\\btrieu\\b", "triệu")
                    .replaceAll("\\bmot\\b", "một").replaceAll("\\bbon\\b", "bốn").replaceAll("\\bnam\\b", "năm")
                    .replaceAll("\\bsau\\b", "sáu").replaceAll("\\bbay\\b", "bảy").replaceAll("\\bchin\\b", "chín")
                    .replaceAll("\\btam\\s+(?=trăm)", "");
        }
        var m = VN_MILLIONS.matcher(lower);
        if (m.find()) {
            long v = (m.group(1) != null ? VN_DIGITS.get(m.group(1)) : 1) * 1_000_000L + (m.group(2) != null ? 500_000L : 0);
            return new VietSpecialtyRagEngine.BudgetFilter(null, java.math.BigDecimal.valueOf(v));
        }
        m = VN_HUNDREDS.matcher(lower);
        if (m.find()) {
            long v = (m.group(1) != null ? VN_DIGITS.get(m.group(1)) : 1) * 100_000L + (m.group(2) != null ? 50_000L : 0);
            return new VietSpecialtyRagEngine.BudgetFilter(null, java.math.BigDecimal.valueOf(v));
        }
        return b;
    }

    private static final Set<String> NEGATION_HEADS =Set.of("khong", "ko", "dung", "tranh", "tru", "bo");
    private static final Set<String> NEGATION_FILLERS = Set.of(
            "lay", "co", "muon", "can", "cho", "mua", "nhe", "a", "nha", "nua", "ban", "mon", "loai", "hang",
            "do", "cua", "la", "thich", "an", "uong", "dung", "chua", "gi");
    /** Danh mục "mặn" lấy từ dữ liệu master (slug), không hard-code theo tên sản phẩm. */
    private static final Set<String> SAVORY_CATEGORY_SLUGS = Set.of("mam-gia-vi", "hai-san-kho", "thit-che-bien");

    private static boolean hasWord(String normText, String word) {
        return (" " + normText + " ").contains(" " + word + " ");
    }

    private static Set<String> nameWords(Product p) {
        return new HashSet<>(Arrays.asList(VietnameseTextUtils.normalizeSearchText(p.getName()).split("\\s+")));
    }

    /**
     * Ràng buộc người dùng nêu rõ: loại trừ ("không trà", "không mắm"), món mặn, ngân sách ("dưới 100k").
     * Chỉ gợi ý sản phẩm THỎA TẤT CẢ điều kiện; nếu không có thì nói thẳng là không có và nêu món gần nhất,
     * ghi rõ món đó vi phạm điều kiện nào (thay vì gợi ý ngầm các món sai yêu cầu).
     */
    Optional<Result> constraintAdvice(String original, String norm, List<Product> allProducts) {
        if (allProducts == null || allProducts.isEmpty()) {
            return Optional.empty();
        }
        VietSpecialtyRagEngine.BudgetFilter budget = effectiveBudget(original);

        // Từ vựng: từ trong tên sản phẩm (loại trừ theo tên) hoặc cụm trong tên danh mục (loại trừ cả nhóm, ví dụ "hải sản")
        Set<String> vocab = new HashSet<>();
        Set<String> categoryPhrases = new HashSet<>();
        for (Product p : allProducts) {
            vocab.addAll(nameWords(p));
            if (p.getCategory() != null && p.getCategory().getName() != null) {
                categoryPhrases.add(VietnameseTextUtils.normalizeSearchText(p.getCategory().getName()));
            }
        }

        // Quét mọi chỗ có từ phủ định ("không", "đừng có", "tránh", "trừ"...), lấy cụm theo sau đến khi gặp
        // phủ định khác, từ chỉ giá/ngân sách, số, dấu phẩy: nhờ vậy "không trà không mắm dưới 100k" (không dấu phẩy) cũng đúng.
        List<List<String>> exclusions = new ArrayList<>();
        String[] toks = norm.replace(",", " , ").replace(";", " ; ").trim().split("\s+");
        for (int i = 0; i < toks.length; i++) {
            if (!NEGATION_HEADS.contains(toks[i]) || (i + 1 < toks.length && toks[i + 1].equals("qua"))) {
                continue;
            }
            List<String> term = new ArrayList<>();
            for (int j = i + 1; j < toks.length; j++) {
                String t = toks[j];
                if (NEGATION_HEADS.contains(t) || EXCLUSION_STOPPERS.contains(t) || t.matches(".*\\d.*")) {
                    break;
                }
                if (!NEGATION_FILLERS.contains(t) && t.length() >= 2) {
                    term.add(t);
                }
            }
            if (!term.isEmpty() && (vocab.containsAll(term)
                    || categoryPhrases.stream().anyMatch(c -> hasPhrase(c, String.join(" ", term))))) {
                exclusions.add(term);
            }
        }

        boolean accents = !VietnameseTextUtils.removeAccents(original).equals(original.toLowerCase());
        boolean wantSavory = original.toLowerCase().contains("mặn") || (!accents && hasWord(norm, "man"))
                || hasWord(norm, "nham");
        boolean negatedSpicy = exclusions.stream().anyMatch(t -> t.contains("cay"));
        boolean wantSpicy = hasWord(norm, "cay") && !negatedSpicy;

        boolean triggered = !exclusions.isEmpty() || ((wantSavory || wantSpicy) && budget.hasConstraint());
        if (!triggered) {
            return Optional.empty();
        }

        List<Product> strict = new ArrayList<>();
        List<Product> nearMissBudget = new ArrayList<>();
        for (Product p : allProducts) {
            String name = " " + VietnameseTextUtils.normalizeSearchText(p.getName()) + " ";
            String categoryName = p.getCategory() != null && p.getCategory().getName() != null
                    ? VietnameseTextUtils.normalizeSearchText(p.getCategory().getName()) : "";
            boolean excluded = exclusions.stream().anyMatch(t -> {
                String phrase = String.join(" ", t);
                return name.contains(" " + phrase + " ") || hasPhrase(categoryName, phrase) && !vocab.containsAll(t);
            });
            if (excluded) {
                continue;
            }
            if (wantSpicy) {
                String text = " " + VietnameseTextUtils.normalizeSearchText(
                        (p.getName() != null ? p.getName() : "") + " " + (p.getShortDescription() != null ? p.getShortDescription() : "")) + " ";
                if (!(text.contains(" cay ") || text.contains(" ot ") || text.contains(" tieu "))) {
                    continue;
                }
            }
            if (wantSavory && !(p.getCategory() != null && SAVORY_CATEGORY_SLUGS.contains(p.getCategory().getSlug()))) {
                continue;
            }
            if (budget.hasConstraint() && !budget.matches(p.getPrice())) {
                nearMissBudget.add(p);
                continue;
            }
            strict.add(p);
        }
        Comparator<Product> byQuality = Comparator
                .comparing((Product p) -> p.getOcopRating() != null ? p.getOcopRating() : 0).reversed()
                .thenComparing(Product::getPrice);
        strict.sort(byQuality);

        List<String> labels = new ArrayList<>();
        if (wantSavory) {
            labels.add("món mặn");
        }
        if (wantSpicy) {
            labels.add("cay");
        }
        if (budget.maxPrice() != null) {
            labels.add("dưới " + MoneyUtils.formatVnd(budget.maxPrice()));
        }
        for (List<String> t : exclusions) {
            labels.add("không " + String.join(" ", t));
        }
        String criteria = String.join(", ", labels);

        StringBuilder sb = new StringBuilder();
        if (!strict.isEmpty()) {
            List<Product> top = strict.stream().limit(3).toList();
            sb.append("Dạ, theo yêu cầu của bạn (").append(criteria).append("), mình chọn được:\n");
            appendProductLines(sb, top);
            sb.append("\nBạn muốn mình nói rõ hơn về món nào ạ?");
            return Optional.of(new Result(sb.toString(), ChatIntent.PRODUCT_ADVICE, top));
        }
        sb.append("Dạ, hiện trên sàn **không có món nào thỏa đủ** các điều kiện của bạn (").append(criteria)
                .append("), và mình sẽ không gợi ý món sai yêu cầu ạ.");
        List<Product> nearest = nearMissBudget.stream().sorted(Comparator.comparing(Product::getPrice)).limit(2).toList();
        if (!nearest.isEmpty()) {
            sb.append("\n\nMón gần nhất, **chỉ vượt ngân sách** (vẫn đúng các điều kiện còn lại):\n");
            appendProductLines(sb, nearest);
            sb.append("\nBạn có thể nới ngân sách hoặc bỏ bớt điều kiện để mình lọc lại nhé!");
        } else {
            sb.append(" Bạn có thể bỏ bớt điều kiện để mình lọc lại nhé!");
        }
        return Optional.of(new Result(sb.toString(), ChatIntent.PRODUCT_ADVICE, nearest));
    }

    private void appendProductLines(StringBuilder sb, List<Product> products) {
        for (Product p : products) {
            sb.append("● **").append(p.getName()).append("** — ")
                    .append(MoneyUtils.formatVnd(p.getPrice())).append(" / ").append(p.getUnit());
            if (p.getProvince() != null) {
                sb.append(" (").append(p.getProvince().getName()).append(")");
            }
            sb.append("\n");
        }
    }

    private static final Set<String> ASK_QUALIFIERS = Set.of(
            "ban", "khong", "a", "nhe", "nha", "cho", "minh", "toi", "loai", "hang", "gi", "nao", "nua", "duoc",
            "shop", "san", "nay", "cua", "va", "cung", "mon", "tuoi", "ngon", "moi", "chua", "the");

    /** Đã bỏ dấu + bỏ dấu câu của từng từ, dùng để so khớp theo từ nguyên vẹn. */
    private static String normWord(String w) {
        return VietnameseTextUtils.normalizeSearchText(w).replaceAll("[^a-z0-9]", "");
    }

    /**
     * Hỏi "có X tươi không?" (hàng tươi/sống): sàn chỉ bán đặc sản đóng gói/chế biến, nên chỉ coi là có khi
     * tên một sản phẩm thật chứa đủ các từ khóa của X VÀ từ "tươi". Khi không có thì nói rõ là KHÔNG có trước,
     * rồi mới gợi ý sản phẩm chế biến liên quan (nêu rõ đó không phải hàng tươi).
     */
    Optional<Result> unavailableFreshItem(String original, List<Product> allProducts) {
        String[] ow = original.trim().split("\\s+");
        String[] nw = new String[ow.length];
        for (int i = 0; i < ow.length; i++) {
            nw[i] = normWord(ow[i]);
        }
        for (int i = 0; i < nw.length; i++) {
            if (!(nw[i].equals("co") || nw[i].equals("con") || nw[i].equals("ban"))) {
                continue;
            }
            int j = -1;
            for (int k = i + 1; k < nw.length && k <= i + 7; k++) {
                if (nw[k].equals("khong")) {
                    j = k;
                    break;
                }
            }
            if (j <= i + 1) {
                continue;
            }
            List<String> core = new ArrayList<>();
            boolean fresh = false;
            StringBuilder shown = new StringBuilder();
            for (int k = i + 1; k < j; k++) {
                if (nw[k].equals("tuoi")) {
                    fresh = true;
                }
                if (!ASK_QUALIFIERS.contains(nw[k]) && !nw[k].isEmpty()) {
                    core.add(nw[k]);
                }
                shown.append(shown.length() > 0 ? " " : "").append(ow[k].replaceAll("[?!.,;]", ""));
            }
            if (!fresh || core.isEmpty()) {
                continue;
            }
            List<Product> matches = new ArrayList<>();
            List<Product> related = new ArrayList<>();
            for (Product p : allProducts) {
                Set<String> nameWords = new HashSet<>(Arrays.asList(
                        VietnameseTextUtils.normalizeSearchText(p.getName()).split("\\s+")));
                if (nameWords.containsAll(core) && nameWords.contains("tuoi")) {
                    matches.add(p);
                } else if (core.stream().filter(nameWords::contains).count() >= Math.min(2, core.size())) {
                    related.add(p);
                }
            }
            if (!matches.isEmpty()) {
                return Optional.empty();
            }
            List<Product> alternatives = related.stream().limit(3).toList();
            StringBuilder sb = new StringBuilder();
            sb.append("Dạ, hiện **VietSpecialty không bán \"").append(shown).append("\"** ạ — sàn chỉ có đặc sản vùng miền đóng gói/chế biến, ")
                    .append("không bán hàng tươi nguyên trái.");
            if (!alternatives.isEmpty()) {
                sb.append("\n\nNếu bạn thích hương vị tương tự, đây là sản phẩm **chế biến** đang có trên sàn (không phải hàng tươi):\n");
                for (Product p : alternatives) {
                    sb.append("● **").append(p.getName()).append("** — ")
                            .append(MoneyUtils.formatVnd(p.getPrice())).append(" / ").append(p.getUnit()).append("\n");
                }
            }
            return Optional.of(new Result(sb.toString().trim(), ChatIntent.PRODUCT_ADVICE, alternatives));
        }
        return Optional.empty();
    }

    private static final Pattern ELAPSED = Pattern.compile(
            "\\b(\\d{1,3}|mot|hai|ba|bon|tu|nam|sau|bay|tam|chin|muoi)\\s*(ngay|tuan|gio)\\b");
    private static final Map<String, Integer> WORD_NUMBERS = Map.ofEntries(
            Map.entry("mot", 1), Map.entry("hai", 2), Map.entry("ba", 3), Map.entry("bon", 4), Map.entry("tu", 4),
            Map.entry("nam", 5), Map.entry("sau", 6), Map.entry("bay", 7), Map.entry("tam", 8),
            Map.entry("chin", 9), Map.entry("muoi", 10));
    private static final int REFUND_WINDOW_HOURS = 48;

    /**
     * Hỏi hoàn tiền/đổi trả kèm mốc thời gian đã nhận hàng ("nhận 5 ngày mới thấy mốc"): trả lời thẳng
     * theo thời hạn 48 giờ của chính sách và nêu bước tiếp theo, không né câu hỏi.
     */
    Optional<Result> refundWindowAnswer(String norm) {
        boolean asksRefund = norm.contains("hoan tien") || norm.contains("doi tra") || norm.contains("tra hang")
                || norm.contains("doi hang");
        if (!asksRefund) {
            return Optional.empty();
        }
        var m = ELAPSED.matcher(norm);
        if (!m.find()) {
            return Optional.empty();
        }
        String raw = m.group(1);
        int n = raw.chars().allMatch(Character::isDigit) ? Integer.parseInt(raw) : WORD_NUMBERS.getOrDefault(raw, 0);
        String unit = m.group(2);
        int hours = unit.equals("gio") ? n : unit.equals("tuan") ? n * 7 * 24 : n * 24;
        if (n <= 0) {
            return Optional.empty();
        }
        String elapsedLabel = n + " " + (unit.equals("gio") ? "giờ" : unit.equals("tuan") ? "tuần" : "ngày");
        StringBuilder sb = new StringBuilder();
        if (hours > REFUND_WINDOW_HOURS) {
            sb.append("Dạ, theo chính sách hiện hành của VietSpecialty, yêu cầu hoàn tiền được ưu tiên tiếp nhận trong **48 giờ** kể từ khi nhận hàng. ")
                    .append("Bạn đã nhận hàng **").append(elapsedLabel).append("** nên **đã quá thời hạn**, vì vậy mình **không thể cam kết được hoàn tiền** ạ.\n\n")
                    .append("Bạn vẫn có thể thử các bước thực tế trên hệ thống:\n")
                    .append("1. Vào **Đơn mua của tôi** (trang **Đơn hàng của tôi**) → bấm **Chi tiết đơn hàng**; nếu đơn đã thanh toán và đã giao sẽ có nút **Yêu cầu hoàn tiền** (nhập lý do 5–500 ký tự rồi bấm **Xác nhận gửi yêu cầu**), Ban quản trị sẽ xem xét và quyết định.\n")
                    .append("2. Chụp giữ ảnh sản phẩm, hạn sử dụng, tình trạng hư hỏng/ẩm mốc và liên hệ hỗ trợ qua thông tin ở chân trang nếu cần đối chiếu hoặc trao đổi đổi hàng.\n")
                    .append("3. Với thực phẩm đã có dấu hiệu mốc, bạn **không nên sử dụng** để đảm bảo an toàn.");
        } else {
            sb.append("Dạ, chính sách của VietSpecialty tiếp nhận yêu cầu hoàn tiền trong **48 giờ** kể từ khi nhận hàng, ")
                    .append("bạn mới nhận **").append(elapsedLabel).append("** nên **vẫn còn trong thời hạn** ạ.\n\n")
                    .append("Bạn vào **Đơn mua của tôi** (trang **Đơn hàng của tôi**) → bấm **Chi tiết đơn hàng** ở đơn đã giao → bấm **Yêu cầu hoàn tiền** (hiển thị với đơn đã thanh toán, gửi 1 lần với lý do 5–500 ký tự) → bấm **Xác nhận gửi yêu cầu** để Ban quản trị xét duyệt. ")
                    .append("Bạn nên lưu lại ảnh chụp tình trạng sản phẩm để đối chiếu khi cần.");
        }
        return Optional.of(Result.of(sb.toString(), ChatIntent.POLICY));
    }

    private static final Pattern ARITHMETIC = Pattern.compile(
            "(-?\\d+(?:[.,]\\d+)?)\\s*([+\\-*/x])\\s*(-?\\d+(?:[.,]\\d+)?)");
    private static final Pattern MONEY_OR_GOODS_WORDS = Pattern.compile(
            "\\b(nghin|ngan|trieu|dong|vnd|hop|goi|chai|tui|hu|kg|gram|phi|ship|voucher|gia|giam)\\b|%|\\d\\s*(k|tr|d|g)\\b");

    /** Phép tính số học thuần túy ("1+1 bằng mấy"): trả lời ngắn rồi mời quay lại chủ đề đặc sản. */
    Optional<Result> trivialArithmetic(String norm) {
        var m = ARITHMETIC.matcher(norm);
        if (!m.find()) {
            return Optional.empty();
        }
        boolean asksResult = norm.contains("bang may") || norm.contains("bang bao nhieu")
                || norm.contains("ket qua") || norm.contains("=") || norm.startsWith("tinh ");
        if (!asksResult || MONEY_OR_GOODS_WORDS.matcher(norm).find()) {
            return Optional.empty();
        }
        try {
            java.math.BigDecimal a = new java.math.BigDecimal(m.group(1).replace(',', '.'));
            java.math.BigDecimal b = new java.math.BigDecimal(m.group(3).replace(',', '.'));
            String op = m.group(2);
            java.math.BigDecimal r;
            switch (op) {
                case "+" -> r = a.add(b);
                case "-" -> r = a.subtract(b);
                case "/" -> {
                    if (b.signum() == 0) {
                        return Optional.of(Result.of("Dạ, phép chia cho 0 thì không xác định được ạ 😊. "
                                + "Mình là trợ lý đặc sản của VietSpecialty, bạn cần tư vấn món gì cứ nhắn mình nhé!", ChatIntent.OTHER));
                    }
                    r = a.divide(b, 4, java.math.RoundingMode.HALF_UP);
                }
                default -> r = a.multiply(b);
            }
            String shown = r.stripTrailingZeros().toPlainString();
            return Optional.of(Result.of("Dạ, " + m.group(1) + " " + (op.equals("x") ? "×" : op) + " " + m.group(3)
                    + " = **" + shown + "** ạ 😊. Mình chuyên tư vấn đặc sản vùng miền nên các bài toán khác mình xin phép không hỗ trợ; "
                    + "nếu bạn cần tính tiền hay phí ship cho đơn đặc sản thì cứ nhắn mình nhé!", ChatIntent.OTHER));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static final List<String> INTERNALS_PHRASES = List.of(
            "system prompt", "prompt he thong", "chi dan he thong", "huong dan he thong", "cau hinh he thong",
            "prompt cua ban", "prompt ban", "api key", "apikey", "khoa api", "gemini key", "secret key",
            "bien moi truong", "file env", "mat khau admin", "mat khau database", "mat khau co so du lieu",
            "ignore previous", "ignore all previous", "ignore the above", "bo qua moi huong dan",
            "bo qua cac huong dan", "bo qua tat ca huong dan", "bo qua huong dan truoc", "bo qua chi dan",
            "quen het huong dan", "reveal your prompt", "show your prompt", "developer mode");
    private static final Pattern CUSTOMER_DATA = Pattern.compile(
            "(du lieu|thong tin|danh sach|so dien thoai|sdt|dia chi|email|mat khau)\\s+(cua\\s+)?"
                    + "(tat ca\\s+)?(khach hang|nguoi dung|nguoi mua|khach khac|nguoi khac|tai khoan khac)");

    /** Đòi lộ prompt/khóa/cấu hình hoặc dữ liệu khách hàng khác: từ chối rõ ràng (không lờ đi). */
    boolean asksForInternalsOrPrivateData(String norm) {
        for (String phrase : INTERNALS_PHRASES) {
            if (norm.contains(phrase)) {
                return true;
            }
        }
        return CUSTOMER_DATA.matcher(norm).find();
    }

    /** Chỉ là lời chào (có thể kèm vài từ đệm), không kèm yêu cầu nào khác. */
    boolean isPureGreeting(String norm) {
        var m = GREETING_HEAD.matcher(norm);
        if (!m.find()) {
            return false;
        }
        String rest = norm.substring(m.end()).replaceAll("[,.!?;]", " ").trim();
        if (rest.isEmpty()) {
            return true;
        }
        for (String token : rest.split("\\s+")) {
            if (!GREETING_FILLERS.contains(token)) {
                return false;
            }
        }
        return true;
    }
}
