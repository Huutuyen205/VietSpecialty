package com.vietspecialty.service.ai;

import com.vietspecialty.util.VietnameseTextUtils;
import org.springframework.stereotype.Component;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bộ nhận diện dữ liệu nhạy cảm dùng chung cho tin nhắn hiện tại và lịch sử hội thoại:
 * - Chữ số (an toàn theo mặc định): loại bỏ số tiền/khoảng ngân sách và số lượng có đơn vị,
 *   mọi chuỗi còn lại gom được từ 8 chữ số trở lên hoặc mã đơn/vận đơn đều bị giữ xử lý cục bộ.
 * - Tên người nhận và địa chỉ đường phố (best-effort, nhẹ nhàng): thay bằng "[đã ẩn]" thay vì chặn lượt chat.
 */
@Component
public class ChatPrivacyDetector {

    public static final String REDACTED_PLACEHOLDER = "[đã ẩn]";

    private static final Pattern ZERO_WIDTH = Pattern.compile("[\\u200B-\\u200D\\uFEFF]");
    private static final Pattern UNICODE_SPACES = Pattern.compile("[\\u00A0\\u2007\\u202F\\t\\f\\v]+");
    private static final Pattern UNICODE_DASHES = Pattern.compile("[\\u2010-\\u2015\\u2212]");
    private static final Pattern MULTI_SPACE = Pattern.compile(" {2,}");

    // Số điện thoại nội địa / quốc tế đầy đủ (chạy SAU khi tách ngày tháng & khoảng giá hai đầu)
    private static final Pattern COMPLETE_PHONE_PATTERN = Pattern.compile(
            "(?iu)(?<![0-9.,])(?:(?:\\+\\s*84|0084|84(?![\\s.\\-]*00))(?:[\\s.\\-_/(),\\[\\]|·•]*\\d){9,10}|0[1-9](?:[\\s.\\-_/(),\\[\\]|·•]*\\d){8,9})(?!\\d)(?!\\s*(?:₫|đ(?![\\p{L}0-9])|vnđ(?![\\p{L}0-9])|vnd(?![\\p{L}0-9])|đồng(?![\\p{L}0-9])|dong(?![\\p{L}0-9])))"
    );

