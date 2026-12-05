package com.launchcheck.service;

import com.launchcheck.ai.AiExplainer;
import com.launchcheck.analysis.VerdictEngine;
import com.launchcheck.discovery.EndpointDiscoveryAgent;
import com.launchcheck.model.BusinessInput;
import com.launchcheck.model.DiscoveryReport;
import com.launchcheck.model.EndpointTarget;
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
    private final EndpointDiscoveryAgent discoveryAgent;
    private final LoadProfileCalculator profileCalculator;
    private final LoadRunner loadRunner;
    private final VerdictEngine verdictEngine;
    private final AiExplainer aiExplainer;
    private final ReportStore reportStore;

    public TestPipelineService(
            TargetGuard targetGuard,
            EndpointDiscoveryAgent discoveryAgent,
            LoadProfileCalculator profileCalculator,
            LoadRunner loadRunner,
            VerdictEngine verdictEngine,
            AiExplainer aiExplainer,
            ReportStore reportStore
    ) {
        this.targetGuard = targetGuard;
        this.discoveryAgent = discoveryAgent;
        this.profileCalculator = profileCalculator;
        this.loadRunner = loadRunner;
        this.verdictEngine = verdictEngine;
        this.aiExplainer = aiExplainer;
        this.reportStore = reportStore;
    }

    /**
     * Pipeline: guard -> discover -> calculate -> run -> evaluate -> explain -> store.
     */
    public TestRun run(BusinessInput input) {
        if (input == null) {
            throw new IllegalArgumentException("BusinessInput must not be null.");
        }
        targetGuard.assertAllowed(input.baseUrl());

        DiscoveryReport discovery = discoveryAgent.discover(
                input.baseUrl(),
                input.sourcePath(),
                input.endpoints()
        );
        List<EndpointTarget> targets = discovery.targets();
        if (targets.isEmpty()) {
            throw new IllegalArgumentException("No testable endpoints were discovered for " + input.baseUrl());
        }

        BusinessInput resolvedInput = new BusinessInput(
                input.baseUrl(),
                input.registeredUsers(),
                input.peakPercent(),
                targets,
                input.sourcePath()
        );

        LoadProfile profile = profileCalculator.calculate(resolvedInput);
        List<StageResult> stageResults = loadRunner.run(resolvedInput.baseUrl(), targets, profile.stages());
        Verdict verdict = verdictEngine.evaluate(stageResults, resolvedInput, profile);
        Explanation explanation = aiExplainer.explain(verdict, profile, discovery);

        TestRun testRun = new TestRun(
                UUID.randomUUID().toString(),
                Instant.now(),
                resolvedInput,
                profile,
                verdict,
                explanation,
                discovery
        );
        reportStore.save(testRun);
        return testRun;
    }
}
