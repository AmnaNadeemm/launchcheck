package com.launchcheck.service;

import com.launchcheck.ai.AiExplainer;
import com.launchcheck.analysis.VerdictEngine;
import com.launchcheck.model.BusinessInput;
import com.launchcheck.model.Explanation;
import com.launchcheck.model.LoadProfile;
import com.launchcheck.model.StageResult;
import com.launchcheck.model.TestRun;
import com.launchcheck.model.Verdict;
import com.launchcheck.profile.LoadProfileCalculator;
import com.launchcheck.runner.LoadRunner;
import com.launchcheck.safety.TargetGuard;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class TestPipelineService {

    private final TargetGuard targetGuard;
    private final LoadProfileCalculator profileCalculator;
    private final LoadRunner loadRunner;
    private final VerdictEngine verdictEngine;
    private final AiExplainer aiExplainer;
    private final ReportStore reportStore;

    public TestPipelineService(
            TargetGuard targetGuard,
            LoadProfileCalculator profileCalculator,
            LoadRunner loadRunner,
            VerdictEngine verdictEngine,
            AiExplainer aiExplainer,
            ReportStore reportStore
    ) {
        this.targetGuard = targetGuard;
        this.profileCalculator = profileCalculator;
        this.loadRunner = loadRunner;
        this.verdictEngine = verdictEngine;
        this.aiExplainer = aiExplainer;
        this.reportStore = reportStore;
    }

    /**
     * Pipeline: guard -> calculate -> run -> evaluate -> explain -> store.
     */
    public TestRun run(BusinessInput input) {
        if (input == null) {
            throw new IllegalArgumentException("BusinessInput must not be null.");
        }
        targetGuard.assertAllowed(input.baseUrl());
        if (input.endpoints() == null || input.endpoints().isEmpty()) {
            throw new IllegalArgumentException("At least one endpoint target is required.");
        }

        LoadProfile profile = profileCalculator.calculate(input);
        List<StageResult> stageResults = loadRunner.run(input.baseUrl(), input.endpoints(), profile.stages());
        Verdict verdict = verdictEngine.evaluate(stageResults, input, profile);
        Explanation explanation = aiExplainer.explain(verdict, profile);

        TestRun testRun = new TestRun(
                UUID.randomUUID().toString(),
                Instant.now(),
                input,
                profile,
                verdict,
                explanation
        );
        reportStore.save(testRun);
        return testRun;
    }
}
