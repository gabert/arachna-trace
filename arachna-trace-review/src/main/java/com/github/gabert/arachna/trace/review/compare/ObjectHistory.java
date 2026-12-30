package com.github.gabert.arachna.trace.review.compare;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.gabert.arachna.trace.review.compare.Alignment.Pair;
import com.github.gabert.arachna.trace.review.recording.Recorded;
import com.github.gabert.arachna.trace.review.recording.Values;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Follows the objects of one request by their recorded identity, to find out
 * which method changed an object that it neither received nor returned, for
 * example one that it loaded from the database.
 *
 * <p>An object is seen whenever a call receives or returns it. If it is not the
 * same as the last time, it was changed in between. The change belongs to the
 * innermost call that was running during all of that time.</p>
 *
 * <p>The calls have to be entered and left in the order in which they ran.</p>
 */
final class ObjectHistory {

    /** A field of a named object, for example the payout of "Claim CLM-1004". */
    private record Field(String object, String name) {
        String path() {
            return object + " › " + name;
        }
    }

    /** What a field contains: texts, and the identities of other objects. */
    private record Content(List<Object> parts) {}

    private static final class Running {
        final Running caller;
        boolean ended;
        /** Objects the call received or returned. */
        final Set<Long> handedOver = new HashSet<>();
        /** Contents before the first change, by object and field. */
        final Map<Long, Map<String, Content>> original = new LinkedHashMap<>();

        Running(Running caller) {
            this.caller = caller;
        }
    }

    private static final class Seen {
        String name;
        final Map<String, Content> fields = new LinkedHashMap<>();
        /** The call that went on running after the object was seen. */
        Running next;
    }

    private static final Content REMOVED = new Content(List.of("(removed)"));
    /** Stands for an object that is not loaded yet. Loading it is no change. */
    private static final String PROXY = "<proxy>";

    private final Map<Long, Seen> objects = new HashMap<>();
    /** The object that was seen last under a name. */
    private final Map<String, Seen> byName = new HashMap<>();
    private Running running;

    /** @param values of the call that starts now; null when it exists only in the other run */
    void enter(Recorded values) {
        if (values == null) return;
        Running call = new Running(running);
        look(values.received(), call, call);
        running = call;
    }

    /**
     * Ends the running calls of both runs. Returns the objects that were changed inside of at least one of them,
     * as "path = value at the end". A value that only one run changed is compared with the unchanged one.
     *
     * @param valuesBefore null when the call exists only in the new run, and the other way round
     */
    static Pair<Map<String, String>> leave(ObjectHistory before, Recorded valuesBefore, ObjectHistory now, Recorded valuesNow) {
        Map<Field, String> changedBefore = before.leave(valuesBefore);
        Map<Field, String> changedNow = now.leave(valuesNow);
        if (valuesBefore != null && valuesNow != null) {
            Set<Field> onlyBefore = new HashSet<>(changedBefore.keySet());
            onlyBefore.removeAll(changedNow.keySet());
            before.addUnchanged(changedNow.keySet(), changedBefore);
            now.addUnchanged(onlyBefore, changedNow);
        }
        return new Pair<>(paths(changedBefore), paths(changedNow));
    }

    private static Map<String, String> paths(Map<Field, String> values) {
        Map<String, String> paths = new LinkedHashMap<>();
        values.forEach((field, value) -> paths.put(field.path(), value));
        return paths;
    }

    private Map<Field, String> leave(Recorded values) {
        if (values == null) return Map.of();
        Running call = running;
        look(values.receivedAtExit(), call, call.caller);
        look(values.result(), call, call.caller);
        call.ended = true;
        running = call.caller;

        Map<Field, String> changed = new LinkedHashMap<>();
        call.original.forEach((id, fields) -> {
            if (call.handedOver.contains(id)) return;
            Seen object = objects.get(id);
            fields.forEach((name, original) -> {
                Content last = object.fields.get(name);
                if (!last.equals(original)) changed.put(new Field(object.name, name), text(last));
            });
        });
        return changed;
    }

    private void addUnchanged(Set<Field> wanted, Map<Field, String> changed) {
        for (Field field : wanted) {
            if (changed.containsKey(field)) continue;
            Seen object = byName.get(field.object());
            Content content = object == null ? null : object.fields.get(field.name());
            if (content != null) changed.put(field, text(content));
        }
    }

    /**
     * @param call the call that receives or returns the value
     * @param next the call that runs from now on
     */
    private void look(JsonNode value, Running call, Running next) {
        if (value == null || value.isValueNode() || Values.isMissing(value)) return;
        if (Values.isRepeat(value)) {
            call.handedOver.add(Values.repeatedId(value));
            return;
        }
        long id = Values.objectId(value);
        if (id != 0) {
            call.handedOver.add(id);
            if (Values.elements(value) == null) see(id, value, next);
        }
        for (JsonNode inner : value) look(inner, call, next);
    }

    private void see(long id, JsonNode value, Running next) {
        Seen object = objects.get(id);
        boolean known = object != null;
        if (!known) {
            objects.put(id, object = new Seen());
            object.name = nameOf(value);
        }
        Map<String, Content> fields = known ? originalsFor(id, object) : null;
        Set<String> gone = new HashSet<>(object.fields.keySet());
        for (var names = value.fieldNames(); names.hasNext(); ) {
            String name = names.next();
            gone.remove(name);
            Content content = name.equals("__meta__") ? null : contentOf(value.get(name));
            if (content != null) set(object, name, content, fields);
        }
        for (String name : gone) set(object, name, REMOVED, fields);
        object.next = next;
        byName.put(object.name, object);
    }

    /** Where to note what the object was like, or null when no recorded call was running all the time. */
    private Map<String, Content> originalsFor(long id, Seen object) {
        Running call = object.next;
        while (call != null && call.ended) call = call.caller;
        return call == null ? null : call.original.computeIfAbsent(id, key -> new LinkedHashMap<>());
    }

    private static void set(Seen object, String name, Content content, Map<String, Content> originals) {
        Content earlier = object.fields.put(name, content);
        if (originals != null && earlier != null && !earlier.equals(content)) originals.putIfAbsent(name, earlier);
    }

    private static String nameOf(JsonNode value) {
        String name = Values.nameOf(value);
        return Values.simpleClassName(value) + (name == null || name.isEmpty() ? "" : " " + name);
    }

    /** Null when it is not known. Other objects are only named here, their fields belong to themselves. */
    private static Content contentOf(JsonNode value) {
        JsonNode elements = value.isValueNode() ? null : Values.elements(value);
        List<Object> parts = new ArrayList<>();
        for (JsonNode element : elements != null ? elements : List.of(value)) {
            if (element.isValueNode()) {
                if (element.asText().equals(PROXY)) return null;
                parts.add(Values.text(element));
            } else if (Values.isRepeat(element)) {
                parts.add(Values.repeatedId(element));
            } else if (!Values.isMissing(element) && Values.objectId(element) != 0) {
                parts.add(Values.objectId(element));
            } else {
                return null;
            }
        }
        // Hash based sets have no order of their own.
        if (elements != null && Values.isUnordered(value)) parts.sort((a, b) -> String.valueOf(a).compareTo(String.valueOf(b)));
        return new Content(parts);
    }

    private String text(Content content) {
        if (content.parts().isEmpty()) return "(empty)";
        List<String> texts = new ArrayList<>();
        for (Object part : content.parts()) {
            Seen object = part instanceof Long id ? objects.get(id) : null;
            texts.add(object != null ? object.name : part instanceof Long ? "object" : (String) part);
        }
        return String.join(", ", texts);
    }
}
