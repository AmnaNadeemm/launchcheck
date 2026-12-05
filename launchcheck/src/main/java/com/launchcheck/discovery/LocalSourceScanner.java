package com.launchcheck.discovery;

import com.launchcheck.model.CodeInsight;
import com.launchcheck.model.DiscoveredEndpoint;
import com.launchcheck.model.EndpointTarget;
import com.launchcheck.model.SkippedEndpoint;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

@Component
public class LocalSourceScanner {

    private static final Pattern CONTROLLER_PATTERN = Pattern.compile("@(?:Rest)?Controller\\b");
    private static final Pattern CLASS_REQUEST_MAPPING = Pattern.compile(
            "@RequestMapping\\s*\\((?:[^)]*?(?:value|path)\\s*=\\s*)?\"([^\"]*)\"[^)]*\\)"
    );
    private static final Pattern MAPPING_ANNOTATION_PATTERN = Pattern.compile(
            "@(GetMapping|PostMapping|PutMapping|DeleteMapping|PatchMapping|RequestMapping)\\b"
    );
    private static final Pattern PUBLIC_METHOD_START_PATTERN = Pattern.compile(
            "\\bpublic\\s+[^{;]+?\\s+(\\w+)\\s*\\("
    );
    private static final Pattern PATH_VALUE_PATTERN = Pattern.compile("(?:(?:value|path)\\s*=\\s*)?\"([^\"]*)\"");
    private static final Pattern REQUEST_METHOD_PATTERN = Pattern.compile("RequestMethod\\.(GET|POST|PUT|DELETE|PATCH)");
    private static final Pattern REQUEST_PARAM_PATTERN = Pattern.compile("@RequestParam(?:\\([^)]*\\))?\\s+(\\w+)\\s+(\\w+)");
    private static final Pattern REQUEST_BODY_PATTERN = Pattern.compile("@RequestBody(?:\\([^)]*\\))?\\s+(\\w+)\\s+\\w+");
    private static final Pattern RECORD_PATTERN = Pattern.compile("\\brecord\\s+(\\w+)\\s*\\(([^)]*)\\)");
    private static final Pattern POOL_SIZE_PATTERN = Pattern.compile("spring\\.datasource\\.hikari\\.maximum-pool-size\\s*=\\s*(\\d+)");
    private static final Pattern SERVER_PORT_PATTERN = Pattern.compile("server\\.port\\s*=\\s*(\\d+)");
    private static final Pattern REPO_FIND_BY_PATTERN = Pattern.compile("findBy([A-Z]\\w+)\\s*\\(");

    public record SourceScanResult(
            Path projectRoot,
            List<DiscoveredEndpoint> endpoints,
            List<SkippedEndpoint> skipped,
            List<CodeInsight> codeInsights
    ) {
    }

    public Optional<SourceScanResult> scan(String baseUrl, String explicitSourcePath) {
        Optional<Path> projectRootOpt = resolveProjectRoot(baseUrl, explicitSourcePath);
        if (projectRootOpt.isEmpty()) {
            return Optional.empty();
        }
        Path root = projectRootOpt.get();
        List<Path> javaFiles = findFiles(root, ".java");
        List<Path> propFiles = findFiles(root, ".properties");

        Map<String, String> recordPayloads = collectRecordPayloads(javaFiles);
        List<DiscoveredEndpoint> detected = new ArrayList<>();
        List<SkippedEndpoint> skipped = new ArrayList<>();
        List<CodeInsight> insights = new ArrayList<>();

        for (Path file : javaFiles) {
            String content = readString(file);
            if (content == null) {
                continue;
            }
            if (CONTROLLER_PATTERN.matcher(content).find()) {
                extractControllerEndpoints(file, content, recordPayloads, detected, skipped);
                inspectControllerInsights(root, file, content, insights);
            }
            inspectRepositoryAndEntityInsights(root, file, content, javaFiles, insights);
        }

        for (Path propFile : propFiles) {
            inspectPropertiesInsights(root, propFile, insights);
        }

        return Optional.of(new SourceScanResult(root, detected, skipped, deduplicateInsights(insights)));
    }

