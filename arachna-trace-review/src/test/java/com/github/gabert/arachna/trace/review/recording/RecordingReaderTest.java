package com.github.gabert.arachna.trace.review.recording;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.gabert.arachna.trace.review.RecordingText;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

class RecordingReaderTest {

    @TempDir
    Path folder;

    @Test
    void linksCallsAndReadsSignatures() throws Exception {
        Recording recording = new RecordingText()
                .enter("1", null, "a.b::C.run(java.util::Map, a.b::Outer$Inner, int[]) -> void [public static]", "{\"x\":35.00}")
                .enter("2", "1", "a.b::C.step() -> int [private]", "{}")
                .leave("2", "VALUE", "5", null)
                .leave("1", "VOID", null, "{\"x\":36.00}")
                .read(folder);

        Call root = recording.roots().get(0);
        assertEquals(1, recording.roots().size());
        assertEquals("a.b.C.run(Map,Inner,int[])", root.methodKey());
        assertTrue(root.isPublic);
        assertEquals(1000, root.startedAt);
        assertEquals(1001, root.children.get(0).startedAt);
        assertEquals("35.00", Values.text(root.values().received().get("x")));
        assertEquals("36.00", Values.text(root.values().receivedAtExit().get("x")));
        assertFalse(root.children.get(0).isPublic);
        assertEquals(Call.Outcome.VALUE, root.children.get(0).outcome());
    }

    @Test
    void keepsWhatWasRecordedBeforeTheProgramWasKilled() throws Exception {
        Recording recording = new RecordingText()
                .enter("1", null, "a::C.run() -> void [public]", "{}")
                .raw("TS;1001\nMS;a::C.next(int) -> void [public]\nCI;00000000-0000-0000-0000-000000000002\nPI;00000000-0000-0000-0000-000000000001\nSQ;2|2\nAR;{\"x\":")
                .read(folder);

        assertEquals(1, recording.damaged());
        assertEquals(Call.Outcome.UNFINISHED, recording.roots().get(0).outcome());
    }

    @Test
    void findsValuesThatAreLongerThanAnyBuffer() throws Exception {
        String text = "ľ".repeat(700_000);
        Recording recording = new RecordingText()
                .enter("1", null, "a::C.run(java.lang::String) -> java.lang::String [public]", "{\"x\":\"" + text + "\"}")
                .leave("1", "VALUE", "\"" + text + "!\"", null)
                .enter("2", null, "a::C.run(java.lang::String) -> java.lang::String [public]", "{\"x\":\"next\"}")
                .leave("2", "VALUE", "\"last\"", null)
                .read(folder);

        assertEquals(text, recording.roots().get(0).values().received().get("x").asText());
        assertEquals(text + "!", recording.roots().get(0).values().result().asText());
        assertEquals("last", recording.roots().get(1).values().result().asText());
        assertTrue(recording.roots().get(0).resultText().length() < 10_000);
        recording.close();
    }

    @Test
    void namesReturnedObjectsByClassAndIdentity() throws Exception {
        String claim = "{\"__meta__\":{\"id\":770,\"class\":\"a.b.Outer$Claim\"},\"number\":\"CLM-1\"}";
        try (Recording recording = new RecordingText().enter("1", null, "a::C.load() -> a::Claim [public]", "{}").leave("1", "VALUE", claim, null)
                .enter("2", null, "a::C.count() -> int [public]", "{}").leave("2", "VALUE", "5", null).read(folder.resolve("objects"))) {
            assertEquals("Claim", recording.roots().get(0).resultText());
            assertEquals(770, recording.roots().get(0).resultId());
            assertEquals("5", recording.roots().get(1).resultText());
            assertEquals(0, recording.roots().get(1).resultId());
        }
    }
}
