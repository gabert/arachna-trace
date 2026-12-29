package com.github.gabert.arachna.trace.review;

import com.github.gabert.arachna.trace.review.recording.Recording;
import com.github.gabert.arachna.trace.review.recording.RecordingReader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Builds recordings in the agent's text format. */
public final class RecordingText {

    private final StringBuilder text = new StringBuilder("VR;1.4\n");
    private int sequence;

    /** @param signature e.g. {@code a.b::C.run(int) -> int [public]} */
    public RecordingText enter(String id, String parent, String signature, String received) {
        text.append("TS;").append(1000 + sequence).append("\nMS;").append(signature).append("\nCI;").append(id);
        if (parent != null) text.append("\nPI;").append(parent);
        text.append("\nCL;7\nSQ;").append(id).append('|').append(++sequence).append("\nAR;").append(received).append('\n');
        return this;
    }

    public RecordingText leave(String id, String kind, String result, String receivedAtExit) {
        text.append("TE;").append(1000 + sequence).append("\nCI;").append(id).append("\nRT;").append(kind).append('\n');
        if (result != null) text.append("RE;").append(result).append('\n');
        if (receivedAtExit != null) text.append("AX;").append(receivedAtExit).append('\n');
        return this;
    }

    public RecordingText raw(String line) {
        text.append(line);
        return this;
    }

    public Recording read(Path folder) throws IOException {
        Path run = Files.createDirectories(folder.resolve("SESSION-1"));
        Files.writeString(run.resolve("main.dft"), text);
        return RecordingReader.read(folder);
    }
}
