package com.vietspecialty.service.ai;

import com.vietspecialty.config.AppProperties;
import com.vietspecialty.domain.entity.Product;
import com.vietspecialty.util.MoneyUtils;
import com.vietspecialty.util.VietnameseTextUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Công cụ tính toán xác định cho chat: tách nhiều món + số lượng và tính tiền/phí ship theo từng shop bằng code,
 * so sánh hạn dùng/giá giữa hai sản phẩm bằng dữ liệu thật. Không để model tự tính hay tự bịa số liệu.
 */
@Component
@RequiredArgsConstructor
public class ChatCommerceTools {

    private final AppProperties appProperties;

    public record QuoteLine(Product product, int quantity, String phrase) {}

    public record ShopQuoteGroup(Long shopId, String shopName, List<QuoteLine> lines,
                                 BigDecimal subtotal, BigDecimal standardShipping) {}

    public record QuoteCalculation(List<ShopQuoteGroup> shopGroups,
                                   BigDecimal goodsSubtotal,
                                   BigDecimal shippingTotal,
                                   BigDecimal grandTotal,
                                   BigDecimal freeThreshold,
                                   BigDecimal standardFee,
                                   BigDecimal expressFee) {}

    public record ParsedQuote(List<QuoteLine> lines, List<String> unmatched) {
        public int segments() {
            return lines.size() + unmatched.size();
        }
    }

    private static final Map<String, Integer> NUMBER_WORDS = Map.ofEntries(
            Map.entry("mot", 1), Map.entry("hai", 2), Map.entry("ba", 3), Map.entry("bon", 4), Map.entry("tu", 4),
            Map.entry("nam", 5), Map.entry("sau", 6), Map.entry("bay", 7), Map.entry("tam", 8),
            Map.entry("chin", 9), Map.entry("muoi", 10));
    private static final Set<String> UNIT_WORDS = Set.of(
            "hop", "goi", "chai", "tui", "hu", "binh", "bo", "cai", "phan", "lon", "kg", "ky", "thung", "set", "combo");
    private static final Set<String> DELIMITERS = Set.of(
            "voi", "va", "them", "cong", "thi", "neu", "tong", "het", "bao", "la", "tinh", "ship", "phi", "giao", "can",
            "nhe", "nha", "vay", "luon", "roi", "hay", ",", "+", "gom", "ap", "dung", "khong", "bang", "x");
    private static final Set<String> FILLER = Set.of(
            "cho", "minh", "lay", "mua", "toi", "em", "loai", "cai", "cua", "shop", "mon", "dat", "an", "ban", "xin", "oi",
            "gia", "de", "hang", "san", "pham", "dac");

    private static String norm(String s) {
        return VietnameseTextUtils.normalizeSearchText(s).replace(",", " , ").replace("+", " + ")
                .replaceAll("[^a-z0-9,+\\s]", " ").replaceAll("\\s+", " ").trim();
    }

    private static Set<String> nameWords(Product p) {
        return new HashSet<>(Arrays.asList(VietnameseTextUtils.normalizeSearchText(p.getName()).split("\\s+")));
    }

    /** Tìm sản phẩm khớp cụm từ (tất cả từ đặc trưng của cụm phải có trong tên); nhiều kết quả thì lấy tên ngắn nhất. */
    Optional<Product> matchProduct(List<String> phraseTokens, List<Product> all) {
        List<String> core = phraseTokens.stream().filter(t -> !FILLER.contains(t) && !t.isBlank()).toList();
        if (core.isEmpty()) {
            return Optional.empty();
        }
        return all.stream()
                .filter(p -> nameWords(p).containsAll(core))
                .min(Comparator.comparingInt((Product p) -> nameWords(p).size()).thenComparing(Product::getPrice));
    }

