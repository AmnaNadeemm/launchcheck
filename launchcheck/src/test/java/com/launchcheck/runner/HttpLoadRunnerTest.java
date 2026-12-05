package com.launchcheck.runner;

import com.launchcheck.model.EndpointTarget;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpLoadRunnerTest {

    @Test
    void splitsUsersProportionallyByWeightWithMinimumOneEach() {
        List<EndpointTarget> targets = List.of(
                new EndpointTarget("GET", "/products", "", 2),
                new EndpointTarget("GET", "/orders?userId=42", "", 2),
                new EndpointTarget("POST", "/checkout", "{}", 5)
        );

        assertArrayEquals(new int[]{20, 20, 50}, HttpLoadRunner.allocateUsersByWeight(90, targets));
        assertArrayEquals(new int[]{2, 2, 6}, HttpLoadRunner.allocateUsersByWeight(10, targets));
        assertArrayEquals(new int[]{1, 1, 1}, HttpLoadRunner.allocateUsersByWeight(2, targets));

        int[] uneven = HttpLoadRunner.allocateUsersByWeight(5, List.of(
                new EndpointTarget("GET", "/a", "", 1),
                new EndpointTarget("GET", "/b", "", 1),
                new EndpointTarget("POST", "/c", "", 8)
        ));
        assertEquals(5, uneven[0] + uneven[1] + uneven[2]);
        assertTrue(uneven[0] >= 1 && uneven[1] >= 1 && uneven[2] >= 1);
    }
}
