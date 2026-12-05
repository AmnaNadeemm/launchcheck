package com.launchcheck.discovery;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.launchcheck.ai.FallbackExplainer;
import com.launchcheck.model.DiscoveryReport;
import com.launchcheck.model.EndpointTarget;
import com.launchcheck.model.Explanation;
import com.launchcheck.model.Finding;
import com.launchcheck.model.LoadProfile;
import com.launchcheck.model.Verdict;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EndpointDiscoveryAgentTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final LocalSourceScanner sourceScanner = new LocalSourceScanner();

    @Test
    void discoversVictimAppEndpointsAndCodeInsightsFromSourceWithoutHardcoding() {
        EndpointDiscoveryAgent agent = new EndpointDiscoveryAgent(objectMapper, sourceScanner, url -> Optional.empty());
        Path victimRoot = Path.of("../victim-app").toAbsolutePath().normalize();
        if (!victimRoot.toFile().isDirectory()) {
            victimRoot = Path.of("victim-app").toAbsolutePath().normalize();
        }

        DiscoveryReport report = agent.discover("http://localhost:8081", victimRoot.toString(), List.of());

        assertEquals("LOCAL_SOURCE_SCAN", report.strategy());
        List<EndpointTarget> targets = report.targets();
        assertTrue(targets.stream().anyMatch(t -> t.method().equals("GET") && t.path().equals("/products")));
        assertTrue(targets.stream().anyMatch(t -> t.method().equals("GET") && t.path().startsWith("/orders?userId=")));
        assertTrue(targets.stream().anyMatch(t -> t.method().equals("POST") && t.path().equals("/orders") && t.body().contains("userId")));
        assertTrue(targets.stream().anyMatch(t -> t.method().equals("POST") && t.path().equals("/checkout") && t.body().contains("userId") && t.weight() == 5));

        assertFalse(report.codeInsights().isEmpty());
        assertTrue(report.codeInsights().stream().anyMatch(c -> c.issue().contains("findAll")));
        assertTrue(report.codeInsights().stream().anyMatch(c -> c.issue().contains("@Index")));
        assertTrue(report.codeInsights().stream().anyMatch(c -> c.issue().contains("Thread.sleep")));
        assertTrue(report.codeInsights().stream().anyMatch(c -> c.issue().contains("maximum-pool-size=3")));
        assertFalse(report.limitations().isEmpty());
    }

    @Test
    void discoversEndpointsFromOpenApiSpecAndSkipsDelete() {
        String openApi = """
                {
                  "openapi": "3.0.1",
                  "paths": {
                    "/items": {
                      "get": {
                        "parameters": [
                          {"name": "category", "in": "query", "schema": {"type": "string"}}
                        ]
                      }
                    },
                    "/checkout": {
                      "post": {
                        "requestBody": {
                          "content": {
                            "application/json": {
                              "schema": {
                                "type": "object",
                                "properties": {
                                  "cartId": {"type": "integer"}
                                }
                              }
                            }
                          }
                        }
                      }
                    },
                    "/items/{id}": {
                      "delete": {}
                    }
                  }
                }
                """;

        EndpointDiscoveryAgent agent = new EndpointDiscoveryAgent(
                objectMapper,
                sourceScanner,
                url -> url.endsWith("/v3/api-docs") ? Optional.of(openApi) : Optional.empty()
        );

        DiscoveryReport report = agent.discover("http://127.0.0.1:9999", "", List.of());

        assertEquals("OPENAPI", report.strategy());
        assertEquals(2, report.detected().size());
        assertEquals(1, report.skipped().size());
        assertEquals("DELETE", report.skipped().get(0).method());
        assertTrue(report.targets().stream().anyMatch(t -> t.path().equals("/items?category=sample")));
        assertTrue(report.targets().stream().anyMatch(t -> t.path().equals("/checkout") && t.body().contains("cartId")));
    }

    @Test
    void discoversEndpointsFromActuatorMappings() {
        String actuator = """
                {
                  "contexts": {
                    "application": {
                      "mappings": {
                        "dispatcherServlets": {
                          "dispatcherServlet": [
                            {
                              "details": {
                                "requestMappingConditions": {
                                  "patterns": ["/orders"],
                                  "methods": ["GET"],
                                  "params": ["userId"]
                                }
                              }
                            },
                            {
                              "details": {
                                "requestMappingConditions": {
                                  "patterns": ["/actuator/health"],
                                  "methods": ["GET"],
                                  "params": []
                                }
                              }
                            }
                          ]
                        }
                      }
                    }
                  }
                }
                """;

        EndpointDiscoveryAgent agent = new EndpointDiscoveryAgent(
                objectMapper,
                sourceScanner,
                url -> url.endsWith("/actuator/mappings") ? Optional.of(actuator) : Optional.empty()
        );

        DiscoveryReport report = agent.discover("http://127.0.0.1:9999", "", List.of());

        assertEquals("ACTUATOR_MAPPINGS", report.strategy());
        assertEquals(1, report.detected().size());
        assertEquals("/orders?userId=1", report.detected().get(0).target().path());
        assertEquals(1, report.skipped().size());
    }

    @Test
    void fallbackExplainerSurfacesProposedChangesAndLimitations() {
        EndpointDiscoveryAgent agent = new EndpointDiscoveryAgent(objectMapper, sourceScanner, url -> Optional.empty());
        DiscoveryReport discovery = agent.discover("http://localhost:8081",
                Path.of("../victim-app").toFile().isDirectory() ? "../victim-app" : "victim-app",
                List.of());
        Verdict verdict = new Verdict(
                false,
                50,
                100,
                "NOT READY",
                List.of(new Finding("POST /checkout", 50, 2200.0, 40.0, 510, "CRITICAL",
                        "Suspected: possible DB connection exhaustion", "Observed 500s")),
                List.of()
        );

        Explanation explanation = new FallbackExplainer().explain(verdict, new LoadProfile(100, List.of(), ""), discovery);

        assertFalse(explanation.proposedChanges().isEmpty());
        assertFalse(explanation.limitations().isEmpty());
        assertTrue(explanation.proposedChanges().stream().anyMatch(c -> c.contains("Pageable")));
    }
}
