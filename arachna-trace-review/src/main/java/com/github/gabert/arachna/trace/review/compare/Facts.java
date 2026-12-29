package com.github.gabert.arachna.trace.review.compare;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.gabert.arachna.trace.review.recording.Call;
import com.github.gabert.arachna.trace.review.recording.Recorded;
import com.github.gabert.arachna.trace.review.recording.Values;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * What one call received and what it left behind, as flat "path = value" lists.
 *
 * <p>"Left behind" covers every way a Java method hands out a result: the
 * return value, an exception, and changes to the objects it was given.</p>
 */
final class Facts {

    static final String RETURNS = "returns";
    static final String THROWS = "throws";
    static final String ORDER = "order";
    static final String NOT_RECORDED = "(not recorded)";

    private static final String STEP = " › ";
    private static final String REMOVED = "(removed)";

    final Map<String, String> received;
    final Map<String, String> left;

    private Facts(Map<String, String> received, Map<String, String> left) {
        this.received = received;
        this.left = left;
    }

    static Facts of(Call call) {
        return of(call, call.values(), Map.of());
    }

    /** @param newNames new names of parameters that were renamed */
    static Facts of(Call call, Recorded values, Map<String, String> newNames) {
        if (call == null) return new Facts(Map.of(), Map.of());
        JsonNode entry = rename(values.received(), newNames);
        JsonNode exit = rename(values.receivedAtExit(), newNames);
        Map<String, String> received = new LinkedHashMap<>();
        collect(entry, "", received, Map.of());
        Map<String, String> atExit = new LinkedHashMap<>();
        collect(exit, "", atExit, Map.of());
        Map<String, String> left = new LinkedHashMap<>();
        if (call.failed()) left.put(THROWS, call.errorMessage());
        if (call.outcome() == Call.Outcome.VALUE) collect(values.result(), RETURNS, left, parameterNames(entry));
        atExit.forEach((path, value) -> {
            if (!value.equals(received.get(path))) left.put(path, value);
        });
        for (String path : received.keySet()) {
            if (!atExit.containsKey(path)) left.put(path, REMOVED);
        }
        return new Facts(received, left);
    }

    /** Parameters that exist on one side only are the same ones under a new name, if their number matches. */
    static Map<String, String> renamedParameters(Recorded before, Recorded now) {
        if (before == null || now == null) return Map.of();
        List<String> gone = new ArrayList<>();
        List<String> added = new ArrayList<>();
        before.received().fieldNames().forEachRemaining(name -> { if (!now.received().has(name)) gone.add(name); });
        now.received().fieldNames().forEachRemaining(name -> { if (!before.received().has(name)) added.add(name); });
        if (gone.size() != added.size()) return Map.of();
        Map<String, String> names = new HashMap<>();
        for (int i = 0; i < gone.size(); i++) names.put(gone.get(i), added.get(i));
        return names;
    }

    static boolean isOrder(String path) {
        return path.equals(ORDER) || path.endsWith(STEP + ORDER);
    }

    boolean hasMissingValues() {
        return received.containsValue(NOT_RECORDED) || left.containsValue(NOT_RECORDED);
    }

    private static JsonNode rename(JsonNode parameters, Map<String, String> newNames) {
        if (newNames.isEmpty()) return parameters;
        ObjectNode renamed = JsonNodeFactory.instance.objectNode();
        parameters.fields().forEachRemaining(parameter ->
                renamed.set(newNames.getOrDefault(parameter.getKey(), parameter.getKey()), parameter.getValue()));
        return renamed;
    }

    /** Lets a returned object that came in as a parameter be shown as just that. */
    private static Map<Long, String> parameterNames(JsonNode parameters) {
        Map<Long, String> names = new HashMap<>();
        parameters.fields().forEachRemaining(parameter -> {
            long id = Values.objectId(parameter.getValue());
            if (id != 0) names.putIfAbsent(id, parameter.getKey());
        });
        return names;
    }

    private static void collect(JsonNode value, String path, Map<String, String> facts, Map<Long, String> known) {
        if (value == null || value.isValueNode()) {
            facts.put(path, Values.text(value));
        } else if (Values.isMissing(value)) {
            facts.put(path, NOT_RECORDED);
        } else if (known.containsKey(Values.objectId(value))) {
            facts.put(path, "same object as " + known.get(Values.objectId(value)));
        } else if (Values.elements(value) != null) {
            collectElements(value, path, facts, known);
        } else if (!Values.isRepeat(value)) {
            Iterator<Map.Entry<String, JsonNode>> fields = value.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                if (!field.getKey().equals("__meta__")) {
                    collect(field.getValue(), step(path, field.getKey()), facts, known);
                }
            }
        }
    }

    private static void collectElements(JsonNode list, String path, Map<String, String> facts, Map<Long, String> known) {
        JsonNode elements = Values.elements(list);
        // Hash based sets have no order of their own; it can differ between two equal runs.
        boolean unordered = Values.className(list).contains("Hash") && !Values.className(list).contains("Linked");
        if (elements.isEmpty()) {
            facts.put(path, "(empty)");
        } else if (allSimple(elements)) {
            List<String> texts = new ArrayList<>();
            elements.forEach(element -> texts.add(Values.text(element)));
            facts.put(path, String.join(", ", unordered ? new TreeSet<>(texts) : texts));
        } else {
            List<String> names = Values.elementNames(elements);
            if (names != null && names.size() > 1 && !unordered) facts.put(step(path, ORDER), String.join(", ", names));
            for (int i = 0; i < elements.size(); i++) {
                collect(elements.get(i), step(path, names == null ? "#" + (i + 1) : names.get(i)), facts, known);
            }
        }
    }

    private static boolean allSimple(JsonNode elements) {
        for (JsonNode element : elements) {
            if (!element.isValueNode()) return false;
        }
        return true;
    }

    private static String step(String path, String name) {
        return path.isEmpty() ? name : path + STEP + name;
    }
}
