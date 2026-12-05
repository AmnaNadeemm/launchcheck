package com.launchcheck.model;

public record DiscoveredEndpoint(
        EndpointTarget target,
        String source,
        String rationale
) {
}
