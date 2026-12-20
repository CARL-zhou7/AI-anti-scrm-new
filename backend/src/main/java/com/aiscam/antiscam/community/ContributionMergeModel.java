package com.aiscam.antiscam.community;

import java.util.List;

/** The only model boundary of module 2: it receives authorized, redacted material and returns draft proposals. */
public interface ContributionMergeModel {
    record Input(long topicId, long caseVersionId, String category, String caseText,
                 List<CommunityViews.Source> evidence, String contributionText, List<String> requestedRefs,
                 Long baseReviewId, boolean moderationApproved, String intent, String editedText) {
        public Input(long topicId, long caseVersionId, String category, String caseText,
                     List<CommunityViews.Source> evidence, String contributionText, List<String> requestedRefs,
                     Long baseReviewId, boolean moderationApproved) {
            this(topicId, caseVersionId, category, caseText, evidence, contributionText, requestedRefs,
                    baseReviewId, moderationApproved, "AMEND", null);
        }
        public Input(long topicId, long caseVersionId, String category, String caseText,
                     List<CommunityViews.Source> evidence, String contributionText, List<String> requestedRefs) {
            this(topicId, caseVersionId, category, caseText, evidence, contributionText, requestedRefs, null, false);
        }
        public Input(long topicId, long caseVersionId, String category, String caseText,
                     List<CommunityViews.Source> evidence, String contributionText, List<String> requestedRefs, Long baseReviewId) {
            this(topicId, caseVersionId, category, caseText, evidence, contributionText, requestedRefs, baseReviewId, false);
        }
    }

    record Assessment(String verification, String summary, List<String> disputes,
                      List<CommunityViews.Source> webSources, boolean webSearched,
                      String baseReviewId, String searchStatus) {
        public Assessment(String verification, String summary, List<String> disputes,
                          List<CommunityViews.Source> webSources, boolean webSearched, String baseReviewId) {
            this(verification, summary, disputes, webSources, webSearched, baseReviewId, null);
        }
        public Assessment {
            if (searchStatus == null) searchStatus = webSearched
                    ? (webSources.isEmpty() ? "NO_RESULTS" : "COMPLETED") : "NOT_REQUESTED";
        }
        static Assessment unverified() {
            return new Assessment("UNVERIFIED", "尚无独立核验结论，请成员核对依据后投票。", List.of(), List.of(), false, null);
        }
    }

    record Draft(String kind, String scope, String directionKey, String mergedText,
                 List<CommunityViews.Source> evidence, List<CommunityViews.DiffView> diff, String effect,
                 List<String> applicableModes, Assessment assessment) {
        public Draft(String kind, String scope, String directionKey, String mergedText,
                     List<CommunityViews.Source> evidence, List<CommunityViews.DiffView> diff, String effect,
                     List<String> applicableModes) {
            this(kind, scope, directionKey, mergedText, evidence, diff, effect, applicableModes, Assessment.unverified());
        }
    }

    List<Draft> merge(Input input);
}
