package com.launchcheck.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
        String apiKey = System.getenv("GEMINI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            log.info("GEMINI_API_KEY is not set; using FallbackExplainer.");
            return fallbackExplainer.explain(verdict, profile);
        }

        try {
            String verdictJson = objectMapper.writeValueAsString(verdict);
            String prompt = buildPrompt(verdictJson);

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
                return fallbackExplainer.explain(verdict, profile);
            }

            return parseGeminiResponse(response.body(), verdict, profile);
        } catch (Exception ex) {
            log.warn("Gemini API call failed ({}); using FallbackExplainer.", ex.getMessage());
            return fallbackExplainer.explain(verdict, profile);
        }
    }

    private Explanation parseGeminiResponse(String rawBody, Verdict verdict, LoadProfile profile) throws Exception {
        JsonNode root = objectMapper.readTree(rawBody);
        JsonNode textNode = root.path("candidates").path(0).path("content").path("parts").path(0).path("text");
        if (textNode.isMissingNode() || textNode.asText().isBlank()) {
            return fallbackExplainer.explain(verdict, profile);
        }

        String jsonPayload = stripCodeFences(textNode.asText().trim());
        JsonNode parsed = objectMapper.readTree(jsonPayload);
        String summary = parsed.path("summary").asText("").trim();
        List<String> fixPrompts = new ArrayList<>();
        JsonNode promptsNode = parsed.path("fixPrompts");
        if (promptsNode.isArray()) {
            for (JsonNode item : promptsNode) {
                String p = item.asText("").trim();
                if (!p.isBlank()) {
                    fixPrompts.add(p);
                }
            }
        }

        if (summary.isBlank()) {
            return fallbackExplainer.explain(verdict, profile);
        }
        return new Explanation(summary, fixPrompts, "gemini");
    }

    private String buildPrompt(String verdictJson) {
        return "You are analyzing a pre-launch load test report. " +
                "Use ONLY the Verdict JSON provided below. Do NOT invent endpoints, metrics, or root causes not supported by the JSON. " +
                "Explicitly label every claim in your summary as [OBSERVED] (for metrics/status/breakingPoint in the JSON) " +
                "or [SUSPECTED] (for inferred causes). " +
                "Return strict JSON with exact keys: {\"summary\": string, \"fixPrompts\": string[]}.\n\n" +
                "Verdict JSON:\n" + verdictJson;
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