    // Các token số vô hại có ranh giới chặt: số 9 chữ số KHÔNG kèm tiền tệ/đơn vị bậc (nghìn/triệu) không bao giờ coi là tiền trần (>= 100 triệu)
    private static final Pattern DATE_PATTERN = Pattern.compile(
            "(?<!\\d)(?:(?:0?[1-9]|[12]\\d|3[01])[/\\-.](?:0?[1-9]|1[0-2])[/\\-.](?:19|20)\\d{2}|(?:19|20)\\d{2}[/\\-.](?:0?[1-9]|1[0-2])[/\\-.](?:0?[1-9]|[12]\\d|3[01]))(?!\\d)"
    );
    private static final Pattern TWO_SIDED_VND_PRICE_RANGE = Pattern.compile(
            "(?iu)(?<![0-9.,+])(?:[1-9]\\d{0,2}\\.\\d{2}0|[1-9]\\d?\\.\\d{3}\\.\\d{2}0)\\s*(?:-|đến|tới|to)\\s*(?:[1-9]\\d{0,2}\\.\\d{2}0|[1-9]\\d?\\.\\d{3}\\.\\d{2}0)(?:\\s*(?:₫|đ(?![\\p{L}0-9])|vnđ(?![\\p{L}0-9])|vnd(?![\\p{L}0-9])|đồng(?![\\p{L}0-9])|dong(?![\\p{L}0-9])))?(?![0-9.])"
    );
    private static final Pattern GROUPED_MONEY_WITH_CURRENCY = Pattern.compile(
            "(?iu)(?<![0-9.,+])\\d{1,3}(?:\\.\\d{3})+(?:\\s*(?:-|đến|tới|to)\\s*\\d{1,3}(?:\\.\\d{3})+)?\\s*(?:₫|đ(?![\\p{L}0-9])|vnđ(?![\\p{L}0-9])|vnd(?![\\p{L}0-9])|đồng(?![\\p{L}0-9])|dong(?![\\p{L}0-9]))(?![0-9.])"
    );
    private static final Pattern GROUPED_MONEY_BARE_RANGE = Pattern.compile(
            "(?iu)(?<![0-9.,+])(?:[1-9]\\d{0,2}\\.\\d{3}|[1-9]\\d?\\.\\d{3}\\.\\d{3})(?:\\s*(?:-|đến|tới|to)\\s*(?:[1-9]\\d{0,2}\\.\\d{3}|[1-9]\\d?\\.\\d{3}\\.\\d{3}))?(?![0-9.])"
    );
    private static final Pattern SCALED_MONEY_RANGE = Pattern.compile(
            "(?iu)(?<![0-9.,+])\\d{1,4}(?:[.,]\\d{1,2})?\\s*(?:k(?![a-zà-ỹ0-9])|nghìn|nghin|ngàn|ngan|triệu|trieu|tr(?![a-zà-ỹ]))?(?:\\s*(?:-|đến|tới|to)\\s*\\d{1,4}(?:[.,]\\d{1,2})?)?\\s*(?:k(?![a-zà-ỹ0-9])|nghìn(?![a-zà-ỹ])|nghin(?![a-zà-ỹ])|ngàn(?![a-zà-ỹ])|ngan(?![a-zà-ỹ])|triệu(?![a-zà-ỹ])|trieu(?![a-zà-ỹ])|tr(?![a-zà-ỹ])|₫|đ(?![a-zà-ỹ])|vnđ(?![a-zà-ỹ])|vnd(?![a-zà-ỹ])|đồng(?![a-zà-ỹ])|dong(?![a-zà-ỹ]))"
    );
    private static final Pattern TAIL_MILLION = Pattern.compile("(?iu)(?<![0-9.,+])\\d{1,3}\\s*(?:tr|triệu|trieu)\\s*\\d{1,3}(?!\\d)");
    private static final Pattern QUANTITY_UNIT = Pattern.compile(
            "(?iu)(?<![0-9.,+])\\d{1,4}(?:[.,]\\d{1,2})?\\s*(?:hộp|gói|chai|túi|hũ|bình|quả|bó|cái|chiếc|phần|suất|lọ|kg|ký|g(?![a-zà-ỹ])|gam|gram|grams|ml|lít|giờ|h(?![a-zà-ỹ])|ngày|tháng|tuần|năm|sao|tỉnh|thành|người|món|loại|đặc\\s+sản|sản\\s+phẩm|lượt|boxes?|packs?|bottles?|bags?|jars?|days?|hours?|months?|years?)(?![\\p{L}0-9])"
    );

    // Chuỗi chữ số bất kỳ nối qua dấu phân cách, ngoặc, thanh đứng, dấu chấm giữa (không bị chặn bởi chữ dính cuối như "0912345678nhé")
    private static final Pattern DIGIT_RUN_PATTERN = Pattern.compile(
            "(?<!\\d)\\+?\\s*(?:\\(\\s*\\d{1,4}\\s*\\)|\\[\\s*\\d{1,4}\\s*\\]|\\d)(?:[\\s.\\-_/(),\\[\\]|·•+]*\\d)*"
    );
    private static final Pattern MASKED_PHONE_PATTERN = Pattern.compile("(?<!\\d)0\\d{2,3}\\*{2,4}\\d{2,3}(?!\\d)");

    // Mã đơn chuẩn production (CodeGenerator): (VSG|VS|ORD) + 6 chữ số yyMMdd + 6 ký tự hậu tố (có thể có dấu tách)
    private static final Pattern PROD_ORDER_CODE = Pattern.compile(
            "(?i)(?<![A-Z0-9])(VSG|VS|ORD)[\\s._-]*(\\d{2}[\\s._-]?\\d{2}[\\s._-]?\\d{2})[\\s._-]*([A-Z0-9]{6})(?![A-Z0-9])"
    );
    private static final Pattern COMPACT_ORDER_CODE = Pattern.compile(
            "(?i)(?<![A-Z0-9])(VSG|VS|ORD)([A-Z0-9-]{4,22})(?![A-Z0-9])"
    );
    private static final Pattern SPLIT_SHORT_ORDER_CODE = Pattern.compile(
            "(?i)(?<![A-Z0-9])(VSG|VS|ORD)[\\s._-]+(?!\\d+(?:k|g|gam|gr|gram|grams|kg|ml|l|lit|lít|tr|h|đ|₫|vnd)?(?![\\p{L}0-9]))([A-Z0-9-]{4,16})(?![A-Z0-9])"
    );
    // Mã đơn trần yyMMdd + 6 ký tự (không phân biệt hoa thường, cho phép 1 dấu tách giữa ngày và hậu tố)
    private static final Pattern BARE_DATE_ORDER_CODE = Pattern.compile(
            "(?i)(?<![A-Z0-9])(2[0-9](?:0[1-9]|1[0-2])(?:0[1-9]|[12][0-9]|3[01]))[\\s._-]?([A-Z0-9]{6})(?![A-Z0-9])"
    );
    // Mã vận đơn hãng vận chuyển thực tế (không khớp "best 500g" hay từ tiếng Anh thường)
    private static final Pattern CARRIER_TRACKING_CODE = Pattern.compile(
            "(?i)(?<![A-Z0-9])(?:(?:GHN|GHTK|VTP|JNT|SPX|VNPOST|EMS|NJV)[\\s._-]*[A-Z0-9-]{6,20}|VTP-[A-Z0-9-]{4,20})(?![A-Z0-9])"
    );

