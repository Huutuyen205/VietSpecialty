package com.vietspecialty.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.vietspecialty.config.AppProperties;
import com.vietspecialty.service.ai.GeminiClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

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

    @Test
    @DisplayName("Giới hạn tổng thời gian trên toàn bộ lần thử Gemini bao gồm các model dự phòng")
    void enforcesTotalTimeLimitAcrossFallbackModels() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        java.util.concurrent.atomic.AtomicBoolean slowMode = new java.util.concurrent.atomic.AtomicBoolean(false);
        List<String> requestedPaths = new CopyOnWriteArrayList<>();
        server.createContext("/", exchange -> {
            if (!slowMode.get()) {
                byte[] warm = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"warm\"}]}}]}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, warm.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(warm);
                }
                return;
            }
            requestedPaths.add(exchange.getRequestURI().getPath());
            try {
                Thread.sleep(10000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        try {
            AppProperties props = new AppProperties();
            props.getAi().getGemini().setApiKey("AIzaSyDummyKey12345678901234567890");
            props.getAi().getGemini().setModel("slow-primary");
            GeminiClient client = new GeminiClient(props, new ObjectMapper());

            var setBaseUrl = GeminiClient.class.getDeclaredMethod("setApiBaseUrlForTesting", String.class);
            setBaseUrl.setAccessible(true);
            setBaseUrl.invoke(client, "http://127.0.0.1:" + server.getAddress().getPort());

            var setTotalTimeout = GeminiClient.class.getDeclaredMethod("setTotalTimeoutOverrideForTesting", Duration.class);
            setTotalTimeout.setAccessible(true);

            // Làm nóng client & server trước khi đo giới hạn thời gian
            setTotalTimeout.invoke(client, Duration.ofSeconds(10));
            assertEquals("warm", client.generateMultiTurnContent("sys", List.of(), "warmup"));

            slowMode.set(true);
            setTotalTimeout.invoke(client, Duration.ofMillis(2500));

            long startMs = System.currentTimeMillis();
            String result = client.generateMultiTurnContent("sys", List.of(), "hello");
            long elapsedMs = System.currentTimeMillis() - startMs;

            assertNull(result);
            assertFalse(requestedPaths.isEmpty(), "Stub server phải nhận được ít nhất 1 yêu cầu");
            assertTrue(elapsedMs < 7000,
                    "Tổng thời gian thử tất cả model phải bị chặn rõ ràng dưới mức 10000ms/model, nhưng mất " + elapsedMs + "ms");
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("Tự động chuyển sang model dự phòng trong giới hạn tổng thời gian khi model chính trả HTTP 503")
    void fallsBackWithinTotalTimeLimitWhenPrimaryFailsFast() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        java.util.concurrent.atomic.AtomicBoolean armed = new java.util.concurrent.atomic.AtomicBoolean(false);
        List<String> requestedPaths = new CopyOnWriteArrayList<>();
        server.createContext("/", exchange -> {
            if (!armed.get()) {
                byte[] warm = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"warm\"}]}}]}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, warm.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(warm);
                }
                return;
            }
            String path = exchange.getRequestURI().getPath();
            requestedPaths.add(path);
            if (path.contains("primary-down")) {
                byte[] err = "{\"error\":\"overloaded\"}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(503, err.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(err);
                }
            } else {
                byte[] ok = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Fallback OK\"}]}}]}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, ok.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(ok);
                }
            }
        });
        server.start();
        try {
            AppProperties props = new AppProperties();
            props.getAi().getGemini().setApiKey("AIzaSyDummyKey12345678901234567890");
            props.getAi().getGemini().setModel("primary-down");
            GeminiClient client = new GeminiClient(props, new ObjectMapper());

            var setBaseUrl = GeminiClient.class.getDeclaredMethod("setApiBaseUrlForTesting", String.class);
            setBaseUrl.setAccessible(true);
            setBaseUrl.invoke(client, "http://127.0.0.1:" + server.getAddress().getPort());

            var setTotalTimeout = GeminiClient.class.getDeclaredMethod("setTotalTimeoutOverrideForTesting", Duration.class);
            setTotalTimeout.setAccessible(true);

            setTotalTimeout.invoke(client, Duration.ofSeconds(10));
            assertEquals("warm", client.generateMultiTurnContent("sys", List.of(), "warmup"));

            armed.set(true);
            setTotalTimeout.invoke(client, Duration.ofSeconds(5));

            String result = client.generateMultiTurnContent("sys", List.of(), "hello");
            assertEquals("Fallback OK", result);
            assertEquals(2, requestedPaths.size());
            assertTrue(requestedPaths.get(0).contains("primary-down"));
            assertTrue(requestedPaths.get(1).contains("gemini-3.8-flash"));
        } finally {
            server.stop(0);
        }
    }
}
