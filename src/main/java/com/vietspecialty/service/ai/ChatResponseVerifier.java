package com.vietspecialty.service.ai;

import com.vietspecialty.domain.entity.Product;
import com.vietspecialty.domain.entity.Voucher;
import com.vietspecialty.domain.enums.DiscountType;
import com.vietspecialty.domain.enums.VoucherScope;
import com.vietspecialty.service.impl.VoucherServiceImpl;
import com.vietspecialty.util.MoneyUtils;
import com.vietspecialty.util.VietnameseTextUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bộ kiểm chứng & dựng placeholder nguyên tử (tự mô tả) cho câu trả lời LLM:
 * - Không có placeholder nào sinh ra giá trần tách rời sản phẩm/tổng/nhãn phí ship/điều kiện voucher.
 * - Trước khi dựng, chặn tiền thô (trừ đúng ngân sách khách tự nêu khi không gán làm giá/tổng),
 *   mã giảm giá thô và phần trăm/tỉ lệ giảm giá thô; giữ nguyên các con số thông thường.
 */
@Component
@RequiredArgsConstructor
public class ChatResponseVerifier {

    private final ChatCommerceTools commerceTools;

    public record RenderResult(boolean valid, String renderedReply, String reason, List<Product> referencedProducts) {
        public static RenderResult ok(String renderedReply, List<Product> referencedProducts) {
            return new RenderResult(true, renderedReply, null, referencedProducts);
        }

        public static RenderResult reject(String reason) {
            return new RenderResult(false, null, reason, List.of());
        }
    }

    private static final String PH_SENTINEL = " \u001F ";
    private static final int MAX_EXPR_TERMS = 20;
    private static final int MAX_TERM_QTY = 500;

    // Placeholder nguyên tử: {{P12}}, {{TOTAL:P12x2+P15x1}}, {{TOTAL:P12x2|V:SAVE10}}, {{V:SAVE10}}, {{SHIP}}, {{FREESHIP_GAP:P12x2}}
    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\{\\{([^{}]+)\\}\\}");
    private static final Pattern ADJACENT_DIGIT_PLACEHOLDER = Pattern.compile("\\d\\{\\{|\\}\\}\\d");
    private static final Pattern UNRENDERED_PLACEHOLDER = Pattern.compile(
            "(?iu)\\{\\{|\\}\\}|\\[(?:giá|mã\\s+ưu\\s+đãi|đã\\s+ẩn)\\]|[\\{\\[]\\s*(?:P\\d+|V\\s*:[^\\}\\]]+|SHIP|TOTAL\\s*:[^\\}\\]]+|FREESHIP_GAP\\s*:[^\\}\\]]+)\\s*[\\}\\]]|\\bP\\d+\\.(?:name|price|unit)\\b"
    );
    private static final Pattern ATOMIC_PRODUCT = Pattern.compile("^P(\\d{1,18})$");
    private static final Pattern ATOMIC_VOUCHER = Pattern.compile("^V:([A-Za-z0-9_-]{3,50})$");
    private static final Pattern ATOMIC_TOTAL = Pattern.compile("^TOTAL:([A-Za-z0-9+xX]+)(?:\\|V:([A-Za-z0-9_-]{3,50}))?$");
    private static final Pattern ATOMIC_FREESHIP_GAP = Pattern.compile("^FREESHIP_GAP:([A-Za-z0-9+xX]+)$");
    private static final Pattern EXPR_TERM = Pattern.compile("^P(\\d{1,18})(?:[xX](\\d{1,3}))?$");
    private static final Pattern PREFIX_EXPLICIT_QTY = Pattern.compile(
            "(?iu)\\b(\\d{1,3})\\s*(?:(?:hộp|gói|chai|túi|hũ|bình|quả|bó|lọ|kg|phần|suất|boxes?|packs?|bottles?|bags?|jars?)\\s*(?:\\{\\{P\\d{1,18}\\}\\}|[^.!?:\\n]{0,40})|\\{\\{P\\d{1,18}\\}\\})\\s*[:\\-–—=]\\s*$"
    );

    // Đơn vị đo lường / thời gian / đánh giá không phải tiền (bắt buộc ranh giới ký tự Unicode cho MỌI đơn vị để 'm'/'h' không khớp 'một'/'mỗi'/'hôm')
    private static final String NON_MONEY_UNITS =
            "(?:g|gam|gr|gram|grams|kg|ml|l|lít|m|km|cm|mm|giờ|h|hrs?|phút|min|ngày|tháng|tuần|năm|sao|lượt|người|tỉnh|thành|days?|hours?|months?|years?|stars?)";

    // Tiền thô (sau khi đã bỏ markdown và chuẩn hóa khoảng trắng/ngoặc kép Unicode)
    private static final Pattern RAW_MONEY_PATTERN = Pattern.compile(
            "(?iu)(?:"
                    + "(?<!\\d)\\d{1,4}(?:[.,]\\d{1,2})?\\s*-\\s*\\d{1,4}(?:[.,]\\d{1,2})?\\s*(?:k|nghìn|nghin|ngàn|ngan|triệu|trieu|tr)(?![\\p{L}0-9])"
                    + "|(?<!\\d)\\d{1,3}\\s*(?:tr|triệu|trieu)\\s*\\d{1,3}(?!\\d)"
                    + "|(?:(?:vnd|vnđ)(?![\\p{L}0-9])|₫|đ(?=\\s*\\d)|\\$|(?:usd|eur)(?![\\p{L}0-9])|€|£)\\s*\\d{1,3}(?:[., ]\\d{3})*(?:[.,]\\d{1,2})?"
                    + "|(?<!\\d)(?:\\d{1,3}(?:[., ]\\d{3})+|\\d+(?:[.,]\\d{1,2})?)\\s*(?:₫|(?:đ|vnđ|vnd|dong|usd|dollars?|eur)(?![\\p{L}0-9])|đồng(?![\\p{L}0-9])(?!\\s+nghiệp(?![\\p{L}0-9])))"
                    + "|(?<!\\d)\\d{1,4}(?:[.,]\\d{1,2})?\\s*(?:k|nghìn|nghin|ngàn|ngan)(?![\\p{L}0-9])"
                    + "|(?<!\\d)\\d{1,3}(?:[.,]\\d{1,3})?\\s*(?:triệu|trieu|tr)(?![\\p{L}0-9])"
                    + "|(?<!\\d)\\d{1,3}(?:[.,]\\d{3})+(?!\\d)(?!\\s*" + NON_MONEY_UNITS + "(?![\\p{L}0-9]))"
                    + ")"
    );
    private static final Pattern FOREIGN_CURRENCY_TOKEN = Pattern.compile("(?iu)(?:\\$|€|£|(?:usd|dollars?|eur)(?![\\p{L}0-9]))");
    private static final Pattern SPOKEN_MONEY_PATTERN = Pattern.compile(
            "(?iu)\\b(?:(?:một|hai|ba|bốn|tư|năm|sáu|bảy|tám|chín|mười|mươi|trăm|chục)(?:\\s+(?:một|mốt|hai|ba|bốn|tư|năm|lăm|sáu|bảy|tám|chín|mười|mươi|trăm|linh|lẻ|rưỡi))*\\s*(?:nghìn|ngàn|triệu|đồng(?!\\s+nghiệp(?![\\p{L}0-9])))|(?:một|hai|ba|bốn|năm)\\s+triệu\\s+rưỡi|(?:one|two|three|four|five|six|seven|eight|nine|ten|twenty|thirty|forty|fifty|hundred)(?:\\s+(?:hundred|thousand|million|and|fifty|one|two|three|four|five))*\\s+(?:thousand\\s+)?(?:dong|vnd|dollars?|usd))(?![\\p{L}0-9])"
    );
    private static final Pattern SPOKEN_HUNDREDS_RUOI = Pattern.compile(
            "(?iu)(?<![\\p{L}0-9])(?:(một|hai|ba|bốn|năm|sáu|bảy|tám|chín)\\s+)?trăm\\s+rưỡi(?![\\p{L}0-9])(?!\\s*" + NON_MONEY_UNITS + "(?![\\p{L}0-9]))"
    );
    private static final Pattern PRICE_CLAUSE_CUE = Pattern.compile(
            "(?iu)(?:(?<![\\p{L}])giá(?:\\s+(?:bán|bán\\s+lẻ|niêm\\s+yết|mỗi|chỉ|gốc))?|(?<![\\p{L}])đơn\\s+giá|\\bprice|(?<![\\p{L}])tổng(?:\\s+(?:cộng|tiền|đơn|thanh\\s+toán))?|\\bsubtotal|(?<![\\p{L}])tạm\\s+tính|(?<![\\p{L}])thành\\s+tiền|\\btotal|(?<![\\p{L}])phí\\s+(?:ship|vận\\s+chuyển)|\\bshipping|\\bfreeship|(?<![\\p{L}])đơn\\s+từ|(?<![\\p{L}])tối\\s+thiểu|(?<![\\p{L}])giảm|(?<![\\p{L}])chỉ\\s+còn|(?<![\\p{L}])còn|(?<![\\p{L}])(?<!trước\\s)hết|\\bcosts?|=)"
    );
    private static final Pattern BARE_5PLUS_AMOUNT = Pattern.compile(
            "(?iu)(?<!\\d)\\d{5,9}(?!\\d)(?!\\s*" + NON_MONEY_UNITS + "(?![\\p{L}0-9]))"
    );