    // Tên người nhận & địa chỉ đường phố (chỉ dùng để thay bằng "[đã ẩn]", không chặn lượt chat)
    private static final Pattern VI_DELIVERY_PERSON_PATTERN = Pattern.compile(
            "((?:giao\\s+(?:hàng\\s+)?cho|gửi\\s+(?:hàng\\s+)?cho|ship\\s+(?:hàng\\s+)?cho|người\\s+nhận(?:\\s+là)?|tên\\s+người\\s+nhận(?:\\s+là)?)\\s+)(\\p{Lu}\\p{L}+(?:\\s+\\p{Lu}\\p{L}+){1,3})"
    );
    private static final Pattern VI_SURNAME_AFTER_CHO_PATTERN = Pattern.compile(
            "(cho\\s+(?:(?:anh|chị|cô|chú|bác|ông|bà)\\s+)?)((?:Nguyễn|Trần|Lê|Phạm|Hoàng|Huỳnh|Phan|Vũ|Võ|Đặng|Bùi|Đỗ|Hồ|Ngô|Dương|Lý|Trương|Đinh)\\s+\\p{Lu}\\p{L}+(?:\\s+\\p{Lu}\\p{L}+){0,2})"
    );
    private static final Pattern EN_DELIVERY_PERSON_PATTERN = Pattern.compile(
            "((?:[Dd]eliver(?:y)?\\s+to|[Ss]hip(?:ping)?\\s+to|[Rr]ecipient:?|[Pp]ackage\\s+for|[Pp]arcel\\s+for|[Aa]ddressed\\s+to)\\s+)([A-Z][a-z]+(?:\\s+[A-Z][a-z]+){1,3})"
    );
    private static final Pattern VI_STREET_CUE_PATTERN = Pattern.compile(
            "((?:địa\\s+chỉ|số\\s+nhà|giao\\s+(?:tới|đến|tại)|ship\\s+(?:tới|đến)|gửi\\s+(?:tới|đến)|đường|phố|ngõ|ngách|hẻm)\\s+(?:số\\s+)?)(\\d{1,4}[A-Za-z]?(?:/\\d{1,3})?\\s+(?:(?:đường|phố|ngõ|hẻm|ngách)\\s+)?\\p{Lu}\\p{L}+(?:\\s+\\p{Lu}\\p{L}+){1,3})"
    );
    private static final Pattern VI_HOUSE_STREET_COMMA_PATTERN = Pattern.compile(
            "(?<![0-9.,])\\b(\\d{1,4}[A-Za-z]?(?:/\\d{1,3})?\\s+(?:(?:đường|phố|ngõ|hẻm|ngách)\\s+)?\\p{Lu}\\p{L}+(?:\\s+\\p{Lu}\\p{L}+){1,3})(?=\\s*,)"
    );
    private static final Pattern EN_STREET_ADDRESS_PATTERN = Pattern.compile(
            "(?i)(?<![A-Za-z0-9])(\\d{1,5}[A-Za-z]?\\s+[A-Za-z][A-Za-z'\\-]+(?:\\s+[A-Za-z][A-Za-z'\\-]+){0,3}\\s+(?:street|st\\.?|avenue|ave\\.?|road|rd\\.?|lane|ln\\.?|boulevard|blvd\\.?|drive|dr\\.?|court|ct\\.?|way|alley))(?![A-Za-z])"
    );

