package com.launchcheck.model;

import java.util.Map;

public record StageResult(
        String stageLabel,
        int concurrentUsers,
        String endpoint,
        long totalRequests,
        long successCount,
        long errorCount,
        double errorRatePercent,
        double p50Ms,
        double p95Ms,
        Map<Integer, Long> statusCounts
) {
    public StageResult {
        statusCounts = statusCounts == null ? Map.of() : Map.copyOf(statusCounts);
    }
}
