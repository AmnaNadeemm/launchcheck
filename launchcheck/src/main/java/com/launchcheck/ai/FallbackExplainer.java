package com.launchcheck.ai;

import com.launchcheck.model.Explanation;
import com.launchcheck.model.Finding;
import com.launchcheck.model.LoadProfile;
import com.launchcheck.model.Verdict;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
public class FallbackExplainer implements AiExplainer {

    @Override
    public Explanation explain(Verdict verdict, LoadProfile profile) {
        if (verdict == null) {
            return new Explanation(
                    "[OBSERVED] No verdict data was available to summarize.",
                    List.of(),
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

        List<String> fixPrompts = new ArrayList<>();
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
                }
            }
        }

        if (fixPrompts.isEmpty()) {
            fixPrompts.add("All tested endpoints stayed within p95 <= 2000ms and error rate <= 5%. " +
                    "Continue monitoring production latency and connection pool metrics.");
        }

        return new Explanation(summary.toString(), fixPrompts, "fallback");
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
}
