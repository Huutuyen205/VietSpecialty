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
public class ChatGuardrails {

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
            "cac", "quan", "ca");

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
        Optional<Result> math = trivialArithmetic(norm);
        if (math.isPresent()) {
            return math;
        }
        return Optional.empty();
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
        String rest = norm.substring(m.end()).trim();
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
