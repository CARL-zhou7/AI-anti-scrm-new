package com.aiscam.antiscam.community;

import java.util.List;

/** The only model boundary of module 2: it receives authorized, redacted material and returns draft proposals. */
public interface ContributionMergeModel {
    record Input(long topicId, long caseVersionId, String category, String caseText,
                 List<CommunityViews.Source> evidence, String contributionText, List<String> requestedRefs) {}

    record Draft(String kind, String scope, String directionKey, String mergedText,
                 List<CommunityViews.Source> evidence, List<CommunityViews.DiffView> diff, String effect,
                 List<String> applicableModes) {}

    List<Draft> merge(Input input);
}
