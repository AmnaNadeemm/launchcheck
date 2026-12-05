package com.launchcheck.model;

public record Finding(
        String endpoint,
        int concurrentUsers,
        double p95Ms,
        double errorRatePercent,
        int impactScore,
        String severity,
        String suspectedCause,
        String evidence
) {
}