    // Cho phép nhắc lại đúng số ngân sách khách tự nêu CHỈ trong mệnh đề riêng của số tiền đó (kiểm tra cả trước và sau)
    private static final Pattern RANGE_CONNECTOR_ONLY = Pattern.compile("(?iu)^\\s*(?:-|đến|tới|to|and|hoặc|hay)\\s*$");
    private static final Pattern DIRECT_UPPER_BOUND_BEFORE = Pattern.compile(
            "(?iu)(?:(?<![\\p{L}])dưới|\\bunder|\\bbelow|\\bwithin|(?<![\\p{L}])tối\\s+đa|\\bup\\s+to)\\s*$"
    );
    private static final Pattern UPPER_BOUND_CUE = Pattern.compile(
            "(?iu)(?:(?<![\\p{L}])(?:dưới|không\\s+quá|tối\\s+đa)|\\b(?:under|below|up\\s+to))\\s+$"
    );
    private static final Pattern NEGATED_UPPER_BOUND_BEFORE = Pattern.compile(
            "(?iu)(?:(?<![\\p{L}])(?:không\\s+có|chưa\\s+có|chẳng\\s+có|không\\s+tìm\\s+thấy|hiếm\\s+có)|\\bno\\s+(?:item|product|tea|gift)s?\\b|\\bnone\\b)"
    );
    private static final Pattern COLLECTIVE_UPPER_BOUND_BEFORE = Pattern.compile(
            "(?iu)(?:(?<![\\p{L}])(?:giá\\s+(?:đều|chỉ)|đều\\s+(?:có\\s+giá\\s+)?|(?:cả\\s+)?(?:hai|ba|bốn|\\d+|các|tất\\s+cả)(?:\\s+(?:món|sản\\s+phẩm|hộp|gói|loại))?(?:\\s+này)?(?:\\s+có\\s+giá)?\\s+(?:đều|chỉ)|mỗi\\s+(?:món|hộp|gói|chai|túi|sp)(?:\\s+(?:đều|chỉ))?)|\\b(?:both|all|each)(?:\\s+(?:of\\s+them|items?|products?|teas?|options?|prices?))?(?:\\s+are)?|\\bprices?\\s+are)\\s+(?:dưới|không\\s+quá|tối\\s+đa|under|below|up\\s+to)\\s+$"
    );
    private static final Pattern CONTRAST_CLAUSE_BREAK = Pattern.compile(
            "(?iu)[,;]\\s*(?:còn(?:\\s+nếu)?|nhưng|tuy\\s+nhiên|ngoài\\s+ra|nếu\\s+(?:muốn|thích|nâng|thêm)|hoặc\\s+nếu|but\\b|however\\b)"
    );
    private static final Pattern PLACEHOLDER_PRODUCT_REF = Pattern.compile("\\{\\{[^{}]*\\bP(\\d{1,18})\\b[^{}]*\\}\\}");
    private static final Pattern LIST_CONTINUATION_LINES = Pattern.compile("^(?:(?:\\r?\\n)+\\s*(?:[-●*•]|\\d+[.)])\\s*[^\\r\\n]+)+");
    private static final Pattern SHIPPING_OR_THRESHOLD_CLAUSE = Pattern.compile(
            "(?iu)(?:(?<![\\p{L}])phí\\s+(?:ship|vận\\s+chuyển)|\\bshipping|\\bfreeship|(?<![\\p{L}])miễn\\s+phí|(?<![\\p{L}])đơn\\s+(?:hàng\\s+)?từ|(?<![\\p{L}])tối\\s+thiểu|\\bmin\\s+order)"
    );
    private static final Pattern BUDGET_CUE_BEFORE = Pattern.compile(
            "(?iu)(?:(?<![\\p{L}])(?:ngân\\s+sách|kinh\\s+phí|số\\s+tiền|tầm(?:\\s+giá)?|mức(?:\\s+giá)?|khoảng(?:\\s+giá)?|khung\\s+giá|dưới|tối\\s+đa|mỗi\\s+người)|\\b(?:budget|under|below|within|up\\s+to|around|per\\s+person)\\b|(?<![\\p{L}])quà\\s+(?:dưới|tầm|khoảng|từ|biếu)|(?<![\\p{L}])trong\\s+(?:tầm|khoảng|mức|ngân\\s+sách)|(?<![\\p{L}])nằm\\s+trong|(?<![\\p{L}])vừa\\s+(?:tầm|ngân\\s+sách)|(?<![\\p{L}])(?:bạn|nếu|khi|mình|khách)(?:\\s+(?:đang|hiện))?\\s+có\\s*$|(?<![\\p{L}])(?:nếu\\s+bạn\\s+có)\\s*$|^\\s*có\\s+$|(?<![\\p{L}])(?:với\\s+)?đơn(?:\\s+hàng)?\\s+$|(?<![\\p{L}])với\\s*$|(?<![\\p{L}])(?:từ|đến|tới)\\s+$|\\b(?:with|for)(?:\\s+(?:your|a|an|the))?\\s+$|\\byour\\s+$)"
    );
    private static final Pattern BUDGET_CUE_AFTER = Pattern.compile(
            "(?iu)^\\s*(?:budget|gift\\s+budget|price\\s+range|để\\s+mua|mua\\s+quà|làm\\s+quà|mỗi\\s+người|của\\s+bạn|bạn\\s+nêu|bạn\\s+đưa\\s+ra)(?![\\p{L}])"
    );
    private static final Pattern FORBIDDEN_PRICE_BEFORE = Pattern.compile(
            "(?iu)(?:(?<![\\p{L}])(?<!(?:tầm|mức|khoảng|khung)\\s)giá(?:\\s+(?:bán|bán\\s+lẻ|mỗi|niêm\\s+yết|chỉ|gốc|khuyến\\s+mãi|ưu\\s+đãi|là|từ))?(?!\\s+(?:dưới|đều\\s+dưới|chỉ\\s+dưới))|(?<![\\p{L}])(?:mỗi|một|1)\\s+(?:hộp|gói|chai|túi|hũ|kg|kiện|món|sp|lọ|bình|quả|phần|suất)(?![\\p{L}])|(?<![\\p{L}])đơn\\s+giá|\\bprice(?!\\s+(?:under|below|range))|(?<![\\p{L}])tổng(?:\\s+(?:cộng|tiền|đơn|thanh\\s+toán))?|\\bsubtotal|(?<![\\p{L}])tạm\\s+tính|(?<![\\p{L}])thành\\s+tiền|\\btotal|(?<![\\p{L}])phí\\s+(?:ship|vận\\s+chuyển)|\\bshipping(?:\\s+fee)?|\\bfreeship|(?<![\\p{L}])miễn\\s+phí|(?<![\\p{L}])đơn\\s+(?:hàng\\s+)?từ|(?<![\\p{L}])đơn\\s+tối\\s+thiểu|(?<![\\p{L}])tối\\s+thiểu|\\bmin\\s+order|(?<![\\p{L}])giảm(?:\\s+ngay|\\s+trực\\s+tiếp)?|(?<![\\p{L}])chỉ\\s+(?:còn|có)|(?<![\\p{L}])còn(?:\\s+lại)?|(?<![\\p{L}])(?<!trước\\s)hết|(?<![\\p{L}])vừa\\s+tròn|\\bcosts?|=)"
    );
    private static final Pattern FORBIDDEN_PRICE_AFTER = Pattern.compile(
            "(?iu)^\\s*(?:/\\s*(?:hộp|gói|chai|túi|hũ|kg|kiện|món|sp|lọ|bình|quả|box|pack|bottle)|(?:một|mỗi|1)\\s+(?:hộp|gói|chai|túi|hũ|kg|kiện|món|lọ|bình|quả)(?![\\p{L}])|per\\s+(?:box|pack|bottle|item|parcel|shop)\\b|a\\s+(?:box|pack|bottle)\\b|each\\b|(?:là\\s+|sẽ\\s+|mới\\s+)?(?:được\\s+)?(?:miễn\\s+phí|freeship|free\\s+shipping)|để\\s+(?:được\\s+)?(?:miễn\\s+phí|freeship|free\\s+shipping|áp\\s+dụng|áp\\s+mã)|trở\\s+lên\\s*(?:được|là|sẽ|mới)?\\s*(?:miễn\\s+phí|freeship|giảm))"
    );

