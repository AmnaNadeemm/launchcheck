package com.launchcheck.analysis;

import com.launchcheck.model.BusinessInput;
import com.launchcheck.model.EndpointTarget;
import com.launchcheck.model.Finding;
import com.launchcheck.model.LoadProfile;
import com.launchcheck.model.LoadStage;
import com.launchcheck.model.StageResult;
import com.launchcheck.model.Verdict;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VerdictEngineTest {

    private final VerdictEngine engine = new VerdictEngine();

    @Test
    void readyWhenNoEndpointCrossesThresholds() {
        BusinessInput input = new BusinessInput(
                "http://localhost:8081",
                500,
                10.0,
                List.of(
                        new EndpointTarget("GET", "/products", "", 2),
                        new EndpointTarget("POST", "/checkout", "{}", 5)
                )
        );
        LoadProfile profile = new LoadProfile(50, List.of(
                new LoadStage("100%", 100, 50, 10)
        ), "formula");

        List<StageResult> results = List.of(
                new StageResult("100%", 50, "GET /products", 200, 200, 0, 0.0, 120.0, 450.0, Map.of(200, 200L)),
                new StageResult("100%", 50, "POST /checkout", 150, 148, 2, 1.33, 210.0, 620.0, Map.of(200, 148L, 500, 2L))
        );

        Verdict verdict = engine.evaluate(results, input, profile);

        assertTrue(verdict.ready());
        assertEquals(-1, verdict.breakingPointUsers());
        assertEquals("READY", verdict.statusLabel());
    }

    @Test
    void readyWhenBreakingPointIsStrictlyAboveExpectedConcurrent() {
        BusinessInput input = new BusinessInput(
                "http://localhost:8081",
                500,
                10.0,
                List.of(new EndpointTarget("GET", "/products", "", 2))
        );
        LoadProfile profile = new LoadProfile(50, List.of(), "formula");

        List<StageResult> results = List.of(
                new StageResult("100%", 50, "GET /products", 200, 200, 0, 0.0, 400.0, 1200.0, Map.of(200, 200L)),
                new StageResult("150%", 75, "GET /products", 180, 180, 0, 0.0, 900.0, 2500.0, Map.of(200, 180L))
        );

        Verdict verdict = engine.evaluate(results, input, profile);

        assertTrue(verdict.ready());
        assertEquals(75, verdict.breakingPointUsers());
    }

    @Test
    void notReadyAtOrBelowExpectedAndRanksFindingsWithSuspectedCauses() {
        BusinessInput input = new BusinessInput(
                "http://localhost:8081",
                1000,
                10.0,
                List.of(
                        new EndpointTarget("GET", "/products", "", 2),
                        new EndpointTarget("GET", "/missing", "", 1),
                        new EndpointTarget("POST", "/checkout", "{}", 5)
                )
        );
        LoadProfile profile = new LoadProfile(100, List.of(), "formula");

        List<StageResult> results = List.of(
                // /products slow query with 200s at 50 users -> score = (0*2 + min(3000/100, 50))*2 = 60
                new StageResult("50%", 50, "GET /products", 100, 100, 0, 0.0, 1200.0, 3000.0, Map.of(200, 100L)),
                // /missing 404s at 100 users -> score = (100*2 + min(20/100, 50))*1 = 200
                new StageResult("100%", 100, "GET /missing", 100, 0, 100, 100.0, 10.0, 20.0, Map.of(404, 100L)),
                // /checkout 500s at 50 users -> score = (40*2 + min(1800/100, 50))*5 = (80+18)*5 = 490
                new StageResult("50%", 50, "POST /checkout", 100, 60, 40, 40.0, 500.0, 1800.0, Map.of(200, 60L, 500, 40L)),
                // /checkout worse at 100 users -> score = (80*2 + 25)*5 = 925
                new StageResult("100%", 100, "POST /checkout", 100, 20, 80, 80.0, 900.0, 2500.0, Map.of(200, 20L, 500, 80L))
        );

        Verdict verdict = engine.evaluate(results, input, profile);

        assertFalse(verdict.ready());
        assertEquals("NOT READY", verdict.statusLabel());
        assertEquals(50, verdict.breakingPointUsers());
        assertEquals(3, verdict.findings().size());

        Finding first = verdict.findings().get(0);
        Finding second = verdict.findings().get(1);
        Finding third = verdict.findings().get(2);

        assertEquals("POST /checkout", first.endpoint());
        assertEquals(925, first.impactScore());
        assertTrue(first.suspectedCause().toLowerCase().contains("suspected"));
        assertTrue(first.suspectedCause().toLowerCase().contains("db connection exhaustion"));

        assertEquals("GET /missing", second.endpoint());
        assertEquals(200, second.impactScore());
        assertTrue(second.suspectedCause().toLowerCase().contains("suspected"));
        assertTrue(second.suspectedCause().toLowerCase().contains("route missing"));

        assertEquals("GET /products", third.endpoint());
        assertEquals(60, third.impactScore());
        assertTrue(third.suspectedCause().toLowerCase().contains("suspected"));
        assertTrue(third.suspectedCause().toLowerCase().contains("slow query or no pagination"));
    }
}