    private Optional<Path> resolveProjectRoot(String baseUrl, String explicitSourcePath) {
        if (explicitSourcePath != null && !explicitSourcePath.isBlank()) {
            Path candidate = Path.of(explicitSourcePath.trim()).toAbsolutePath().normalize();
            if (Files.isDirectory(candidate)) {
                return Optional.of(candidate);
            }
            return Optional.empty();
        }

        int targetPort = extractPort(baseUrl);
        Path cwd = Path.of("").toAbsolutePath().normalize();
        List<Path> searchBases = new ArrayList<>();
        searchBases.add(cwd);
        if (cwd.getParent() != null) {
            searchBases.add(cwd.getParent());
        }

        List<Path> candidates = new ArrayList<>();
        for (Path base : searchBases) {
            try (Stream<Path> children = Files.list(base)) {
                children.filter(Files::isDirectory)
                        .filter(dir -> Files.exists(dir.resolve("src/main/java")))
                        .filter(dir -> !Files.exists(dir.resolve("src/main/java/com/launchcheck")))
                        .forEach(candidates::add);
            } catch (IOException ignored) {
            }
        }

        for (Path candidate : candidates) {
            if (matchesPort(candidate, targetPort)) {
                return Optional.of(candidate);
            }
        }
        return candidates.stream().findFirst();
    }

    private boolean matchesPort(Path projectDir, int targetPort) {
        if (targetPort <= 0) {
            return false;
        }
        Path props = projectDir.resolve("src/main/resources/application.properties");
        String content = readString(props);
        if (content == null) {
            return targetPort == 8080;
        }
        Matcher m = SERVER_PORT_PATTERN.matcher(content);
        if (m.find()) {
            return Integer.parseInt(m.group(1)) == targetPort;
        }
        return targetPort == 8080;
    }

    private void extractControllerEndpoints(
            Path file,
            String content,
            Map<String, String> recordPayloads,
            List<DiscoveredEndpoint> detected,
            List<SkippedEndpoint> skipped
    ) {
        String classPrefix = "";
        int classIdx = content.indexOf("class ");
        String header = classIdx > 0 ? content.substring(0, classIdx) : content;
        Matcher classMapping = CLASS_REQUEST_MAPPING.matcher(header);
        if (classMapping.find()) {
            classPrefix = normalizeSegment(classMapping.group(1));
        }

        String bodySection = classIdx > 0 ? content.substring(classIdx) : content;
        Matcher annMatcher = MAPPING_ANNOTATION_PATTERN.matcher(bodySection);
        while (annMatcher.find()) {
            String annotation = annMatcher.group(1);
            int pos = annMatcher.end();
            while (pos < bodySection.length() && Character.isWhitespace(bodySection.charAt(pos))) {
                pos++;
            }
            String annotationArgs = "";
            if (pos < bodySection.length() && bodySection.charAt(pos) == '(') {
                int closeIdx = findMatchingParen(bodySection, pos);
                if (closeIdx > pos) {
                    annotationArgs = bodySection.substring(pos + 1, closeIdx);
                    pos = closeIdx + 1;
                }
            }

            String window = bodySection.substring(pos, Math.min(bodySection.length(), pos + 500));
            Matcher methodMatcher = PUBLIC_METHOD_START_PATTERN.matcher(window);
            if (!methodMatcher.find()) {
                continue;
            }
            int openParenIdx = pos + methodMatcher.end() - 1;
            int closeParenIdx = findMatchingParen(bodySection, openParenIdx);
            if (closeParenIdx <= openParenIdx) {
                continue;
            }
            String params = bodySection.substring(openParenIdx + 1, closeParenIdx);

            String httpMethod = resolveHttpMethod(annotation, annotationArgs);
            String methodPath = extractPathFromArgs(annotationArgs);
            String fullPath = combinePaths(classPrefix, methodPath);
            fullPath = fullPath.replaceAll("\\{[^}]+}", "1");

            if ("DELETE".equals(httpMethod)) {
                skipped.add(new SkippedEndpoint(httpMethod, fullPath,
                        "Skipped destructive DELETE route during automated safety scan"));
                continue;
            }

            String queryString = buildQueryString(params);
            String targetPath = fullPath + queryString;
            String reqBody = buildRequestBody(httpMethod, params, recordPayloads);
            int weight = EndpointDiscoveryAgent.inferWeight(httpMethod, targetPath);

            detected.add(new DiscoveredEndpoint(
                    new EndpointTarget(httpMethod, targetPath, reqBody, weight),
                    "LOCAL_SOURCE (" + file.getFileName() + ")",
                    "Discovered from @" + annotation + " in " + file.getFileName()
                            + "; weight=" + weight
            ));
        }
    }