    private static final Set<String> NON_PERSON_OR_PLACE_PHRASES = Set.of(
            "can tho", "hai phong", "quang ninh", "ha noi", "ho chi minh", "ho chi minh city", "da nang",
            "sai gon", "thai nguyen", "son la", "ben tre", "khanh hoa", "lam dong", "ca mau", "phu quoc",
            "soc trang", "an giang", "tay ninh", "dong thap", "quang ngai", "thanh hoa", "ha tinh",
            "cao bang", "dien bien", "hai duong", "binh dinh", "thua thien hue", "nha trang", "da lat",
            "hoi an", "vung tau", "bien hoa", "phan thiet", "thu duc", "quy nhon", "buon ma thuot", "pleiku",
            "my tho", "long xuyen", "rach gia", "ha long", "mong cai", "uong bi", "cam pha", "sa pa", "sapa",
            "tam dao", "phu ly", "nam dinh", "dong hoi", "dong ha", "tam ky", "tuy hoa", "cam ranh", "phan rang",
            "bao loc", "thu dau mot", "di an", "thuan an", "tan an", "vinh long", "tra vinh", "bac lieu",
            "chau doc", "ha tien", "con dao", "cat ba", "ly son", "cu chi", "binh thanh", "tan binh", "go vap",
            "cau giay", "hoan kiem", "dong da", "ba dinh", "long bien", "ha dong",
            "new york", "los angeles", "san francisco", "london", "tokyo", "singapore", "vietnam", "viet nam",
            "me chong", "ba ngoai", "ba noi", "ong ngoai", "ong noi", "bo me", "cha me", "vo chong",
            "my boss", "my mom", "my dad", "my parents", "my family", "new year", "vietnamese new year", "lunar new year",
            "keo dua", "banh pia", "me xung", "tom chua", "mat ong", "yen sao", "mac ca", "ca phe",
            "mien dong", "tra sen", "thit trau", "nuoc mam", "banh chung", "banh tet"
    );
    private static final Set<String> NON_PERSON_OR_ADDRESS_WORDS = Set.of(
            "vietspecialty", "ocop", "vnpay", "cod", "tet", "tra", "che", "banh", "keo", "mam", "thit",
            "ruou", "phe", "toi", "tom", "hat", "pia", "xoai", "buoi",
            "tinh", "thanh", "nguoi", "mon", "loai", "dac", "san", "hop", "goi", "chai", "tui", "hu", "qua",
            "gia", "dinh", "sep", "boss", "mom", "dad", "mother", "father", "parents", "family", "holiday", "year",
            "gift", "tea", "coffee", "honey", "city", "province", "district", "country", "shop", "htx"
    );

    private static final Pattern NON_DIGITS = Pattern.compile("[^0-9]");

    /** Chuẩn hóa NFKC, khoảng trắng không ngắt, ký tự rỗng và gạch ngang Unicode. */
    public String normalizeForScan(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String s = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        s = ZERO_WIDTH.matcher(s).replaceAll("");
        s = UNICODE_SPACES.matcher(s).replaceAll(" ");
        s = UNICODE_DASHES.matcher(s).replaceAll("-");
        s = MULTI_SPACE.matcher(s).replaceAll(" ");
        return s.trim();
    }

    /** Kiểm tra dữ liệu số/mã nhạy cảm (phải xử lý cục bộ và loại khỏi lịch sử gửi Gemini). */
    public boolean containsSensitiveDigitsOrCodes(String text) {
        if (text == null || text.isBlank()) return false;
        return containsOrderOrTrackingCode(text) || containsPhoneLikeRun(text);
    }

    /** Kiểm tra mã đơn (VS/VSG/ORD kể cả có dấu cách trong hậu tố, mã trần yyMMdd+6) hoặc mã vận đơn hãng. */
    public boolean containsOrderOrTrackingCode(String text) {
        String s = normalizeForScan(text);
        if (s.isEmpty()) return false;
        if (!extractOrderCodeCandidates(s).isEmpty()) return true;
        String withoutUnits = QUANTITY_UNIT.matcher(s).replaceAll(" ");
        Matcher cm = CARRIER_TRACKING_CODE.matcher(withoutUnits);
        while (cm.find()) {
            if (countDigits(cm.group()) >= 4 || cm.group().toUpperCase(Locale.ROOT).startsWith("VTP-")) {
                if (hasDigit(cm.group())) return true;
            }
        }
        return false;
    }

