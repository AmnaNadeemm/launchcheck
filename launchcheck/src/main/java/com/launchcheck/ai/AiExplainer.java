package com.launchcheck.ai;

import com.launchcheck.model.Explanation;
import com.launchcheck.model.LoadProfile;
import com.launchcheck.model.Verdict;

public interface AiExplainer {

    Explanation explain(Verdict verdict, LoadProfile profile);
}