    /** Tách "2 hộp kẹo dừa với 1 chai nước mắm Nam Ô" thành từng cặp (số lượng, sản phẩm). */
    public ParsedQuote parseQuote(String message, List<Product> all) {
        String[] tokens = norm(message).split(" ");
        List<QuoteLine> lines = new ArrayList<>();
        List<String> unmatched = new ArrayList<>();
        int i = 0;
        while (i < tokens.length) {
            Integer qty = quantityAt(tokens, i);
            if (qty == null) {
                i++;
                continue;
            }
            int j = i + 1;
            boolean hasUnit = j < tokens.length && UNIT_WORDS.contains(tokens[j]);
            if (hasUnit) {
                j++;
            }
            List<String> phrase = new ArrayList<>();
            while (j < tokens.length && !DELIMITERS.contains(tokens[j]) && quantityAt(tokens, j) == null) {
                phrase.add(tokens[j]);
                j++;
            }
            // Số đứng trơ trọi ("2 x 3 bằng mấy") không phải số lượng: cần có đơn vị hoặc cụm tên đủ dài
            long coreSize = phrase.stream().filter(t -> !FILLER.contains(t)).count();
            if (!phrase.isEmpty() && (hasUnit || coreSize >= 2)) {
                Optional<Product> hit = matchProduct(phrase, all);
                if (hit.isPresent()) {
                    lines.add(new QuoteLine(hit.get(), qty, String.join(" ", phrase)));
                } else if (phrase.stream().anyMatch(t -> !FILLER.contains(t))) {
                    unmatched.add(String.join(" ", phrase));
                }
            }
            i = Math.max(j, i + 1);
        }
        return new ParsedQuote(lines, unmatched);
    }

    /** Số lượng tại vị trí i: chữ số, hoặc từ chỉ số ("hai") nhưng chỉ khi theo sau là đơn vị ("hai hộp") để không nhầm "Nam Ô". */
    private Integer quantityAt(String[] t, int i) {
        String w = t[i];
        if (w.matches("\\d{1,3}")) {
            int n = Integer.parseInt(w);
            return n > 0 ? n : null;
        }
        if (NUMBER_WORDS.containsKey(w) && i + 1 < t.length && UNIT_WORDS.contains(t[i + 1])) {
            return NUMBER_WORDS.get(w);
        }
        return null;
    }

    private BigDecimal cfg(BigDecimal v, long fallback) {
        return v != null ? v : BigDecimal.valueOf(fallback);
    }

    /** Tính tiền hàng và phí ship tiêu chuẩn tách theo từng gian hàng từ danh sách (sản phẩm, số lượng). */
    public QuoteCalculation calculateQuote(List<QuoteLine> lines) {
        AppProperties.Shipping sh = appProperties.getShipping();
        BigDecimal freeThreshold = cfg(sh != null ? sh.getFreeStandardThreshold() : null, 500000L);
        BigDecimal standardFee = cfg(sh != null ? sh.getStandardFee() : null, 30000L);
        BigDecimal expressFee = cfg(sh != null ? sh.getExpressFee() : null, 50000L);

        Map<Long, List<QuoteLine>> byShop = new LinkedHashMap<>();
        for (QuoteLine l : lines) {
            Long shopId = l.product().getShop() != null && l.product().getShop().getId() != null
                    ? l.product().getShop().getId() : -1L;
            byShop.computeIfAbsent(shopId, k -> new ArrayList<>()).add(l);
        }

        List<ShopQuoteGroup> groups = new ArrayList<>();
        BigDecimal goods = BigDecimal.ZERO;
        BigDecimal shipping = BigDecimal.ZERO;
        for (Map.Entry<Long, List<QuoteLine>> entry : byShop.entrySet()) {
            List<QuoteLine> groupLines = entry.getValue();
            String shopName = (groupLines.get(0).product().getShop() != null
                    && groupLines.get(0).product().getShop().getName() != null)
                    ? groupLines.get(0).product().getShop().getName()
                    : VietSpecialtyRagEngine.MISSING_INFO_VI;
            BigDecimal shopSubtotal = BigDecimal.ZERO;
            for (QuoteLine l : groupLines) {
                shopSubtotal = shopSubtotal.add(l.product().getPrice().multiply(BigDecimal.valueOf(l.quantity())));
            }
            BigDecimal ship = shopSubtotal.compareTo(freeThreshold) >= 0 ? BigDecimal.ZERO : standardFee;
            groups.add(new ShopQuoteGroup(entry.getKey(), shopName, groupLines, shopSubtotal, ship));
            goods = goods.add(shopSubtotal);
            shipping = shipping.add(ship);
        }

        return new QuoteCalculation(groups, goods, shipping, goods.add(shipping), freeThreshold, standardFee, expressFee);
    }