    private void inspectControllerInsights(Path root, Path file, String content, List<CodeInsight> insights) {
        String relPath = root.relativize(file).toString();
        if (content.contains(".findAll()") && !content.contains("Pageable")) {
            insights.add(new CodeInsight(
                    relPath,
                    "Unpaginated repository.findAll() call detected in controller",
                    "Accept Spring Data Pageable and return Page<T> (e.g. findAll(Pageable)) with a bounded page size."
            ));
        }
        if (content.contains("@Transactional") && content.contains("Thread.sleep")) {
            insights.add(new CodeInsight(
                    relPath,
                    "Blocking Thread.sleep() executed inside @Transactional method",
                    "Move sleeps, external API calls, and non-DB work outside @Transactional so database connections are not held idle."
            ));
        }
    }

    private void inspectRepositoryAndEntityInsights(
            Path root, Path file, String content, List<Path> allJavaFiles, List<CodeInsight> insights
    ) {
        if (!content.contains("JpaRepository")) {
            return;
        }
        Matcher m = REPO_FIND_BY_PATTERN.matcher(content);
        while (m.find()) {
            String fieldCap = m.group(1);
            String fieldLower = Character.toLowerCase(fieldCap.charAt(0)) + fieldCap.substring(1);
            for (Path candidate : allJavaFiles) {
                String entityContent = readString(candidate);
                if (entityContent != null && entityContent.contains("@Entity")
                        && entityContent.contains(fieldLower)
                        && !entityContent.contains("@Index")) {
                    insights.add(new CodeInsight(
                            root.relativize(candidate).toString(),
                            "Query method findBy" + fieldCap + "() targets entity field '" + fieldLower + "' without a JPA @Index",
                            "Add @Table(indexes = @Index(name = \"idx_" + fieldLower + "\", columnList = \"" + fieldLower + "\")) on the entity."
                    ));
                    break;
                }
            }
        }
    }

    private void inspectPropertiesInsights(Path root, Path propFile, List<CodeInsight> insights) {
        String content = readString(propFile);
        if (content == null) {
            return;
        }
        Matcher m = POOL_SIZE_PATTERN.matcher(content);
        if (m.find()) {
            int poolSize = Integer.parseInt(m.group(1));
            if (poolSize <= 5) {
                insights.add(new CodeInsight(
                        root.relativize(propFile).toString(),
                        "Small HikariCP connection pool configured (maximum-pool-size=" + poolSize + ")",
                        "Increase spring.datasource.hikari.maximum-pool-size based on DB capacity and shorten transaction hold times."
                ));
            }
        }
    }

    private Map<String, String> collectRecordPayloads(List<Path> javaFiles) {
        Map<String, String> payloads = new HashMap<>();
        for (Path file : javaFiles) {
            String content = readString(file);
            if (content == null) {
                continue;
            }
            Matcher m = RECORD_PATTERN.matcher(content);
            while (m.find()) {
                String recordName = m.group(1);
                String fieldsRaw = m.group(2).trim();
                payloads.put(recordName, synthesizeJsonFromFields(fieldsRaw));
            }
        }
        return payloads;
    }

