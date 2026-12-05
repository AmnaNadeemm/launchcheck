package com.launchcheck.model;

import java.util.List;

public record LoadProfile(
        int expectedConcurrent,
        List<LoadStage> stages,
        String formulaText
) {
    public LoadProfile {
        stages = stages == null ? List.of() : List.copyOf(stages);
    }
}
