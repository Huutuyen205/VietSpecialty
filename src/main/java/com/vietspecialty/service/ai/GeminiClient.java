package com.vietspecialty.service.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vietspecialty.config.AppProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

@Slf4j
@Component
@RequiredArgsConstructor
public class GeminiClient {

    private static final String DEFAULT_API_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models";
    private static final long MIN_ATTEMPT_BUDGET_MS = 150L;

    private final AppProperties appProperties;
    private final ObjectMapper objectMapper;

    private final AtomicLong fallbackCount = new AtomicLong();

    private static final List<String> FALLBACK_MODELS = List.of(
            "gemini-3.8-flash",
            "gemini-3.5-flash-lite"
    );

    private final HttpClient sharedHttpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    // Cho phép ghi đè URL gốc và thời hạn tổng trong bài test với HTTP stub nội bộ
    private volatile String apiBaseUrl = DEFAULT_API_BASE_URL;
    private volatile Duration totalTimeoutOverride;

    void setApiBaseUrlForTesting(String apiBaseUrl) {
        this.apiBaseUrl = (apiBaseUrl == null || apiBaseUrl.isBlank()) ? DEFAULT_API_BASE_URL : apiBaseUrl;
    }

    void setTotalTimeoutOverrideForTesting(Duration totalTimeoutOverride) {
        this.totalTimeoutOverride = totalTimeoutOverride;
    }

    /**
     * Gửi yêu cầu sinh nội dung đơn lượt (tương thích ngược)
     */
    public String generateContent(String systemInstruction, String userPrompt) {
        return generateMultiTurnContent(systemInstruction, List.of(), userPrompt);
    }

    /**
     * Gửi yêu cầu hội thoại đa lượt (Multi-turn Conversational RAG) tới Gemini REST API.
     * Tự động kiểm tra định dạng API Key (bắt đầu bằng "AIza" hoặc "AQ.") và giới hạn tổng thời gian
     * trên toàn bộ lần thử bao gồm cả các model dự phòng.
     */
    public String generateMultiTurnContent(
            String systemInstruction,
            List<Map<String, String>> historyTurns,
            String currentMessage
    ) {
        if (appProperties.getAi() == null || appProperties.getAi().getGemini() == null) {
            return null;
        }

        String rawKey = appProperties.getAi().getGemini().getApiKey();
        if (!isValidGoogleAiStudioKey(rawKey)) {
            log.debug("Gemini API key missing/invalid; skip LLM call.");
            return null;
        }
        String apiKey = rawKey.trim();

        String configuredModel = appProperties.getAi().getGemini().getModel();
        List<String> candidateModels = buildCandidateModels(configuredModel);

        String requestJson;
        try {
            Map<String, Object> requestBody = buildRequestBody(systemInstruction, historyTurns, currentMessage);
            requestJson = objectMapper.writeValueAsString(requestBody);
        } catch (Exception e) {
            log.warn("Không thể tuần tự hóa request gửi Gemini: {}", e.getMessage());
            return null;
        }

        long totalBudgetMs = resolveTotalTimeoutMillis();
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(totalBudgetMs);
        String baseUrl = this.apiBaseUrl;

        for (int i = 0; i < candidateModels.size(); i++) {
            String model = candidateModels.get(i);
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
            if (remainingMs < MIN_ATTEMPT_BUDGET_MS) {
                log.warn("Hết tổng thời gian chờ Gemini ({}ms), bỏ qua model {} và các model dự phòng còn lại.",
                        totalBudgetMs, model);
                break;
            }

            boolean hasMoreModels = i < candidateModels.size() - 1;
            long attemptTimeoutMs = hasMoreModels && remainingMs >= MIN_ATTEMPT_BUDGET_MS * 2
                    ? Math.max(MIN_ATTEMPT_BUDGET_MS, (remainingMs * 2L) / 3L)
                    : remainingMs;

            try {
                String url = baseUrl + "/" + model + ":generateContent";
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .timeout(Duration.ofMillis(attemptTimeoutMs))
                        .header("x-goog-api-key", apiKey)
                        .header("Accept", "application/json")
                        .header("Content-Type", "application/json; charset=UTF-8")
                        .POST(HttpRequest.BodyPublishers.ofString(requestJson, StandardCharsets.UTF_8))
                        .build();

                // Dùng sendAsync + future.get có thời hạn để giới hạn bao trùm cả phần đọc response body (tránh treo sau khi nhận header)
                CompletableFuture<HttpResponse<byte[]>> future =
                        sharedHttpClient.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
                HttpResponse<byte[]> response;
                try {
                    response = future.get(attemptTimeoutMs, TimeUnit.MILLISECONDS);
                } catch (TimeoutException te) {
                    future.cancel(true);
                    log.warn("Gemini API call timed out after {}ms on model {}. Trying fallback if available.",
                            attemptTimeoutMs, model);
                    continue;
                } catch (ExecutionException ee) {
                    Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
                    log.warn("Gemini API call failed on model {} ({}). Trying fallback if available.",
                            model, cause.getClass().getSimpleName());
                    continue;
                } catch (InterruptedException ie) {
                    future.cancel(true);
                    Thread.currentThread().interrupt();
                    log.warn("Gemini API call interrupted on model {}.", model);
                    return null;
                }

                int status = response.statusCode();
                if (status < 200 || status >= 300) {
                    log.warn("Gemini API trả HTTP {} cho model {}. Thử model dự phòng nếu còn thời gian.", status, model);
                    continue;
                }

                String responseJson = response.body() != null
                        ? new String(response.body(), StandardCharsets.UTF_8)
                        : null;

                String extracted = extractResponseText(responseJson);
                if (extracted != null) {
                    return extracted;
                }
            } catch (Exception e) {
                log.warn("Gemini API call failed on model {} ({}). Trying fallback if available.",
                        model, e.getClass().getSimpleName());
            }
        }

        return null;
    }

