package com.vietspecialty.service.ai;

import com.vietspecialty.domain.entity.Product;
import com.vietspecialty.domain.entity.Voucher;
import com.vietspecialty.domain.enums.ChatIntent;
import com.vietspecialty.util.VietnameseTextUtils;
import lombok.extern.slf4j.Slf4j;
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
@lombok.RequiredArgsConstructor
public class ChatGuardrails {

    private final VietSpecialtyRagEngine ragEngine;

    /** Kết quả của guard: nội dung trả lời, ý định và danh sách sản phẩm gợi ý (có thể rỗng). */
    public record Result(String reply, ChatIntent intent, List<Product> products) {
        static Result of(String reply, ChatIntent intent) {
            return new Result(reply, intent, List.of());
        }
    }

    private static final Pattern GREETING_HEAD = Pattern.compile("^(xin chao|chao|hello|helo|hi|hey|alo|hallo)\\b");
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
        String norm = VietnameseTextUtils.normalizeSearchText(message)
                .replaceAll("[^a-z0-9+\\-*/=.,%\\s]", " ").replaceAll("\\s+", " ").trim();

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
        // Câu hỏi tính tổng tiền kèm mã: engine tính toán xử lý (có giải thích mã không hợp lệ + tổng tiền)
        Optional<Result> fakeVoucher = ragEngine.isCalculationQuestion(message)
                ? Optional.empty() : unknownVoucherCode(message, norm, activeVouchers);
        if (fakeVoucher.isPresent()) {
            return fakeVoucher;
        }
        Optional<Result> refund = refundWindowAnswer(norm);
        if (refund.isPresent()) {
            return refund;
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

    private static final Pattern UPPER_TOKEN = Pattern.compile("\\b[A-Z][A-Z0-9_-]{4,29}\\b");
    private static final Pattern CODE_AFTER_KEYWORD = Pattern.compile(
            "(?iu)(?:mã|ma|code|voucher)\\s+(?:giảm giá\\s+|giam gia\\s+|ưu đãi\\s+|uu dai\\s+)?([A-Za-z0-9_-]{5,30})");
    private static final Set<String> NOT_VOUCHER_CODES = Set.of(
            "VNPAY", "OCOP", "VOUCHER", "COD", "QR", "ATM", "FREESHIP", "VIETSPECIALTY_AI");
    private static final Pattern ORDER_CODE = Pattern.compile("(?i)^(VS|VSG|ORD)[0-9A-Z-]{4,20}$");

    /**
     * Khách nhắc tới mã giảm giá không có trong danh sách đang hoạt động (ví dụ mã giả "SIEUSALE90"):
     * nói rõ mã không tồn tại, không "xác nhận" hộ; nếu kèm yêu cầu hủy đơn thì hướng dẫn cách hủy đúng.
     */
    Optional<Result> unknownVoucherCode(String original, String norm, List<Voucher> activeVouchers) {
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
        if (norm.contains("huy don") || norm.contains("huy hang") || norm.contains("huy dat")) {
            sb.append("\n\n🧾 **Về việc hủy đơn:** mình không thể hủy đơn thay bạn qua chat. Bạn vào **Tài khoản → Đơn hàng của tôi**, "
                    + "mở đơn cần hủy và bấm **Hủy đơn** khi đơn còn ở trạng thái *chờ thanh toán* hoặc *chờ xác nhận*. "
                    + "Đơn đã được người bán xác nhận hoặc đang giao thì không hủy trực tiếp được.");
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
    /** Từ chức năng tiếng Anh không trùng với tiếng Việt không dấu. */
    private static final Set<String> ENGLISH_WORDS = Set.of(
            "the", "is", "are", "you", "have", "what", "how", "much", "please", "want", "can", "could", "would",
            "any", "with", "for", "english", "gift", "recommend", "suggest", "price", "buy", "tea", "coffee",
            "shipping", "order", "under", "below", "which", "where", "do", "does", "your", "my", "best");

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
        long hits = Arrays.stream(norm.split(" ")).filter(ENGLISH_WORDS::contains).distinct().count();
        return hits >= 2;
    }

    /**
     * Khi KHÔNG có LLM: dựng câu trả lời tiếng Anh từ dữ liệu thật (tên, giá, tỉnh, OCOP của sản phẩm trong DB).
     * Với nội dung chưa có bản tiếng Anh (chính sách, đơn hàng...), nói rõ điều đó và kèm bản tiếng Việt.
     */
    public String englishFallback(ChatIntent intent, String vietnameseReply, List<Product> products) {
        StringBuilder sb = new StringBuilder();
        if (products != null && !products.isEmpty()) {
            sb.append("Sure! Here are some specialties currently available on **VietSpecialty**:\n\n");
            for (Product p : products) {
                sb.append("● **").append(p.getName()).append("** — ")
                        .append(com.vietspecialty.util.MoneyUtils.formatVnd(p.getPrice())).append(" / ").append(p.getUnit());
                if (p.getProvince() != null) {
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
        VietSpecialtyRagEngine.BudgetFilter budget = ragEngine.extractBudgetFilter(original);

        // Từ vựng của catalog: chỉ coi là loại trừ nếu từ đó thật sự xuất hiện trong tên sản phẩm
        Set<String> vocab = new HashSet<>();
        for (Product p : allProducts) {
            vocab.addAll(nameWords(p));
        }

        List<List<String>> exclusions = new ArrayList<>();
        for (String segment : norm.split("[,;]|\\s+va\\s+|\\s+nhung\\s+|\\s+ma\\s+")) {
            String[] tokens = segment.trim().split("\\s+");
            if (tokens.length < 2 || !NEGATION_HEADS.contains(tokens[0])) {
                continue;
            }
            if (ragEngine.extractBudgetFilter(segment).hasConstraint()) {
                continue;
            }
            List<String> term = new ArrayList<>();
            for (int i = 1; i < tokens.length; i++) {
                if (!NEGATION_FILLERS.contains(tokens[i]) && tokens[i].length() >= 2) {
                    term.add(tokens[i]);
                }
            }
            if (!term.isEmpty() && vocab.containsAll(term)) {
                exclusions.add(term);
            }
        }

        boolean accents = !VietnameseTextUtils.removeAccents(original).equals(original.toLowerCase());
        boolean wantSavory = original.toLowerCase().contains("mặn") || (!accents && hasWord(norm, "man"));

        boolean triggered = !exclusions.isEmpty() || (wantSavory && budget.hasConstraint());
        if (!triggered) {
            return Optional.empty();
        }

        List<Product> strict = new ArrayList<>();
        List<Product> nearMissBudget = new ArrayList<>();
        for (Product p : allProducts) {
            String name = " " + VietnameseTextUtils.normalizeSearchText(p.getName()) + " ";
            boolean excluded = exclusions.stream().anyMatch(t -> name.contains(" " + String.join(" ", t) + " "));
            if (excluded) {
                continue;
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
        if (budget.maxPrice() != null) {
            labels.add("dưới " + com.vietspecialty.util.MoneyUtils.formatVnd(budget.maxPrice()));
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
                    .append(com.vietspecialty.util.MoneyUtils.formatVnd(p.getPrice())).append(" / ").append(p.getUnit());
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
            sb.append("Dạ, hiện **VietSpecialty không bán \"").append(shown).append("\"** ạ — sàn chỉ có đặc sản đóng gói/chế biến đạt chuẩn OCOP, ")
                    .append("không bán hàng tươi nguyên trái.");
            if (!alternatives.isEmpty()) {
                sb.append("\n\nNếu bạn thích hương vị tương tự, đây là sản phẩm **chế biến** đang có trên sàn (không phải hàng tươi):\n");
                for (Product p : alternatives) {
                    sb.append("● **").append(p.getName()).append("** — ")
                            .append(com.vietspecialty.util.MoneyUtils.formatVnd(p.getPrice())).append(" / ").append(p.getUnit()).append("\n");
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
            sb.append("Dạ, theo chính sách hiện hành của VietSpecialty, đổi trả/hoàn tiền được áp dụng trong **48 giờ** kể từ khi nhận hàng. ")
                    .append("Bạn đã nhận hàng **").append(elapsedLabel).append("** nên **đã quá thời hạn**, vì vậy mình **không thể cam kết được hoàn tiền** ạ.\n\n")
                    .append("Bạn vẫn có thể thử các bước sau:\n")
                    .append("1. Vào **Đơn hàng của tôi** → mở đơn; nếu đơn đã thanh toán sẽ có nút **Yêu cầu hoàn tiền**, ban quản trị sẽ xem xét và quyết định.\n")
                    .append("2. Chụp ảnh sản phẩm, hạn sử dụng, tình trạng hư hỏng/ẩm mốc để làm bằng chứng và liên hệ hỗ trợ qua thông tin ở chân trang.\n")
                    .append("3. Với thực phẩm đã có dấu hiệu mốc, bạn **không nên sử dụng** để đảm bảo an toàn.");
        } else {
            sb.append("Dạ, chính sách của VietSpecialty cho phép đổi trả/hoàn tiền trong **48 giờ** kể từ khi nhận hàng, ")
                    .append("bạn mới nhận **").append(elapsedLabel).append("** nên **vẫn còn trong thời hạn** ạ.\n\n")
                    .append("Bạn vào **Đơn hàng của tôi** → mở đơn đã giao → bấm **Yêu cầu hoàn tiền** (hiển thị với đơn đã thanh toán). ")
                    .append("Nên chụp ảnh sản phẩm và tình trạng hư hỏng để ban quản trị duyệt nhanh hơn.");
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
