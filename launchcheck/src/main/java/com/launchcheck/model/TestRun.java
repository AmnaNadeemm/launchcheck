package com.launchcheck.model;

import java.time.Instant;
import java.util.List;

public record TestRun(
        String id,
        Instant createdAt,
        BusinessInput input,
        LoadProfile loadProfile,
        Verdict verdict,
        Explanation explanation,
        DiscoveryReport discovery
) {
    public TestRun(
            String id,
            Instant createdAt,
            BusinessInput input,
            LoadProfile loadProfile,
            Verdict verdict,
            Explanation explanation
    ) {
        this(id, createdAt, input, loadProfile, verdict, explanation,
                new DiscoveryReport("MANUAL", List.of(), List.of(), List.of(), List.of()));
    }
}
