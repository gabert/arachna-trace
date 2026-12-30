package com.github.gabert.arachna.trace.review.compare;

import com.github.gabert.arachna.trace.review.compare.Alignment.Pair;
import com.github.gabert.arachna.trace.review.recording.Call;
import com.github.gabert.arachna.trace.review.recording.Recorded;
import com.github.gabert.arachna.trace.review.recording.Recording;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Values such as timestamps that differ even when the same code runs twice.
 * Best learned from two runs of the old code. When there is only one, moments
 * within the recording and random UUIDs are recognised by their form.
 */
public final class Noise {

    private static final Pattern UUID =
            Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
    private static final long CLOCK_TOLERANCE_MILLIS = 60_000;

    private final Set<String> values = new TreeSet<>();
    private final Recording before;
    private final Recording now;

    private Noise(Recording before, Recording now) {
        this.before = before;
        this.now = now;
    }

    /** Learns from two recordings of the same code. */
    public static Noise between(Recording first, Recording second) {
        Noise noise = new Noise(null, null);
        for (Pair<Call> pair : CallPairs.of(first.roots(), second.roots(), Call::methodKey)) {
            noise.learn(pair, new ObjectHistory(), new ObjectHistory());
        }
        return noise;
    }

    /** Recognises noise by its form while the two versions are compared. */
    public static Noise byForm(Recording before, Recording now) {
        return new Noise(before, now);
    }

    boolean contains(Call call, String path, String valueBefore, String valueNow) {
        String name = name(call, path);
        if (values.contains(name)) return true;
        if (before == null || valueBefore == null || valueNow == null || valueBefore.equals(valueNow)) return false;
        boolean noise = UUID.matcher(valueBefore).matches() && UUID.matcher(valueNow).matches()
                || happenedDuring(before, valueBefore) && happenedDuring(now, valueNow);
        if (noise) values.add(name);
        return noise;
    }

    /** For display: "Class.method: path". */
    public Set<String> values() {
        return values;
    }

    private static boolean happenedDuring(Recording recording, String value) {
        long moment = moment(value);
        return moment >= recording.start() - CLOCK_TOLERANCE_MILLIS && moment <= recording.end() + CLOCK_TOLERANCE_MILLIS;
    }

    private static long moment(String value) {
        if (value.matches("\\d{13}")) return Long.parseLong(value);
        if (!value.matches("\\d{4}-\\d{2}-\\d{2}T.*")) return Long.MIN_VALUE;
        try {
            if (value.endsWith("Z")) return Instant.parse(value).toEpochMilli();
            if (value.matches(".*[+-]\\d{2}:\\d{2}(\\[.*])?")) {
                return OffsetDateTime.parse(value.replaceAll("\\[.*]", "")).toInstant().toEpochMilli();
            }
            return LocalDateTime.parse(value).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (DateTimeParseException notAMoment) {
            return Long.MIN_VALUE;
        }
    }

    private void learn(Pair<Call> pair, ObjectHistory objectsFirst, ObjectHistory objectsSecond) {
        Call first = pair.before();
        Call second = pair.now();
        Recorded valuesFirst = first == null ? null : first.values();
        Recorded valuesSecond = second == null ? null : second.values();
        boolean both = first != null && second != null;
        if (both) {
            Facts a = Facts.of(first, valuesFirst, Map.of());
            Facts b = Facts.of(second, valuesSecond, Map.of());
            addDifferences(second, a.received, b.received);
            addDifferences(second, a.left, b.left);
        }
        objectsFirst.enter(valuesFirst);
        objectsSecond.enter(valuesSecond);
        List<Call> none = List.of();
        for (Pair<Call> inner : CallPairs.of(first == null ? none : first.children, second == null ? none : second.children, Call::methodKey)) {
            learn(inner, objectsFirst, objectsSecond);
        }
        Pair<Map<String, String>> changed = ObjectHistory.leave(objectsFirst, valuesFirst, objectsSecond, valuesSecond);
        if (both) addDifferences(second, changed.before(), changed.now());
    }

    private void addDifferences(Call call, Map<String, String> a, Map<String, String> b) {
        a.forEach((path, value) -> {
            if (!Objects.equals(value, b.get(path))) values.add(name(call, path));
        });
        for (String path : b.keySet()) {
            if (!a.containsKey(path)) values.add(name(call, path));
        }
    }

    private static String name(Call call, String path) {
        return call.className.substring(call.className.lastIndexOf('.') + 1) + "." + call.method + ": " + path;
    }
}
