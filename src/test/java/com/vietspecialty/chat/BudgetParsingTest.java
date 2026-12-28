package com.vietspecialty.chat;

import com.vietspecialty.config.AppProperties;
import com.vietspecialty.domain.entity.*;
import com.vietspecialty.domain.enums.ProductStatus;
import com.vietspecialty.dto.request.ChatRequest;
import com.vietspecialty.dto.response.ChatResponse;
import com.vietspecialty.repository.*;
import com.vietspecialty.service.ai.*;
import com.vietspecialty.service.impl.ChatServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** AI-02: các pattern ngân sách trước đây viết có dấu nhưng áp dụng trên văn bản đã bỏ dấu nên không bao giờ khớp. */
class BudgetParsingTest {

    private final AppProperties props = new AppProperties();
    private final VietSpecialtyRagEngine engine = new VietSpecialtyRagEngine(props);

    @ParameterizedTest(name = "\"{0}\" -> max {1}")
    @CsvSource(delimiter = '|', value = {
            "món mặn dưới 100k|100000",
            "mon man duoi 100k|100000",
            "tối đa 250 nghìn|250000",
            "không quá 1,5 triệu|1500000",
            "tầm 300.000đ|300000",
            "quà biếu dưới 2.500.000đ|2500000",
            "quà dưới 1.500.000|1500000",
            "mình có 1.500.000 mua quà tết|1500000",
            "quà dưới 12.500.000đ|12500000",
            "ngân sách 2.000.000|2000000",
            "quà tầm 1tr5|1500000",
            "tầm 1,5 triệu|1500000",
            "dưới 500.000đ|500000",
            "dưới 400k|400000",
            "2 triệu|2000000",
            "dưới 2 triệu|2000000",
            "1,5 triệu|1500000"
    })
    void maxBudgetParsedWithAndWithoutAccents(String msg, long expectedMax) {
        var f = engine.extractBudgetFilter(msg);
        assertNull(f.minPrice(), msg);
        assertNotNull(f.maxPrice(), msg);
        assertEquals(expectedMax, f.maxPrice().longValue());
    }

    @Test
    void rangeAndMinBudget() {
        var range = engine.extractBudgetFilter("từ 100k đến 300k");
        assertEquals(100000, range.minPrice().longValue());
        assertEquals(300000, range.maxPrice().longValue());

        var millionDash = engine.extractBudgetFilter("từ 1.000.000 - 2.000.000");
        assertEquals(1_000_000L, millionDash.minPrice().longValue());
        assertEquals(2_000_000L, millionDash.maxPrice().longValue());

        var millionDen = engine.extractBudgetFilter("từ 1.500.000 đến 2.500.000đ");
        assertEquals(1_500_000L, millionDen.minPrice().longValue());
        assertEquals(2_500_000L, millionDen.maxPrice().longValue());

        var bareDotRange = engine.extractBudgetFilter("200.000-300.000");
        assertEquals(200_000L, bareDotRange.minPrice().longValue());
        assertEquals(300_000L, bareDotRange.maxPrice().longValue());

        assertEquals(engine.extractBudgetFilter("tầm 1,5 triệu"), engine.extractBudgetFilter("quà tầm 1tr5"));

        var min = engine.extractBudgetFilter("trên 500k");
        assertEquals(500000, min.minPrice().longValue());
        assertNull(min.maxPrice());
    }

    @Test
    void noBudgetWhenNoAmountOrWhenNumberIsPhone() {
        assertFalse(engine.extractBudgetFilter("tôi muốn mua 2 hộp trà").hasConstraint());
        assertFalse(engine.extractBudgetFilter("xin chào").hasConstraint());

        for (String phoneMsg : List.of(
                "+84.356.789.012",
                "0987.654.321",
                "Tư vấn quà tết, liên hệ +84.356.789.012",
                "liên hệ 0987.654.321 báo giá quà tết"
        )) {
            assertFalse(engine.extractBudgetFilter(phoneMsg).hasConstraint(),
                    "SĐT không được đọc nhầm thành ngân sách: " + phoneMsg);
        }
    }