    /**
     * Trích xuất ứng viên mã đơn hợp lệ (có ít nhất 1 chữ số) để tra cứu DB.
     * Với mã trần yyMMdd+6, sinh thêm dạng có tiền tố "VS" để tra cứu trực tiếp đơn hàng.
     */
    public List<String> extractOrderCodeCandidates(String text) {
        String s = normalizeForScan(text);
        if (s.isEmpty()) return List.of();
        LinkedHashSet<String> out = new LinkedHashSet<>();

        // Ưu tiên khớp chuẩn production (prefix + 6 số ngày + 6 ký tự hậu tố) một khối kín trước, rồi xóa khối đó để không tách ngắn hay nuốt SĐT phía sau
        StringBuilder remainder = new StringBuilder();
        int lastEnd = 0;
        Matcher prod = PROD_ORDER_CODE.matcher(s);
        while (prod.find()) {
            String prefix = prod.group(1).toUpperCase(Locale.ROOT);
            String datePart = prod.group(2).replaceAll("[\\s._-]+", "");
            String suffixPart = prod.group(3).toUpperCase(Locale.ROOT);
            out.add(prefix + datePart + suffixPart);
            remainder.append(s, lastEnd, prod.start()).append(' ');
            lastEnd = prod.end();
        }
        remainder.append(s, lastEnd, s.length());
        String rem = remainder.toString();

        Matcher compact = COMPACT_ORDER_CODE.matcher(rem);
        StringBuilder remAfterCompact = new StringBuilder();
        lastEnd = 0;
        while (compact.find()) {
            String prefix = compact.group(1).toUpperCase(Locale.ROOT);
            String suffix = compact.group(2).toUpperCase(Locale.ROOT);
            if (hasDigit(suffix)) {
                out.add(prefix + suffix);
                remAfterCompact.append(rem, lastEnd, compact.start()).append(' ');
                lastEnd = compact.end();
            }
        }
        remAfterCompact.append(rem, lastEnd, rem.length());
        rem = remAfterCompact.toString();

        Matcher split = SPLIT_SHORT_ORDER_CODE.matcher(rem);
        while (split.find()) {
            String prefix = split.group(1).toUpperCase(Locale.ROOT);
            String rawSuffix = split.group(2).toUpperCase(Locale.ROOT);
            String joined = rawSuffix.replaceAll("[\\s._-]+", "");
            if (joined.length() >= 4 && joined.length() <= 16 && hasDigit(joined)) {
                out.add(prefix + joined);
                if (rawSuffix.contains("-")) {
                    out.add(prefix + "-" + rawSuffix);
                }
            }
        }

        Matcher bare = BARE_DATE_ORDER_CODE.matcher(rem);
        while (bare.find()) {
            String joined = (bare.group(1) + bare.group(2)).toUpperCase(Locale.ROOT);
            if (joined.chars().anyMatch(Character::isLetter)) {
                out.add("VS" + joined);
                out.add(joined);
            }
        }

        return new ArrayList<>(out);
    }

    /**
     * An toàn theo mặc định cho chữ số: tách mã đơn, ngày tháng và khoảng giá hai đầu trước,
     * nhận diện SĐT nội địa/quốc tế, xóa số tiền (số trần tối đa 8 chữ số) và số lượng có đơn vị;
     * mọi chuỗi còn lại từ 8 chữ số trở lên (kể cả SĐT 9 chữ số có dấu chấm) đều nhạy cảm trong mọi ngữ cảnh.
     */
    public boolean containsPhoneLikeRun(String text) {
        String s = normalizeForScan(text);
        if (s.isEmpty()) return false;
        if (MASKED_PHONE_PATTERN.matcher(s).find()) return true;
        String preCleaned = stripDatesAndTwoSidedPriceRanges(stripOrderCodesOnly(s));
        if (COMPLETE_PHONE_PATTERN.matcher(preCleaned).find()) return true;
        String cleaned = stripNonSensitiveNumbers(preCleaned);
        Matcher dm = DIGIT_RUN_PATTERN.matcher(cleaned);
        while (dm.find()) {
            if (countDigits(dm.group()) >= 8) {
                return true;
            }
        }
        return false;
    }

