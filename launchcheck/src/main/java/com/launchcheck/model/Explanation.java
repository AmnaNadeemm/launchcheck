package com.launchcheck.model;

import java.util.List;

public record Explanation(
        String summary,
        List<String> fixPrompts,
        List<String> proposedChanges,
        List<String> limitations,
        String source
) {
    public Explanation {
        fixPrompts = fixPrompts == null ? List.of() : List.copyOf(fixPrompts);
        proposedChanges = proposedChanges == null ? List.of() : List.copyOf(proposedChanges);
        limitations = limitations == null ? List.of() : List.copyOf(limitations);
    }

    public Explanation(String summary, List<String> fixPrompts, String source) {
        this(summary, fixPrompts, List.of(), List.of(), source);
    }
}
