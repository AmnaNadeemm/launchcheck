package com.launchcheck.model;

public record SkippedEndpoint(
        String method,
        String path,
        String reason
) {
}
