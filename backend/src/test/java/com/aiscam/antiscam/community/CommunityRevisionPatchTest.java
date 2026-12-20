package com.aiscam.antiscam.community;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CommunityRevisionPatchTest {
    @Test
    void replaysAUniqueChangeAcrossAnUnrelatedParagraphEdit() {
        String base = "原案记录案发于八月。\n原案记载一次转账。";
        String candidate = "原案记录案发于七月。\n原案记载一次转账。";
        String head = "原案记录案发于八月。\n原案记载两次转账。";
        assertEquals("原案记录案发于七月。\n原案记载两次转账。",
                CommunityRevisionPatch.apply(base, candidate, head));
    }

    @Test
    void overlappingAndAmbiguousChangesNeverOverwriteTheHead() {
        String base = "原案记录案发于八月。\n另记一次转账。";
        String candidate = "原案记录案发于七月。\n另记一次转账。";
        assertNull(CommunityRevisionPatch.apply(base, candidate, base.replace("八月", "九月")));
        assertNull(CommunityRevisionPatch.apply(base, candidate, base + "\n原案记录案发于八月。"));
    }
}