    @Test
    void structuredFactsAndKeywordReplyUseExactMillionAndShorthandBudgets() {
        GeminiClient geminiClient = mock(GeminiClient.class);
        ChatCommerceTools tools = new ChatCommerceTools(props);
        ChatPrivacyDetector detector = new ChatPrivacyDetector();
        ChatGuardrails guardrails = new ChatGuardrails(engine, tools, detector);
        ChatResponseVerifier verifier = new ChatResponseVerifier(tools);
        ChatConversationRepository convRepo = mock(ChatConversationRepository.class);
        ChatMessageRepository msgRepo = mock(ChatMessageRepository.class);
        ProductRepository prodRepo = mock(ProductRepository.class);
        ProvinceRepository provRepo = mock(ProvinceRepository.class);
        OrderRepository orderRepo = mock(OrderRepository.class);
        OrderItemRepository orderItemRepo = mock(OrderItemRepository.class);
        VoucherRepository voucherRepo = mock(VoucherRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        PlatformTransactionManager txMgr = new PlatformTransactionManager() {
            @Override public TransactionStatus getTransaction(TransactionDefinition definition) { return new SimpleTransactionStatus(); }
            @Override public void commit(TransactionStatus status) {}
            @Override public void rollback(TransactionStatus status) {}
        };

        Province haNoi = Province.builder().id(1).name("Hà Nội").build();
        Shop shop = Shop.builder().id(10L).name("HTX Trà Bắc").province(haNoi).build();
        Category cat = Category.builder().id(1).name("Trà & Cà phê").slug("tra-ca-phe").build();
        Product pLow = Product.builder().id(1L).name("Trà Sen").price(BigDecimal.valueOf(350000)).unit("Hộp")
                .weightGram(250).ocopRating(5).shelfLife("12 tháng").shop(shop).province(haNoi).category(cat).stock(20)
                .shortDescription("Trà ướp sen").build();
        Product pHigh = Product.builder().id(2L).name("Set Quà Trà Thượng Hạng").price(BigDecimal.valueOf(1800000)).unit("Hộp")
                .weightGram(600).ocopRating(5).shelfLife("12 tháng").shop(shop).province(haNoi).category(cat).stock(15)
                .shortDescription("Set quà cao cấp").build();

        Map<String, ChatConversation> convs = new HashMap<>();
        AtomicLong seq = new AtomicLong(1);
        when(prodRepo.findAllByStatusWithDetails(ProductStatus.ACTIVE)).thenReturn(List.of(pLow, pHigh));
        when(voucherRepo.findAllActiveWithShop(any())).thenReturn(List.of());
        when(provRepo.findAll()).thenReturn(List.of(haNoi));
        when(geminiClient.isEnabled()).thenReturn(true);
        // Trả về null để kiểm chứng đồng thời cả structured facts gửi sang Gemini LẪN câu trả lời keyword fallback
        when(geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString())).thenReturn(null);
        when(convRepo.findBasicByChatKey(anyString())).thenAnswer(i -> Optional.ofNullable(convs.get(i.getArgument(0))));
        when(convRepo.findByChatKeyForUpdate(anyString())).thenAnswer(i -> Optional.ofNullable(convs.get(i.getArgument(0))));
        when(convRepo.saveAndFlush(any(ChatConversation.class))).thenAnswer(i -> {
            ChatConversation c = i.getArgument(0);
            if (c.getId() == null) c.setId(seq.getAndIncrement());
            convs.put(c.getChatKey(), c);
            return c;
        });
        when(msgRepo.saveAndFlush(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            if (m.getId() == null) m.setId(seq.getAndIncrement());
            if (m.getCreatedAt() == null) m.setCreatedAt(LocalDateTime.now());
            return m;
        });
        when(msgRepo.findRecentMessages(anyLong(), any(Pageable.class))).thenReturn(List.of());

        ChatServiceImpl service = new ChatServiceImpl(
                geminiClient, engine, guardrails, verifier, detector,
                convRepo, msgRepo, prodRepo, provRepo, orderRepo, orderItemRepo, voucherRepo, userRepo, txMgr
        );

        // 1. "quà biếu dưới 2.500.000đ" -> cả structured facts lẫn keyword reply đều là 2.500.000₫ (không bị cắt thành 500.000₫), lấy được món 1.800.000₫
        ChatResponse r1 = service.sendMessage(null, new ChatRequest("quà biếu dưới 2.500.000đ", "bp_1"));
        ArgumentCaptor<String> prompt1 = ArgumentCaptor.forClass(String.class);
        verify(geminiClient, times(1)).generateMultiTurnContent(anyString(), anyList(), prompt1.capture());
        assertTrue(prompt1.getValue().contains("- Ngân sách khách nêu: tối đa 2.500.000₫"), prompt1.getValue());
        assertFalse(prompt1.getValue().contains("tối đa 500.000₫"), prompt1.getValue());
        assertTrue(r1.reply().contains("**dưới 2.500.000₫**"), r1.reply());
        assertTrue(r1.reply().contains("Set Quà Trà Thượng Hạng"), r1.reply());

        // 2. "từ 1.000.000 - 2.000.000" -> cả structured facts lẫn keyword reply đều đúng khoảng 1.000.000₫ - 2.000.000₫
        reset(geminiClient);
        when(geminiClient.isEnabled()).thenReturn(true);
        when(geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString())).thenReturn(null);
        ChatResponse r2 = service.sendMessage(null, new ChatRequest("từ 1.000.000 - 2.000.000", "bp_2"));
        ArgumentCaptor<String> prompt2 = ArgumentCaptor.forClass(String.class);
        verify(geminiClient, times(1)).generateMultiTurnContent(anyString(), anyList(), prompt2.capture());
        assertTrue(prompt2.getValue().contains("- Ngân sách khách nêu: từ 1.000.000₫ tối đa 2.000.000₫"), prompt2.getValue());
        assertTrue(r2.reply().contains("**từ 1.000.000₫ đến 2.000.000₫**"), r2.reply());
        assertTrue(r2.reply().contains("Set Quà Trà Thượng Hạng") && !r2.reply().contains("1. **Trà Sen**"), r2.reply());

