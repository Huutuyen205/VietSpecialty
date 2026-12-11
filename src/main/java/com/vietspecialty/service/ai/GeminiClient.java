package com.vietspecialty.service.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vietspecialty.config.AppProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

@Slf4j
@Component
@RequiredArgsConstructor
public class GeminiClient {

    private final AppProperties appProperties;
    private final ObjectMapper objectMapper;

    private final AtomicLong fallbackCount = new AtomicLong();

    private static final List<String> FALLBACK_MODELS = List.of(
            "gemini-3.8-flash",
            "gemini-3.5-flash-lite"
    );

    private final HttpClient sharedHttpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final Map<Integer, RestClient> restClientsByTimeout = new ConcurrentHashMap<>();

    private RestClient getRestClient(int timeoutSeconds) {
        return restClientsByTimeout.computeIfAbsent(timeoutSeconds, t -> {
            JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(sharedHttpClient);
            requestFactory.setReadTimeout(Duration.ofSeconds(t));
            return RestClient.builder()
                    .requestFactory(requestFactory)
                    .build();
        });
    }

    /**
     * Gửi yêu cầu sinh nội dung đơn lượt (tương thích ngược)
     */
    public String generateContent(String systemInstruction, String userPrompt) {
        return generateMultiTurnContent(systemInstruction, List.of(), userPrompt);
    }

    /**
     * Gửi yêu cầu hội thoại đa lượt (Multi-turn Conversational RAG) tới Gemini REST API.
     * Tự động kiểm tra định dạng API Key (bắt đầu bằng "AIza" hoặc "AQ.") và hỗ trợ fallback model.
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

        Map<String, Object> requestBody = buildRequestBody(systemInstruction, historyTurns, currentMessage);

        int timeoutSeconds = Math.max(4, Math.min(30, appProperties.getAi().getGemini().getTimeoutSeconds()));
        RestClient restClient = getRestClient(timeoutSeconds);

        for (String model : candidateModels) {
            try {
                String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                        + model + ":generateContent";

                byte[] responseBytes = restClient.post()
                        .uri(url)
                        .header("x-goog-api-key", apiKey)
                        .accept(MediaType.APPLICATION_JSON)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(requestBody)
                        .retrieve()
                        .body(byte[].class);

                String responseJson = responseBytes != null
                        ? new String(responseBytes, StandardCharsets.UTF_8)
                        : null;

                String extracted = extractResponseText(responseJson);
                if (extracted != null) {
                    return extracted;
                }
            } catch (Exception e) {
                log.warn("Gemini API call failed on model {}: {}. Trying fallback if available.", model, e.getMessage());
            }
        }

        return null;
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
            log.warn("Failed to parse Gemini response JSON: {}", e.getMessage());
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