    // Mã voucher thô (hỗ trợ cả mã 3 ký tự như TET và mã thuần số như 123456; dừng trước sentinel)
    private static final Pattern BACKTICK_CODE = Pattern.compile("`([A-Za-z0-9_-]{3,40})`");
    private static final Pattern KEYWORD_CODE = Pattern.compile(
            "(?iu)\\b(áp\\s+dụng\\s+mã|áp\\s+mã|nhập\\s+mã|dùng\\s+mã|enter\\s+code|use\\s+code|apply\\s+code|mã(?:\\s+(?:giảm\\s+giá|ưu\\s+đãi|khuyến\\s+mãi|voucher))?|voucher(?:\\s+code)?|promo\\s+code|discount\\s+code|coupon(?:\\s+code)?|code)"
                    + "(?:\\s+(?:hôm\\s+nay|hiện\\s+tại|đang\\s+mở))?(?:\\s*(?:là|is|:))?"
                    + "\\s*([\"'`]?)([A-Za-z0-9_-]{3,30})\\2"
    );
    private static final Pattern ACTION_UPPER_CODE = Pattern.compile(
            "(?u)\\b(?:[Dd]ùng|[Nn]hập|[Áá]p|[Uu]se|[Aa]pply|[Ee]nter)\\s+([A-Z][A-Z0-9_-]{2,29})\\b"
    );
    private static final Pattern STANDALONE_UPPER_CODE = Pattern.compile("\\b([A-Z][A-Z0-9_-]{3,29})\\b");
    private static final Pattern UNIT_OR_DURATION_UPPER = Pattern.compile("^\\d+(?:G|KG|ML|L|H|K|M|TR|VND|D)$");

    // Phần trăm & phân số giảm giá (tính theo từng mệnh đề/câu, khớp từ nguyên vẹn có tôn trọng dấu)
    private static final Pattern CLAUSE_SPLIT = Pattern.compile("[.!?]\\s+|\\r?\\n");
    private static final Pattern SUBCLAUSE_SPLIT = Pattern.compile("[.!?;]\\s+|\\r?\\n");
    private static final Pattern NON_DISCOUNT_PERCENT_PHRASE = Pattern.compile(
            "(?iu)(?:hoàn\\s+tiền|đổi\\s+trả|chính\\s+hãng|bồi\\s+hoàn)\\s+100\\s*%|100\\s*%\\s*(?:hoàn\\s+tiền|đổi\\s+trả|chính\\s+hãng|nguyên\\s+chất|tự\\s+nhiên|natural|refund)"
    );
    private static final Pattern PERCENT_EXPR = Pattern.compile("(?iu)(?<!\\d)\\d{1,3}(?:[.,]\\d+)?\\s*(?:%|phần\\s+trăm|phan\\s+tram|percent\\b)");
    private static final Pattern DISCOUNT_WHOLE_WORD = Pattern.compile(
            "(?iu)(?<![\\p{L}])(?:giảm(?!\\s+(?:cân|béo|mỡ|stress|căng\\s+thẳng|đường\\s+huyết|cholesterol|ngấy|mùi|nhiệt|cảm|ho|đau)\\b)|chiết\\s+khấu|khuyến\\s+mãi|ưu\\s+đãi|sale|voucher|coupon|promo|discount|off)(?![\\p{L}])"
    );
    private static final Pattern DISCOUNT_FRACTION = Pattern.compile(
            "(?iu)(?:giảm\\s+(?:nửa\\s+giá|một\\s+nửa)|half\\s+(?:price|off))"
    );

    private static final Set<String> SAFE_TECH_TOKENS = Set.of(
            "HMAC-SHA512", "SHA512", "VNPAY", "COD", "OCOP", "QR", "ATM", "HTX", "HSD", "NSX",
            "VND", "USD", "BBQ", "HCM", "FAQ", "VIP", "ISO", "HACCP", "STANDARD", "EXPRESS"
    );
    private static final Set<String> ORDINARY_AFTER_ACTION_WORDS = Set.of(
            "nay", "do", "nao", "trong", "khi", "tai", "cho", "cua", "tren", "de", "nhe", "nha", "sau", "theo",
            "ngay", "luon", "luc", "hom", "giam", "uu", "khuyen", "voucher", "code", "moi", "shop", "san",
            "duoc", "khong", "hien", "dang",
            "the", "this", "that", "here", "below", "above", "when", "with", "for", "from", "into", "your",
            "applies", "works", "gives", "discount", "coupon", "promo", "order", "orders", "checkout"
    );

    private static final Pattern VN_HUNDREDS = Pattern.compile("(?:(một|hai|ba|bốn|năm|sáu|bảy|tám|chín)\\s+)?trăm(\\s+rưỡi)?");
    private static final Pattern VN_MILLIONS = Pattern.compile("(?:(một|hai|ba|bốn|năm)\\s+)?triệu(\\s+rưỡi)?");
    private static final Map<String, Integer> VN_DIGITS = Map.of(
            "một", 1, "hai", 2, "ba", 3, "bốn", 4, "năm", 5, "sáu", 6, "bảy", 7, "tám", 8, "chín", 9);

