package com.vietspecialty.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vietspecialty.config.AppProperties;
import com.vietspecialty.service.ai.GeminiClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GeminiClientTest {

    @Test
    @DisplayName("Chấp nhận API key bắt đầu bằng AIza hoặc AQ. (độ dài >= 30)")
    void acceptsAizaAndAqKeys() {
        AppProperties props = new AppProperties();
        GeminiClient client = new GeminiClient(props, new ObjectMapper());

        assertTrue(client.isValidGoogleAiStudioKey("AIzaSyDummyKey12345678901234567890"));
        assertTrue(client.isValidGoogleAiStudioKey("AQ.Ab8RN6DummyKey12345678901234567890123456789012345"));
        assertFalse(client.isValidGoogleAiStudioKey(""));
        assertFalse(client.isValidGoogleAiStudioKey("sk-invalid-key-12345678901234567890"));
        assertFalse(client.isValidGoogleAiStudioKey("AQ.short"));
    }

    @Test
    @DisplayName("Ghép mọi phần text trong candidates[0].content.parts và bỏ qua phần thought=true")
    void concatenatesTextPartsAndSkipsThought() throws Exception {
        AppProperties props = new AppProperties();
        GeminiClient client = new GeminiClient(props, new ObjectMapper());

        String json = """
                {
                  "candidates": [{
                    "content": {
                      "parts": [
                        {"thought": true, "text": "Suy nghĩ nội bộ không được lộ"},
                        {"text": "Dạ chào bạn, "},
                        {"thought": false, "text": "bạn có thể chọn Trà Đinh Nõn."}
                      ]
                    }
                  }]
                }
                """;

        // Dùng reflection gọi method package-private extractResponseText
        var method = GeminiClient.class.getDeclaredMethod("extractResponseText", String.class);
        method.setAccessible(true);
        String result = (String) method.invoke(client, json);

        assertEquals("Dạ chào bạn, bạn có thể chọn Trà Đinh Nõn.", result);
        assertFalse(result.contains("Suy nghĩ nội bộ"));
    }

    @Test
    @DisplayName("Request body có maxOutputTokens = 4096 và danh sách fallback gồm gemini-3.8-flash, gemini-3.5-flash-lite")
    void requestBodyHas4096TokensAndFallbackModels() throws Exception {
        AppProperties props = new AppProperties();
        props.getAi().getGemini().setModel("custom-model");
        GeminiClient client = new GeminiClient(props, new ObjectMapper());

        var buildBody = GeminiClient.class.getDeclaredMethod("buildRequestBody", String.class, java.util.List.class, String.class);
        buildBody.setAccessible(true);
        @SuppressWarnings("unchecked")
        var body = (java.util.Map<String, Object>) buildBody.invoke(client, "sys", java.util.List.of(), "hello");
        @SuppressWarnings("unchecked")
        var genConfig = (java.util.Map<String, Object>) body.get("generationConfig");
        assertEquals(4096, genConfig.get("maxOutputTokens"));

        var buildModels = GeminiClient.class.getDeclaredMethod("buildCandidateModels", String.class);
        buildModels.setAccessible(true);
        @SuppressWarnings("unchecked")
        var models = (java.util.List<String>) buildModels.invoke(client, "custom-model");
        assertEquals(java.util.List.of("custom-model", "gemini-3.8-flash", "gemini-3.5-flash-lite"), models);
    }
}