    /** Báo giá bằng code: tiền hàng từng món, phí ship tách theo từng shop (miễn phí khi shop đủ ngưỡng), tổng cộng. */
    public String formatQuote(ParsedQuote q) {
        QuoteCalculation calc = calculateQuote(q.lines());

        StringBuilder sb = new StringBuilder("Dạ, mình tính giúp bạn từng món nhé:\n\n");
        int shopCount = calc.shopGroups().size();
        for (ShopQuoteGroup group : calc.shopGroups()) {
            sb.append("🏡 **Gian hàng ").append(group.shopName()).append("**\n");
            for (QuoteLine l : group.lines()) {
                BigDecimal line = l.product().getPrice().multiply(BigDecimal.valueOf(l.quantity()));
                sb.append("● ").append(l.quantity()).append(" × **").append(l.product().getName()).append("** (")
                        .append(MoneyUtils.formatVnd(l.product().getPrice())).append(") = **").append(MoneyUtils.formatVnd(line)).append("**");
                if (l.product().getStock() != null && l.quantity() > l.product().getStock()) {
                    sb.append(" ⚠️ chỉ còn ").append(l.product().getStock()).append(" trong kho");
                }
                sb.append("\n");
            }
            sb.append("  Tiền hàng shop: **").append(MoneyUtils.formatVnd(group.subtotal())).append("** · Phí ship tiêu chuẩn: **")
                    .append(group.standardShipping().signum() == 0
                            ? "miễn phí (đạt " + MoneyUtils.formatVnd(calc.freeThreshold()) + ")"
                            : MoneyUtils.formatVnd(group.standardShipping()))
                    .append("**\n\n");
        }

        sb.append("🧾 **Tổng tiền hàng:** ").append(MoneyUtils.formatVnd(calc.goodsSubtotal())).append("\n")
                .append("🚚 **Tổng phí ship tiêu chuẩn:** ").append(MoneyUtils.formatVnd(calc.shippingTotal())).append(" (tính riêng cho từng gian hàng")
                .append(shopCount > 1 ? ", đơn có " + shopCount + " shop nên sẽ tách thành " + shopCount + " đơn" : "").append(")\n")
                .append("💰 **Tạm tính cần thanh toán: ").append(MoneyUtils.formatVnd(calc.grandTotal())).append("**\n\n")
                .append("Giao hỏa tốc thay phí ship tiêu chuẩn là ").append(MoneyUtils.formatVnd(calc.expressFee())).append("/kiện (mỗi shop một kiện). ")
                .append("Mã giảm giá chưa được trừ trong con số này.");
        if (!q.unmatched().isEmpty()) {
            sb.append("\n\n⚠️ Mình chưa tìm thấy món nào khớp với: ")
                    .append(String.join("; ", q.unmatched().stream().map(s -> "\"" + s + "\"").toList()))
                    .append(", nên chưa tính vào tổng. Bạn kiểm tra lại tên món giúp mình nhé.");
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ So sánh hai sản phẩm

    public record Comparison(Product first, Product second, String kind) {}

    private static final Pattern SHELF_LIFE = Pattern.compile("(\\d+)\\s*(thang|nam|ngay|tuan)");
    private static final List<String> SHELF_ASKS = List.of(
            "lau hon", "de duoc lau", "bao quan lau", "han su dung dai", "han dung dai", "de lau", "giu duoc lau", "bao quan duoc lau");
    private static final List<String> PRICE_ASKS = List.of("re hon", "dat hon", "gia thap hon", "gia cao hon");

    private static final Set<String> COMPARE_WORDS = Set.of(
            "cai", "nao", "de", "lau", "hon", "duoc", "bao", "quan", "han", "su", "dung", "dai", "giu", "so", "re", "dat",
            "gia", "thap", "cao", "giua", "hai", "mon", "nay", "thi", "la", "hoi", "cho", "minh", "mam", "va");

    /** Hai sản phẩm được nêu tên trong câu so sánh ("A với B cái nào ... hơn") và tiêu chí so sánh. */
    public Optional<Comparison> detectComparison(String message, List<Product> all) {
        String n = norm(message);
        String kind = SHELF_ASKS.stream().anyMatch(n::contains) ? "shelf"
                : PRICE_ASKS.stream().anyMatch(n::contains) ? "price" : null;
        if (kind == null) {
            return Optional.empty();
        }
        String[] halves = n.split("\\s+(?:voi|va|hay|hoac|so voi)\\s+");
        if (halves.length < 2) {
            return Optional.empty();
        }
        List<Product> found = new ArrayList<>();
        for (String half : halves) {
            List<String> tokens = Arrays.stream(half.split(" "))
                    .filter(t -> !COMPARE_WORDS.contains(t) || t.equals("mam"))
                    .toList();
            Optional<Product> p = bestByTokens(tokens, all);
            p.filter(x -> !found.contains(x)).ifPresent(found::add);
        }
        return found.size() >= 2 ? Optional.of(new Comparison(found.get(0), found.get(1), kind)) : Optional.empty();
    }

    /** Sản phẩm có nhiều từ khớp nhất với cụm (cần khớp ít nhất 2 từ hoặc toàn bộ cụm nếu ngắn). */
    private Optional<Product> bestByTokens(List<String> tokens, List<Product> all) {
        List<String> core = tokens.stream().filter(t -> !FILLER.contains(t) && !t.isBlank()).toList();
        if (core.isEmpty()) {
            return Optional.empty();
        }
        Product best = null;
        long bestScore = 0;
        for (Product p : all) {
            Set<String> words = nameWords(p);
            long score = core.stream().filter(words::contains).count();
            long needed = Math.min(2, core.size());
            if (score >= needed && (score > bestScore
                    || (score == bestScore && best != null && words.size() < nameWords(best).size()))) {
                best = p;
                bestScore = score;
            }
        }
        return Optional.ofNullable(best);
    }

    /** Hạn dùng tính theo ngày từ chuỗi như "12 tháng kể từ ngày sản xuất"; null nếu thiếu/không đọc được. */
    static Integer shelfLifeDays(String shelfLife) {
        if (shelfLife == null) {
            return null;
        }
        Matcher m = SHELF_LIFE.matcher(VietnameseTextUtils.normalizeSearchText(shelfLife));
        if (!m.find()) {
            return null;
        }
        int n = Integer.parseInt(m.group(1));
        return switch (m.group(2)) {
            case "nam" -> n * 365;
            case "thang" -> n * 30;
            case "tuan" -> n * 7;
            default -> n;
        };
    }

    public String formatComparison(Comparison c) {
        Product a = c.first();
        Product b = c.second();
        StringBuilder sb = new StringBuilder();
        if ("price".equals(c.kind())) {
            int cmp = a.getPrice().compareTo(b.getPrice());
            if (cmp == 0) {
                sb.append("Dạ, **").append(a.getName()).append("** và **").append(b.getName()).append("** có cùng giá ")
                        .append(MoneyUtils.formatVnd(a.getPrice())).append(" ạ.");
            } else {
                Product cheaper = cmp < 0 ? a : b;
                Product pricier = cmp < 0 ? b : a;
                sb.append("Dạ, **").append(cheaper.getName()).append("** rẻ hơn: ").append(MoneyUtils.formatVnd(cheaper.getPrice()))
                        .append(" so với **").append(pricier.getName()).append("** ").append(MoneyUtils.formatVnd(pricier.getPrice())).append(" ạ.");
            }
            return sb.toString();
        }

        Integer da = shelfLifeDays(a.getShelfLife());
        Integer db = shelfLifeDays(b.getShelfLife());
        if (da == null || db == null) {
            sb.append("Dạ, mình chưa so sánh được vì ");
            if (da == null && db == null) {
                sb.append("cả hai món chưa có thông tin hạn sử dụng rõ ràng trong hệ thống");
            } else {
                sb.append("**").append(da == null ? a.getName() : b.getName()).append("** chưa có thông tin hạn sử dụng rõ ràng trong hệ thống");
            }
            sb.append(".");
            if (da != null) {
                sb.append(" Món còn lại, **").append(a.getName()).append("**: ").append(a.getShelfLife()).append(".");
            } else if (db != null) {
                sb.append(" Món còn lại, **").append(b.getName()).append("**: ").append(b.getShelfLife()).append(".");
            }
            sb.append(" Bạn xem nhãn trên bao bì hoặc hỏi gian hàng để chắc chắn nhé.");
            return sb.toString();
        }
        if (da.equals(db)) {
            sb.append("Dạ, hai món có hạn sử dụng như nhau: **").append(a.getName()).append("** và **").append(b.getName())
                    .append("** đều ").append(a.getShelfLife()).append(" ạ.");
        } else {
            Product longer = da > db ? a : b;
            Product shorter = da > db ? b : a;
            sb.append("Dạ, **").append(longer.getName()).append("** để được lâu hơn: ").append(longer.getShelfLife())
                    .append(" so với **").append(shorter.getName()).append("** là ").append(shorter.getShelfLife()).append(".");
        }
        sb.append("\n(Hạn dùng tính từ ngày sản xuất khi chưa mở bao bì; sau khi mở nên dùng sớm và bảo quản theo hướng dẫn.)");
        return sb.toString();
    }
}