    /** Trích xuất các ứng viên SĐT hoàn chỉnh sau khi tách riêng mã đơn, ngày tháng, số tiền và số lượng có đơn vị. */
    public List<String> extractNormalizedPhoneCandidates(String text) {
        String s = normalizeForScan(text);
        if (s.isEmpty()) return List.of();
        String preCleaned = stripDatesAndTwoSidedPriceRanges(stripOrderCodesOnly(s));
        LinkedHashSet<String> results = new LinkedHashSet<>();

        addPhoneMatches(COMPLETE_PHONE_PATTERN.matcher(preCleaned), results);
        String cleaned = stripNonSensitiveNumbers(preCleaned);
        addPhoneMatches(DIGIT_RUN_PATTERN.matcher(cleaned), results);
        return new ArrayList<>(results);
    }

    private void addPhoneMatches(Matcher matcher, Set<String> results) {
        while (matcher.find()) {
            String rawDigits = NON_DIGITS.matcher(matcher.group()).replaceAll("");
            if (rawDigits.length() < 9 || rawDigits.length() > 15) continue;
            String normalized = normalizePhoneDigits(rawDigits);
            if (normalized.length() >= 9 && normalized.length() <= 15) {
                results.add(normalized);
            }
        }
    }

    /** Xác minh SĐT người nhận bằng so khớp ĐÚNG NGUYÊN VẸN từng ứng viên hoàn chỉnh. */
    public boolean matchesReceiverPhone(String message, String receiverPhone) {
        if (message == null || message.isBlank() || receiverPhone == null || receiverPhone.isBlank()) {
            return false;
        }
        String wanted = normalizePhoneDigits(receiverPhone);
        if (wanted.length() < 9) return false;
        return extractNormalizedPhoneCandidates(message).stream().anyMatch(wanted::equals);
    }

    /**
     * Ẩn nhẹ nhàng tên người nhận và địa chỉ đường phố bằng "[đã ẩn]" mà KHÔNG chặn lượt chat.
     * Bỏ qua tỉnh/thành phố, từ gia đình, ngày lễ, cụm tên sản phẩm danh mục, ngân sách và số lượng.
     */
    public String redactNamesAndAddresses(String text, Set<String> extraPlaceNames, Set<String> catalogPhrases) {
        if (text == null || text.isBlank()) return text;
        String s = normalizeForScan(text);
        Set<String> places = extraPlaceNames != null ? extraPlaceNames : Set.of();
        Set<String> catalog = catalogPhrases != null ? catalogPhrases : Set.of();

        s = replaceAddressMatches(s, EN_STREET_ADDRESS_PATTERN, 1, places, catalog);
        s = replaceAddressMatches(s, VI_STREET_CUE_PATTERN, 2, places, catalog);
        s = replaceAddressMatches(s, VI_HOUSE_STREET_COMMA_PATTERN, 1, places, catalog);
        s = replacePersonMatches(s, VI_DELIVERY_PERSON_PATTERN, places, catalog);
        s = replacePersonMatches(s, VI_SURNAME_AFTER_CHO_PATTERN, places, catalog);
        s = replacePersonMatches(s, EN_DELIVERY_PERSON_PATTERN, places, catalog);
        return s;
    }

