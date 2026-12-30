package com.github.gabert.arachna.trace.review.recording;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/** Reads the recorded JSON form of Java values. */
public final class Values {

    private static final List<String> NAMING_FIELDS = List.of("title", "name", "code", "number", "key", "id");
    private static final int SUMMARY_LIMIT = 44;

    private Values() {}

    public static String text(JsonNode value) {
        if (value == null || value.isNull()) return "null";
        if (value.isBigDecimal()) {
            BigDecimal number = value.decimalValue();
            return Math.abs(number.scale()) < 40 ? number.toPlainString() : number.toString();
        }
        return value.asText();
    }

    /** Recorded identity of an object, 0 when it has none. */
    public static long objectId(JsonNode value) {
        return value != null && value.isObject() ? value.path("__meta__").path("id").asLong(0) : 0;
    }

    public static String className(JsonNode value) {
        return value.path("__meta__").path("class").asText("");
    }

    /** Without package and enclosing class; empty when it was not recorded. */
    public static String simpleClassName(JsonNode value) {
        String name = className(value);
        return name.substring(Math.max(name.lastIndexOf('.'), name.lastIndexOf('$')) + 1);
    }

    /** The agent replaces values it cannot capture by a marker. */
    public static boolean isMissing(JsonNode value) {
        return value.path("__unreadable").asBoolean() || value.path("__truncated").asBoolean();
    }

    public static boolean isRepeat(JsonNode value) {
        return value.path("cycle_ref").asBoolean();
    }

    /** Identity of the object that was recorded in full at another place of the same value. */
    public static long repeatedId(JsonNode repeat) {
        return repeat.path("ref_id").asLong(0);
    }

    /** Hash based sets have no order of their own; it can differ between two equal runs. */
    public static boolean isUnordered(JsonNode collection) {
        return className(collection).contains("Hash") && !className(collection).contains("Linked");
    }

    /** Recorded elements of a list, set or array, or null for anything else. */
    public static JsonNode elements(JsonNode value) {
        if (value.isArray()) return value;
        JsonNode items = value.get("items");
        return items != null && items.isArray() && value.size() == 2 && value.has("__meta__") ? items : null;
    }

    /**
     * Names for the elements of a list, so that an element is still recognised
     * after the list was reordered. Null when no field tells them apart.
     */
    public static List<String> elementNames(JsonNode elements) {
        if (elements.isEmpty()) return null;
        List<String> candidates = new ArrayList<>(NAMING_FIELDS);
        elements.get(0).fieldNames().forEachRemaining(field -> {
            if (field.endsWith("Id") || field.endsWith("Code") || field.endsWith("Number")) candidates.add(field);
        });
        for (String field : candidates) {
            List<String> names = new ArrayList<>();
            for (JsonNode element : elements) {
                JsonNode name = element.get(field);
                if (name == null || name.isNull() || !name.isValueNode() || names.contains(text(name))) break;
                names.add(text(name));
            }
            if (names.size() == elements.size()) return names;
        }
        return null;
    }

    static String summarize(JsonNode parameters) {
        List<String> parts = new ArrayList<>();
        for (JsonNode parameter : parameters) {
            String part = parameter.isValueNode() ? text(parameter) : nameOf(parameter);
            if (part != null && !part.isEmpty()) parts.add(part);
        }
        String summary = String.join(", ", parts);
        return summary.length() <= SUMMARY_LIMIT ? summary : summary.substring(0, SUMMARY_LIMIT - 1) + "…";
    }

    /** What a person would call the object: its title, number or the like. Null when it has nothing of that kind. */
    public static String nameOf(JsonNode object) {
        for (String field : NAMING_FIELDS) {
            JsonNode name = object.get(field);
            if (name != null && name.isValueNode() && !name.isNull()) return text(name);
        }
        return null;
    }
}