    public RenderResult verifyAndRender(
            String rawReply,
            String userMessage,
            List<Map<String, String>> historyTurns,
            List<Product> suppliedProducts,
            List<Voucher> activeVouchers,
            VietSpecialtyRagEngine.ShippingPolicy shippingPolicy,
            boolean english
    ) {
        if (rawReply == null || rawReply.isBlank()) {
            return RenderResult.reject("empty_reply");
        }
        if (ADJACENT_DIGIT_PLACEHOLDER.matcher(rawReply).find()) {
            return RenderResult.reject("malformed_placeholder");
        }

        List<Product> products = suppliedProducts != null ? suppliedProducts : List.of();
        List<Voucher> vouchers = activeVouchers != null ? activeVouchers : List.of();
        VietSpecialtyRagEngine.ShippingPolicy policy = shippingPolicy != null
                ? shippingPolicy
                : new VietSpecialtyRagEngine.ShippingPolicy(
                BigDecimal.valueOf(30000L), BigDecimal.valueOf(50000L), BigDecimal.valueOf(500000L));

        Map<Long, Product> productsById = new LinkedHashMap<>();
        for (Product p : products) {
            if (p.getId() != null) productsById.put(p.getId(), p);
        }
        Map<String, Voucher> vouchersByCode = new LinkedHashMap<>();
        for (Voucher v : vouchers) {
            if (v.getCode() != null && !v.getCode().isBlank()) {
                vouchersByCode.put(v.getCode().trim().toUpperCase(Locale.ROOT), v);
            }
        }

        // Bước 1: Đánh giá tất cả placeholder nguyên tử và thay vị trí bằng sentinel không thể bị cắt ngang
        List<PlaceholderReplacement> replacements = new ArrayList<>();
        LinkedHashSet<Product> referencedProducts = new LinkedHashSet<>();
        StringBuilder outsideBuilder = new StringBuilder();
        int lastEnd = 0;

        Matcher pm = PLACEHOLDER_PATTERN.matcher(rawReply);
        while (pm.find()) {
            outsideBuilder.append(rawReply, lastEnd, pm.start()).append(PH_SENTINEL);
            lastEnd = pm.end();

            String compactToken = pm.group(1).trim().replaceAll("\\s*([:|+xX])\\s*", "$1");
            String prefixBeforePlaceholder = rawReply.substring(Math.max(0, pm.start() - 80), pm.start());
            PlaceholderEval eval = evaluateAtomicPlaceholder(
                    compactToken, prefixBeforePlaceholder, productsById, vouchersByCode, policy, english, referencedProducts
            );
            if (!eval.valid()) {
                return RenderResult.reject(eval.errorReason());
            }
            replacements.add(new PlaceholderReplacement(pm.start(), pm.end(), eval.rendered()));
        }
        outsideBuilder.append(rawReply, lastEnd, rawReply.length());
        String outsideRaw = normalizeUnicode(outsideBuilder.toString());

        if (UNRENDERED_PLACEHOLDER.matcher(outsideRaw).find()) {
            return RenderResult.reject("malformed_placeholder");
        }

        // Bước 2: Kiểm tra văn bản ngoài placeholder (bỏ markdown cho check tiền, giữ backtick cho check mã)
        String outsideNoMd = stripMarkdownEmphasis(outsideRaw);
        Set<Long> customerBudgets = collectCustomerStatedAmounts(userMessage, historyTurns);

        String moneyErr = checkRawMoney(outsideNoMd.replace("`", "").replace("_", ""), customerBudgets);
        if (moneyErr != null) return RenderResult.reject(moneyErr);

        String voucherErr = checkRawVoucherCodes(outsideNoMd, products, vouchersByCode.keySet());
        if (voucherErr != null) return RenderResult.reject(voucherErr);

        String percentErr = checkRawDiscountPercent(outsideNoMd.replace("`", ""));
        if (percentErr != null) return RenderResult.reject(percentErr);

        String upperBoundErr = checkUpperBoundProductConsistency(rawReply, productsById, products, referencedProducts);
        if (upperBoundErr != null) return RenderResult.reject(upperBoundErr);

        // Bước 3: Dựng chuỗi cuối cùng từ các placeholder nguyên tử đã kiểm chứng
        StringBuilder rendered = new StringBuilder(rawReply.length() + 128);
        int cursor = 0;
        for (PlaceholderReplacement rep : replacements) {
            rendered.append(rawReply, cursor, rep.start()).append(rep.value());
            cursor = rep.end();
        }
        rendered.append(rawReply, cursor, rawReply.length());

        String finalText = rendered.toString();
        if (finalText.contains("{{") || finalText.contains("}}")) {
            return RenderResult.reject("leftover_placeholder");
        }
        return RenderResult.ok(finalText, new ArrayList<>(referencedProducts));
    }

    /**
     * Làm sạch tin BOT trong lịch sử trước khi gửi lại cho Gemini: thay từng số tiền nguyên vẹn
     * bằng "[giá]" (có ranh giới chữ số chặt) và thay mã voucher in hoa/backtick (không đụng tên thương hiệu "VietSpecialty").
     */
    public String sanitizeBotHistoryForModel(String botText, List<Voucher> activeVouchers) {
        if (botText == null || botText.isBlank()) return botText;
        String norm = normalizeUnicode(botText);
        String out = RAW_MONEY_PATTERN.matcher(norm).replaceAll("[giá]");
        if (activeVouchers != null) {
            for (Voucher v : activeVouchers) {
                if (v.getCode() == null || v.getCode().isBlank()) continue;
                String code = v.getCode().trim();
                String upperCode = code.toUpperCase(Locale.ROOT);
                out = out.replace("`" + code + "`", "[mã ưu đãi]");
                out = out.replace("`" + upperCode + "`", "[mã ưu đãi]");
                // Khớp phân biệt hoa/thường để không đổi tên thương hiệu "VietSpecialty" thành voucher
                out = out.replaceAll("(?<![A-Za-z0-9_])" + Pattern.quote(upperCode) + "(?![A-Za-z0-9_])", "[mã ưu đãi]");
            }
        }
        return out;
    }

