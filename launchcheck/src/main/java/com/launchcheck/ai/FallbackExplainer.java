package com.launchcheck.ai;

import com.launchcheck.model.CodeInsight;
import com.launchcheck.model.DiscoveryReport;
import com.launchcheck.model.Explanation;
import com.launchcheck.model.Finding;
import com.launchcheck.model.LoadProfile;
import com.launchcheck.model.Verdict;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Component
public class FallbackExplainer implements AiExplainer {

    @Override
    public Explanation explain(Verdict verdict, LoadProfile profile) {
        return explain(verdict, profile, null);
    }

    @Override
    public Explanation explain(Verdict verdict, LoadProfile profile, DiscoveryReport discovery) {
        if (verdict == null) {
            return new Explanation(
                    "[OBSERVED] No verdict data was available to summarize.",
                    List.of(),
                    List.of(),
                    List.of("No test run data was provided."),
                    "fallback"
            );
        }

        StringBuilder summary = new StringBuilder();
        summary.append("[OBSERVED] Launch readiness status: ")
                .append(verdict.statusLabel())
                .append(" (expected concurrent users: ")
                .append(verdict.expectedConcurrent())
                .append(", breaking point: ")
                .append(verdict.breakingPointUsers() == -1 ? "not reached" : verdict.breakingPointUsers() + " users")
                .append("). ");

        if (discovery != null) {
            summary.append("[OBSERVED] Discovery strategy '")
                    .append(discovery.strategy())
                    .append("' detected ")
                    .append(discovery.detected().size())
                    .append(" endpoint(s)");
            if (!discovery.skipped().isEmpty()) {
                summary.append(" and skipped ").append(discovery.skipped().size());
            }
            summary.append(". ");
        }

        List<String> fixPrompts = new ArrayList<>();
        Set<String> proposedChanges = new LinkedHashSet<>();

        if (verdict.findings().isEmpty()) {
            summary.append("[OBSERVED] No endpoint stage results were recorded.");
        } else {
            Finding top = verdict.findings().get(0);
            summary.append("[OBSERVED] Highest-impact endpoint was ")
                    .append(top.endpoint())
                    .append(" at ")
                    .append(top.concurrentUsers())
                    .append(" users (p95=")
                    .append(String.format("%.1f", top.p95Ms()))
                    .append("ms, errorRate=")
                    .append(String.format("%.2f%%", top.errorRatePercent()))
                    .append(", impactScore=")
                    .append(top.impactScore())
                    .append("). ")
                    .append("[SUSPECTED] ")
                    .append(top.suspectedCause())
                    .append(".");

            for (Finding finding : verdict.findings()) {
                if (!"LOW".equals(finding.severity())) {
                    fixPrompts.add(buildFixPrompt(finding));
                    proposedChanges.add(buildProposedChange(finding));
                }
            }
        }

        if (discovery != null) {
            for (CodeInsight insight : discovery.codeInsights()) {
                proposedChanges.add(insight.location() + ": " + insight.issue() + " -> " + insight.recommendedChange());
            }
        }

        if (fixPrompts.isEmpty()) {
            fixPrompts.add("All tested endpoints stayed within p95 <= 2000ms and error rate <= 5%. " +
                    "Continue monitoring production latency and connection pool metrics.");
        }
        if (proposedChanges.isEmpty()) {
            proposedChanges.add("No immediate code changes required for the tested concurrency stages.");
        }

        List<String> limitations = buildLimitations(discovery);

        return new Explanation(
                summary.toString(),
                fixPrompts,
                List.copyOf(proposedChanges),
                limitations,
                "fallback"
        );
    }

    private String buildFixPrompt(Finding finding) {
        String causeLower = finding.suspectedCause().toLowerCase();
        if (causeLower.contains("connection exhaustion")) {
            return String.format(
                    "For %s (observed %.2f%% errors and p95=%.1fms at %d users; %s): " +
                            "Inspect HikariCP pool sizing, move slow sleeps/network calls out of @Transactional methods, " +
                            "and verify transaction boundaries so DB connections are released promptly.",
                    finding.endpoint(), finding.errorRatePercent(), finding.p95Ms(),
                    finding.concurrentUsers(), finding.suspectedCause()
            );
        }
        if (causeLower.contains("slow query") || causeLower.contains("pagination")) {
            return String.format(
                    "For %s (observed p95=%.1fms at %d users; %s): " +
                            "Add Pageable pagination to list endpoints and add database indexes on filter columns (e.g. orders.user_id).",
                    finding.endpoint(), finding.p95Ms(), finding.concurrentUsers(), finding.suspectedCause()
            );
        }
        if (causeLower.contains("route missing")) {
            return String.format(
                    "For %s (observed 404 responses at %d users; %s): " +
                            "Verify the controller @RequestMapping path, HTTP method, and query parameters.",
                    finding.endpoint(), finding.concurrentUsers(), finding.suspectedCause()
            );
        }
        return String.format(
                "For %s (observed p95=%.1fms, errorRate=%.2f%% at %d users; %s): " +
                        "Profile the endpoint under concurrency and verify server availability and timeouts.",
                finding.endpoint(), finding.p95Ms(), finding.errorRatePercent(),
                finding.concurrentUsers(), finding.suspectedCause()
        );
    }

    private String buildProposedChange(Finding finding) {
        String causeLower = finding.suspectedCause().toLowerCase();
        if (causeLower.contains("connection exhaustion")) {
            return finding.endpoint() + ": Shorten @Transactional scope (remove blocking sleeps/I/O from DB transactions) " +
                    "and raise HikariCP maximum-pool-size to handle peak concurrency.";
        }
        if (causeLower.contains("slow query") || causeLower.contains("pagination")) {
            return finding.endpoint() + ": Introduce Spring Data Pageable pagination or add a database index on the lookup column.";
        }
        if (causeLower.contains("route missing")) {
            return finding.endpoint() + ": Align controller mapping path/method or OpenAPI/parameter signature (404 returned under test).";
        }
        return finding.endpoint() + ": Investigate elevated timeouts/errors under concurrency and add circuit/timeout guards.";
    }

    private List<String> buildLimitations(DiscoveryReport discovery) {
        Set<String> limits = new LinkedHashSet<>();
        if (discovery != null) {
            limits.addAll(discovery.limitations());
        }
        limits.add("Root-cause diagnoses from HTTP status codes and p95 latency are suspected heuristics; confirm with SQL EXPLAIN plans, JVM thread dumps, or Hikari metrics.");
        limits.add("Localhost testing excludes real WAN latency, TLS termination overhead, and multi-instance database lock contention.");
        return List.copyOf(limits);
    }
}