    private String synthesizeJsonFromFields(String fieldsRaw) {
        if (fieldsRaw.isEmpty()) {
            return "{}";
        }
        Map<String, Object> map = new LinkedHashMap<>();
        for (String part : fieldsRaw.split(",")) {
            String[] tokens = part.trim().split("\\s+");
            if (tokens.length >= 2) {
                String type = tokens[tokens.length - 2];
                String name = tokens[tokens.length - 1];
                map.put(name, sampleValueForType(type));
            }
        }
        StringBuilder sb = new StringBuilder("{");
        int i = 0;
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            if (i++ > 0) sb.append(',');
            sb.append('"').append(entry.getKey()).append("\":");
            if (entry.getValue() instanceof String s) {
                sb.append('"').append(s).append('"');
            } else {
                sb.append(entry.getValue());
            }
        }
        return sb.append('}').toString();
    }

    private Object sampleValueForType(String type) {
        String lower = type.toLowerCase();
        if (lower.contains("long") || lower.contains("int") || lower.contains("short")) {
            return 1;
        }
        if (lower.contains("double") || lower.contains("float") || lower.contains("bigdecimal")) {
            return 10.0;
        }
        if (lower.contains("boolean")) {
            return true;
        }
        return "sample";
    }

    private String buildQueryString(String params) {
        List<String> pairs = new ArrayList<>();
        Matcher m = REQUEST_PARAM_PATTERN.matcher(params);
        while (m.find()) {
            String type = m.group(1);
            String name = m.group(2);
            pairs.add(name + "=" + sampleValueForType(type));
        }
        return pairs.isEmpty() ? "" : "?" + String.join("&", pairs);
    }

    private String buildRequestBody(String httpMethod, String params, Map<String, String> recordPayloads) {
        if (!"POST".equals(httpMethod) && !"PUT".equals(httpMethod) && !"PATCH".equals(httpMethod)) {
            return "";
        }
        Matcher m = REQUEST_BODY_PATTERN.matcher(params);
        if (m.find()) {
            String typeName = m.group(1);
            return recordPayloads.getOrDefault(typeName, "{}");
        }
        return "{}";
    }

    private static int findMatchingParen(String text, int openIndex) {
        int depth = 0;
        boolean inString = false;
        for (int i = openIndex; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' && (i == 0 || text.charAt(i - 1) != '\\')) {
                inString = !inString;
                continue;
            }
            if (inString) {
                continue;
            }
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private String resolveHttpMethod(String annotation, String args) {
        return switch (annotation) {
            case "GetMapping" -> "GET";
            case "PostMapping" -> "POST";
            case "PutMapping" -> "PUT";
            case "DeleteMapping" -> "DELETE";
            case "PatchMapping" -> "PATCH";
            default -> {
                Matcher m = REQUEST_METHOD_PATTERN.matcher(args);
                yield m.find() ? m.group(1) : "GET";
            }
        };
    }

    private String extractPathFromArgs(String args) {
        if (args == null || args.isBlank()) {
            return "";
        }
        Matcher m = PATH_VALUE_PATTERN.matcher(args);
        return m.find() ? normalizeSegment(m.group(1)) : "";
    }

    private static String normalizeSegment(String seg) {
        if (seg == null || seg.isBlank()) {
            return "";
        }
        String trimmed = seg.trim();
        return trimmed.startsWith("/") ? trimmed : "/" + trimmed;
    }

    private static String combinePaths(String prefix, String sub) {
        String p = prefix == null ? "" : prefix;
        String s = sub == null ? "" : sub;
        String combined = (p + s).replaceAll("//+", "/");
        return combined.isEmpty() ? "/" : combined;
    }

    private static int extractPort(String baseUrl) {
        try {
            URI uri = URI.create(baseUrl);
            return uri.getPort();
        } catch (Exception e) {
            return -1;
        }
    }

    private static List<Path> findFiles(Path root, String suffix) {
        List<Path> found = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root, 10)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> !p.toString().contains("/target/"))
                    .filter(p -> p.getFileName().toString().endsWith(suffix))
                    .forEach(found::add);
        } catch (IOException ignored) {
        }
        return found;
    }

    private static String readString(Path path) {
        try {
            return Files.isRegularFile(path) ? Files.readString(path) : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static List<CodeInsight> deduplicateInsights(List<CodeInsight> raw) {
        Map<String, CodeInsight> unique = new LinkedHashMap<>();
        for (CodeInsight insight : raw) {
            unique.putIfAbsent(insight.location() + "|" + insight.issue(), insight);
        }
        return List.copyOf(unique.values());
    }
}
