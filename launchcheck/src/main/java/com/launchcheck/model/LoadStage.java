package com.launchcheck.model;

public record LoadStage(
        String label,
        int percentOfExpected,
        int concurrentUsers,
        int durationSeconds
) {
}
