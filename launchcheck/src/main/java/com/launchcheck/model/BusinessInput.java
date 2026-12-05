package com.launchcheck.model;

import java.util.List;

public record BusinessInput(
        String baseUrl,
        int registeredUsers,
        double peakPercent,
        List<EndpointTarget> endpoints
) {
    public BusinessInput {
        endpoints = endpoints == null ? List.of() : List.copyOf(endpoints);
    }
}
