package com.github.gabert.arachna.trace.review.recording;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.github.gabert.arachna.trace.processor.ParsedCall;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/** Reads the stored calls of {@link CallFile} back into call trees. */
public final class RecordingReader {

    /** Tags the agent must emit for this reader. */
    public static final String REQUIRED_TAGS = "TN,RI,TS,CL,CI,PI,AR,AX,RT,RE,TE,SQ,CS";

    private static final Set<String> VALUES = Set.of("AR", "AX", "RE");

    private final List<CallTree> trees = new ArrayList<>();
    private final List<ValueFile> files = new ArrayList<>();
    private int damaged;

    private RecordingReader() {}

    public static Recording read(Path directory) throws IOException {
        RecordingReader reader = new RecordingReader();
        for (Path run : runs(directory)) reader.readRun(run);
        return CallTree.recording(reader.trees, reader.damaged, reader.files);
    }

    /** One file per recorded JVM, oldest first. */
    private static List<Path> runs(Path directory) throws IOException {
        try (Stream<Path> files = Files.walk(directory)) {
            return files.filter(file -> file.toString().endsWith(CallFile.ENDING)).sorted().toList();
        }
    }

    /** Every call starts with a TS line. */
    private void readRun(Path run) throws IOException {
        CallTree tree = new CallTree();
        ValueFile file = ValueFile.open(run);
        trees.add(tree);
        files.add(file);
        Map<String, String> call = null;
        long start = 0;
        long end = 0;
        try (LineReader lines = new LineReader(run)) {
            for (byte[] line = lines.read(); line != null; line = lines.read()) {
                if (line.length < 3 || line[2] != ';') continue;
                String tag = new String(line, 0, 2, StandardCharsets.US_ASCII);
                if (tag.equals("TS")) {
                    if (call != null) addCall(tree, call, file, start, (int) (end - start));
                    call = new HashMap<>();
                    start = lines.position();
                }
                if (call == null) continue;
                if (!VALUES.contains(tag)) call.put(tag, new String(line, 3, line.length - 3, StandardCharsets.UTF_8));
                end = lines.position();
            }
        }
        if (call != null) addCall(tree, call, file, start, (int) (end - start));
    }

    private void addCall(CallTree tree, Map<String, String> call, ValueFile file, long position, int length) throws IOException {
        if (!call.containsKey("MS") || !call.containsKey("CI")) {
            damaged++;
            return;
        }
        for (String tag : List.of("TS", "TE")) {
            if (call.containsKey(tag)) tree.noteTime(Long.parseLong(call.get(tag)));
        }
        UUID id = UUID.fromString(call.get("CI"));
        String sequence = call.getOrDefault("SQ", "|0");
        String codeSource = call.getOrDefault("CS", "|");
        codeSource = codeSource.substring(codeSource.indexOf('|') + 1);
        tree.add(id, call.containsKey("PI") ? UUID.fromString(call.get("PI")) : null, Long.parseLong(call.getOrDefault("TS", "0")),
                Long.parseLong(sequence.substring(sequence.indexOf('|') + 1)), call.get("MS"),
                Integer.parseInt(call.getOrDefault("CL", "0")), call.getOrDefault("RT", ParsedCall.UNFINISHED), codeSource);
        try {
            tree.setValues(id, file, position, file.read(position, length));
        } catch (JsonProcessingException cutOff) {
            damaged++;
        }
    }
}
