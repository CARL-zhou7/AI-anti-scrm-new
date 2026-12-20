package com.aiscam.antiscam.chat;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigInteger;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChatRiskModelTest {
    private final ObjectMapper json = new ObjectMapper();
    private final ChatRiskModel model = new ChatRiskModel(
            new ChatProcessingConfig(json, "", "", "", "", "", "", "", "", "", false), json);
    private final ChatService.Pair pair = new ChatService.Pair(1, 1, 2, "ACTIVE", 1, BigInteger.TWO);

    @Test
    void accountBoundCallTracksCanProduceAPrivateRiskReport() throws Exception {
        var input = ChatRiskModel.input(pair, List.of(
                new ChatRiskModel.Line(3, 1, 3L, "先付保证金才可以提现。", true),
                new ChatRiskModel.Line(4, 2, 4L, "我现在准备付款。", true)), List.of(), false, List.of());
        var result = model.parse(input, json.readTree("""
                {"outcome":"TARGETED","target":"B","riskType":"FAKE_INVESTMENT","events":[
                  {"ref":"m1","quote":"先付保证金才可以提现","signal":"MONEY_REQUEST"},
                  {"ref":"m2","quote":"我现在准备付款","signal":"ACTION_INTENT"}
                ]}
                """));
        assertEquals("TARGETED", result.outcome());
        assertEquals("B", result.alias());
        assertEquals(50, result.score());
        assertEquals(3L, result.evidence().getFirst().utteranceId());
    }

    @Test
    void masksPrivateValuesWithoutShiftingCodePointOffsets() throws Exception {
        var input = ChatRiskModel.input(pair, List.of(
                new ChatRiskModel.Line(3, 1, null, "https://sample.test/😀 先付保证金。验证码：9999"),
                new ChatRiskModel.Line(4, 2, null, "我先核实")), List.of(), false, List.of());
        assertFalse(input.turns().getFirst().redacted().contains("9999"));
        assertFalse(input.turns().getFirst().redacted().contains("sample.test"));
        var result = model.parse(input, json.readTree("""
                {"outcome":"TARGETED","target":"B","riskType":"OTHER","events":[
                  {"ref":"m1","quote":"先付保证金","signal":"MONEY_REQUEST"}
                ]}
                """));
        var evidence = result.evidence().getFirst();
        String original = "https://sample.test/😀 先付保证金。验证码：9999";
        assertEquals("先付保证金", original.substring(original.offsetByCodePoints(0, evidence.quoteStart()),
                original.offsetByCodePoints(0, evidence.quoteEnd())));
    }

    @Test
    void rejectsInventedAndAmbiguousQuotes() throws Exception {
        var input = ChatRiskModel.input(pair,
                List.of(new ChatRiskModel.Line(3, 1, null, "先付保证金。先付保证金。")), List.of(), false, List.of());
        for (var quote : List.of("从没说过的话", "先付保证金")) {
            var output = json.readTree("""
                    {"outcome":"TARGETED","target":"B","riskType":"OTHER","events":[
                      {"ref":"m1","quote":"%s","signal":"MONEY_REQUEST"}
                    ]}
                    """.formatted(quote));
            assertThrows(ChatRiskModel.Failure.class, () -> model.parse(input, output));
        }
    }

    @Test
    void unavailableEvidenceCannotBecomeAClearResultOrTargetedVoiceOnlyReport() throws Exception {
        var clear = json.readTree("{\"outcome\":\"CLEAR\",\"events\":[]}");
        var text = List.of(new ChatRiskModel.Line(3, 1, null, "教学内容"));
        assertEquals("UNCERTAIN", model.parse(ChatRiskModel.input(pair, text, List.of(), true, List.of()), clear).outcome());
        var voice = ChatRiskModel.input(pair,
                List.of(new ChatRiskModel.Line(3, 1, 12L, "先付保证金。")), List.of(), false, List.of());
        var targeted = json.readTree("""
                {"outcome":"TARGETED","target":"B","riskType":"OTHER","events":[
                  {"ref":"m1","quote":"先付保证金","signal":"MONEY_REQUEST"}
                ]}
                """);
        assertEquals("UNCERTAIN", model.parse(voice, targeted).outcome());
    }

    @Test
    void scoresInSourceOrderEvenWhenProviderReturnsEventsInAnotherOrder() throws Exception {
        var input = ChatRiskModel.input(pair, List.of(
                new ChatRiskModel.Line(3, 1, null, "先付保证金"),
                new ChatRiskModel.Line(4, 1, null, "今天之内办好"),
                new ChatRiskModel.Line(5, 2, null, "我现在准备付款")), List.of(), false, List.of());
        var result = model.parse(input, json.readTree("""
                {"outcome":"TARGETED","target":"B","riskType":"OTHER","events":[
                  {"ref":"m3","quote":"我现在准备付款","signal":"ACTION_INTENT"},
                  {"ref":"m1","quote":"先付保证金","signal":"MONEY_REQUEST"},
                  {"ref":"m2","quote":"今天之内办好","signal":"PRESSURE"}
                ]}
                """));
        assertEquals(List.of(30, 45, 65), result.points().stream().map(ChatAnalysisModels.RiskPoint::score).toList());
    }
}
