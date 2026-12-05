package com.launchcheck.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.launchcheck.model.DiscoveryReport;
import com.launchcheck.model.Explanation;
import com.launchcheck.model.LoadProfile;
import com.launchcheck.model.Verdict;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Primary
@Component
public class GeminiExplainer implements AiExplainer {

    private static final Logger log = LoggerFactory.getLogger(GeminiExplainer.class);
    private static final String GEMINI_ENDPOINT =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent";

    private final FallbackExplainer fallbackExplainer;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public GeminiExplainer(FallbackExplainer fallbackExplainer, ObjectMapper objectMapper) {
        this.fallbackExplainer = fallbackExplainer;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    @Override
    public Explanation explain(Verdict verdict, LoadProfile profile) {
        return explain(verdict, profile, null);
    }

    @Override
    public Explanation explain(Verdict verdict, LoadProfile profile, DiscoveryReport discovery) {
        String apiKey = System.getenv("GEMINI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            log.info("GEMINI_API_KEY is not set; using FallbackExplainer.");
            return fallbackExplainer.explain(verdict, profile, discovery);
        }

        try {
            String verdictJson = objectMapper.writeValueAsString(verdict);
            String discoveryJson = discovery == null ? "{}" : objectMapper.writeValueAsString(discovery);
            String prompt = buildPrompt(verdictJson, discoveryJson);

            Map<String, Object> requestBody = Map.of(
                    "contents", List.of(
                            Map.of("parts", List.of(Map.of("text", prompt)))
                    ),
                    "generationConfig", Map.of(
                            "responseMimeType", "application/json",
                            "temperature", 0.2
                    )
            );

            HttpRequest request = HttpRequest.newBuilder(URI.create(GEMINI_ENDPOINT + "?key=" + apiKey.trim()))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(requestBody)))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("Gemini API returned status {}; falling back.", response.statusCode());
                return fallbackExplainer.explain(verdict, profile, discovery);
            }

            return parseGeminiResponse(response.body(), verdict, profile, discovery);
        } catch (Exception ex) {
            log.warn("Gemini API call failed ({}); using FallbackExplainer.", ex.getMessage());
            return fallbackExplainer.explain(verdict, profile, discovery);
        }
    }

    private Explanation parseGeminiResponse(
            String rawBody, Verdict verdict, LoadProfile profile, DiscoveryReport discovery
    ) throws Exception {
        JsonNode root = objectMapper.readTree(rawBody);
        JsonNode textNode = root.path("candidates").path(0).path("content").path("parts").path(0).path("text");
        if (textNode.isMissingNode() || textNode.asText().isBlank()) {
            return fallbackExplainer.explain(verdict, profile, discovery);
        }

        String jsonPayload = stripCodeFences(textNode.asText().trim());
        JsonNode parsed = objectMapper.readTree(jsonPayload);
        String summary = parsed.path("summary").asText("").trim();
        List<String> fixPrompts = readStringList(parsed.path("fixPrompts"));
        List<String> proposedChanges = readStringList(parsed.path("proposedChanges"));
        List<String> limitations = readStringList(parsed.path("limitations"));

        if (summary.isBlank()) {
            return fallbackExplainer.explain(verdict, profile, discovery);
        }

        Explanation fallback = fallbackExplainer.explain(verdict, profile, discovery);
        return new Explanation(
                summary,
                fixPrompts.isEmpty() ? fallback.fixPrompts() : fixPrompts,
                proposedChanges.isEmpty() ? fallback.proposedChanges() : proposedChanges,
                limitations.isEmpty() ? fallback.limitations() : limitations,
                "gemini"
        );
    }

    private List<String> readStringList(JsonNode arrayNode) {
        List<String> items = new ArrayList<>();
        if (arrayNode.isArray()) {
            for (JsonNode item : arrayNode) {
                String val = item.asText("").trim();
                if (!val.isBlank()) {
                    items.add(val);
                }
            }
        }
        return items;
    }

    private String buildPrompt(String verdictJson, String discoveryJson) {
        return "You are analyzing a pre-launch load test report. " +
                "Use ONLY the Verdict JSON and Discovery JSON provided below. " +
                "Do NOT invent endpoints, metrics, or root causes not supported by the JSON. " +
                "Explicitly label every claim in your summary as [OBSERVED] (for metrics, status, breakingPoint, or discovered codeInsights) " +
                "or [SUSPECTED] (for inferred runtime causes). " +
                "Return strict JSON with exact keys: " +
                "{\"summary\": string, \"fixPrompts\": string[], \"proposedChanges\": string[], \"limitations\": string[]}.\n\n" +
                "Verdict JSON:\n" + verdictJson + "\n\nDiscovery JSON:\n" + discoveryJson;
    }

    private static String stripCodeFences(String text) {
        if (text.startsWith("```")) {
            int firstNewline = text.indexOf('\n');
            int lastFence = text.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                return text.substring(firstNewline + 1, lastFence).trim();
            }
        }
        return text;
    }
}