    private long resolveTotalTimeoutMillis() {
        Duration override = this.totalTimeoutOverride;
        if (override != null && !override.isNegative() && !override.isZero()) {
            return override.toMillis();
        }
        int timeoutSeconds = Math.max(4, Math.min(30, appProperties.getAi().getGemini().getTimeoutSeconds()));
        return timeoutSeconds * 1000L;
    }

    /** LLM có thể được gọi hay không (có khóa Google AI Studio hợp lệ). */
    public boolean isEnabled() {
        return appProperties.getAi() != null && appProperties.getAi().getGemini() != null
                && isValidGoogleAiStudioKey(appProperties.getAi().getGemini().getApiKey());
    }

    /** Ghi log mỗi lần chat phải dùng engine dự phòng (không có câu trả lời từ LLM). */
    public void logFallback(String reason) {
        long n = fallbackCount.incrementAndGet();
        if (n == 1 || n % 50 == 0) {
            log.warn("Chat đang dùng ENGINE DỰ PHÒNG theo từ khóa, không phải LLM (lý do: {}; llmEnabled={}; lần thứ {})",
                    reason, isEnabled(), n);
        } else {
            log.info("Chat fallback (lý do: {}; llmEnabled={})", reason, isEnabled());
        }
    }

    @jakarta.annotation.PostConstruct
    void logMode() {
        if (isEnabled()) {
            log.info("Chat AI: Gemini được bật (model={})", appProperties.getAi().getGemini().getModel());
        } else {
            log.warn("Chat AI: GEMINI_API_KEY thiếu hoặc không hợp lệ -> mọi câu trả lời dùng engine dự phòng theo từ khóa");
        }
    }

