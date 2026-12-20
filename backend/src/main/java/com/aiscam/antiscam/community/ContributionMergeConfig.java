package com.aiscam.antiscam.community;

import com.aiscam.antiscam.agent.LlmClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Production merge model uses the project's existing LLM adapter. Tests override this bean with fakes; there is no
 * local template fallback, because a template concatenation is not an AI merge and must not be recorded as one.
 */
@Configuration
public class ContributionMergeConfig {
    @Bean
    @ConditionalOnMissingBean(ContributionMergeModel.class)
    ContributionMergeModel contributionMergeModel(LlmClient llm, ObjectMapper mapper, CommunityWebSearch search) {
        return new LlmContributionMergeModel(llm, mapper, search);
    }
}
