package com.launchcheck.runner;

import com.launchcheck.model.EndpointTarget;
import com.launchcheck.model.LoadStage;
import com.launchcheck.model.StageResult;

import java.util.List;

public interface LoadRunner {

    List<StageResult> run(String baseUrl, List<EndpointTarget> targets, List<LoadStage> stages);
}
