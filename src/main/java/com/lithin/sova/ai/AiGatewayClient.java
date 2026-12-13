package com.lithin.sova.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lithin.sova.config.SovaAiProperties;
import com.lithin.sova.domain.TriageCategory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Lightweight LLM and embedding client supporting Gemini, OpenAI-compatible APIs,
 * and a deterministic local fallback when no API key is configured.
 */
@Component
public class AiGatewayClient {

    public static final int EMBEDDING_DIM = 768;
    private static final Logger log = LoggerFactory.getLogger(AiGatewayClient.class);

    public record TriageResult(
            TriageCategory category,
            boolean safeToReplay,
            String summary,
            String suggestedFix) {}

    private final SovaAiProperties properties;
    private final ObjectMapper objectMapper;
    private volatile HttpClient httpClient;

    public AiGatewayClient(SovaAiProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    private HttpClient getHttpClient() {
        HttpClient client = this.httpClient;
        if (client == null) {
            synchronized (this) {
                client = this.httpClient;
                if (client == null) {
                    client = HttpClient.newBuilder()
                            .connectTimeout(Duration.ofSeconds(10))
                            .build();
                    this.httpClient = client;
                }
            }
        }
        return client;
    }

    public float[] embed(String text) {
        String provider = resolveProvider();
        if ("gemini".equals(provider)) {
            try {
                return embedGemini(text);
            } catch (Exception e) {
                log.warn("Gemini embedding failed, falling back to local embedding: {}", e.getMessage());
            }
        } else if ("openai".equals(provider)) {
            try {
                return embedOpenAi(text);
            } catch (Exception e) {
                log.warn("OpenAI embedding failed, falling back to local embedding: {}", e.getMessage());
            }
        }
        return deterministicEmbedding(text);
    }

    public TriageResult triageFailure(String jobType, String payload, String errorTrace) {
        String provider = resolveProvider();
        if ("gemini".equals(provider)) {
            try {
                return triageGemini(jobType, payload, errorTrace);
            } catch (Exception e) {
                log.warn("Gemini triage failed, falling back to heuristic triage: {}", e.getMessage());
            }
        } else if ("openai".equals(provider)) {
            try {
                return triageOpenAi(jobType, payload, errorTrace);
            } catch (Exception e) {
                log.warn("OpenAI triage failed, falling back to heuristic triage: {}", e.getMessage());
            }
        }
        return heuristicTriage(jobType, errorTrace);
    }

    public static String toPgVectorLiteral(float[] vec) {
        StringBuilder sb = new StringBuilder(vec.length * 10);
        sb.append('[');
        for (int i = 0; i < vec.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(String.format(Locale.US, "%.6f", vec[i]));
        }
        sb.append(']');
        return sb.toString();
    }

    String resolveProvider() {
        String p = properties.provider().toLowerCase(Locale.ROOT);
        if ("heuristic".equals(p)) {
            return "heuristic";
        }
        String key = properties.apiKey();
        if (key == null || key.isBlank()) {
            return "heuristic";
        }
        if ("gemini".equals(p) || "openai".equals(p)) {
            return p;
        }
        String baseUrl = properties.baseUrl() == null ? "" : properties.baseUrl().toLowerCase(Locale.ROOT);
        if (baseUrl.contains("openai") || key.startsWith("sk-")) {
            return "openai";
        }
        return "gemini";
    }

    private float[] embedGemini(String text) throws Exception {
        String model = nonBlankOr(properties.embeddingModel(), "gemini-embedding-001");
        String base = nonBlankOr(properties.baseUrl(), "https://generativelanguage.googleapis.com");
        String url = base + "/v1beta/models/" + model + ":embedContent";
        Map<String, Object> body = Map.of(
                "content", Map.of("parts", List.of(Map.of("text", truncate(text, 2000)))),
                "outputDimensionality", EMBEDDING_DIM);
        JsonNode root = postJson(url, body, "x-goog-api-key", properties.apiKey());
        JsonNode values = root.path("embedding").path("values");
        return parseAndNormalizeVector(values);
    }

    private float[] embedOpenAi(String text) throws Exception {
        String model = nonBlankOr(properties.embeddingModel(), "text-embedding-3-small");
        String base = nonBlankOr(properties.baseUrl(), "https://api.openai.com");
        String url = base + "/v1/embeddings";
        Map<String, Object> body = Map.of(
                "model", model,
                "input", truncate(text, 2000),
                "dimensions", EMBEDDING_DIM);
        JsonNode root = postJson(url, body, "Authorization", "Bearer " + properties.apiKey());
        JsonNode values = root.path("data").get(0).path("embedding");
        return parseAndNormalizeVector(values);
    }

    private TriageResult triageGemini(String jobType, String payload, String errorTrace) throws Exception {
        String model = nonBlankOr(properties.chatModel(), "gemini-3.1-flash-lite-preview");
        String base = nonBlankOr(properties.baseUrl(), "https://generativelanguage.googleapis.com");
        String url = base + "/v1beta/models/" + model + ":generateContent";
        Map<String, Object> body = Map.of(
                "contents", List.of(Map.of("parts", List.of(Map.of("text", buildPrompt(jobType, payload, errorTrace))))),
                "generationConfig", Map.of(
                        "responseMimeType", "application/json",
                        "temperature", 0.1));
        JsonNode root = postJson(url, body, "x-goog-api-key", properties.apiKey());
        String jsonText = root.path("candidates").get(0).path("content").path("parts").get(0).path("text").asText();
        return parseTriageJson(jsonText);
    }

    private TriageResult triageOpenAi(String jobType, String payload, String errorTrace) throws Exception {
        String model = nonBlankOr(properties.chatModel(), "gpt-4o-mini");
        String base = nonBlankOr(properties.baseUrl(), "https://api.openai.com");
        String url = base + "/v1/chat/completions";
        Map<String, Object> body = Map.of(
                "model", model,
                "temperature", 0.1,
                "response_format", Map.of("type", "json_object"),
                "messages", List.of(
                        Map.of("role", "system", "content", "You triage failed distributed background jobs. Return strict JSON only."),
                        Map.of("role", "user", "content", buildPrompt(jobType, payload, errorTrace))));
        JsonNode root = postJson(url, body, "Authorization", "Bearer " + properties.apiKey());
        String jsonText = root.path("choices").get(0).path("message").path("content").asText();
        return parseTriageJson(jsonText);
    }

    private JsonNode postJson(String url, Object body, String headerName, String headerValue) throws Exception {
        String raw = objectMapper.writeValueAsString(body);
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(raw));
        if (headerName != null && headerValue != null) {
            builder.header(headerName, headerValue);
        }
        HttpResponse<String> response = getHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("AI HTTP " + response.statusCode() + ": " + truncate(response.body(), 200));
        }
        return objectMapper.readTree(response.body());
    }

    private TriageResult parseTriageJson(String jsonText) throws Exception {
        JsonNode node = objectMapper.readTree(jsonText);
        TriageCategory category = parseCategory(node.path("category").asText("UNKNOWN"));
        boolean safe = node.path("safe_to_replay").asBoolean(false);
        String summary = truncate(node.path("summary").asText("Failure analyzed by AI triage."), 300);
        String suggestedFix = truncate(node.path("suggested_fix").asText("Inspect attempt logs and upstream health."), 300);
        return new TriageResult(category, safe, summary, suggestedFix);
    }

    private static TriageCategory parseCategory(String raw) {
        try {
            return TriageCategory.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return TriageCategory.UNKNOWN;
        }
    }

    private static String buildPrompt(String jobType, String payload, String errorTrace) {
        return """
                Analyze this dead-letter background job failure and return a JSON object with exact keys:
                - "category": one of ["TRANSIENT_UPSTREAM", "RATE_LIMITED", "BAD_PAYLOAD", "CODE_BUG", "UNKNOWN"]
                - "safe_to_replay": boolean (true only if transient/rate-limited and safe to retry)
                - "summary": concise 1-sentence root cause
                - "suggested_fix": concise 1-sentence remediation step

                Job Type: %s
                Payload: %s
                Error Trace: %s
                """.formatted(
                truncate(jobType, 80),
                truncate(payload, 400),
                truncate(errorTrace, 1000));
    }

    /**
     * Deterministic L2-normalized hashed n-gram projection into 768 dimensions.
     * Preserves cosine similarity for identical and near-identical error messages when offline.
     */
    static float[] deterministicEmbedding(String text) {
        float[] vec = new float[EMBEDDING_DIM];
        String normalized = (text == null ? "" : text).toLowerCase(Locale.ROOT)
                .replaceAll("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", "<uuid>")
                .replaceAll("\\d+", "<num>");
        String[] tokens = normalized.split("\\W+");
        for (int i = 0; i < tokens.length; i++) {
            String tok = tokens[i];
            if (tok.isEmpty()) {
                continue;
            }
            addFeature(vec, tok, 1.0f);
            if (i + 1 < tokens.length && !tokens[i + 1].isEmpty()) {
                addFeature(vec, tok + "_" + tokens[i + 1], 0.7f);
            }
        }
        normalize(vec);
        return vec;
    }

    static TriageResult heuristicTriage(String jobType, String errorTrace) {
        String lower = (errorTrace == null ? "" : errorTrace).toLowerCase(Locale.ROOT);
        if (lower.contains("429") || lower.contains("rate limit") || lower.contains("too many requests")) {
            return new TriageResult(
                    TriageCategory.RATE_LIMITED,
                    true,
                    "Upstream API rejected requests with rate limiting on job type '" + jobType + "'.",
                    "Wait for rate-limit window reset or lower worker concurrency before replaying cluster.");
        }
        if (lower.contains("timeout") || lower.contains("503") || lower.contains("502")
                || lower.contains("connection refused") || lower.contains("transient")
                || lower.contains("heartbeat expired") || lower.contains("simulated failure")) {
            return new TriageResult(
                    TriageCategory.TRANSIENT_UPSTREAM,
                    true,
                    "Transient dependency or worker failure exhausted retries for '" + jobType + "'.",
                    "Verify downstream service health and replay affected DLQ jobs.");
        }
        if (lower.contains("illegalargument") || lower.contains("json") || lower.contains("parse")
                || lower.contains("validation") || lower.contains("bad request") || lower.contains("400")) {
            return new TriageResult(
                    TriageCategory.BAD_PAYLOAD,
                    false,
                    "Malformed or invalid job payload rejected during '" + jobType + "' execution.",
                    "Fix the producer payload schema before re-submitting; replaying as-is will fail again.");
        }
        if (lower.contains("nullpointer") || lower.contains("classcast") || lower.contains("indexoutofbounds")
                || lower.contains("no jobhandler")) {
            return new TriageResult(
                    TriageCategory.CODE_BUG,
                    false,
                    "Application-level exception in handler for '" + jobType + "'.",
                    "Patch the handler bug and deploy a fix before replaying this cluster.");
        }
        return new TriageResult(
                TriageCategory.UNKNOWN,
                false,
                "Job '" + jobType + "' exhausted max attempts with an unclassified error.",
                "Inspect attempt trace details before deciding whether to replay.");
    }

    private static void addFeature(float[] vec, String feature, float weight) {
        byte[] bytes = feature.getBytes(StandardCharsets.UTF_8);
        int h = 0x811c9dc5;
        for (byte b : bytes) {
            h ^= (b & 0xff);
            h *= 0x01000193;
        }
        int idx = Math.floorMod(h, EMBEDDING_DIM);
        float sign = ((h >>> 31) == 0) ? 1.0f : -1.0f;
        vec[idx] += sign * weight;
    }

    private static float[] parseAndNormalizeVector(JsonNode values) {
        float[] vec = new float[EMBEDDING_DIM];
        int len = Math.min(EMBEDDING_DIM, values.size());
        for (int i = 0; i < len; i++) {
            vec[i] = (float) values.get(i).asDouble();
        }
        normalize(vec);
        return vec;
    }

    private static void normalize(float[] vec) {
        double sumSq = 0.0;
        for (float v : vec) {
            sumSq += (double) v * v;
        }
        if (sumSq == 0.0) {
            vec[0] = 1.0f;
            return;
        }
        float norm = (float) Math.sqrt(sumSq);
        for (int i = 0; i < vec.length; i++) {
            vec[i] /= norm;
        }
    }

    private static String nonBlankOr(String val, String fallback) {
        return (val == null || val.isBlank()) ? fallback : val.trim();
    }

    private static String truncate(String val, int maxLen) {
        if (val == null) {
            return "";
        }
        return val.length() <= maxLen ? val : val.substring(0, maxLen) + "...";
    }
}
