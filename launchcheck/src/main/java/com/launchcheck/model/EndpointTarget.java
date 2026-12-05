package com.launchcheck.model;

public record EndpointTarget(
        String method,
        String path,
        String body,
        int weight
) {
    public EndpointTarget {
        method = method == null || method.isBlank() ? "GET" : method.trim().toUpperCase();
        path = path == null ? "/" : (path.startsWith("/") ? path.trim() : "/" + path.trim());
        body = body == null ? "" : body;
        weight = Math.max(1, weight);
    }

    public String label() {
        return method + " " + path;
    }
}
