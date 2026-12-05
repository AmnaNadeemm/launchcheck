package com.launchcheck.analysis;

import com.launchcheck.model.EndpointTarget;
import com.launchcheck.model.StageResult;
import org.springframework.stereotype.Component;

@Component
public class ImpactScorer {

    /**
     * Formula: (errorRate% * 2 + min(p95/100, 50)) * weight
     */
    public int score(StageResult result, EndpointTarget target) {
        if (result == null) {
            return 0;
        }
        int weight = target == null ? 1 : Math.max(1, target.weight());
        double latencyComponent = Math.min(result.p95Ms() / 100.0, 50.0);
        double raw = (result.errorRatePercent() * 2.0 + latencyComponent) * weight;
        return (int) Math.round(raw);
    }
}
