package com.launchcheck.ai;

import com.launchcheck.model.DiscoveryReport;
import com.launchcheck.model.Explanation;
import com.launchcheck.model.LoadProfile;
import com.launchcheck.model.Verdict;

public interface AiExplainer {

    Explanation explain(Verdict verdict, LoadProfile profile);

    default Explanation explain(Verdict verdict, LoadProfile profile, DiscoveryReport discovery) {
        return explain(verdict, profile);
    }
}
