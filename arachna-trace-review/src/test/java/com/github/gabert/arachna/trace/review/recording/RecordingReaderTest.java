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
        assertEquals("35.00", Values.text(root.received.get("x")));
        assertEquals("36.00", Values.text(root.receivedAtExit().get("x")));
        assertFalse(root.children.get(0).isPublic);
        assertEquals(Call.Outcome.VALUE, root.children.get(0).outcome());
    }

    @Test
    void keepsWhatWasRecordedBeforeTheProgramWasKilled() throws Exception {
        Recording recording = new RecordingText()
                .enter("1", null, "a::C.run() -> void [public]", "{}")
                .raw("TS;1001\nMS;a::C.next(int) -> void [public]\nCI;2\nPI;1\nSQ;2|2\nAR;{\"x\":")
                .read(folder);

        assertEquals(1, recording.damaged());
        assertEquals(Call.Outcome.UNFINISHED, recording.roots().get(0).outcome());
    }
}
