package com.launchcheck.safety;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TargetGuardTest {

    private final TargetGuard guard = new TargetGuard();

    @Test
    void allowsLocalhostAndLoopback() {
        assertDoesNotThrow(() -> guard.assertAllowed("http://localhost:8081"));
        assertDoesNotThrow(() -> guard.assertAllowed("http://127.0.0.1:8081"));
        assertDoesNotThrow(() -> guard.assertAllowed("https://localhost:8443"));
    }

    @Test
    void rejectsRemoteAndInvalidHosts() {
        assertThrows(IllegalArgumentException.class, () -> guard.assertAllowed("https://example.com"));
        assertThrows(IllegalArgumentException.class, () -> guard.assertAllowed("http://192.168.1.10:8080"));
        assertThrows(IllegalArgumentException.class, () -> guard.assertAllowed("http://0.0.0.0:8081"));
        assertThrows(IllegalArgumentException.class, () -> guard.assertAllowed("ftp://localhost:8081"));
        assertThrows(IllegalArgumentException.class, () -> guard.assertAllowed(" "));
    }

    @Test
    void capsConcurrentUsersAt500() {
        assertEquals(500, guard.capConcurrentUsers(999));
        assertEquals(250, guard.capConcurrentUsers(250));
        assertEquals(1, guard.capConcurrentUsers(0));
    }
}