    private String replacePersonMatches(String input, Pattern pattern, Set<String> places, Set<String> catalogPhrases) {
        Matcher m = pattern.matcher(input);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String cue = m.group(1);
            String candidate = m.group(2);
            if (isLikelyPersonName(candidate, places, catalogPhrases)) {
                m.appendReplacement(sb, Matcher.quoteReplacement(cue + REDACTED_PLACEHOLDER));
            } else {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private String replaceAddressMatches(String input, Pattern pattern, int addrGroup, Set<String> places, Set<String> catalogPhrases) {
        Matcher m = pattern.matcher(input);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String candidate = m.group(addrGroup);
            if (isLikelyStreetAddress(candidate, places, catalogPhrases)) {
                String prefix = addrGroup == 2 ? m.group(1) : "";
                m.appendReplacement(sb, Matcher.quoteReplacement(prefix + REDACTED_PLACEHOLDER));
            } else {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private boolean isLikelyPersonName(String candidate, Set<String> places, Set<String> catalogPhrases) {
        if (candidate == null || candidate.isBlank()) return false;
        String norm = VietnameseTextUtils.normalizeSearchText(candidate);
        if (NON_PERSON_OR_PLACE_PHRASES.contains(norm) || places.contains(norm) || catalogPhrases.contains(norm)) {
            return false;
        }
        String[] words = norm.split("\\s+");
        if (words.length < 2 || words.length > 4) return false;
        for (String w : words) {
            if (NON_PERSON_OR_ADDRESS_WORDS.contains(w)) return false;
        }
        return true;
    }

    private boolean isLikelyStreetAddress(String candidate, Set<String> places, Set<String> catalogPhrases) {
        if (candidate == null || candidate.isBlank()) return false;
        String norm = VietnameseTextUtils.normalizeSearchText(candidate);
        // Không coi mốc ngân sách (150k, 300k) là số nhà
        if (norm.matches("^\\d+[km]\\b.*")) return false;
        String withoutNum = norm.replaceFirst("^\\d+[a-z]?(?:/\\d+)?\\s+", "");
        if (withoutNum.isBlank() || NON_PERSON_OR_PLACE_PHRASES.contains(withoutNum)
                || places.contains(withoutNum) || catalogPhrases.contains(withoutNum)) {
            return false;
        }
        String[] words = withoutNum.split("\\s+");
        if (words.length < 2) return false;
        for (String w : words) {
            if (NON_PERSON_OR_ADDRESS_WORDS.contains(w)) return false;
        }
        return true;
    }

    private String stripOrderCodesOnly(String normalized) {
        String res = PROD_ORDER_CODE.matcher(normalized).replaceAll(" ");
        res = COMPACT_ORDER_CODE.matcher(res).replaceAll(m -> hasDigit(m.group(2)) ? " " : Matcher.quoteReplacement(m.group()));
        res = SPLIT_SHORT_ORDER_CODE.matcher(res).replaceAll(m -> hasDigit(m.group(2)) ? " " : Matcher.quoteReplacement(m.group()));
        res = BARE_DATE_ORDER_CODE.matcher(res).replaceAll(m ->
                (m.group(1) + m.group(2)).chars().anyMatch(Character::isLetter) ? " " : Matcher.quoteReplacement(m.group()));
        res = CARRIER_TRACKING_CODE.matcher(res).replaceAll(m -> hasDigit(m.group()) ? " " : Matcher.quoteReplacement(m.group()));
        return res;
    }

    private String stripDatesAndTwoSidedPriceRanges(String text) {
        String res = DATE_PATTERN.matcher(text).replaceAll(" ");
        res = TWO_SIDED_VND_PRICE_RANGE.matcher(res).replaceAll(" ");
        return res;
    }

    private String stripNonSensitiveNumbers(String text) {
        String res = stripDatesAndTwoSidedPriceRanges(text);
        res = GROUPED_MONEY_WITH_CURRENCY.matcher(res).replaceAll(" ");
        res = GROUPED_MONEY_BARE_RANGE.matcher(res).replaceAll(" ");
        res = TAIL_MILLION.matcher(res).replaceAll(" ");
        res = SCALED_MONEY_RANGE.matcher(res).replaceAll(" ");
        res = QUANTITY_UNIT.matcher(res).replaceAll(" ");
        return res;
    }

    public static String normalizePhoneDigits(String phone) {
        if (phone == null) return "";
        String d = NON_DIGITS.matcher(phone).replaceAll("");
        if (d.startsWith("0084") && d.length() >= 13 && d.length() <= 14) {
            return "0" + d.substring(4);
        }
        if (d.startsWith("840") && d.length() >= 11 && d.length() <= 13) {
            return "0" + d.substring(3);
        }
        if (d.startsWith("84") && d.length() >= 11 && d.length() <= 12) {
            return "0" + d.substring(2);
        }
        if (d.length() == 9 && d.charAt(0) != '0') {
            return "0" + d;
        }
        return d;
    }

    private static int countDigits(String s) {
        int c = 0;
        for (int i = 0; i < s.length(); i++) {
            if (Character.isDigit(s.charAt(i))) c++;
        }
        return c;
    }

    private static boolean hasDigit(String s) {
        return countDigits(s) > 0;
    }
}