        // 3. "quà tầm 1tr5" -> xử lý giống hệt "tầm 1,5 triệu" (tối đa 1.500.000₫)
        reset(geminiClient);
        when(geminiClient.isEnabled()).thenReturn(true);
        when(geminiClient.generateMultiTurnContent(anyString(), anyList(), anyString())).thenReturn(null);
        ChatResponse r3 = service.sendMessage(null, new ChatRequest("quà tầm 1tr5", "bp_3"));
        ArgumentCaptor<String> prompt3 = ArgumentCaptor.forClass(String.class);
        verify(geminiClient, times(1)).generateMultiTurnContent(anyString(), anyList(), prompt3.capture());
        assertTrue(prompt3.getValue().contains("- Ngân sách khách nêu: tối đa 1.500.000₫"), prompt3.getValue());
        assertTrue(r3.reply().contains("**dưới 1.500.000₫**"), r3.reply());

        // 4. Câu hỏi sản phẩm có kèm SĐT -> xử lý cục bộ, không bịa ngân sách 654.321₫ từ SĐT trong câu trả lời keyword
        ChatResponse rPhone = service.sendMessage(null, new ChatRequest("liên hệ 0987.654.321 báo giá quà tết", "bp_phone"));
        assertFalse(rPhone.reply().contains("654.321"), rPhone.reply());
        assertFalse(rPhone.reply().contains("với mức ngân sách"), rPhone.reply());
    }
}
