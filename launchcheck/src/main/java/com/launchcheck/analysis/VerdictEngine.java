package com.launchcheck.analysis;

import com.launchcheck.model.BusinessInput;
import com.launchcheck.model.EndpointTarget;
import com.launchcheck.model.Finding;
import com.launchcheck.model.LoadProfile;
import com.launchcheck.model.StageResult;
import com.launchcheck.model.Verdict;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class VerdictEngine {

    private final BreakingPointDetector breakingPointDetector;
    private final ImpactScorer impactScorer;

    public VerdictEngine() {
        this(new BreakingPointDetector(), new ImpactScorer());
    }

    public VerdictEngine(BreakingPointDetector breakingPointDetector, ImpactScorer impactScorer) {
        this.breakingPointDetector = breakingPointDetector;
        this.impactScorer = impactScorer;
    }

    public Verdict evaluate(List<StageResult> results, BusinessInput input, LoadProfile profile) {
        List<StageResult> safeResults = results == null ? List.of() : results;
        int breakingPoint = breakingPointDetector.find(safeResults);
        int expectedConcurrent = profile != null ? profile.expectedConcurrent() : 1;
        boolean ready = (breakingPoint == -1 || breakingPoint > expectedConcurrent);
        String statusLabel = ready ? "READY" : "NOT READY";

        Map<String, StageResult> worstPerEndpoint = new LinkedHashMap<>();
        for (StageResult result : safeResults) {
            EndpointTarget target = resolveTarget(result.endpoint(), input);
            worstPerEndpoint.merge(result.endpoint(), result, (existing, candidate) -> {
                int existingScore = impactScorer.score(existing, target);
                int candidateScore = impactScorer.score(candidate, target);
                if (candidateScore != existingScore) {
                    return candidateScore > existingScore ? candidate : existing;
                }
                if (candidate.errorRatePercent() != existing.errorRatePercent()) {
                    return candidate.errorRatePercent() > existing.errorRatePercent() ? candidate : existing;
                }
                return candidate.p95Ms() >= existing.p95Ms() ? candidate : existing;
            });
        }

        List<Finding> findings = worstPerEndpoint.values().stream()
                .map(worst -> toFinding(worst, resolveTarget(worst.endpoint(), input)))
                .sorted(Comparator.comparingInt(Finding::impactScore).reversed())
                .toList();

        return new Verdict(ready, breakingPoint, expectedConcurrent, statusLabel, findings, safeResults);
    }

    private Finding toFinding(StageResult worst, EndpointTarget target) {
        int score = impactScorer.score(worst, target);
        String severity = classifySeverity(worst, score);
        String suspectedCause = inferSuspectedCause(worst);
        String evidence = String.format(
                "Observed at %d users: p95=%.1fms, p50=%.1fms, errorRate=%.2f%% (%d/%d errors), statuses=%s",
                worst.concurrentUsers(),
                worst.p95Ms(),
                worst.p50Ms(),
                worst.errorRatePercent(),
                worst.errorCount(),
                worst.totalRequests(),
                worst.statusCounts()
        );

        return new Finding(
                worst.endpoint(),
                worst.concurrentUsers(),
                worst.p95Ms(),
                worst.errorRatePercent(),
                score,
                severity,
                suspectedCause,
                evidence
        );
    }

    private String classifySeverity(StageResult worst, int score) {
        if (!Thresholds.breaches(worst)) {
            return "LOW";
        }
        if (worst.errorRatePercent() >= 25.0 || score >= 200) {
            return "CRITICAL";
        }
        if (worst.errorRatePercent() > Thresholds.ERROR_RATE_LIMIT_PERCENT || worst.p95Ms() > 4000.0) {
            return "HIGH";
        }
        return "MEDIUM";
    }

    private String inferSuspectedCause(StageResult result) {
        Map<Integer, Long> statuses = result.statusCounts();
        long count404 = statuses.getOrDefault(404, 0L);
        long count500 = statuses.entrySet().stream()
                .filter(e -> e.getKey() >= 500 && e.getKey() < 600)
                .mapToLong(Map.Entry::getValue)
                .sum();
        long count200 = statuses.entrySet().stream()
                .filter(e -> e.getKey() >= 200 && e.getKey() < 300)
                .mapToLong(Map.Entry::getValue)
                .sum();

        long total = Math.max(1L, result.totalRequests());
        double rate404 = (count404 * 100.0) / total;
        double rate500 = (count500 * 100.0) / total;

        if (count404 > 0 && (rate404 > Thresholds.ERROR_RATE_LIMIT_PERCENT || count404 >= count500)) {
            if (count404 >= result.errorCount() / 2.0) {
                return "Suspected: route missing";
            }
        }
        if (count500 > 0 && (rate500 > Thresholds.ERROR_RATE_LIMIT_PERCENT || count500 >= count404)) {
            return "Suspected: possible DB connection exhaustion";
        }
        if (result.errorCount() > 0 && count200 == 0 && count404 == 0 && count500 == 0) {
            return "Suspected: connection failure or request timeout";
        }
        if (result.p95Ms() > Thresholds.P95_LIMIT_MS && count200 > 0) {
            return "Suspected: slow query or no pagination";
        }
        if (result.errorRatePercent() > Thresholds.ERROR_RATE_LIMIT_PERCENT) {
            return "Suspected: elevated error rate under concurrency";
        }
        return "Suspected: none (observed metrics within thresholds)";
    }

    private EndpointTarget resolveTarget(String endpoint, BusinessInput input) {
        if (input == null || input.endpoints() == null) {
            return new EndpointTarget("GET", endpoint, "", 1);
        }
        return input.endpoints().stream()
                .filter(t -> t.label().equalsIgnoreCase(endpoint) || t.path().equalsIgnoreCase(endpoint))
                .findFirst()
                .orElse(new EndpointTarget("GET", endpoint, "", 1));
    }
}
