package com.launchcheck.profile;

import com.launchcheck.model.BusinessInput;
import com.launchcheck.model.EndpointTarget;
import com.launchcheck.model.LoadProfile;
import com.launchcheck.model.LoadStage;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoadProfileCalculatorTest {

    private final LoadProfileCalculator calculator = new LoadProfileCalculator();

    @Test
    void calculatesExpectedConcurrentAndSixStages() {
        BusinessInput input = new BusinessInput(
                "http://localhost:8081",
                1000,
                10.0,
                List.of(new EndpointTarget("GET", "/products", "", 1))
        );

        LoadProfile profile = calculator.calculate(input);

        assertEquals(100, profile.expectedConcurrent());
        assertEquals(6, profile.stages().size());

        assertEquals(List.of(10, 25, 50, 100, 150, 200),
                profile.stages().stream().map(LoadStage::concurrentUsers).toList());
        assertTrue(profile.stages().stream().allMatch(s -> s.durationSeconds() == LoadProfileCalculator.STAGE_DURATION_SECONDS));
        assertEquals(5, LoadProfileCalculator.STAGE_DURATION_SECONDS);
        assertTrue(profile.formulaText().contains("100"));
    }

    @Test
    void enforcesMinimumOfOneConcurrentUser() {
        BusinessInput input = new BusinessInput(
                "http://127.0.0.1:8081",
                10,
                1.0,
                List.of(new EndpointTarget("GET", "/products", "", 1))
        );

        LoadProfile profile = calculator.calculate(input);

        assertEquals(1, profile.expectedConcurrent());
        assertTrue(profile.stages().stream().allMatch(s -> s.concurrentUsers() >= 1));
    }

    @Test
    void capsStageConcurrencyAt500Users() {
        BusinessInput input = new BusinessInput(
                "http://localhost:8081",
                10_000,
                10.0,
                List.of(new EndpointTarget("POST", "/checkout", "{}", 5))
        );

        LoadProfile profile = calculator.calculate(input);

        assertEquals(1000, profile.expectedConcurrent());
        assertEquals(List.of(100, 250, 500, 500, 500, 500),
                profile.stages().stream().map(LoadStage::concurrentUsers).toList());
        assertTrue(profile.formulaText().contains("500"));
    }

    @Test
    void rejectsNonPositiveInputs() {
        BusinessInput badUsers = new BusinessInput("http://localhost:8081", 0, 10.0, List.of());
        BusinessInput badPeak = new BusinessInput("http://localhost:8081", 100, 0.0, List.of());

        assertThrows(IllegalArgumentException.class, () -> calculator.calculate(badUsers));
        assertThrows(IllegalArgumentException.class, () -> calculator.calculate(badPeak));
    }
}