    private PlaceholderEval evaluateAtomicPlaceholder(
            String token,
            String prefixBeforePlaceholder,
            Map<Long, Product> productsById,
            Map<String, Voucher> vouchersByCode,
            VietSpecialtyRagEngine.ShippingPolicy policy,
            boolean english,
            Set<Product> referencedProducts
    ) {
        if ("SHIP".equals(token)) {
            String std = MoneyUtils.formatVnd(policy.standardFee());
            String exp = MoneyUtils.formatVnd(policy.expressFee());
            String free = MoneyUtils.formatVnd(policy.freeThreshold());
            return PlaceholderEval.ok(english
                    ? ("standard shipping " + std + "/parcel, express shipping " + exp + "/parcel, free standard shipping from " + free + "/shop")
                    : ("phí ship tiêu chuẩn " + std + "/kiện, giao hỏa tốc " + exp + "/kiện, miễn phí ship tiêu chuẩn cho đơn từ " + free + "/gian hàng"));
        }

        Matcher prodMatcher = ATOMIC_PRODUCT.matcher(token);
        if (prodMatcher.matches()) {
            Product p = productsById.get(Long.parseLong(prodMatcher.group(1)));
            if (p == null || p.getPrice() == null) return PlaceholderEval.error("unknown_product_id");
            referencedProducts.add(p);
            String unitPart = (p.getUnit() != null && !p.getUnit().isBlank()) ? (" / " + p.getUnit()) : "";
            return PlaceholderEval.ok("**" + p.getName() + "** (" + MoneyUtils.formatVnd(p.getPrice()) + unitPart + ")");
        }

        Matcher voucherMatcher = ATOMIC_VOUCHER.matcher(token);
        if (voucherMatcher.matches()) {
            Voucher v = vouchersByCode.get(voucherMatcher.group(1).toUpperCase(Locale.ROOT));
            if (v == null) return PlaceholderEval.error("unknown_voucher_placeholder");
            String benefit = formatVoucherBenefit(v, english);
            boolean hasMin = v.getMinOrderValue() != null && v.getMinOrderValue().signum() > 0;
            String minPart = hasMin
                    ? (english ? (", min order " + MoneyUtils.formatVnd(v.getMinOrderValue()))
                    : (", đơn tối thiểu " + MoneyUtils.formatVnd(v.getMinOrderValue())))
                    : "";
            return PlaceholderEval.ok("`" + v.getCode() + "` (" + benefit + minPart + ")");
        }

        Matcher gapMatcher = ATOMIC_FREESHIP_GAP.matcher(token);
        if (gapMatcher.matches()) {
            List<ChatCommerceTools.QuoteLine> lines = parseExprLines(gapMatcher.group(1), productsById, referencedProducts);
            if (lines == null) return PlaceholderEval.error("malformed_placeholder");
            ChatCommerceTools.QuoteCalculation calc = commerceTools.calculateQuote(lines);
            BigDecimal threshold = calc.freeThreshold();
            List<ChatCommerceTools.ShopQuoteGroup> groups = calc.shopGroups();
            if (groups.size() <= 1) {
                BigDecimal goods = calc.goodsSubtotal();
                return PlaceholderEval.ok(formatSingleShopFreeshipGap(goods, threshold, english));
            }
            // Nhiều gian hàng: tính riêng ngưỡng freeship theo từng gian hàng (nhất quán với TOTAL)
            List<String> perShop = new ArrayList<>();
            for (ChatCommerceTools.ShopQuoteGroup g : groups) {
                perShop.add(g.shopName() + ": " + formatSingleShopFreeshipGap(g.subtotal(), threshold, english));
            }
            return PlaceholderEval.ok(String.join("; ", perShop));
        }

        Matcher totalMatcher = ATOMIC_TOTAL.matcher(token);
        if (totalMatcher.matches()) {
            List<ChatCommerceTools.QuoteLine> lines = parseExprLines(totalMatcher.group(1), productsById, referencedProducts);
            if (lines == null) return PlaceholderEval.error("malformed_placeholder");
            if (hasConflictingPrefixQuantity(prefixBeforePlaceholder, lines)) {
                return PlaceholderEval.error("conflicting_quantity");
            }
            ChatCommerceTools.QuoteCalculation calc = commerceTools.calculateQuote(lines);

            Voucher appliedVoucher = null;
            BigDecimal discount = BigDecimal.ZERO;
            String voucherCode = totalMatcher.group(2);
            if (voucherCode != null) {
                appliedVoucher = vouchersByCode.get(voucherCode.toUpperCase(Locale.ROOT));
                if (appliedVoucher == null) return PlaceholderEval.error("unknown_voucher_placeholder");
                BigDecimal eligibleBase = resolveEligibleVoucherBase(appliedVoucher, calc);
                if (eligibleBase == null) return PlaceholderEval.error("ineligible_voucher_placeholder");
                // Dùng chung công thức checkout (làm tròn HALF_UP và chặn không vượt tiền hàng)
                discount = VoucherServiceImpl.computeDiscount(appliedVoucher, eligibleBase);
            }

            // Giảm giá chỉ trừ vào tiền hàng, không trừ vào phí vận chuyển (khớp checkout)
            BigDecimal goodsAfterDiscount = calc.goodsSubtotal().subtract(discount).max(BigDecimal.ZERO);
            BigDecimal finalTotal = goodsAfterDiscount.add(calc.shippingTotal());
            return PlaceholderEval.ok(renderAtomicTotal(lines, calc, appliedVoucher, discount, finalTotal, english));
        }

        return PlaceholderEval.error("malformed_placeholder");
    }

    private List<ChatCommerceTools.QuoteLine> parseExprLines(
            String expr,
            Map<Long, Product> productsById,
            Set<Product> referencedProducts
    ) {
        // Dùng limit -1 để giữ phần tử rỗng khi có dấu '+' thừa như "P1+"
        String[] rawTerms = expr.split("\\+", -1);
        if (rawTerms.length == 0 || rawTerms.length > MAX_EXPR_TERMS) return null;

        List<ChatCommerceTools.QuoteLine> lines = new ArrayList<>();
        for (String rawTerm : rawTerms) {
            Matcher tm = EXPR_TERM.matcher(rawTerm);
            if (!tm.matches()) return null;
            long pid = Long.parseLong(tm.group(1));
            int qty = tm.group(2) != null ? Integer.parseInt(tm.group(2)) : 1;
            if (qty <= 0 || qty > MAX_TERM_QTY) return null;
            Product p = productsById.get(pid);
            if (p == null || p.getPrice() == null) return null;
            referencedProducts.add(p);
            lines.add(new ChatCommerceTools.QuoteLine(p, qty, rawTerm));
        }
        return lines;
    }

