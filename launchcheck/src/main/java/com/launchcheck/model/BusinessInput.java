package com.launchcheck.model;

import java.util.List;

public record BusinessInput(
        String baseUrl,
        int registeredUsers,
        double peakPercent,
        List<EndpointTarget> endpoints,
        String sourcePath
) {
    public BusinessInput {
        endpoints = endpoints == null ? List.of() : List.copyOf(endpoints);
        sourcePath = sourcePath == null ? "" : sourcePath.trim();
    }

    public BusinessInput(String baseUrl, int registeredUsers, double peakPercent, List<EndpointTarget> endpoints) {
        this(baseUrl, registeredUsers, peakPercent, endpoints, "");
    }
}
