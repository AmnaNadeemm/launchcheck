package com.launchcheck.analysis;

import com.launchcheck.model.StageResult;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class BreakingPointDetector {

    /**
     * Returns the lowest concurrent user count at which any endpoint crosses a threshold,
     * or -1 if no stage crosses a threshold.
     */
    public int find(List<StageResult> results) {
        if (results == null || results.isEmpty()) {
            return -1;
        }
        return results.stream()
                .filter(Thresholds::breaches)
                .mapToInt(StageResult::concurrentUsers)
                .min()
                .orElse(-1);
    }
}
