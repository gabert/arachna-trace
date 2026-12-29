package com.github.gabert.arachna.trace.review.recording;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads the {@code .dft} files of the agent's file destination back into call
 * trees. Calls are linked by their recorded IDs, never by their position, so
 * work handed to other threads ends up under the call that started it.
 */
public final class RecordingReader {

    /** Tags the agent must emit for this reader. */
    public static final String REQUIRED_TAGS = "TN,RI,TS,CL,CI,PI,AR,AX,RT,RE,TE,SQ";

    private static final Pattern SIGNATURE =
            Pattern.compile("(?:(.*)::)?([^\\s:]+)\\.([^\\s.(]+)\\((.*)\\) -> .* \\[(.*)]");

    // Exact decimals: 35.00 must not become 35.0 or lose digits.
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .setNodeFactory(JsonNodeFactory.withExactBigDecimals(true));

    private final List<Call> roots = new ArrayList<>();
    private long start = Long.MAX_VALUE;
    private long end;
    private int damaged;

    private RecordingReader() {}

    public static Recording read(Path directory) throws IOException {
        RecordingReader reader = new RecordingReader();
        for (Path run : runs(directory)) reader.readRun(run);
        return new Recording(reader.roots, reader.end == 0 ? 0 : reader.start, reader.end, reader.damaged);
    }

    /** One directory per recorded JVM, oldest first. */
    private static List<Path> runs(Path directory) throws IOException {
        try (Stream<Path> files = Files.walk(directory)) {
            return files.filter(file -> file.toString().endsWith(".dft"))
                    .map(Path::getParent).distinct().sorted().toList();
        }
    }

    private void readRun(Path run) throws IOException {
        Map<String, Entry> entries = new HashMap<>();
        List<Map<String, String>> exits = new ArrayList<>();
        for (Path file : filesOf(run)) {
            for (Map<String, String> event : events(file)) {
                noteTime(event);
                if (event.containsKey("TE")) exits.add(event);
                else addEntry(event, entries);
            }
        }
        for (Map<String, String> exit : exits) {
            Entry entry = entries.get(exit.get("CI"));
            if (entry != null) complete(entry.call, exit);
        }
        roots.addAll(link(entries));
    }

    private static List<Path> filesOf(Path run) throws IOException {
        try (Stream<Path> files = Files.list(run)) {
            return files.filter(file -> file.toString().endsWith(".dft")).sorted().toList();
        }
    }

    /** Every entry starts with a TS line and every exit with a TE line. */
    private static List<Map<String, String>> events(Path file) throws IOException {
        List<Map<String, String>> events = new ArrayList<>();
        Map<String, String> current = null;
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                int separator = line.indexOf(';');
                if (separator < 0) continue;
                String tag = line.substring(0, separator);
                if (tag.equals("TS") || tag.equals("TE")) {
                    current = new LinkedHashMap<>();
                    events.add(current);
                }
                if (current != null) current.put(tag, line.substring(separator + 1));
            }
        }
        return events;
    }

    private void noteTime(Map<String, String> event) {
        String time = event.getOrDefault("TS", event.get("TE"));
        if (time == null || !time.matches("\\d+")) return;
        start = Math.min(start, Long.parseLong(time));
        end = Math.max(end, Long.parseLong(time));
    }

    private void addEntry(Map<String, String> event, Map<String, Entry> entries) throws IOException {
        if (!event.containsKey("MS") || !event.containsKey("CI")) {
            damaged++;
            return;
        }
        try {
            entries.put(event.get("CI"), entry(event));
        } catch (JsonProcessingException cutOff) {
            damaged++;
        }
    }

    private static Entry entry(Map<String, String> event) throws IOException {
        Matcher signature = SIGNATURE.matcher(event.get("MS"));
        if (!signature.matches()) throw new IOException("Unknown signature: " + event.get("MS"));
        String packageName = signature.group(1);
        String className = packageName == null ? signature.group(2) : packageName + "." + signature.group(2);
        Call call = new Call(className, signature.group(3), parameterTypes(signature.group(4)),
                Arrays.asList(signature.group(5).split(" ")).contains("public"),
                Integer.parseInt(event.getOrDefault("CL", "0")), json(event.getOrDefault("AR", "{}")));
        String sequence = event.getOrDefault("SQ", "|0");
        return new Entry(call, event.get("PI"), Long.parseLong(sequence.substring(sequence.indexOf('|') + 1)));
    }

    private static List<String> parameterTypes(String types) {
        if (types.isBlank()) return List.of();
        return Arrays.stream(types.split(", "))
                .map(type -> type.substring(Math.max(type.lastIndexOf(':'), type.lastIndexOf('$')) + 1))
                .toList();
    }

    private void complete(Call call, Map<String, String> exit) throws IOException {
        try {
            if (exit.containsKey("AX")) call.receivedAtExit = json(exit.get("AX"));
            if (exit.containsKey("RE")) call.result = json(exit.get("RE"));
            call.outcome = Call.Outcome.valueOf(exit.getOrDefault("RT", "VOID"));
        } catch (JsonProcessingException | IllegalArgumentException cutOff) {
            damaged++;
        }
    }

    private static List<Call> link(Map<String, Entry> entries) {
        List<Call> roots = new ArrayList<>();
        entries.values().stream().sorted((a, b) -> Long.compare(a.sequence, b.sequence)).forEach(entry -> {
            Entry parent = entries.get(entry.parentId);
            (parent == null ? roots : parent.call.children).add(entry.call);
        });
        return roots;
    }

    private static JsonNode json(String text) throws IOException {
        return JSON.readTree(text);
    }

    private record Entry(Call call, String parentId, long sequence) {}
}
