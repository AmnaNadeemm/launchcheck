package com.launchcheck.model;

import java.util.List;

public record Explanation(
        String summary,
        List<String> fixPrompts,
        String source
) {
    public Explanation {
        fixPrompts = fixPrompts == null ? List.of() : List.copyOf(fixPrompts);
    }
}
