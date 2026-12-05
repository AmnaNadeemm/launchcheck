package com.launchcheck.profile;

import com.launchcheck.model.BusinessInput;
import com.launchcheck.model.LoadProfile;
import com.launchcheck.model.LoadStage;
import com.launchcheck.safety.TargetGuard;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
public class LoadProfileCalculator {

    private static final int[] STAGE_PERCENTAGES = {10, 25, 50, 100, 150, 200};
    private static final int STAGE_DURATION_SECONDS = 10;

    private final TargetGuard targetGuard;

    public LoadProfileCalculator() {
        this(new TargetGuard());
    }

    public LoadProfileCalculator(TargetGuard targetGuard) {
        this.targetGuard = targetGuard;
    }

    public LoadProfile calculate(BusinessInput input) {
        if (input == null) {
            throw new IllegalArgumentException("BusinessInput must not be null.");
        }
        if (input.registeredUsers() <= 0) {
            throw new IllegalArgumentException("registeredUsers must be positive.");
        }
        if (input.peakPercent() <= 0) {
            throw new IllegalArgumentException("peakPercent must be positive.");
        }

        int expectedConcurrent = (int) Math.max(
                1,
                Math.round(input.registeredUsers() * input.peakPercent() / 100.0)
        );

        boolean capped = false;
        List<LoadStage> stages = new ArrayList<>(STAGE_PERCENTAGES.length);
        for (int pct : STAGE_PERCENTAGES) {
            int rawUsers = (int) Math.max(1, Math.round(expectedConcurrent * pct / 100.0));
            int boundedUsers = targetGuard.capConcurrentUsers(rawUsers);
            if (boundedUsers < rawUsers) {
                capped = true;
            }
            stages.add(new LoadStage(pct + "%", pct, boundedUsers, STAGE_DURATION_SECONDS));
        }

        String formulaText = String.format(
                "expectedConcurrent = max(1, round(%d × %.2f%% / 100)) = %d concurrent users. " +
                        "Stages run at 10%%, 25%%, 50%%, 100%%, 150%%, and 200%% of expectedConcurrent " +
                        "(%ds per stage, capped at %d users%s).",
                input.registeredUsers(),
                input.peakPercent(),
                expectedConcurrent,
                STAGE_DURATION_SECONDS,
                TargetGuard.MAX_CONCURRENT_USERS,
                capped ? " — cap applied" : ""
        );

        return new LoadProfile(expectedConcurrent, stages, formulaText);
    }
}
