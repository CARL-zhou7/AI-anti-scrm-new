package com.aiscam.antiscam.volunteer.submission;

import java.util.List;

/** Model port for the two private submission checks. Implementations must not log submission text. */
interface CaseCheckModel {
    record Evidence(String type, String quote) {}

    record Content(ContentVerdict verdict, String reason, List<String> quoteRefs) {}

    /**
     * @param round       how many distinct questions this submission chain already issued (0..5)
     * @param answers    answers to the previous round in server question order; skipped/unknown are explicit text
     */
    record Completeness(int stars, List<String> missing, String question) {}

    Content content(String text, List<Evidence> sources);

    Completeness completeness(String text, List<Evidence> sources, List<String> answers, int round);
}