    /**
     * Ghép toàn bộ các phần text trong candidates[0].content.parts, bỏ qua các phần suy nghĩ nội bộ (thought=true).
     */
    String extractResponseText(String responseJson) {
        if (responseJson == null || responseJson.isBlank()) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(responseJson);
            JsonNode parts = root.path("candidates").path(0).path("content").path("parts");
            if (!parts.isArray()) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            for (JsonNode part : parts) {
                if (part.path("thought").asBoolean(false)) {
                    continue;
                }
                JsonNode textNode = part.path("text");
                if (!textNode.isMissingNode() && !textNode.isNull()) {
                    String text = textNode.asText();
                    if (!text.isEmpty()) {
                        sb.append(text);
                    }
                }
            }
            String combined = sb.toString().trim();
            return combined.isBlank() ? null : combined;
        } catch (Exception e) {
            // Không ghi e.getMessage() vì Jackson có thể in lại token thô từ đầu ra mô hình
            log.warn("Failed to parse Gemini response JSON ({})", e.getClass().getSimpleName());
            return null;
        }
    }

    public boolean isValidGoogleAiStudioKey(String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            return false;
        }
        String trimmed = apiKey.trim();
        return (trimmed.startsWith("AIza") || trimmed.startsWith("AQ.")) && trimmed.length() >= 30;
    }

    private List<String> buildCandidateModels(String configuredModel) {
        List<String> models = new ArrayList<>();
        if (configuredModel != null && !configuredModel.isBlank()) {
            models.add(configuredModel.trim());
        }
        for (String fb : FALLBACK_MODELS) {
            if (!models.contains(fb)) {
                models.add(fb);
            }
        }
        return models;
    }

    private Map<String, Object> buildRequestBody(
            String systemInstruction,
            List<Map<String, String>> historyTurns,
            String currentMessage
    ) {
        Map<String, Object> body = new LinkedHashMap<>();

        if (systemInstruction != null && !systemInstruction.isBlank()) {
            body.put("system_instruction", Map.of(
                    "parts", List.of(Map.of("text", systemInstruction.trim()))
            ));
        }

        List<Map<String, Object>> contents = new ArrayList<>();
        String lastRole = null;

        if (historyTurns != null) {
            for (Map<String, String> turn : historyTurns) {
                if (turn == null) continue;
                String rawRole = turn.getOrDefault("role", "user");
                String role = ("bot".equalsIgnoreCase(rawRole) || "model".equalsIgnoreCase(rawRole))
                        ? "model"
                        : "user";
                String text = turn.getOrDefault("content", turn.getOrDefault("text", ""));
                if (text == null || text.isBlank()) continue;

                // Gemini API yêu cầu lượt đầu tiên trong contents nên là "user" và không lặp role liên tiếp
                if (contents.isEmpty() && "model".equals(role)) {
                    continue;
                }
                if (role.equals(lastRole) && !contents.isEmpty()) {
                    // Gộp vào turn trước nếu cùng role
                    Map<String, Object> prev = contents.get(contents.size() - 1);
                    @SuppressWarnings("unchecked")
                    List<Map<String, String>> prevParts = (List<Map<String, String>>) prev.get("parts");
                    String merged = prevParts.get(0).get("text") + "\n" + text.trim();
                    prev.put("parts", List.of(Map.of("text", merged)));
                } else {
                    Map<String, Object> turnMap = new LinkedHashMap<>();
                    turnMap.put("role", role);
                    turnMap.put("parts", List.of(Map.of("text", text.trim())));
                    contents.add(turnMap);
                    lastRole = role;
                }
            }
        }

        String userText = currentMessage != null ? currentMessage.trim() : "";
        if ("user".equals(lastRole) && !contents.isEmpty()) {
            Map<String, Object> prev = contents.get(contents.size() - 1);
            @SuppressWarnings("unchecked")
            List<Map<String, String>> prevParts = (List<Map<String, String>>) prev.get("parts");
            String merged = prevParts.get(0).get("text") + "\n" + userText;
            prev.put("parts", List.of(Map.of("text", merged)));
        } else {
            contents.add(Map.of(
                    "role", "user",
                    "parts", List.of(Map.of("text", userText))
            ));
        }

        body.put("contents", contents);
        body.put("generationConfig", Map.of(
                "temperature", 0.35,
                "maxOutputTokens", 4096,
                "topP", 0.9
        ));

        return body;
    }
}
