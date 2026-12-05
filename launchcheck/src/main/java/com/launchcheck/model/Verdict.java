package com.launchcheck.model;

import java.util.List;

public record Verdict(
        boolean ready,
        int breakingPointUsers,
        int expectedConcurrent,
        String statusLabel,
        List<Finding> findings,
        List<StageResult> stageResults
) {
    public Verdict {
        findings = findings == null ? List.of() : List.copyOf(findings);
        stageResults = stageResults == null ? List.of() : List.copyOf(stageResults);
    }
}
