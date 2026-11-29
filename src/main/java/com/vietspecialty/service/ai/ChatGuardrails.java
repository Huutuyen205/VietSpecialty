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

        if (isPureGreeting(norm)) {
            return Optional.of(Result.of(
                    "Dạ chào bạn! Mình là trợ lý AI của **VietSpecialty** 🌾. Mình có thể gợi ý đặc sản theo ngân sách hoặc dịp "
                            + "(quà biếu, mồi nhắm, mâm cơm), tra cứu đơn hàng và giải đáp mã giảm giá, chính sách của sàn. "
                            + "Bạn đang cần mình giúp gì ạ?",
                    ChatIntent.OTHER));
        }
        return Optional.empty();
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
