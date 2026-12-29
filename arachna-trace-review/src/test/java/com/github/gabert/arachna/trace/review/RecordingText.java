package com.github.gabert.arachna.trace.review;

import com.github.gabert.arachna.trace.review.recording.Recording;
import com.github.gabert.arachna.trace.review.recording.RecordingReader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Builds recordings in the text format of the stored calls. */
public final class RecordingText {

    private final Map<String, StringBuilder> calls = new LinkedHashMap<>();
    private int sequence;

    /** @param signature e.g. {@code a.b::C.run(int) -> int [public]} */
    public RecordingText enter(String id, String parent, String signature, String received) {
        StringBuilder text = new StringBuilder();
        text.append("TS;").append(1000 + sequence).append("\nMS;").append(signature).append("\nCI;").append(uuid(id));
        if (parent != null) text.append("\nPI;").append(uuid(parent));
        text.append("\nCL;7\nSQ;").append(id).append('|').append(++sequence).append("\nAR;").append(received).append('\n');
        calls.put(id, text);
        return this;
    }

    public RecordingText leave(String id, String kind, String result, String receivedAtExit) {
        StringBuilder text = calls.get(id);
        if (receivedAtExit != null) text.append("AX;").append(receivedAtExit).append('\n');
        text.append("RT;").append(kind).append('\n');
        if (result != null) text.append("RE;").append(result).append('\n');
        text.append("TE;").append(1000 + sequence).append('\n');
        return this;
    }

    public RecordingText raw(String lines) {
        calls.put("raw" + calls.size(), new StringBuilder(lines));
        return this;
    }

    /** Call ids are written as short numbers in the tests. */
    private static UUID uuid(String id) {
        return new UUID(0, Long.parseLong(id));
    }

    public Recording read(Path folder) throws IOException {
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("1.dft"), "VR;1.4\n\n" + String.join("\n", calls.values()));
        return RecordingReader.read(folder);
    }
}
