package com.launchcheck.analysis;

import com.launchcheck.model.StageResult;

public final class Thresholds {

    public static final double P95_LIMIT_MS = 2000.0;
    public static final double ERROR_RATE_LIMIT_PERCENT = 5.0;

    private Thresholds() {
    }

    public static boolean breaches(StageResult result) {
        if (result == null) {
            return false;
        }
        return result.p95Ms() > P95_LIMIT_MS || result.errorRatePercent() > ERROR_RATE_LIMIT_PERCENT;
    }
}