    private String renderAtomicTotal(
            List<ChatCommerceTools.QuoteLine> lines,
            ChatCommerceTools.QuoteCalculation calc,
            Voucher appliedVoucher,
            BigDecimal discount,
            BigDecimal finalTotal,
            boolean english
    ) {
        StringBuilder items = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) items.append(" + ");
            ChatCommerceTools.QuoteLine l = lines.get(i);
            items.append(l.quantity()).append(" × **").append(l.product().getName()).append("** (")
                    .append(MoneyUtils.formatVnd(l.product().getPrice())).append(")");
        }

        String shipLabel;
        if (calc.shippingTotal().signum() == 0) {
            shipLabel = english ? "free standard shipping" : "miễn phí vận chuyển tiêu chuẩn";
        } else {
            int shops = calc.shopGroups().size();
            shipLabel = english
                    ? ("standard shipping " + MoneyUtils.formatVnd(calc.shippingTotal()) + (shops > 1 ? " (" + shops + " shops)" : ""))
                    : ("phí ship tiêu chuẩn " + MoneyUtils.formatVnd(calc.shippingTotal()) + (shops > 1 ? " (" + shops + " gian hàng)" : ""));
        }

        StringBuilder sb = new StringBuilder();
        sb.append(items);
        if (english) {
            sb.append(" — subtotal ").append(MoneyUtils.formatVnd(calc.goodsSubtotal()))
                    .append(", ").append(shipLabel);
            if (appliedVoucher != null) {
                sb.append(", voucher `").append(appliedVoucher.getCode()).append("` discount ")
                        .append(MoneyUtils.formatVnd(discount));
            }
            sb.append(", total **").append(MoneyUtils.formatVnd(finalTotal)).append("**");
        } else {
            sb.append(" — tiền hàng ").append(MoneyUtils.formatVnd(calc.goodsSubtotal()))
                    .append(", ").append(shipLabel);
            if (appliedVoucher != null) {
                sb.append(", giảm mã `").append(appliedVoucher.getCode()).append("` ")
                        .append(MoneyUtils.formatVnd(discount));
            }
            sb.append(", tổng cộng **").append(MoneyUtils.formatVnd(finalTotal)).append("**");
        }
        return sb.toString();
    }

    private BigDecimal resolveEligibleVoucherBase(Voucher v, ChatCommerceTools.QuoteCalculation calc) {
        BigDecimal minOrder = v.getMinOrderValue() != null ? v.getMinOrderValue() : BigDecimal.ZERO;
        if (v.getScope() == VoucherScope.PLATFORM) {
            return calc.goodsSubtotal().compareTo(minOrder) >= 0 ? calc.goodsSubtotal() : null;
        }
        if (v.getShop() == null || v.getShop().getId() == null) return null;
        Long shopId = v.getShop().getId();
        for (ChatCommerceTools.ShopQuoteGroup g : calc.shopGroups()) {
            if (shopId.equals(g.shopId())) {
                return g.subtotal().compareTo(minOrder) >= 0 ? g.subtotal() : null;
            }
        }
        return null;
    }

    private String formatSingleShopFreeshipGap(BigDecimal shopSubtotal, BigDecimal threshold, boolean english) {
        if (shopSubtotal.compareTo(threshold) >= 0) {
            return english
                    ? ("eligible for free standard shipping (" + MoneyUtils.formatVnd(threshold) + " threshold)")
                    : ("đã đạt ngưỡng miễn phí vận chuyển tiêu chuẩn " + MoneyUtils.formatVnd(threshold));
        }
        BigDecimal gap = threshold.subtract(shopSubtotal);
        return english
                ? (MoneyUtils.formatVnd(gap) + " more needed for free standard shipping (" + MoneyUtils.formatVnd(threshold) + " threshold)")
                : ("còn thiếu " + MoneyUtils.formatVnd(gap) + " để đạt ngưỡng miễn phí vận chuyển tiêu chuẩn " + MoneyUtils.formatVnd(threshold));
    }

    private boolean hasConflictingPrefixQuantity(String prefix, List<ChatCommerceTools.QuoteLine> lines) {
        if (prefix == null || prefix.isBlank() || lines.size() != 1) return false;
        int lastBreak = Math.max(prefix.lastIndexOf('\n'), Math.max(prefix.lastIndexOf('.'), Math.max(prefix.lastIndexOf('!'), prefix.lastIndexOf('?'))));
        String clause = lastBreak >= 0 ? prefix.substring(lastBreak + 1) : prefix;
        Matcher m = PREFIX_EXPLICIT_QTY.matcher(clause);
        if (!m.find()) return false;
        int statedQty = Integer.parseInt(m.group(1));
        return statedQty != lines.get(0).quantity();
    }

    private String checkRawMoney(String text, Set<Long> customerBudgets) {
        Matcher m = RAW_MONEY_PATTERN.matcher(text);
        int prevEnd = 0;
        boolean prevWasValidBudget = false;
        while (m.find()) {
            String rawMatch = m.group();
            List<Long> parsed = parseMoneyExpression(rawMatch);
            boolean isRangeContinuation = prevWasValidBudget && prevEnd > 0
                    && RANGE_CONNECTOR_ONLY.matcher(text.substring(prevEnd, m.start())).matches();
            boolean allowedCustomerBudget = !FOREIGN_CURRENCY_TOKEN.matcher(rawMatch).find()
                    && !parsed.isEmpty()
                    && !customerBudgets.isEmpty()
                    && parsed.stream().allMatch(customerBudgets::contains)
                    && (isRangeContinuation
                    ? !hasForbiddenPriceAfter(text, m.end())
                    : isGenuineBudgetContext(text, m.start(), m.end(), prevEnd));
            if (!allowedCustomerBudget) {
                return "raw_money_not_allowed";
            }
            prevEnd = m.end();
            prevWasValidBudget = true;
        }
        if (SPOKEN_MONEY_PATTERN.matcher(text).find()) {
            return "raw_money_not_allowed";
        }
        Matcher hr = SPOKEN_HUNDREDS_RUOI.matcher(text);
        int prevHrEnd = 0;
        while (hr.find()) {
            long val = (hr.group(1) != null ? VN_DIGITS.get(hr.group(1).toLowerCase(Locale.ROOT)) : 1) * 100_000L + 50_000L;
            boolean allowed = !customerBudgets.isEmpty()
                    && customerBudgets.contains(val)
                    && isGenuineBudgetContext(text, hr.start(), hr.end(), prevHrEnd);
            if (!allowed) {
                return "raw_money_not_allowed";
            }
            prevHrEnd = hr.end();
        }
        for (String clause : SUBCLAUSE_SPLIT.split(text)) {
            if (clause == null || clause.isBlank()) continue;
            if (PRICE_CLAUSE_CUE.matcher(clause).find() && BARE_5PLUS_AMOUNT.matcher(clause).find()) {
                return "raw_money_not_allowed";
            }
        }
        return null;
    }

    private boolean isGenuineBudgetContext(String text, int matchStart, int matchEnd, int minStartBoundary) {
        int clauseStart = Math.max(minStartBoundary, Math.max(0, matchStart - 55));
        for (int i = matchStart - 1; i >= clauseStart; i--) {
            char c = text.charAt(i);
            if (c == '\n' || c == '.' || c == '!' || c == '?' || c == ';' || c == ',' || c == '(' || c == ')') {
                clauseStart = i + 1;
                break;
            }
        }
        String before = text.substring(clauseStart, matchStart);
        String after = extractLocalAfterClause(text, matchEnd);

        if (FORBIDDEN_PRICE_AFTER.matcher(after).find()) return false;
        if (DIRECT_UPPER_BOUND_BEFORE.matcher(before).find()
                && !SHIPPING_OR_THRESHOLD_CLAUSE.matcher(before + " " + after).find()) {
            return true;
        }
        if (FORBIDDEN_PRICE_BEFORE.matcher(before).find()) return false;
        return BUDGET_CUE_BEFORE.matcher(before).find() || BUDGET_CUE_AFTER.matcher(after).find();
    }

    private boolean hasForbiddenPriceAfter(String text, int matchEnd) {
        return FORBIDDEN_PRICE_AFTER.matcher(extractLocalAfterClause(text, matchEnd)).find();
    }

    private String extractLocalAfterClause(String text, int matchEnd) {
        int clauseEnd = Math.min(text.length(), matchEnd + 55);
        for (int i = matchEnd; i < clauseEnd; i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '.' || c == '!' || c == '?' || c == ';' || c == ',' || c == ')') {
                clauseEnd = i;
                break;
            }
        }
        return text.substring(matchEnd, clauseEnd);
    }

    /**
     * Kiểm tra tính nhất quán khi câu trả lời khẳng định mức trần giá cho sản phẩm (vd: "Giá đều dưới 200k: {{P1}}, {{P2}}",
     * "Hai món đều dưới 200k"): nếu sản phẩm được tham chiếu trong cùng câu/danh sách có giá cao hơn mức trần thì từ chối.
     */
    private String checkUpperBoundProductConsistency(
            String rawReply,
            Map<Long, Product> productsById,
            List<Product> allProducts,
            Set<Product> allReferencedProducts
    ) {
        String norm = stripMarkdownEmphasis(normalizeUnicode(rawReply));
        Matcher m = RAW_MONEY_PATTERN.matcher(norm);
        while (m.find()) {
            List<Long> parsed = parseMoneyExpression(m.group());
            if (parsed.size() != 1) continue;
            long limit = parsed.get(0);

            int sentStart = findSentenceStart(norm, m.start());
            String prefixInSentence = norm.substring(sentStart, m.start());
            if (!UPPER_BOUND_CUE.matcher(prefixInSentence).find()) continue;
            if (NEGATED_UPPER_BOUND_BEFORE.matcher(prefixInSentence).find()) continue;

            int sentEnd = findSentenceEndWithOptionalList(norm, m.end());
            String tailFromLimit = norm.substring(m.end(), sentEnd);
            Matcher contrast = CONTRAST_CLAUSE_BREAK.matcher(tailFromLimit);
            if (contrast.find()) {
                sentEnd = m.end() + contrast.start();
            }
            String governedSpan = norm.substring(sentStart, sentEnd);
            if (SHIPPING_OR_THRESHOLD_CLAUSE.matcher(governedSpan).find()) continue;

            List<Product> governedProducts = collectProductsInSpan(governedSpan, productsById, allProducts);
            if (governedProducts.isEmpty() && COLLECTIVE_UPPER_BOUND_BEFORE.matcher(prefixInSentence).find()) {
                governedProducts = !allReferencedProducts.isEmpty()
                        ? new ArrayList<>(allReferencedProducts)
                        : collectProductsInSpan(norm, productsById, allProducts);
            }
            BigDecimal maxAllowed = BigDecimal.valueOf(limit);
            for (Product p : governedProducts) {
                if (p != null && p.getPrice() != null && p.getPrice().compareTo(maxAllowed) > 0) {
                    return "upper_bound_contradiction";
                }
            }
        }
        return null;
    }

    private int findSentenceStart(String text, int pos) {
        for (int i = pos - 1; i >= 0; i--) {
            char c = text.charAt(i);
            if (c == '\n' || c == '.' || c == '!' || c == '?' || c == ';') {
                return i + 1;
            }
        }
        return 0;
    }

    private int findSentenceEndWithOptionalList(String text, int pos) {
        int end = text.length();
        for (int i = pos; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '.' || c == '!' || c == '?' || c == ';') {
                end = i;
                break;
            }
            if (c == '\n') {
                end = i;
                String beforeNewline = text.substring(pos, i).trim();
                if (beforeNewline.endsWith(":")) {
                    Matcher listMatcher = LIST_CONTINUATION_LINES.matcher(text.substring(i));
                    if (listMatcher.find()) {
                        end = i + listMatcher.end();
                    }
                }
                break;
            }
        }
        return end;
    }

    private List<Product> collectProductsInSpan(String span, Map<Long, Product> productsById, List<Product> allProducts) {
        LinkedHashSet<Product> found = new LinkedHashSet<>();
        Matcher pm = PLACEHOLDER_PRODUCT_REF.matcher(span);
        while (pm.find()) {
            Product p = productsById.get(Long.parseLong(pm.group(1)));
            if (p != null) found.add(p);
        }
        String normSpan = VietnameseTextUtils.normalizeSearchText(span.replaceAll("\\{\\{[^{}]*\\}\\}", " "));
        record SpanHit(int start, int end, Product product) {}
        List<SpanHit> hits = new ArrayList<>();
        for (Product p : allProducts) {
            if (p.getName() == null || p.getName().isBlank()) continue;
            String normName = VietnameseTextUtils.normalizeSearchText(p.getName());
            if (normName.isBlank()) continue;
            int from = 0;
            while (from <= normSpan.length() - normName.length()) {
                int idx = normSpan.indexOf(normName, from);
                if (idx < 0) break;
                int e = idx + normName.length();
                boolean leftOk = idx == 0 || !Character.isLetterOrDigit(normSpan.charAt(idx - 1));
                boolean rightOk = e == normSpan.length() || !Character.isLetterOrDigit(normSpan.charAt(e));
                if (leftOk && rightOk) hits.add(new SpanHit(idx, e, p));
                from = idx + 1;
            }
        }
        hits.sort((a, b) -> Integer.compare(b.end() - b.start(), a.end() - a.start()));
        List<SpanHit> kept = new ArrayList<>();
        for (SpanHit h : hits) {
            if (kept.stream().noneMatch(k -> h.start() < k.end() && h.end() > k.start())) {
                kept.add(h);
                found.add(h.product());
            }
        }
        return new ArrayList<>(found);
    }

    private String checkRawVoucherCodes(String text, List<Product> products, Set<String> activeVoucherCodes) {
        Set<String> catalogUpper = collectCatalogUpperTokens(products);

        Matcher bm = BACKTICK_CODE.matcher(text);
        while (bm.find()) {
            String up = bm.group(1).trim().toUpperCase(Locale.ROOT);
            if (!isSafeNonVoucherToken(up, catalogUpper)) {
                return "raw_voucher_code_not_allowed";
            }
        }

        Matcher km = KEYWORD_CODE.matcher(text);
        while (km.find()) {
            String keyword = VietnameseTextUtils.normalizeSearchText(km.group(1));
            String quote = km.group(2);
            String raw = km.group(3).trim();
            String up = raw.toUpperCase(Locale.ROOT);
            String norm = VietnameseTextUtils.normalizeSearchText(raw);
            if (isSafeNonVoucherToken(up, catalogUpper)) continue;

            boolean quoted = quote != null && !quote.isEmpty();
            boolean allUpper = raw.equals(up) && raw.chars().anyMatch(Character::isLetter);
            boolean hasDigit = raw.chars().anyMatch(Character::isDigit);
            boolean isActionVerb = keyword.startsWith("nhap") || keyword.startsWith("dung") || keyword.startsWith("ap")
                    || keyword.startsWith("enter") || keyword.startsWith("use") || keyword.startsWith("apply");

            if (quoted || allUpper || hasDigit || (isActionVerb && !ORDINARY_AFTER_ACTION_WORDS.contains(norm))) {
                return "raw_voucher_code_not_allowed";
            }
        }

        Matcher am = ACTION_UPPER_CODE.matcher(text);
        while (am.find()) {
            if (!isSafeNonVoucherToken(am.group(1), catalogUpper)) {
                return "raw_voucher_code_not_allowed";
            }
        }

        Matcher sm = STANDALONE_UPPER_CODE.matcher(text);
        while (sm.find()) {
            String token = sm.group(1);
            if (activeVoucherCodes.contains(token)) {
                return "raw_voucher_code_not_allowed";
            }
            boolean hasLetter = token.chars().anyMatch(Character::isLetter);
            boolean hasDigit = token.chars().anyMatch(Character::isDigit);
            if (hasLetter && hasDigit && !isSafeNonVoucherToken(token, catalogUpper)) {
                return "raw_voucher_code_not_allowed";
            }
        }

        return null;
    }

    private String checkRawDiscountPercent(String text) {
        for (String clause : CLAUSE_SPLIT.split(text)) {
            if (clause == null || clause.isBlank()) continue;
            if (DISCOUNT_FRACTION.matcher(clause).find()) {
                return "raw_discount_percent_not_allowed";
            }
            String scrubbed = NON_DISCOUNT_PERCENT_PHRASE.matcher(clause).replaceAll(" ");
            if (PERCENT_EXPR.matcher(scrubbed).find() && DISCOUNT_WHOLE_WORD.matcher(scrubbed).find()) {
                return "raw_discount_percent_not_allowed";
            }
        }
        return null;
    }

    private boolean isSafeNonVoucherToken(String upperToken, Set<String> catalogUpper) {
        if (upperToken == null || upperToken.length() < 3) return true;
        if (SAFE_TECH_TOKENS.contains(upperToken)) return true;
        if (UNIT_OR_DURATION_UPPER.matcher(upperToken).matches()) return true;
        return catalogUpper.contains(upperToken);
    }

    private Set<Long> collectCustomerStatedAmounts(String userMessage, List<Map<String, String>> historyTurns) {
        Set<Long> amounts = new HashSet<>();
        extractAmountsFromUserText(userMessage, amounts);
        if (historyTurns != null) {
            for (Map<String, String> turn : historyTurns) {
                if (turn != null && "user".equalsIgnoreCase(turn.getOrDefault("role", "user"))) {
                    extractAmountsFromUserText(turn.getOrDefault("content", turn.getOrDefault("text", "")), amounts);
                }
            }
        }
        return amounts;
    }

    private void extractAmountsFromUserText(String text, Set<Long> out) {
        if (text == null || text.isBlank()) return;
        String norm = normalizeUnicode(text);
        // Xóa các chuỗi số đã khớp trước khi quét dạng chữ để "1,5 triệu" không bị tách thêm "triệu" = 1.000.000
        StringBuilder remainder = new StringBuilder();
        int lastEnd = 0;
        Matcher m = RAW_MONEY_PATTERN.matcher(norm);
        while (m.find()) {
            out.addAll(parseMoneyExpression(m.group()));
            remainder.append(norm, lastEnd, m.start()).append(' ');
            lastEnd = m.end();
        }
        remainder.append(norm, lastEnd, norm.length());

        String lowerRem = remainder.toString().toLowerCase(Locale.ROOT);
        Matcher mm = VN_MILLIONS.matcher(lowerRem);
        while (mm.find()) {
            long val = (mm.group(1) != null ? VN_DIGITS.get(mm.group(1)) : 1) * 1_000_000L
                    + (mm.group(2) != null ? 500_000L : 0L);
            out.add(val);
        }
        Matcher hm = VN_HUNDREDS.matcher(lowerRem);
        while (hm.find()) {
            long val = (hm.group(1) != null ? VN_DIGITS.get(hm.group(1)) : 1) * 100_000L
                    + (hm.group(2) != null ? 50_000L : 0L);
            out.add(val);
        }
    }

    private List<Long> parseMoneyExpression(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        String trimmed = raw.trim();

        Matcher range = Pattern.compile("(?iu)^(\\d{1,4}(?:[.,]\\d{1,2})?)\\s*-\\s*(\\d{1,4}(?:[.,]\\d{1,2})?)\\s*(k|nghìn|nghin|ngàn|ngan|triệu|trieu|tr)$").matcher(trimmed);
        if (range.matches()) {
            Long a = parseScaledNumber(range.group(1), range.group(3));
            Long b = parseScaledNumber(range.group(2), range.group(3));
            List<Long> res = new ArrayList<>();
            if (a != null) res.add(a);
            if (b != null) res.add(b);
            return res;
        }

        Matcher trTail = Pattern.compile("(?iu)^(\\d{1,3})\\s*(?:tr|triệu|trieu)\\s*(\\d{1,3})$").matcher(trimmed);
        if (trTail.matches()) {
            long whole = Long.parseLong(trTail.group(1)) * 1_000_000L;
            String f = trTail.group(2);
            long frac = switch (f.length()) {
                case 1 -> Long.parseLong(f) * 100_000L;
                case 2 -> Long.parseLong(f) * 10_000L;
                default -> Long.parseLong(f) * 1_000L;
            };
            return List.of(whole + frac);
        }

        Matcher prefix = Pattern.compile("(?iu)^(?:vnd|vnđ|₫|đ|\\$|usd|eur|€|£)\\s*(\\d{1,3}(?:[., ]\\d{3})*(?:[.,]\\d{1,2})?)$").matcher(trimmed);
        if (prefix.matches()) {
            try {
                return List.of(Long.parseLong(prefix.group(1).replaceAll("[., ]", "")));
            } catch (NumberFormatException ignored) {
                return List.of();
            }
        }

        if (trimmed.matches("^\\d{1,3}(?:[.,]\\d{3})+$")) {
            try {
                return List.of(Long.parseLong(trimmed.replaceAll("[.,]", "")));
            } catch (NumberFormatException ignored) {
                return List.of();
            }
        }

        Matcher suffix = Pattern.compile("(?iu)^(\\d+(?:[., ]\\d+)*)\\s*(.+)$").matcher(trimmed);
        if (suffix.matches()) {
            Long v = parseScaledNumber(suffix.group(1), suffix.group(2));
            return v != null ? List.of(v) : List.of();
        }
        return List.of();
    }

    private Long parseScaledNumber(String numPart, String unitRaw) {
        String unit = VietnameseTextUtils.normalizeSearchText(unitRaw);
        try {
            if (unit.equals("k") || unit.startsWith("nghin") || unit.startsWith("ngan")) {
                return Math.round(Double.parseDouble(numPart.replace(" ", "").replace(',', '.')) * 1_000L);
            }
            if (unit.equals("tr") || unit.startsWith("trieu")) {
                return Math.round(Double.parseDouble(numPart.replace(" ", "").replace(',', '.')) * 1_000_000L);
            }
            return Long.parseLong(numPart.replaceAll("[., ]", ""));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String formatVoucherBenefit(Voucher v, boolean english) {
        if (v.getDiscountType() == DiscountType.FIXED) {
            return english
                    ? (MoneyUtils.formatVnd(v.getDiscountValue()) + " off")
                    : ("Giảm trực tiếp " + MoneyUtils.formatVnd(v.getDiscountValue()));
        }
        String pct = v.getDiscountValue().stripTrailingZeros().toPlainString() + "%";
        if (english) {
            String maxStr = v.getMaxDiscount() != null ? (" (up to " + MoneyUtils.formatVnd(v.getMaxDiscount()) + ")") : "";
            return pct + " off" + maxStr;
        }
        String maxStr = v.getMaxDiscount() != null ? (" (tối đa " + MoneyUtils.formatVnd(v.getMaxDiscount()) + ")") : "";
        return "Giảm " + pct + maxStr;
    }

    private Set<String> collectCatalogUpperTokens(List<Product> products) {
        Set<String> tokens = new HashSet<>();
        for (Product p : products) {
            addUpperTokens(tokens, p.getName());
            if (p.getShop() != null) addUpperTokens(tokens, p.getShop().getName());
            if (p.getProvince() != null) addUpperTokens(tokens, p.getProvince().getName());
        }
        return tokens;
    }

    private void addUpperTokens(Set<String> out, String text) {
        if (text == null || text.isBlank()) return;
        Matcher m = STANDALONE_UPPER_CODE.matcher(text.toUpperCase(Locale.ROOT));
        while (m.find()) out.add(m.group(1));
    }

    private static String normalizeUnicode(String text) {
        String s = Normalizer.normalize(text, Normalizer.Form.NFKC);
        s = s.replaceAll("[\\u00A0\\u2007\\u202F]+", " ");
        s = s.replaceAll("[\\u2010-\\u2015\\u2212]", "-");
        s = s.replaceAll("[\\u201C\\u201D\\u201E\\u201F\\u00AB\\u00BB]", "\"");
        s = s.replaceAll("[\\u2018\\u2019\\u201A\\u201B]", "'");
        return s;
    }

    private static String stripMarkdownEmphasis(String text) {
        return text.replaceAll("\\*{1,3}|__|~~", "");
    }

    private record PlaceholderReplacement(int start, int end, String value) {}

    private record PlaceholderEval(boolean valid, String rendered, String errorReason) {
        static PlaceholderEval ok(String rendered) {
            return new PlaceholderEval(true, rendered, null);
        }

        static PlaceholderEval error(String reason) {
            return new PlaceholderEval(false, null, reason);
        }
    }
}
