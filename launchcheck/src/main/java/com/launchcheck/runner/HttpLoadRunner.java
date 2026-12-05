package com.launchcheck.runner;

import com.launchcheck.model.EndpointTarget;
import com.launchcheck.model.LoadStage;
import com.launchcheck.model.StageResult;
import com.launchcheck.safety.TargetGuard;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.LongAdder;

@Component
public class HttpLoadRunner implements LoadRunner {

    private final TargetGuard targetGuard;
    private final HttpClient httpClient;

    public HttpLoadRunner(TargetGuard targetGuard) {
        this.targetGuard = targetGuard;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    @Override
    public List<StageResult> run(String baseUrl, List<EndpointTarget> targets, List<LoadStage> stages) {
        targetGuard.assertAllowed(baseUrl);
        if (targets == null || targets.isEmpty() || stages == null || stages.isEmpty()) {
            return List.of();
        }

        String normalizedBase = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        List<StageResult> results = new ArrayList<>();

        for (LoadStage stage : stages) {
            int concurrency = targetGuard.capConcurrentUsers(stage.concurrentUsers());
            for (EndpointTarget target : targets) {
                results.add(runEndpointStage(normalizedBase, target, stage, concurrency));
            }
        }

        return results;
    }

    private StageResult runEndpointStage(String normalizedBase, EndpointTarget target, LoadStage stage, int concurrency) {
        URI targetUri = URI.create(normalizedBase + target.path());
        ConcurrentLinkedQueue<Double> latencies = new ConcurrentLinkedQueue<>();
        ConcurrentHashMap<Integer, LongAdder> statusCounters = new ConcurrentHashMap<>();
        LongAdder totalCounter = new LongAdder();
        LongAdder successCounter = new LongAdder();
        LongAdder errorCounter = new LongAdder();

        long deadlineNanos = System.nanoTime() + Duration.ofSeconds(stage.durationSeconds()).toNanos();

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>(concurrency);
            for (int i = 0; i < concurrency; i++) {
                futures.add(executor.submit(() -> {
                    while (System.nanoTime() < deadlineNanos && !Thread.currentThread().isInterrupted()) {
                        long reqStart = System.nanoTime();
                        try {
                            HttpRequest request = buildRequest(targetUri, target);
                            HttpResponse<Void> response = httpClient.send(
                                    request, HttpResponse.BodyHandlers.discarding());
                            double elapsedMs = (System.nanoTime() - reqStart) / 1_000_000.0;
                            latencies.add(elapsedMs);
                            totalCounter.increment();

                            int code = response.statusCode();
                            statusCounters.computeIfAbsent(code, k -> new LongAdder()).increment();
                            if (code >= 200 && code < 300) {
                                successCounter.increment();
                            } else {
                                errorCounter.increment();
                            }
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        } catch (Exception ex) {
                            double elapsedMs = (System.nanoTime() - reqStart) / 1_000_000.0;
                            latencies.add(elapsedMs);
                            totalCounter.increment();
                            errorCounter.increment();
                        }
                    }
                }));
            }

            for (Future<?> future : futures) {
                try {
                    future.get();
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } catch (Exception ignored) {
                    // Individual request exceptions are already counted in errorCounter.
                }
            }
        }

        List<Double> sortedLatencies = new ArrayList<>(latencies);
        Collections.sort(sortedLatencies);

        long total = totalCounter.sum();
        long success = successCounter.sum();
        long errors = errorCounter.sum();
        double errorRatePercent = total == 0 ? 0.0 : (errors * 100.0) / total;
        double p50 = percentile(sortedLatencies, 0.50);
        double p95 = percentile(sortedLatencies, 0.95);

        Map<Integer, Long> statusMap = new HashMap<>();
        statusCounters.forEach((code, adder) -> statusMap.put(code, adder.sum()));

        return new StageResult(
                stage.label(),
                concurrency,
                target.label(),
                total,
                success,
                errors,
                roundTwoDecimals(errorRatePercent),
                roundTwoDecimals(p50),
                roundTwoDecimals(p95),
                statusMap
        );
    }

    private HttpRequest buildRequest(URI uri, EndpointTarget target) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(5));

        String method = target.method();
        if ("POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method)) {
            String body = target.body() == null ? "" : target.body();
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body));
        } else if ("DELETE".equals(method)) {
            builder.DELETE();
        } else {
            builder.GET();
        }
        return builder.build();
    }

    private static double percentile(List<Double> sorted, double quantile) {
        if (sorted.isEmpty()) {
            return 0.0;
        }
        int index = (int) Math.ceil(quantile * sorted.size()) - 1;
        int clamped = Math.max(0, Math.min(sorted.size() - 1, index));
        return sorted.get(clamped);
    }

    private static double roundTwoDecimals(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
