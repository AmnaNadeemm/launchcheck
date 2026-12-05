package com.launchcheck.discovery;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.launchcheck.model.CodeInsight;
import com.launchcheck.model.DiscoveredEndpoint;
import com.launchcheck.model.DiscoveryReport;
import com.launchcheck.model.EndpointTarget;
import com.launchcheck.model.SkippedEndpoint;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class EndpointDiscoveryAgent {

    private static final List<String> OPENAPI_PATHS = List.of("/v3/api-docs", "/openapi.json", "/swagger.json");
    private static final Pattern HREF_PATTERN = Pattern.compile("href\\s*=\\s*[\"'](/[^\"'#?\\s>]+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern ACTUATOR_PATH_PATTERN = Pattern.compile("\\[([^\\]]+)\\]");

    private final ObjectMapper objectMapper;
    private final LocalSourceScanner sourceScanner;
    private final HttpClient httpClient;
    private final Function<String, Optional<String>> httpFetcher;

    @org.springframework.beans.factory.annotation.Autowired
    public EndpointDiscoveryAgent(ObjectMapper objectMapper, LocalSourceScanner sourceScanner) {
        this.objectMapper = objectMapper;
        this.sourceScanner = sourceScanner;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .build();
        this.httpFetcher = this::fetchViaHttpClient;
    }

    EndpointDiscoveryAgent(
            ObjectMapper objectMapper,
            LocalSourceScanner sourceScanner,
            Function<String, Optional<String>> httpFetcher
    ) {
        this.objectMapper = objectMapper;
        this.sourceScanner = sourceScanner;
        this.httpClient = null;
        this.httpFetcher = httpFetcher;
    }

    public DiscoveryReport discover(String baseUrl, String sourcePath, List<EndpointTarget> manualOverrides) {
        if (manualOverrides != null && !manualOverrides.isEmpty()) {
            List<DiscoveredEndpoint> manual = manualOverrides.stream()
                    .map(t -> new DiscoveredEndpoint(t, "MANUAL_OVERRIDE", "User-provided endpoint override"))
                    .toList();
            return new DiscoveryReport(
                    "MANUAL",
                    manual,
                    List.of(),
                    List.of(),
                    List.of("Manual endpoint list provided; automated endpoint discovery was bypassed.")
            );
        }

        String normalizedBase = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;

        // 1. Live OpenAPI / Swagger spec
        Optional<DiscoveryReport> openApi = tryOpenApiDiscovery(normalizedBase);
        if (openApi.isPresent()) {
            return enrichWithSourceInsights(openApi.get(), baseUrl, sourcePath);
        }

        // 2. Live Spring Boot Actuator mappings
        Optional<DiscoveryReport> actuator = tryActuatorDiscovery(normalizedBase);
        if (actuator.isPresent()) {
            return enrichWithSourceInsights(actuator.get(), baseUrl, sourcePath);
        }

        // 3. Local source inspection (explicit sourcePath or auto-detected sibling Spring project)
        Optional<LocalSourceScanner.SourceScanResult> sourceScan = sourceScanner.scan(normalizedBase, sourcePath);
        if (sourceScan.isPresent() && !sourceScan.get().endpoints().isEmpty()) {
            LocalSourceScanner.SourceScanResult scan = sourceScan.get();
            List<String> limitations = buildBaseLimitations(scan.skipped(), true);
            limitations.add("Target did not expose /v3/api-docs or /actuator/mappings; routes were resolved from local source at " + scan.projectRoot());
            return new DiscoveryReport(
                    "LOCAL_SOURCE_SCAN",
                    scan.endpoints(),
                    scan.skipped(),
                    scan.codeInsights(),
                    limitations
            );
        }

        // 4. Live HTTP root / health link fallback
        Optional<DiscoveryReport> rootProbe = tryRootLinkProbe(normalizedBase);
        if (rootProbe.isPresent()) {
            return rootProbe.get();
        }

        throw new IllegalArgumentException(
                "Could not auto-detect any endpoints from " + baseUrl + ". " +
                        "Expose OpenAPI (/v3/api-docs), Spring Actuator (/actuator/mappings), " +
                        "or provide the local Source Directory path."
        );
    }

    private Optional<DiscoveryReport> tryOpenApiDiscovery(String baseUrl) {
        for (String specPath : OPENAPI_PATHS) {
            Optional<String> bodyOpt = fetchJsonOrText(baseUrl + specPath);
            if (bodyOpt.isEmpty()) {
                continue;
            }
            try {
                JsonNode root = objectMapper.readTree(bodyOpt.get());
                JsonNode paths = root.path("paths");
                if (!paths.isObject() || paths.isEmpty()) {
                    continue;
                }

                List<DiscoveredEndpoint> detected = new ArrayList<>();
                List<SkippedEndpoint> skipped = new ArrayList<>();
                Iterator<Map.Entry<String, JsonNode>> pathIt = paths.fields();
                while (pathIt.hasNext()) {
                    Map.Entry<String, JsonNode> pathEntry = pathIt.next();
                    String rawPath = pathEntry.getKey();
                    Iterator<Map.Entry<String, JsonNode>> methodIt = pathEntry.getValue().fields();
                    while (methodIt.hasNext()) {
                        Map.Entry<String, JsonNode> methodEntry = methodIt.next();
                        String method = methodEntry.getKey().toUpperCase();
                        if (!List.of("GET", "POST", "PUT", "PATCH", "DELETE").contains(method)) {
                            continue;
                        }
                        if ("DELETE".equals(method) || rawPath.startsWith("/actuator") || "/error".equals(rawPath)) {
                            skipped.add(new SkippedEndpoint(method, rawPath, "Skipped system or destructive route"));
                            continue;
                        }
                        JsonNode op = methodEntry.getValue();
                        String resolvedPath = resolveOpenApiPath(rawPath, op.path("parameters"));
                        String reqBody = resolveOpenApiBody(method, op.path("requestBody"), root);
                        int weight = inferWeight(method, resolvedPath);
                        detected.add(new DiscoveredEndpoint(
                                new EndpointTarget(method, resolvedPath, reqBody, weight),
                                "OPENAPI (" + specPath + ")",
                                "Detected from OpenAPI spec; weight=" + weight
                        ));
                    }
                }

                if (!detected.isEmpty()) {
                    List<String> limitations = buildBaseLimitations(skipped, false);
                    return Optional.of(new DiscoveryReport("OPENAPI", detected, skipped, List.of(), limitations));
                }
            } catch (Exception ignored) {
            }
        }
        return Optional.empty();
    }

    private Optional<DiscoveryReport> tryActuatorDiscovery(String baseUrl) {
        Optional<String> bodyOpt = fetchJsonOrText(baseUrl + "/actuator/mappings");
        if (bodyOpt.isEmpty()) {
            return Optional.empty();
        }
        try {
            JsonNode root = objectMapper.readTree(bodyOpt.get());
            JsonNode contexts = root.path("contexts");
            if (!contexts.isObject()) {
                return Optional.empty();
            }

            List<DiscoveredEndpoint> detected = new ArrayList<>();
            List<SkippedEndpoint> skipped = new ArrayList<>();

            Iterator<Map.Entry<String, JsonNode>> ctxIt = contexts.fields();
            while (ctxIt.hasNext()) {
                JsonNode servlets = ctxIt.next().getValue()
                        .path("mappings").path("dispatcherServlets").path("dispatcherServlet");
                if (!servlets.isArray()) {
                    continue;
                }
                for (JsonNode mapping : servlets) {
                    JsonNode conditions = mapping.path("details").path("requestMappingConditions");
                    if (conditions.isMissingNode()) {
                        continue;
                    }
                    JsonNode patterns = conditions.path("patterns");
                    JsonNode methods = conditions.path("methods");
                    if (!patterns.isArray() || patterns.isEmpty()) {
                        continue;
                    }
                    String rawPath = patterns.get(0).asText("");
                    if (rawPath.isBlank() || rawPath.startsWith("/actuator") || rawPath.startsWith("/error")) {
                        skipped.add(new SkippedEndpoint("*", rawPath, "Skipped framework or actuator endpoint"));
                        continue;
                    }

                    String method = methods.isArray() && !methods.isEmpty()
                            ? methods.get(0).asText("GET").toUpperCase()
                            : "GET";
                    if ("DELETE".equals(method)) {
                        skipped.add(new SkippedEndpoint(method, rawPath, "Skipped destructive DELETE endpoint"));
                        continue;
                    }

                    String normalized = rawPath.replaceAll("\\{[^}]+}", "1");
                    String query = extractActuatorQuery(conditions.path("params"));
                    String fullPath = normalized + query;
                    String reqBody = ("POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method)) ? "{}" : "";
                    int weight = inferWeight(method, fullPath);

                    detected.add(new DiscoveredEndpoint(
                            new EndpointTarget(method, fullPath, reqBody, weight),
                            "ACTUATOR (/actuator/mappings)",
                            "Detected from Spring Actuator dispatcher mappings; weight=" + weight
                    ));
                }
            }

            if (!detected.isEmpty()) {
                List<String> limitations = buildBaseLimitations(skipped, false);
                limitations.add("Actuator /mappings does not expose JSON request schemas; POST/PUT routes use empty JSON '{}' unless source is also scanned.");
                return Optional.of(new DiscoveryReport("ACTUATOR_MAPPINGS", detected, skipped, List.of(), limitations));
            }
        } catch (Exception ignored) {
        }
        return Optional.empty();
    }

    private Optional<DiscoveryReport> tryRootLinkProbe(String baseUrl) {
        List<DiscoveredEndpoint> detected = new ArrayList<>();
        Optional<String> rootBody = fetchJsonOrText(baseUrl + "/");
        if (rootBody.isPresent()) {
            Matcher m = HREF_PATTERN.matcher(rootBody.get());
            Map<String, Boolean> seen = new LinkedHashMap<>();
            while (m.find()) {
                String path = m.group(1);
                if (!path.startsWith("/css") && !path.startsWith("/js") && !seen.containsKey(path)) {
                    seen.put(path, true);
                    int weight = inferWeight("GET", path);
                    detected.add(new DiscoveredEndpoint(
                            new EndpointTarget("GET", path, "", weight),
                            "HTTP_ROOT_PROBE",
                            "Extracted navigable link from root response"
                    ));
                }
            }
        }

        if (detected.isEmpty()) {
            Optional<String> health = fetchJsonOrText(baseUrl + "/actuator/health");
            if (health.isPresent()) {
                detected.add(new DiscoveredEndpoint(
                        new EndpointTarget("GET", "/actuator/health", "", 1),
                        "HTTP_HEALTH_PROBE",
                        "Fallback health endpoint probe"
                ));
            }
        }

        if (detected.isEmpty()) {
            return Optional.empty();
        }
        List<String> limitations = buildBaseLimitations(List.of(), false);
        limitations.add("Only root links were discoverable over HTTP; unlinked API routes and POST flows could not be detected without OpenAPI, Actuator, or source path.");
        return Optional.of(new DiscoveryReport("HTTP_PROBE", detected, List.of(), List.of(), limitations));
    }

    private DiscoveryReport enrichWithSourceInsights(DiscoveryReport report, String baseUrl, String sourcePath) {
        Optional<LocalSourceScanner.SourceScanResult> scan = sourceScanner.scan(baseUrl, sourcePath);
        if (scan.isEmpty() || scan.get().codeInsights().isEmpty()) {
            return report;
        }
        return new DiscoveryReport(
                report.strategy(),
                report.detected(),
                report.skipped(),
                scan.get().codeInsights(),
                report.limitations()
        );
    }

    private Optional<String> fetchJsonOrText(String url) {
        return httpFetcher.apply(url);
    }

    private Optional<String> fetchViaHttpClient(String url) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300 && resp.body() != null && !resp.body().isBlank()) {
                return Optional.of(resp.body());
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
        }
        return Optional.empty();
    }

    private String resolveOpenApiPath(String rawPath, JsonNode parameters) {
        String path = rawPath.replaceAll("\\{[^}]+}", "1");
        List<String> queryPairs = new ArrayList<>();
        if (parameters.isArray()) {
            for (JsonNode p : parameters) {
                if ("query".equalsIgnoreCase(p.path("in").asText())) {
                    String name = p.path("name").asText("");
                    String type = p.path("schema").path("type").asText("string");
                    String sample = ("integer".equals(type) || "number".equals(type)) ? "1" : "sample";
                    if (!name.isBlank()) {
                        queryPairs.add(name + "=" + sample);
                    }
                }
            }
        }
        return queryPairs.isEmpty() ? path : path + "?" + String.join("&", queryPairs);
    }

    private String resolveOpenApiBody(String method, JsonNode requestBody, JsonNode root) {
        if (!"POST".equals(method) && !"PUT".equals(method) && !"PATCH".equals(method)) {
            return "";
        }
        JsonNode schema = requestBody.path("content").path("application/json").path("schema");
        if (schema.isMissingNode()) {
            return "{}";
        }
        if (schema.has("$ref")) {
            String ref = schema.get("$ref").asText("");
            String schemaName = ref.substring(ref.lastIndexOf('/') + 1);
            schema = root.path("components").path("schemas").path(schemaName);
        }
        JsonNode props = schema.path("properties");
        if (!props.isObject() || props.isEmpty()) {
            return "{}";
        }
        Map<String, Object> sample = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> it = props.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            String type = e.getValue().path("type").asText("string");
            sample.put(e.getKey(), switch (type) {
                case "integer" -> 1;
                case "number" -> 10.0;
                case "boolean" -> true;
                default -> "sample";
            });
        }
        try {
            return objectMapper.writeValueAsString(sample);
        } catch (Exception e) {
            return "{}";
        }
    }

    private String extractActuatorQuery(JsonNode paramsNode) {
        if (!paramsNode.isArray() || paramsNode.isEmpty()) {
            return "";
        }
        List<String> pairs = new ArrayList<>();
        for (JsonNode p : paramsNode) {
            String expr = p.path("name").asText(p.asText(""));
            if (!expr.isBlank() && !expr.startsWith("!")) {
                Matcher m = ACTUATOR_PATH_PATTERN.matcher(expr);
                String name = m.find() ? m.group(1) : expr;
                pairs.add(name + "=1");
            }
        }
        return pairs.isEmpty() ? "" : "?" + String.join("&", pairs);
    }

    private List<String> buildBaseLimitations(List<SkippedEndpoint> skipped, boolean usedSourceScan) {
        List<String> limitations = new ArrayList<>();
        limitations.add("Synthesized query params and JSON payloads use placeholder values; real auth tokens, validation rules, or unique-key constraints may differ.");
        limitations.add("Traffic runs in tight loops without human think-time, and TargetGuard caps testing to localhost/127.0.0.1 and <= 500 concurrent users.");
        if (!skipped.isEmpty()) {
            limitations.add(skipped.size() + " endpoint(s) were skipped for safety (e.g. DELETE or system routes) and are untested.");
        }
        if (usedSourceScan) {
            limitations.add("Source scan inspects Spring annotations statically; runtime servlet filters, security chains, or dynamic routes may not be captured.");
        }
        return limitations;
    }

    public static int inferWeight(String method, String path) {
        String lower = path == null ? "" : path.toLowerCase();
        if (lower.contains("checkout") || lower.contains("pay") || lower.contains("purchase")) {
            return 5;
        }
        if (lower.contains("order") || lower.contains("auth") || lower.contains("login")) {
            return "POST".equalsIgnoreCase(method) ? 3 : 2;
        }
        if ("POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method) || "PATCH".equalsIgnoreCase(method)) {
            return 3;
        }
        if (lower.contains("product") || lower.contains("search") || lower.contains("catalog")) {
            return 2;
        }
        return 1;
    }
}
