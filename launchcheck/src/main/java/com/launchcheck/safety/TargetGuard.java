package com.launchcheck.safety;

import org.springframework.stereotype.Component;

import java.net.URI;

@Component
public class TargetGuard {

    public static final int MAX_CONCURRENT_USERS = 500;

    public void assertAllowed(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("Target baseUrl must not be blank.");
        }

        URI uri;
        try {
            uri = URI.create(baseUrl.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid target URL: " + baseUrl, e);
        }

        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            throw new IllegalArgumentException("Target URL must use http or https scheme: " + baseUrl);
        }

        String host = uri.getHost();
        if (host == null || (!host.equalsIgnoreCase("localhost") && !host.equals("127.0.0.1"))) {
            throw new IllegalArgumentException(
                    "TargetGuard blocked host '" + host + "'. Only localhost and 127.0.0.1 are permitted.");
        }
    }

    public int capConcurrentUsers(int requestedUsers) {
        if (requestedUsers < 1) {
            return 1;
        }
        return Math.min(MAX_CONCURRENT_USERS, requestedUsers);
    }
}
