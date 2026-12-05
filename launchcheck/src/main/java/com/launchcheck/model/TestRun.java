package com.launchcheck.model;

import java.time.Instant;

public record TestRun(
        String id,
        Instant createdAt,
        BusinessInput input,
        LoadProfile loadProfile,
        Verdict verdict,
        Explanation explanation
) {
}
