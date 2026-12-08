package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.common.error.ApiException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CaseInputTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final ObjectNode body = mapper.createObjectNode().put("text", "教学样本")
            .put("requestKey", "dbcad60c-f193-4a66-8d59-8c91aef4f619").put("category", "TASK_REBATE")
            .set("sources", mapper.createArrayNode());

    @Test
    void preservesUnknownInheritanceClearAndZeroWithoutMutatingThePreviousVersion() {
        var topic = new CaseTopic(7, "TASK_REBATE", Instant.EPOCH);
        topic.id = 12L;
        var first = new CaseVersion(topic, null, CaseInput.parse(body, false), Instant.EPOCH);
        assertNull(first.reportedAmountYuan);
        body.put("reportedAmountYuan", 4294967295L);
        var known = new CaseVersion(topic, null, CaseInput.parse(body, false), Instant.EPOCH);
        topic.currentDraftId = 21L;
        body.remove("category");
        body.remove("reportedAmountYuan");
        body.put("baseVersionId", "21").putArray("answers");
        var inherited = CaseInput.parse(body, true);
        var clear = CaseInput.parse(body.putNull("reportedAmountYuan"), true);
        var zero = CaseInput.parse(body.put("reportedAmountYuan", 0), true);
        assertEquals(4294967295L, new CaseVersion(topic, known, inherited, Instant.EPOCH).reportedAmountYuan);
        assertNull(new CaseVersion(topic, known, clear, Instant.EPOCH).reportedAmountYuan);
        assertEquals(0L, new CaseVersion(topic, known, zero, Instant.EPOCH).reportedAmountYuan);
        assertEquals(4294967295L, known.reportedAmountYuan);
        assertFalse(Arrays.equals(inherited.fingerprint(mapper), clear.fingerprint(mapper)));
        assertFalse(Arrays.equals(zero.fingerprint(mapper), clear.fingerprint(mapper)));
    }

    @Test
    void acceptsAShortAiExtractedScenarioName() {
        body.put("category", "冒充公检法诈骗");
        var input = CaseInput.parse(body, false);
        assertEquals("冒充公检法诈骗", input.category());
    }

    @Test
    void hashesSourceContentsIndependentlyOfJsonFieldOrderAndRejectsForeignIds() {
        var source = body.putArray("sources").addObject().put("type", "LINK").put("quote", "摘录").put("locator", "甲");
        byte[] hash = CaseInput.parse(body, false).fingerprint(mapper);
        source.remove("type");
        source.put("type", "LINK");
        assertArrayEquals(hash, CaseInput.parse(body, false).fingerprint(mapper));
        source.put("locator", "乙");
        assertFalse(Arrays.equals(hash, CaseInput.parse(body, false).fingerprint(mapper)));
        source.put("id", "8");
        assertThrows(ApiException.class, () -> CaseInput.parse(body, false));
    }
}
