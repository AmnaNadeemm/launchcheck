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
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.LongAdder;

@Component
public class HttpLoadRunner implements LoadRunner {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(3);

    private final TargetGuard targetGuard;
    private final HttpClient httpClient;

    public HttpLoadRunner(TargetGuard targetGuard) {
        this.targetGuard = targetGuard;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(REQUEST_TIMEOUT)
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
            int stageConcurrency = targetGuard.capConcurrentUsers(stage.concurrentUsers());
            results.addAll(runStageConcurrently(normalizedBase, targets, stage, stageConcurrency));
        }

        return results;
    }

    private List<StageResult> runStageConcurrently(
            String normalizedBase,
            List<EndpointTarget> targets,
            LoadStage stage,
            int stageConcurrency
    ) {
        int[] userAllocations = allocateUsersByWeight(stageConcurrency, targets);
        List<EndpointMetrics> metricsList = new ArrayList<>(targets.size());
        for (EndpointTarget target : targets) {
            metricsList.add(new EndpointMetrics(target, URI.create(normalizedBase + target.path())));
        }

        long deadlineNanos = System.nanoTime() + Duration.ofSeconds(stage.durationSeconds()).toNanos();

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < targets.size(); i++) {
                EndpointMetrics metrics = metricsList.get(i);
                int endpointUsers = userAllocations[i];
                for (int u = 0; u < endpointUsers; u++) {
                    futures.add(executor.submit(() -> runWorkerLoop(metrics, deadlineNanos)));
                }
            }

            for (Future<?> future : futures) {
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0) {
                    executor.shutdownNow();
                    break;
                }
                try {
                    future.get(remainingNanos, TimeUnit.NANOSECONDS);
                } catch (TimeoutException te) {
                    executor.shutdownNow();
                    break;
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    executor.shutdownNow();
                    break;
                } catch (ExecutionException ignored) {
                    // Individual request exceptions are already recorded in EndpointMetrics.
                }
            }
        }

        List<StageResult> stageResults = new ArrayList<>(metricsList.size());
        for (EndpointMetrics metrics : metricsList) {
            stageResults.add(metrics.toStageResult(stage.label(), stageConcurrency));
        }
        return stageResults;
    }

    private void runWorkerLoop(EndpointMetrics metrics, long deadlineNanos) {
        while (System.nanoTime() < deadlineNanos && !Thread.currentThread().isInterrupted()) {
            long reqStart = System.nanoTime();
            try {
                HttpRequest request = buildRequest(metrics.uri, metrics.target);
                HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
                double elapsedMs = (System.nanoTime() - reqStart) / 1_000_000.0;
                metrics.latencies.add(elapsedMs);
                metrics.totalCounter.increment();

                int code = response.statusCode();
                metrics.statusCounters.computeIfAbsent(code, k -> new LongAdder()).increment();
                if (code >= 200 && code < 300) {
                    metrics.successCounter.increment();
                } else {
                    metrics.errorCounter.increment();
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            } catch (HttpTimeoutException te) {
                double elapsedMs = (System.nanoTime() - reqStart) / 1_000_000.0;
                metrics.latencies.add(elapsedMs);
                metrics.totalCounter.increment();
                metrics.errorCounter.increment();
            } catch (Exception ex) {
                double elapsedMs = (System.nanoTime() - reqStart) / 1_000_000.0;
                metrics.latencies.add(elapsedMs);
                metrics.totalCounter.increment();
                metrics.errorCounter.increment();
            }
        }
    }

    static int[] allocateUsersByWeight(int totalUsers, List<EndpointTarget> targets) {
        int count = targets.size();
        int[] allocated = new int[count];
        if (totalUsers <= count) {
            for (int i = 0; i < count; i++) {
                allocated[i] = 1;
            }
            return allocated;
        }

        double totalWeight = 0.0;
        for (EndpointTarget target : targets) {
            totalWeight += Math.max(1, target.weight());
        }

        double[] ideal = new double[count];
        int sum = 0;
        for (int i = 0; i < count; i++) {
            ideal[i] = totalUsers * (Math.max(1, targets.get(i).weight()) / totalWeight);
            allocated[i] = Math.max(1, (int) Math.floor(ideal[i]));
            sum += allocated[i];
        }

        while (sum < totalUsers) {
            int bestIdx = 0;
            double bestRemainder = -Double.MAX_VALUE;
            for (int i = 0; i < count; i++) {
                double remainder = ideal[i] - allocated[i];
                if (remainder > bestRemainder) {
                    bestRemainder = remainder;
                    bestIdx = i;
                }
            }
            allocated[bestIdx]++;
            sum++;
        }

        while (sum > totalUsers) {
            int trimIdx = -1;
            double biggestOver = -Double.MAX_VALUE;
            for (int i = 0; i < count; i++) {
                if (allocated[i] > 1) {
                    double over = allocated[i] - ideal[i];
                    if (over > biggestOver) {
                        biggestOver = over;
                        trimIdx = i;
                    }
                }
            }
            if (trimIdx == -1) {
                break;
            }
            allocated[trimIdx]--;
            sum--;
        }

        return allocated;
    }

    private HttpRequest buildRequest(URI uri, EndpointTarget target) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(REQUEST_TIMEOUT);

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

    private static final class EndpointMetrics {
        final EndpointTarget target;
        final URI uri;
        final ConcurrentLinkedQueue<Double> latencies = new ConcurrentLinkedQueue<>();
        final ConcurrentHashMap<Integer, LongAdder> statusCounters = new ConcurrentHashMap<>();
        final LongAdder totalCounter = new LongAdder();
        final LongAdder successCounter = new LongAdder();
        final LongAdder errorCounter = new LongAdder();

        EndpointMetrics(EndpointTarget target, URI uri) {
            this.target = target;
            this.uri = uri;
        }

        StageResult toStageResult(String stageLabel, int stageConcurrency) {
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
                    stageLabel,
                    stageConcurrency,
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
    }
}
