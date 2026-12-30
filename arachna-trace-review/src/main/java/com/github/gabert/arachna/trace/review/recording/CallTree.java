package com.github.gabert.arachna.trace.review.recording;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Puts the calls of one JVM together, wherever they were stored. Calls are
 * linked by their recorded IDs, never by their position, so work handed to
 * other threads ends up under the call that started it.
 */
public final class CallTree {

    private static final Pattern SIGNATURE =
            Pattern.compile("(?:(.*)::)?([^\\s:]+)\\.([^\\s.(]+)\\((.*)\\) -> .* \\[(.*)]");

    private final Map<UUID, Entry> entries = new HashMap<>();
    private final Map<String, Call.Method> methods = new HashMap<>();
    /** Each location once, because every call names one. */
    private final Map<String, String> codeSources = new HashMap<>();
    private long start = Long.MAX_VALUE;
    private long end;

    /**
     * @param parent     null for an outermost call
     * @param startedAt  in milliseconds since 1970, 0 when unknown
     * @param outcome    how the call ended, with the names used by the processor
     * @param codeSource where the class was loaded from, empty when unknown
     */
    public void add(UUID id, UUID parent, long startedAt, long sequence, String signature, int callerLine, String outcome,
                    String codeSource) throws IOException {
        Call.Method method = methods.get(signature);
        if (method == null) methods.put(signature, method = method(signature));
        entries.put(id, new Entry(new Call(method, startedAt, sequence, callerLine, Call.Outcome.valueOf(outcome),
                codeSources.computeIfAbsent(codeSource, source -> source)), parent));
    }

    /** Lines AR, AX and RE of the call, as they are at this place of the file. */
    public void setValues(UUID id, ValueFile file, long position, byte[] lines) throws IOException {
        Entry entry = entries.get(id);
        if (entry != null) entry.call.setValues(file, position, lines.length, Recorded.read(lines));
    }

    public void noteTime(long moment) {
        start = Math.min(start, moment);
        end = Math.max(end, moment);
    }

    public int size() {
        return entries.size();
    }

    /** The outermost calls of all trees, one tree after the other. */
    public static Recording recording(List<CallTree> trees, int damaged, List<ValueFile> files) {
        List<Call> roots = new ArrayList<>();
        long start = Long.MAX_VALUE;
        long end = 0;
        for (CallTree tree : trees) {
            roots.addAll(tree.link());
            start = Math.min(start, tree.start);
            end = Math.max(end, tree.end);
        }
        return new Recording(roots, end == 0 ? 0 : start, end, damaged, files);
    }

    private List<Call> link() {
        List<Call> roots = new ArrayList<>();
        entries.values().stream().sorted(Comparator.comparingLong((Entry entry) -> entry.call.sequence)).forEach(entry -> {
            Entry parent = entry.parent == null ? null : entries.get(entry.parent);
            (parent == null ? roots : parent.call.children).add(entry.call);
        });
        entries.clear();
        return roots;
    }

    private static Call.Method method(String text) throws IOException {
        Matcher signature = SIGNATURE.matcher(text);
        if (!signature.matches()) throw new IOException("Unknown signature: " + text);
        String packageName = signature.group(1);
        String className = packageName == null ? signature.group(2) : packageName + "." + signature.group(2);
        List<String> types = parameterTypes(signature.group(4));
        return new Call.Method(className, signature.group(3), types,
                Arrays.asList(signature.group(5).split(" ")).contains("public"),
                className + "." + signature.group(3) + "(" + String.join(",", types) + ")");
    }

    /** Simple names of the erased types. */
    private static List<String> parameterTypes(String types) {
        if (types.isBlank()) return List.of();
        return Arrays.stream(types.split(", "))
                .map(type -> type.substring(Math.max(type.lastIndexOf(':'), type.lastIndexOf('$')) + 1))
                .toList();
    }

    private record Entry(Call call, UUID parent) {}
}
