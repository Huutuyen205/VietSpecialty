package com.vietspecialty.service.impl;

import com.vietspecialty.domain.entity.*;
import com.vietspecialty.domain.enums.ChatIntent;
import com.vietspecialty.domain.enums.ChatRole;
import com.vietspecialty.domain.enums.ProductStatus;
import com.vietspecialty.domain.enums.Role;
import com.vietspecialty.dto.request.ChatRequest;
import com.vietspecialty.dto.response.ChatResponse;
import com.vietspecialty.dto.response.ProductCardResponse;
import com.vietspecialty.mapper.ProductMapper;
import com.vietspecialty.repository.*;
import com.vietspecialty.service.ChatService;
import com.vietspecialty.service.ai.ChatGuardrails;
import com.vietspecialty.service.ai.ChatPrivacyDetector;
import com.vietspecialty.service.ai.ChatResponseVerifier;
import com.vietspecialty.service.ai.GeminiClient;
import com.vietspecialty.service.ai.VietSpecialtyRagEngine;
import com.vietspecialty.util.MoneyUtils;
import com.vietspecialty.util.VietnameseTextUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class ChatServiceImpl implements ChatService {

    private final GeminiClient geminiClient;
    private final VietSpecialtyRagEngine ragEngine;
    private final ChatGuardrails guardrails;
    private final ChatResponseVerifier responseVerifier;
    private final ChatPrivacyDetector privacyDetector;
    private final ChatConversationRepository chatConversationRepository;
    private final ChatMessageRepository chatMessageRepository;
    private final ProductRepository productRepository;
    private final ProvinceRepository provinceRepository;
    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final VoucherRepository voucherRepository;
    private final UserRepository userRepository;
    private final PlatformTransactionManager transactionManager;

    private static final int MAX_SAVE_RETRIES = 3;

    // Hook package-private chỉ dùng trong bài test đồng thời để ép va chạm có kiểm soát khi lưu hội thoại
    private volatile Runnable beforeSaveLookupHookForTesting;
    private volatile Runnable afterMissingLookupHookForTesting;
    private final AtomicInteger saveConflictRetryCountForTesting = new AtomicInteger();

    void setSaveHooksForTesting(Runnable beforeLookup, Runnable afterMissingLookup) {
        this.beforeSaveLookupHookForTesting = beforeLookup;
        this.afterMissingLookupHookForTesting = afterMissingLookup;
        this.saveConflictRetryCountForTesting.set(0);
    }

    int getSaveConflictRetryCountForTesting() {
        return this.saveConflictRetryCountForTesting.get();
    }

    /**
     * Tách thành 3 pha để KHÔNG giữ kết nối DB trong lúc gọi Gemini API:
     * 1. Giao dịch ngắn (read-only) tải dữ liệu, kiểm tra quyền và chuẩn bị ngữ cảnh.
     * 2. Gọi Gemini & kiểm chứng/dựng placeholder nguyên tử NGOÀI mọi giao dịch DB.
     * 3. Giao dịch ngắn khóa dòng hội thoại trước khi kiểm tra sở hữu & lưu tin nhắn (thử lại khi có xung đột đồng thời).
     *
     * Hợp đồng gọi hàm: ở môi trường chạy thật (ví dụ ChatApiController), hàm này PHẢI được gọi ngoài mọi
     * transaction đang mở. Nếu gọi từ bên trong một transaction bên ngoài (như các bài test @Transactional),
     * PROPAGATION_REQUIRED sẽ tham gia transaction đó và giữ kết nối của transaction ngoài qua cả bước gọi LLM.
     */
    @Override
    public ChatResponse sendMessage(Long userId, ChatRequest request) {
        String msg = request.message().trim();
        String requestedKey = (request.chatKey() != null && !request.chatKey().isBlank())
                ? request.chatKey().trim()
                : UUID.randomUUID().toString();
        boolean outerTxActive = TransactionSynchronizationManager.isActualTransactionActive();

        // Pha 1: Giao dịch ngắn tải dữ liệu & dựng ngữ cảnh có cấu trúc (kết thúc trước khi gọi LLM)
        TransactionTemplate prepareTx = new TransactionTemplate(transactionManager);
        prepareTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        prepareTx.setReadOnly(true);
        PreparedTurn prepared = prepareTx.execute(status -> prepareTurn(userId, msg, requestedKey));
        if (prepared == null) {
            throw new IllegalStateException("Không thể chuẩn bị ngữ cảnh hội thoại");
        }

        // Pha 2: Gọi Gemini & kiểm chứng/dựng placeholder NGOÀI giao dịch DB (không giữ connection trong pool)
        List<Product> suggestedEntityProducts = new ArrayList<>(prepared.suggestedEntityProducts());
        String finalReply;
        if (!prepared.shouldCallLlm()) {
            if (prepared.english() && prepared.intent() != ChatIntent.ORDER_LOOKUP && !prepared.alreadyEnglish()) {
                finalReply = guardrails.englishFallback(
                        prepared.intent(), msg, prepared.groundedReply(), suggestedEntityProducts
                );
            } else {
                finalReply = prepared.groundedReply();
            }
        } else {
            String rawLlmReply = tryEnhanceWithGeminiMultiTurn(
                    prepared.messageForLlm(),
                    prepared.systemPrompt(),
                    prepared.historyTurnsForLlm(),
                    prepared.structuredFactsForLlm(),
                    prepared.english()
            );
            if (rawLlmReply != null) {
                ChatResponseVerifier.RenderResult verified = responseVerifier.verifyAndRender(
                        rawLlmReply,
                        prepared.messageForLlm(),
                        prepared.historyTurnsForLlm(),
                        prepared.allActiveProducts(),
                        prepared.activeVouchers(),
                        ragEngine.shippingPolicy(),
                        prepared.english()
                );
                if (verified.valid()) {
                    finalReply = verified.renderedReply();
                    // Thẻ sản phẩm, bộ nhớ ngữ cảnh và câu hỏi gợi ý lấy theo ID sản phẩm trong reply, rồi fallback danh sách code chọn
                    LinkedHashSet<Product> mentioned = new LinkedHashSet<>(verified.referencedProducts());
                    if (mentioned.isEmpty()) {
                        mentioned.addAll(extractProductsMentionedInReply(finalReply, prepared.allActiveProducts()));
                    }
                    if (!mentioned.isEmpty()) {
                        suggestedEntityProducts.clear();
                        suggestedEntityProducts.addAll(mentioned.stream().limit(4).toList());
                    }
                } else {
                    log.warn("Chat LLM reply rejected by verifier (reason={}); falling back to grounded reply",
                            verified.reason());
                    finalReply = buildFallbackReply(prepared, msg, suggestedEntityProducts);
                }
            } else {
                finalReply = buildFallbackReply(prepared, msg, suggestedEntityProducts);
            }
        }

        List<ProductCardResponse> suggestedProducts = suggestedEntityProducts.stream()
                .distinct()
                .map(ProductMapper::toCardResponse)
                .toList();

        List<String> suggestedQuestions = ragEngine.buildDynamicFollowUpQuestions(
                prepared.intent(), msg, suggestedEntityProducts, prepared.activeContextProducts(), prepared.activeVouchers()
        );

        List<Product> productsToPersistInMemory = !suggestedEntityProducts.isEmpty()
                ? suggestedEntityProducts
                : prepared.activeContextProducts();

        String productIdsStr = productsToPersistInMemory.stream()
                .map(p -> String.valueOf(p.getId()))
                .distinct()
                .collect(Collectors.joining(","));

        // Pha 3: Giao dịch ngắn khóa dòng hội thoại & lưu cặp tin nhắn user/bot
        String savedChatKey = persistTurnWithRaceRetry(
                userId, prepared.chatKey(), msg, finalReply, prepared.intent(), productIdsStr, outerTxActive
        );

        return new ChatResponse(finalReply, prepared.intent(), savedChatKey, suggestedProducts, suggestedQuestions);
    }

    private PreparedTurn prepareTurn(Long userId, String msg, String requestedKey) {
        User user = userId != null ? userRepository.findById(userId).orElse(null) : null;

        ChatConversation existing = chatConversationRepository.findBasicByChatKey(requestedKey).orElse(null);
        String chatKey = requestedKey;
        if (existing != null && existing.getUser() != null
                && (userId == null || !existing.getUser().getId().equals(userId))) {
            log.info("chatKey không thuộc phiên hiện tại (userId={}), cấp hội thoại mới", userId);
            chatKey = generateChatKey();
            existing = null;
        }

        List<ChatMessage> recentMessages = new ArrayList<>();
        if (existing != null) {
            try {
                recentMessages.addAll(chatMessageRepository.findRecentMessages(
                        existing.getId(), PageRequest.of(0, 10)
                ));
                recentMessages.sort(Comparator.comparing(ChatMessage::getId, Comparator.nullsLast(Comparator.reverseOrder())));
            } catch (Exception e) {
                log.warn("Không thể đọc lịch sử tin nhắn cũ cho conversationId={}: {}",
                        existing.getId(), e.getClass().getSimpleName());
            }
        }

        List<Product> allActiveProducts = loadAllActiveProductsInitialized();
        List<Voucher> activeVouchers = loadAllActiveVouchers();
        Set<String> provinceNames = loadNormalizedProvinceNames();
        Set<String> catalogWords = collectCatalogWords(allActiveProducts);

        List<Product> activeContextProducts = extractActiveProductContext(recentMessages, allActiveProducts);
        List<Map<String, String>> rawSafeHistory = buildChronologicalHistoryTurns(recentMessages, provinceNames, catalogWords);

        List<Product> suggestedEntityProducts = new ArrayList<>();
        ChatIntent intent;
        String groundedReply;
        boolean english = guardrails.wantsEnglish(msg);
        boolean alreadyEnglish = false;

        // Khi đang chờ xác minh đơn hàng, mọi tin nhắn có chuỗi số giống SĐT đều được xử lý cục bộ như lượt xác minh
        Optional<PendingOrderVerification> pendingVerification = findPendingOrderVerification(recentMessages);
        Optional<ChatGuardrails.Result> guardResult = Optional.empty();
        List<VietSpecialtyRagEngine.OutOfScopeCategory> outOfScopeCategories = List.of();

        if (pendingVerification.isPresent() && privacyDetector.containsPhoneLikeRun(msg)
                && !privacyDetector.containsOrderOrTrackingCode(msg)) {
            intent = ChatIntent.ORDER_LOOKUP;
            boolean replyEnglish = english || pendingVerification.get().english();
            english = replyEnglish;
            groundedReply = handleOrderLookup(pendingVerification.get().orderCode() + " " + msg, user, replyEnglish);
            alreadyEnglish = replyEnglish;
        } else {
            guardResult = guardrails.evaluate(msg, allActiveProducts, activeVouchers);
            outOfScopeCategories = ragEngine.detectOutOfScopeCategories(msg);
            if (guardResult.isPresent()) {
                intent = guardResult.get().intent();
                groundedReply = guardResult.get().reply();
                alreadyEnglish = guardResult.get().english();
                suggestedEntityProducts.addAll(guardResult.get().products());
            } else if (!outOfScopeCategories.isEmpty()) {
                intent = ChatIntent.OTHER;
                groundedReply = ragEngine.buildOutOfScopeResponse(
                        msg, outOfScopeCategories, allActiveProducts, activeVouchers, suggestedEntityProducts
                );
            } else if (isOrderLookupIntent(msg)) {
                intent = ChatIntent.ORDER_LOOKUP;
                groundedReply = handleOrderLookup(msg, user, english);
                alreadyEnglish = english;
            } else {
                List<Product> explicitProducts = ragEngine.findExplicitlyMentionedProducts(msg, allActiveProducts);
                boolean hasAnaphora = ragEngine.hasAnaphoricProductReference(msg);

                List<Product> targetProducts;
                if (hasAnaphora && !activeContextProducts.isEmpty()) {
                    targetProducts = activeContextProducts;
                } else if (!explicitProducts.isEmpty()) {
                    targetProducts = explicitProducts;
                } else {
                    targetProducts = activeContextProducts;
                }

                if (ragEngine.isCalculationQuestion(msg) && !targetProducts.isEmpty()) {
                    intent = ChatIntent.PRODUCT_ADVICE;
                    Product target = targetProducts.get(0);
                    suggestedEntityProducts.add(target);
                    groundedReply = ragEngine.synthesizeQuantityAndShippingCalculation(msg, target, activeVouchers);
                } else if (ragEngine.isProductAttributeDeepDiveQuestion(msg) && !targetProducts.isEmpty()) {
                    intent = ChatIntent.PRODUCT_ADVICE;
                    suggestedEntityProducts.addAll(targetProducts);
                    groundedReply = ragEngine.synthesizeProductAttributeDeepDive(msg, targetProducts, activeVouchers);
                } else if (ragEngine.isComparisonQuestion(msg) && (!targetProducts.isEmpty() || !allActiveProducts.isEmpty())) {
                    intent = ChatIntent.PRODUCT_ADVICE;
                    List<Product> toCompare = targetProducts.size() >= 2
                            ? targetProducts
                            : ragEngine.retrieveProductsMultiCriteria(msg, allActiveProducts, new VietSpecialtyRagEngine.BudgetFilter(null, null), 3);
                    suggestedEntityProducts.addAll(toCompare);
                    groundedReply = ragEngine.synthesizeProductComparison(toCompare);
                } else if (ragEngine.isCheaperAlternativeQuestion(msg)) {
                    intent = ChatIntent.PRODUCT_ADVICE;
                    Product ref = !targetProducts.isEmpty() ? targetProducts.get(0) : null;
                    groundedReply = ragEngine.synthesizeCheaperAlternatives(msg, ref, allActiveProducts, suggestedEntityProducts);
                } else if (ragEngine.isVoucherInquiry(msg) && !isStrictPolicyOnlyQuestion(msg)) {
                    intent = isPolicyDominantQuestion(msg) ? ChatIntent.POLICY : ChatIntent.PRODUCT_ADVICE;
                    groundedReply = ragEngine.synthesizeActiveVouchersResponse(
                            msg, activeVouchers, activeContextProducts, allActiveProducts, suggestedEntityProducts
                    );
                } else if (isPolicyDominantQuestion(msg)) {
                    intent = ChatIntent.POLICY;
                    groundedReply = ragEngine.synthesizeDynamicPolicyResponse(msg, activeContextProducts, activeVouchers);
                } else if (isProductAdviceIntent(msg, explicitProducts)) {
                    intent = ChatIntent.PRODUCT_ADVICE;
                    Optional<String> unavailableOpt = ragEngine.detectUnavailableSpecialtyRequest(msg, explicitProducts);
                    if (unavailableOpt.isPresent()) {
                        groundedReply = ragEngine.synthesizeUnavailableSpecialtyResponse(
                                unavailableOpt.get(), msg, allActiveProducts, suggestedEntityProducts
                        );
                    } else {
                        VietSpecialtyRagEngine.BudgetFilter budgetFilter = ragEngine.extractBudgetFilter(msg);
                        List<Product> retrieved = ragEngine.retrieveProductsMultiCriteria(msg, allActiveProducts, budgetFilter, 3);
                        suggestedEntityProducts.addAll(retrieved);
                        groundedReply = ragEngine.synthesizeContextualProductAdvice(msg, retrieved, budgetFilter, activeVouchers);
                    }
                } else if (!explicitProducts.isEmpty() && english) {
                    intent = ChatIntent.PRODUCT_ADVICE;
                    suggestedEntityProducts.addAll(explicitProducts);
                    groundedReply = ragEngine.synthesizeProductAttributeDeepDive(msg, explicitProducts, activeVouchers);
                } else {
                    intent = ChatIntent.OTHER;
                    groundedReply = synthesizeDynamicGeneralConversation(
                            msg, activeContextProducts, allActiveProducts, activeVouchers, suggestedEntityProducts
                    );
                }
            }
        }

        // Chữ số nhạy cảm (8+ chữ số / mã đơn / mã vận đơn) luôn xử lý cục bộ; tên & địa chỉ chỉ ẩn bằng "[đã ẩn]" rồi tiếp tục gọi Gemini
        boolean hasSensitiveDigitsOrCodes = privacyDetector.containsSensitiveDigitsOrCodes(msg);
        boolean bypassLlm = (guardResult.isPresent() && (!english || guardResult.get().english()))
                || (!outOfScopeCategories.isEmpty() && !english)
                || intent == ChatIntent.ORDER_LOOKUP
                || hasSensitiveDigitsOrCodes;

        String systemPrompt = null;
        List<Map<String, String>> historyForLlm = List.of();
        String messageForLlm = msg;
        String structuredFactsForLlm = null;
        if (!bypassLlm) {
            messageForLlm = privacyDetector.redactNamesAndAddresses(msg, provinceNames, catalogWords);
            systemPrompt = ragEngine.buildGroundedSystemPrompt(activeContextProducts, allActiveProducts, activeVouchers);
            historyForLlm = sanitizeHistoryForLlm(rawSafeHistory, activeVouchers);
            structuredFactsForLlm = buildStructuredFactsForLlm(intent, messageForLlm, suggestedEntityProducts, activeContextProducts);
        }

        return new PreparedTurn(
                chatKey,
                intent,
                groundedReply,
                english,
                alreadyEnglish,
                !bypassLlm,
                messageForLlm,
                systemPrompt,
                historyForLlm,
                structuredFactsForLlm,
                allActiveProducts,
                activeContextProducts,
                suggestedEntityProducts,
                activeVouchers
        );
    }

    private String buildStructuredFactsForLlm(
            ChatIntent intent,
            String sanitizedMsg,
            List<Product> selectedProducts,
            List<Product> activeContextProducts
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("- Ý định phát hiện: ").append(intent.name()).append("\n");
        List<Product> idsToShow = !selectedProducts.isEmpty() ? selectedProducts : activeContextProducts;
        if (!idsToShow.isEmpty()) {
            String ids = idsToShow.stream()
                    .filter(p -> p.getId() != null)
                    .map(p -> "P" + p.getId())
                    .distinct()
                    .collect(Collectors.joining(", "));
            if (!ids.isEmpty()) {
                sb.append("- ID sản phẩm gợi ý (dùng {{P<id>}}): ").append(ids).append("\n");
            }
        }
        if (ragEngine.isCalculationQuestion(sanitizedMsg)) {
            sb.append("- Số lượng khách hỏi: ").append(ragEngine.extractRequestedQuantity(sanitizedMsg)).append("\n");
        }
        VietSpecialtyRagEngine.BudgetFilter budget = ragEngine.extractBudgetFilter(sanitizedMsg);
        if (budget.hasConstraint()) {
            sb.append("- Ngân sách khách nêu: ");
            if (budget.minPrice() != null) sb.append("từ ").append(MoneyUtils.formatVnd(budget.minPrice())).append(" ");
            if (budget.maxPrice() != null) sb.append("tối đa ").append(MoneyUtils.formatVnd(budget.maxPrice()));
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    private List<Map<String, String>> sanitizeHistoryForLlm(
            List<Map<String, String>> rawSafeHistory,
            List<Voucher> vouchers
    ) {
        if (rawSafeHistory == null || rawSafeHistory.isEmpty()) return List.of();
        List<Map<String, String>> out = new ArrayList<>(rawSafeHistory.size());
        for (Map<String, String> turn : rawSafeHistory) {
            String role = turn.getOrDefault("role", "user");
            String content = turn.getOrDefault("content", "");
            if ("model".equals(role)) {
                content = responseVerifier.sanitizeBotHistoryForModel(content, vouchers);
            }
            out.add(Map.of("role", role, "content", content));
        }
        return out;
    }

    private Set<String> loadNormalizedProvinceNames() {
        Set<String> names = new HashSet<>();
        try {
            for (Province pr : provinceRepository.findAll()) {
                if (pr.getName() != null && !pr.getName().isBlank()) {
                    names.add(VietnameseTextUtils.normalizeSearchText(pr.getName()));
                }
            }
        } catch (Exception ignored) {}
        return names;
    }

    private Set<String> collectCatalogWords(List<Product> products) {
        Set<String> phrases = new HashSet<>();
        for (Product p : products) {
            if (p.getName() == null || p.getName().isBlank()) continue;
            String norm = VietnameseTextUtils.normalizeSearchText(p.getName());
            if (!norm.isBlank()) {
                phrases.add(norm);
                String[] parts = norm.split("\\s+");
                if (parts.length >= 2) {
                    phrases.add(parts[0] + " " + parts[1]);
                }
                if (parts.length >= 3) {
                    phrases.add(parts[0] + " " + parts[1] + " " + parts[2]);
                }
            }
        }
        return phrases;
    }

    private Optional<PendingOrderVerification> findPendingOrderVerification(List<ChatMessage> recentMessages) {
        if (recentMessages == null || recentMessages.isEmpty()) return Optional.empty();
        ChatMessage latestBot = null;
        ChatMessage latestUser = null;
        for (ChatMessage m : recentMessages) {
            if (latestBot == null && m.getRole() == ChatRole.BOT) {
                latestBot = m;
            } else if (latestBot != null && m.getRole() == ChatRole.USER) {
                latestUser = m;
                break;
            }
        }
        if (latestBot == null || latestBot.getIntent() != ChatIntent.ORDER_LOOKUP) {
            return Optional.empty();
        }
        String botContent = latestBot.getContent() != null ? latestBot.getContent() : "";
        String normBot = VietnameseTextUtils.normalizeSearchText(botContent);
        boolean asksVerify = normBot.contains("xac minh") || normBot.contains("verify")
                || normBot.contains("so dien thoai nguoi nhan") || normBot.contains("phone number");
        if (!asksVerify) return Optional.empty();

        List<String> codes = privacyDetector.extractOrderCodeCandidates(botContent);
        if (codes.isEmpty() && latestUser != null) {
            codes = privacyDetector.extractOrderCodeCandidates(latestUser.getContent());
        }
        if (codes.isEmpty()) return Optional.empty();
        boolean botIsEnglish = normBot.contains("verify") || normBot.contains("phone number");
        return Optional.of(new PendingOrderVerification(codes.get(0), botIsEnglish));
    }

    private String persistTurnWithRaceRetry(
            Long userId,
            String initialChatKey,
            String msg,
            String finalReply,
            ChatIntent intent,
            String productIdsStr,
            boolean outerTxActive
    ) {
        TransactionTemplate saveTx = new TransactionTemplate(transactionManager);
        saveTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        saveTx.setReadOnly(false);

        int maxAttempts = outerTxActive ? 1 : (1 + MAX_SAVE_RETRIES);
        String currentChatKey = initialChatKey;
        RuntimeException lastConflict = null;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            final String keyForAttempt = currentChatKey;
            try {
                String persistedKey = saveTx.execute(status -> persistTurnInTransaction(
                        userId, keyForAttempt, msg, finalReply, intent, productIdsStr
                ));
                return persistedKey != null ? persistedKey : keyForAttempt;
            } catch (DataIntegrityViolationException | ConcurrencyFailureException ex) {
                saveConflictRetryCountForTesting.incrementAndGet();
                lastConflict = ex;
                if (attempt < maxAttempts) {
                    log.debug("Xung đột đồng thời khi lưu hội thoại ({}), thử lại lần {}",
                            ex.getClass().getSimpleName(), attempt + 1);
                }
            }
        }
        throw lastConflict;
    }

    private String persistTurnInTransaction(
            Long userId,
            String chatKey,
            String msg,
            String finalReply,
            ChatIntent intent,
            String productIdsStr
    ) {
        Runnable beforeHook = this.beforeSaveLookupHookForTesting;
        if (beforeHook != null) beforeHook.run();

        User user = userId != null ? userRepository.findById(userId).orElse(null) : null;
        // Khóa dòng hội thoại (SELECT ... FOR UPDATE) TRƯỚC khi kiểm tra quyền sở hữu và TRƯỚC khi chèn chat_messages
        ChatConversation existing = chatConversationRepository.findByChatKeyForUpdate(chatKey).orElse(null);
        if (existing == null) {
            Runnable afterMissingHook = this.afterMissingLookupHookForTesting;
            if (afterMissingHook != null) afterMissingHook.run();
        }

        String resolvedKey = chatKey;
        if (existing != null && existing.getUser() != null
                && (userId == null || !existing.getUser().getId().equals(userId))) {
            resolvedKey = generateChatKey();
            existing = null;
        }

        LocalDateTime now = LocalDateTime.now();
        ChatConversation conversation;
        if (existing != null) {
            conversation = existing;
            if (conversation.getUser() == null && user != null) {
                conversation.setUser(user);
            }
            conversation.setLastMessageAt(now);
            chatConversationRepository.saveAndFlush(conversation);
        } else {
            conversation = chatConversationRepository.saveAndFlush(ChatConversation.builder()
                    .chatKey(resolvedKey)
                    .user(user)
                    .lastMessageAt(now)
                    .build());
        }

        chatMessageRepository.saveAndFlush(ChatMessage.builder()
                .conversation(conversation)
                .role(ChatRole.USER)
                .content(msg)
                .intent(intent)
                .build());

        chatMessageRepository.saveAndFlush(ChatMessage.builder()
                .conversation(conversation)
                .role(ChatRole.BOT)
                .content(finalReply)
                .intent(intent)
                .suggestedProductIds(productIdsStr)
                .build());

        return resolvedKey;
    }

    private String buildFallbackReply(PreparedTurn prepared, String msg, List<Product> suggestedEntityProducts) {
        return prepared.english()
                ? guardrails.englishFallback(prepared.intent(), msg, prepared.groundedReply(), suggestedEntityProducts)
                : prepared.groundedReply();
    }

    private static String generateChatKey() {
        return "chat_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private String tryEnhanceWithGeminiMultiTurn(
            String sanitizedUserMessage,
            String systemPrompt,
            List<Map<String, String>> historyTurns,
            String structuredFacts,
            boolean english
    ) {
        String userPrompt = "Tin nhắn khách hàng: \"" + sanitizedUserMessage + "\"\n\n" +
                "[NGỮ CẢNH HỆ THỐNG]:\n" + structuredFacts + "\n\n" +
                "Hãy trả lời tự nhiên, ngắn gọn, thân thiện dựa trên danh sách sản phẩm và voucher trong system instruction. " +
                "QUAN TRỌNG: Tuyệt đối KHÔNG viết số tiền, mã giảm giá hay phần trăm giảm giá thô; BẮT BUỘC dùng placeholder nguyên tử {{P<id>}}, {{TOTAL:...}}, {{FREESHIP_GAP:...}}, {{V:<CODE>}}, {{SHIP}}. " +
                "Nếu trường nào ghi 'chưa có thông tin', hãy nói rõ là chưa có thông tin thay vì tự đoán." +
                (english ? "\nIMPORTANT: Reply entirely in English. Still use {{...}} placeholders for all prices, totals, shipping fees, and voucher codes, and say 'no information available' for missing fields." : "");

        String llmReply = geminiClient.generateMultiTurnContent(systemPrompt, historyTurns, userPrompt);
        if (llmReply != null && !llmReply.isBlank()) {
            return llmReply;
        }
        geminiClient.logFallback(geminiClient.isEnabled() ? "Gemini lỗi/không trả kết quả" : "chưa cấu hình khóa Gemini");
        return null;
    }

    private List<Product> extractProductsMentionedInReply(String reply, List<Product> allActiveProducts) {
        if (reply == null || reply.isBlank() || allActiveProducts == null || allActiveProducts.isEmpty()) {
            return List.of();
        }
        String normReply = VietnameseTextUtils.normalizeSearchText(reply);
        record NameSpan(int start, int end, Product product) {}
        List<NameSpan> candidates = new ArrayList<>();
        for (Product p : allActiveProducts) {
            if (p.getName() == null || p.getName().isBlank()) continue;
            String normName = VietnameseTextUtils.normalizeSearchText(p.getName());
            if (normName.isBlank()) continue;
            int from = 0;
            while (from <= normReply.length() - normName.length()) {
                int idx = normReply.indexOf(normName, from);
                if (idx < 0) break;
                int end = idx + normName.length();
                boolean leftOk = idx == 0 || !Character.isLetterOrDigit(normReply.charAt(idx - 1));
                boolean rightOk = end == normReply.length() || !Character.isLetterOrDigit(normReply.charAt(end));
                if (leftOk && rightOk) {
                    candidates.add(new NameSpan(idx, end, p));
                }
                from = idx + 1;
            }
        }
        // Ưu tiên tên dài hơn trước và loại bỏ tên ngắn bị chồng lấn (vd: "Trà Sen Tây Hồ" không kéo theo "Trà Sen")
        candidates.sort((a, b) -> {
            int lenCmp = Integer.compare(b.end() - b.start(), a.end() - a.start());
            return lenCmp != 0 ? lenCmp : Integer.compare(a.start(), b.start());
        });
        List<NameSpan> accepted = new ArrayList<>();
        for (NameSpan c : candidates) {
            boolean overlaps = accepted.stream().anyMatch(a -> c.start() < a.end() && c.end() > a.start());
            if (!overlaps) {
                accepted.add(c);
            }
        }
        accepted.sort(Comparator.comparingInt(NameSpan::start));
        return accepted.stream().map(NameSpan::product).distinct().limit(4).toList();
    }

    private List<Product> loadAllActiveProductsInitialized() {
        return productRepository.findAllByStatusWithDetails(ProductStatus.ACTIVE);
    }

    private List<Voucher> loadAllActiveVouchers() {
        return voucherRepository.findAllActiveWithShop(LocalDateTime.now());
    }

    private List<Product> extractActiveProductContext(List<ChatMessage> recentMessages, List<Product> allActiveProducts) {
        if (recentMessages == null || recentMessages.isEmpty()) return List.of();
        Map<Long, Product> productMap = allActiveProducts.stream()
                .collect(Collectors.toMap(Product::getId, p -> p, (a, b) -> a));

        for (ChatMessage m : recentMessages) {
            if (m.getRole() == ChatRole.BOT && m.getSuggestedProductIds() != null && !m.getSuggestedProductIds().isBlank()) {
                List<Product> context = new ArrayList<>();
                for (String rawId : m.getSuggestedProductIds().split(",")) {
                    try {
                        Product found = productMap.get(Long.parseLong(rawId.trim()));
                        if (found != null && !context.contains(found)) context.add(found);
                    } catch (NumberFormatException ignored) {}
                }
                if (!context.isEmpty()) return context;
            }
        }
        return List.of();
    }

    /**
     * Dựng lịch sử theo thứ tự thời gian gửi sang Gemini: loại bỏ toàn bộ lượt ORDER_LOOKUP (cả user và bot)
     * và lượt chứa chuỗi số/mã đơn nhạy cảm; đồng thời ẩn tên người nhận/địa chỉ bằng "[đã ẩn]".
     */
    private List<Map<String, String>> buildChronologicalHistoryTurns(
            List<ChatMessage> recentMessages,
            Set<String> provinceNames,
            Set<String> catalogWords
    ) {
        if (recentMessages == null || recentMessages.isEmpty()) return List.of();
        List<ChatMessage> chronological = new ArrayList<>(recentMessages);
        Collections.reverse(chronological);

        boolean[] exclude = new boolean[chronological.size()];
        for (int i = 0; i < chronological.size(); i++) {
            ChatMessage m = chronological.get(i);
            boolean sensitive = m.getIntent() == ChatIntent.ORDER_LOOKUP
                    || privacyDetector.containsSensitiveDigitsOrCodes(m.getContent());
            if (sensitive) {
                exclude[i] = true;
                if (m.getRole() == ChatRole.USER && i + 1 < chronological.size()
                        && chronological.get(i + 1).getRole() == ChatRole.BOT) {
                    exclude[i + 1] = true;
                } else if (m.getRole() == ChatRole.BOT && i - 1 >= 0
                        && chronological.get(i - 1).getRole() == ChatRole.USER) {
                    exclude[i - 1] = true;
                }
            }
        }

        List<Map<String, String>> turns = new ArrayList<>();
        for (int i = 0; i < chronological.size(); i++) {
            if (exclude[i]) continue;
            ChatMessage m = chronological.get(i);
            String role = m.getRole() == ChatRole.BOT ? "model" : "user";
            String content = m.getContent() != null ? m.getContent() : "";
            content = privacyDetector.redactNamesAndAddresses(content, provinceNames, catalogWords);
            turns.add(Map.of("role", role, "content", content));
        }
        return turns;
    }

    private boolean isOrderLookupIntent(String msg) {
        if (privacyDetector.containsOrderOrTrackingCode(msg)) {
            return true;
        }
        String norm = VietnameseTextUtils.normalizeSearchText(msg);
        if (norm.contains("tra cuu") || norm.contains("ma don") || norm.contains("kien hang")
                || norm.contains("van don") || norm.contains("don hang cua toi")
                || norm.contains("don cua toi") || norm.contains("kiem tra don")) {
            return true;
        }
        String padded = " " + norm.replaceAll("[^a-z0-9\\s]", " ").replaceAll("\\s+", " ").trim() + " ";
        boolean englishOrderTracking = padded.contains(" my order ") || padded.contains(" my orders ")
                || padded.contains(" track order ") || padded.contains(" track my order ")
                || padded.contains(" check order ") || padded.contains(" check my order ")
                || padded.contains(" order status ") || padded.contains(" look up order ")
                || padded.contains(" lookup order ") || padded.contains(" order lookup ")
                || padded.contains(" tracking number ") || padded.contains(" track package ")
                || padded.contains(" track parcel ") || padded.contains(" my package ")
                || padded.contains(" my parcel ") || padded.contains(" where is my package ")
                || padded.contains(" where is my parcel ");
        boolean englishPolicyOrEdit = padded.contains(" cancel ") || padded.contains(" refund ")
                || padded.contains(" return ") || padded.contains(" exchange ")
                || padded.contains(" fee ") || padded.contains(" cost ") || padded.contains(" how much ")
                || padded.contains(" payment ") || padded.contains(" voucher ") || padded.contains(" discount ")
                || padded.contains(" change ") || padded.contains(" edit ") || padded.contains(" update ");
        if (englishOrderTracking && !englishPolicyOrEdit) {
            return true;
        }
        if (norm.contains("don hang") && !norm.contains("phi ship") && !norm.contains("van chuyen")
                && !norm.contains("freeship") && !norm.contains("mien phi") && !norm.contains("voucher")
                && !norm.contains("ma giam gia") && !norm.contains("toi thieu")) {
            return true;
        }
        return false;
    }

    private boolean isStrictPolicyOnlyQuestion(String msg) {
        String norm = VietnameseTextUtils.normalizeSearchText(msg);
        return (norm.contains("doi tra") || norm.contains("hoan tien") || norm.contains("chinh sach"))
                && !norm.contains("voucher") && !norm.contains("ma giam gia");
    }

    private boolean isPolicyDominantQuestion(String msg) {
        String norm = VietnameseTextUtils.normalizeSearchText(msg);
        return norm.contains("van chuyen") || norm.contains("phi ship") || norm.contains("bao lau nhan duoc")
                || norm.contains("doi tra") || norm.contains("hoan tien") || norm.contains("chinh sach")
                || norm.contains("thanh toan") || norm.contains("vnpay") || norm.contains("cod")
                || norm.contains("freeship");
    }

    private boolean isProductAdviceIntent(String msg, List<Product> explicitProducts) {
        if (!explicitProducts.isEmpty()) return true;
        if (ragEngine.extractBudgetFilter(msg).hasConstraint()) return true;
        String norm = VietnameseTextUtils.normalizeSearchText(msg);
        String[] keywords = {
                "dac san", "qua", "bieu", "tang", "tet", "sep", "mon nham", "moi nham", "nham", "nhau",
                "uong bia", "lai rai", "mam com", "bua com", "gia dinh", "an vat", "thuong tra",
                "che", "tra", "mat ong", "nuoc mam", "banh", "keo", "nem", "hat", "thit trau",
                "gac bep", "lap xuong", "yen sao", "toi", "tom", "ca", "ruou", "ca phe", "mien",
                "gao", "com", "me xung", "tieu", "muoi", "xoai", "buoi", "mac ca", "ocop",
                "tu van", "goi y", "mien bac", "tay bac", "mien trung", "tay nguyen", "mien nam",
                "mien tay", "thai nguyen", "hue", "ca mau", "son la", "ly son", "khanh hoa",
                "lam dong", "da lat", "ben tre", "soc trang", "dong thap", "phu quoc", "ngon",
                "gia bao nhieu", "mua", "ban gi", "combo", "pho", "bun", "sau rieng",
                "suc khoe", "tot cho", "boi bo", "de khang", "ngu ngon", "me bau", "ba bau",
                "nguoi gia", "nguoi lon tuoi", "tre em", "tieu duong", "an kieng", "giam can",
                "da day", "huyet ap", "dep da", "thanh nhiet", "am bung", "mon gi", "an gi",
                "uong gi", "an voi", "an kem", "cham voi", "cham gi", "rau muong", "rau luoc",
                "thit luoc", "com nong", "chao", "do chua", "do ngot", "do cay", "do kho",
                "khai vi", "trang mieng", "sinh nhat", "hop mat", "tiec", "bbq", "nuong", "lau",
                "gift", "recommend", "suggest", "specialty", "specialties", "souvenir", "snack", "snacks", "coffee", "honey", "tea"
        };
        String padded = " " + norm + " ";
        String lower = " " + msg.toLowerCase(Locale.ROOT) + " ";
        for (String kw : keywords) {
            if (!containsKeywordWithBoundary(padded, kw)) continue;
            boolean ambiguous = switch (kw) {
                case "toi" -> !lower.contains("tỏi");
                case "ca" -> !lower.contains(" cá ");
                case "chao" -> !lower.contains("cháo");
                case "lau" -> !lower.contains("lẩu");
                default -> false;
            };
            if (!ambiguous) return true;
        }
        return false;
    }

    private static boolean containsKeywordWithBoundary(String padded, String kw) {
        if (kw == null || kw.isEmpty()) return false;
        int idx = padded.indexOf(kw);
        while (idx >= 0) {
            char before = idx > 0 ? padded.charAt(idx - 1) : ' ';
            int afterIdx = idx + kw.length();
            char after = afterIdx < padded.length() ? padded.charAt(afterIdx) : ' ';
            if (isKeywordDelimiter(before) && isKeywordDelimiter(after)) return true;
            idx = padded.indexOf(kw, idx + 1);
        }
        return false;
    }

    private static boolean isKeywordDelimiter(char ch) {
        return Character.isWhitespace(ch) || ch == ',' || ch == '.' || ch == ';' || ch == '!' || ch == '?';
    }

    private String orderNotVerifiedReply(String code, boolean loggedIn, boolean english) {
        if (english) {
            if (loggedIn) {
                return "I couldn't find order **\"" + code + "\"** in your account. "
                        + "Please double-check your order code (starting with `VS...`) under **\"My orders\"**. "
                        + "If this order was placed with another account or without signing in, please reply with the **order code and recipient's phone number** so I can verify it.";
            }
            return "To protect customer privacy, I need to verify your identity before looking up order **\"" + code + "\"**. "
                    + "Please **sign in with the account that placed the order**, or reply with the **order code and recipient's phone number** so I can check it.";
        }
        if (loggedIn) {
            return "Dạ, mình không tìm thấy đơn hàng mã **\"" + code + "\"** trong tài khoản của bạn. "
                    + "Bạn vui lòng kiểm tra lại mã đơn (bắt đầu bằng `VS...`) ở mục **\"Đơn hàng của tôi\"**. "
                    + "Nếu đây là đơn bạn đặt bằng tài khoản khác hoặc không đăng nhập, hãy nhắn lại **mã đơn kèm số điện thoại người nhận** để mình xác minh nhé!";
        }
        return "Dạ, để bảo vệ thông tin khách hàng, mình cần xác minh trước khi tra cứu đơn **\"" + code + "\"** ạ. "
                + "Bạn vui lòng **đăng nhập đúng tài khoản đặt hàng**, hoặc nhắn lại **mã đơn kèm số điện thoại người nhận** để mình kiểm tra nhé!";
    }

    private String handleOrderLookup(String msg, User user, boolean english) {
        List<String> candidates = privacyDetector.extractOrderCodeCandidates(msg);
        if (!candidates.isEmpty()) {
            String primaryCode = candidates.get(0);
            Optional<Order> orderOpt = Optional.empty();
            for (String candidate : candidates) {
                orderOpt = orderRepository.findByCode(candidate);
                if (orderOpt.isPresent()) break;
            }
            if (orderOpt.isPresent()) {
                Order o = orderOpt.get();
                if (o.getShop() != null) o.getShop().getName();
                if (o.getUser() != null) o.getUser().getId();
                boolean owner = user != null && ((o.getUser() != null && o.getUser().getId().equals(user.getId()))
                        || user.getRole() == Role.ADMIN);
                if (owner || privacyDetector.matchesReceiverPhone(msg, o.getReceiverPhone())) {
                    List<OrderItem> items = orderItemRepository.findByOrderId(o.getId());
                    return ragEngine.buildPrivacyAwareOrderResponse(o, owner ? user : null, items, english);
                }
            }
            return orderNotVerifiedReply(primaryCode, user != null, english);
        }

        if (user != null) {
            var recentOrders = orderRepository.findByUserIdOrderByCreatedAtDesc(user.getId(), PageRequest.of(0, 3));
            if (!recentOrders.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                if (english) {
                    sb.append("Hello **").append(user.getFullName()).append("**, I found **")
                            .append(recentOrders.getContent().size()).append(" recent order(s)** on your account:\n\n");
                    for (Order o : recentOrders.getContent()) {
                        String shopName = (o.getShop() != null && o.getShop().getName() != null)
                                ? o.getShop().getName() : VietSpecialtyRagEngine.MISSING_INFO_EN;
                        sb.append("● Order **#").append(o.getCode()).append("** (").append(shopName).append(") — Status: **")
                                .append(ragEngine.formatOrderStatus(o.getStatus(), true)).append("** | Total: **")
                                .append(MoneyUtils.formatVnd(o.getTotalAmount())).append("**\n");
                    }
                    sb.append("\nPlease send a specific order code (for example `#").append(recentOrders.getContent().get(0).getCode())
                            .append("`) if you'd like the full item breakdown.");
                    return sb.toString();
                }

                sb.append("Dạ chào **").append(user.getFullName()).append("**, mình tìm thấy **")
                        .append(recentOrders.getContent().size()).append(" đơn hàng gần nhất** trên tài khoản của bạn:\n\n");
                for (Order o : recentOrders.getContent()) {
                    String shopName = (o.getShop() != null && o.getShop().getName() != null)
                            ? o.getShop().getName() : VietSpecialtyRagEngine.MISSING_INFO_VI;
                    sb.append("● Mã đơn **#").append(o.getCode()).append("** (").append(shopName).append(") — Trạng thái: **")
                            .append(o.getStatus().getDescription()).append("** | Tổng thanh toán: **")
                            .append(MoneyUtils.formatVnd(o.getTotalAmount())).append("**\n");
                }
                sb.append("\nBạn hãy nhắn mã đơn cụ thể (ví dụ: `#").append(recentOrders.getContent().get(0).getCode())
                        .append("`) để mình liệt kê chi tiết từng món trong đơn nhé!");
                return sb.toString();
            }
        }

        if (english) {
            return "To look up your order status and items, please send your **order code** (starting with `VS...`, e.g., `VS261111ABCDE`) or sign in to your account.";
        }
        return "Dạ, để mình tra cứu chính xác hành trình kiện hàng và danh sách đặc sản đã đặt, bạn vui lòng nhắn cho mình **mã đơn hàng** (bắt đầu bằng `VS...`, ví dụ: `VS261111ABCDE`) hoặc đăng nhập vào tài khoản mua hàng nhé!";
    }

    private String synthesizeDynamicGeneralConversation(
            String msg,
            List<Product> activeContextProducts,
            List<Product> allProducts,
            List<Voucher> activeVouchers,
            List<Product> outSuggestedProducts
    ) {
        String norm = VietnameseTextUtils.normalizeSearchText(msg);

        if (norm.contains("cam on") || norm.contains("thank")) {
            if (!activeContextProducts.isEmpty()) {
                Product p = activeContextProducts.get(0);
                return "Dạ rất vui được đồng hành cùng bạn! Nếu bạn cần đặt mua món **" + p.getName() + "** (**" +
                        MoneyUtils.formatVnd(p.getPrice()) + "**) hoặc cần hỗ trợ áp mã giảm giá lúc thanh toán, bạn cứ nhắn mình bất cứ lúc nào nhé! Chúc bạn và gia đình thật nhiều sức khỏe! 🌾";
            }
            return "Dạ không có gì ạ! Rất hân hạnh được đồng hành cùng bạn khám phá đặc sản 3 miền trên **VietSpecialty**. Chúc bạn và gia đình có những bữa thưởng thức ẩm thực quê hương thật ấm cúng nhé! 🌾";
        }

        if (norm.isBlank() || norm.length() <= 3 || norm.equals("alo")) {
            if (!activeContextProducts.isEmpty()) {
                Product p = activeContextProducts.get(0);
                outSuggestedProducts.addAll(activeContextProducts.stream().limit(2).toList());
                return "Dạ mình vẫn đang ở đây để hỗ trợ bạn ạ! 😊 Bạn có muốn hỏi thêm về món **" + p.getName() + "** (**" +
                        MoneyUtils.formatVnd(p.getPrice()) + "**) hay muốn mình gợi ý thêm đặc sản vùng miền nào khác không?";
            }
            return "Dạ chào bạn! Mình là Trợ lý AI của **VietSpecialty** đây ạ 😊. Bạn đang muốn tìm đặc sản bồi bổ sức khỏe, món ăn kèm mâm cơm gia đình, mồi nhắm hay quà biếu để mình tư vấn ngay nhé?";
        }

        List<Product> featured = allProducts.stream()
                .filter(p -> p.getOcopRating() != null && p.getOcopRating() == 5)
                .limit(3)
                .toList();
        outSuggestedProducts.addAll(featured);

        long ocopCount = allProducts.stream().filter(p -> p.getOcopRating() != null).count();
        StringBuilder sb = new StringBuilder();
        sb.append("Dạ xin chào bạn! Mình là **Trợ lý AI Tư vấn Ẩm thực & Đặc sản Vùng miền của sàn VietSpecialty** 🌾.\n\n")
                .append("Hiện tại trên sàn đang quy tụ **").append(allProducts.size())
                .append(" đặc sản vùng miền** chính gốc từ các Hợp tác xã Bắc - Trung - Nam");
        if (ocopCount > 0) {
            sb.append(" (trong đó có **").append(ocopCount).append(" sản phẩm đạt chứng nhận OCOP**)");
        }
        if (activeVouchers != null && !activeVouchers.isEmpty()) {
            String highlights = activeVouchers.stream()
                    .limit(2)
                    .map(v -> "mã **`" + v.getCode() + "`** (" + ragEngine.formatVoucherBenefit(v) + ")")
                    .collect(Collectors.joining(", "));
            sb.append(", kèm **").append(activeVouchers.size())
                    .append(" mã Voucher ưu đãi** đang mở (nổi bật như ").append(highlights).append(").\n\n");
        } else {
            sb.append(".\n\n");
        }
        sb.append("Mình có thể hỗ trợ bạn ngay:\n")
                .append("● **Tư vấn chọn đặc sản** theo ngân sách (*dưới 300k, 400k, 500k*), theo dịp (*mồi nhắm uống bia, quà biếu sếp/phụ huynh, mâm cơm gia đình*).\n")
                .append("● **Giải đáp sâu từng món:** cách bảo quản, hạn sử dụng, trọng lượng, câu chuyện làng nghề và tính nhẩm tổng tiền + phí ship.\n")
                .append("● **Tra cứu đơn hàng** theo mã đơn `VS...`.\n\n")
                .append("Hôm nay bạn đang muốn tìm thức quà đặc sản của vùng đất nào ạ?");
        return sb.toString();
    }

    private record PendingOrderVerification(String orderCode, boolean english) {}

    private record PreparedTurn(
            String chatKey,
            ChatIntent intent,
            String groundedReply,
            boolean english,
            boolean alreadyEnglish,
            boolean shouldCallLlm,
            String messageForLlm,
            String systemPrompt,
            List<Map<String, String>> historyTurnsForLlm,
            String structuredFactsForLlm,
            List<Product> allActiveProducts,
            List<Product> activeContextProducts,
            List<Product> suggestedEntityProducts,
            List<Voucher> activeVouchers
    ) {}
}
