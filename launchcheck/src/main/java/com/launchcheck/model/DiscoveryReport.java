package com.launchcheck.model;

import java.util.List;

public record DiscoveryReport(
        String strategy,
        List<DiscoveredEndpoint> detected,
        List<SkippedEndpoint> skipped,
        List<CodeInsight> codeInsights,
        List<String> limitations
) {
    public DiscoveryReport {
        detected = detected == null ? List.of() : List.copyOf(detected);
        skipped = skipped == null ? List.of() : List.copyOf(skipped);
        codeInsights = codeInsights == null ? List.of() : List.copyOf(codeInsights);
        limitations = limitations == null ? List.of() : List.copyOf(limitations);
    }

    public List<EndpointTarget> targets() {
        return detected.stream().map(DiscoveredEndpoint::target).toList();
    }
}
