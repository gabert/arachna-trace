package com.github.gabert.arachna.trace.review.compare;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.gabert.arachna.trace.review.compare.Alignment.Pair;
import com.github.gabert.arachna.trace.review.compare.Row.Change;
import com.github.gabert.arachna.trace.review.compare.Row.Instance;
import com.github.gabert.arachna.trace.review.recording.Call;
import com.github.gabert.arachna.trace.review.recording.Recorded;
import com.github.gabert.arachna.trace.review.recording.Values;
import com.github.gabert.arachna.trace.review.source.MethodMatches;
import com.github.gabert.arachna.trace.review.source.MethodSource;
import com.github.gabert.arachna.trace.review.source.SourceTree;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Compares two recordings call by call and works out where differences start.
 * All conclusions follow from three facts per call: did its code change, was
 * its input the same, was its result the same.
 */
public final class Comparison {

    /** Above this size, calls without any difference are counted but not listed. */
    public static final int MAX_ROWS_WITH_EQUAL_CALLS = 5_000;
    private static final int MAX_VALUES = 200;
    private static final int MAX_VALUES_OF_EQUAL_CALL = 20;

    /**
     * Two requests that are compared with each other.
     *
     * @param firstRow where its rows begin
     * @param before   position in {@link #requestsBefore}, or -1 when it was made only after the change
     * @param now      position in {@link #requestsNow}, or -1 when it was made only before the change
     */
    public record Request(int firstRow, int before, int now) {}

    /** All requests of a run in the order in which they started. */
    public final List<Call> requestsBefore;
    public final List<Call> requestsNow;
    public final List<Request> requests = new ArrayList<>();
    /** Rows in calling order; a parent always precedes its children. */
    public final List<Row> rows = new ArrayList<>();
    /** Source of the recorded methods, old and new version, null where missing. */
    public final Map<String, Pair<MethodSource>> sources = new HashMap<>();

    private final Noise noise;
    private final SourceTree oldSource;
    private final SourceTree newSource;
    private final MethodMatches matches;
    private final Map<String, String> keys = new HashMap<>();
    private final Map<String, Integer> callsBefore;
    private final Map<String, Integer> callsNow;
    /** The objects of the request that is being compared. */
    private ObjectHistory objectsBefore;
    private ObjectHistory objectsNow;

    public Comparison(List<Call> before, List<Call> now, Noise noise, SourceTree oldSource, SourceTree newSource,
                      MethodMatches matches) throws IOException {
        this(before, now, noise, oldSource, newSource, matches, List.of());
    }

    /** @param chosen requests the user wants to compare with each other, as positions in the two runs */
    public Comparison(List<Call> before, List<Call> now, Noise noise, SourceTree oldSource, SourceTree newSource,
                      MethodMatches matches, List<Pair<Integer>> chosen) throws IOException {
        this.noise = noise;
        this.oldSource = oldSource;
        this.newSource = newSource;
        this.matches = matches;
        this.requestsBefore = requests(before);
        this.requestsNow = requests(now);
        addRequests(chosen);
        this.callsBefore = countCalls(requestsBefore, true);
        this.callsNow = countCalls(requestsNow, false);
    }

    /** A test that drives the program is not a request itself; the calls it makes are. */
    private List<Call> requests(List<Call> roots) throws IOException {
        List<Call> requests = new ArrayList<>();
        for (Call root : roots) {
            if (newSource.isTestClass(root.className) || oldSource.isTestClass(root.className)) {
                requests.addAll(requests(root.children));
            } else {
                requests.add(root);
            }
        }
        return requests;
    }

    private void addRequests(List<Pair<Integer>> chosen) throws IOException {
        Map<Call, Integer> positionsBefore = positions(requestsBefore);
        Map<Call, Integer> positionsNow = positions(requestsNow);
        RequestPairs pairs = new RequestPairs(requestsBefore, requestsNow, this::keyOf);
        List<Integer> added = new ArrayList<>();
        for (Pair<Call> pair : pairs.align(chosen)) {
            requests.add(new Request(rows.size(), positionsBefore.getOrDefault(pair.before(), -1), positionsNow.getOrDefault(pair.now(), -1)));
            objectsBefore = new ObjectHistory();
            objectsNow = new ObjectHistory();
            added.add(addRow(pairs.commonStart(pair), -1));
        }
        markMoved(added);
    }

    private static Map<Call, Integer> positions(List<Call> requests) {
        Map<Call, Integer> positions = new IdentityHashMap<>();
        for (int i = 0; i < requests.size(); i++) positions.put(requests.get(i), i);
        return positions;
    }

    private void addRows(List<Call> before, List<Call> now, int parent) throws IOException {
        List<Integer> added = new ArrayList<>();
        for (Pair<Call> pair : CallPairs.of(before, now, this::keyOf)) added.add(addRow(pair, parent));
        markMoved(added);
    }

    /** Adds a pair of calls and everything below it. Returns the index of its row. */
    private int addRow(Pair<Call> pair, int parent) throws IOException {
        int index = rows.size();
        Row row = new Row(parent, pair.before(), pair.now(), keyOf(pair.now() != null ? pair.now() : pair.before()));
        rows.add(row);
        Recorded valuesBefore = row.before == null ? null : row.before.values();
        Recorded valuesNow = row.now == null ? null : row.now.values();
        row.differentStart = row.onBothSides() && !keyOf(row.before).equals(row.key);
        if (row.differentStart) {
            sourceOf(row.key);
            row.differs = true;
        } else {
            compareCode(row);
            compareValues(row, valuesBefore, valuesNow);
        }
        objectsBefore.enter(valuesBefore);
        objectsNow.enter(valuesNow);
        addRows(children(pair.before()), children(pair.now()), index);
        compareChangedObjects(row, ObjectHistory.leave(objectsBefore, valuesBefore, objectsNow, valuesNow));
        conclude(row, rows.subList(index + 1, rows.size()));
        forgetValuesNotShown(row);
        return index;
    }

    /** Key of the method in the new version; recorded and written types can differ for generics. */
    private String keyOf(Call call) {
        String recorded = call.methodKey();
        String key = keys.get(recorded);
        if (key == null) {
            try {
                MethodSource before = oldSource.find(call.className, recorded);
                MethodSource now = newSource.find(call.className, recorded);
                if (before != null && !matches.newKey(before.key()).equals(before.key())) key = matches.newKey(before.key());
                else if (now != null && !matches.oldKey(now.key()).equals(now.key())) key = now.key();
                else key = recorded;
            } catch (IOException problem) {
                throw new UncheckedIOException(problem);
            }
            keys.put(recorded, key);
        }
        return key;
    }

    private void compareCode(Row row) throws IOException {
        Pair<MethodSource> source = sourceOf(row.key);
        row.codeChanged = !matches.sameCode(source.before(), source.now());
        row.onlyNamesChanged = !row.codeChanged && !SourceTree.sameCode(source.before(), source.now());
        row.probablyMatched = row.isMatched() && !matches.isCertain(row.key);
        row.methodAdded = source.before() == null && source.now() != null;
        row.methodRemoved = source.before() != null && source.now() == null;
    }

    private Pair<MethodSource> sourceOf(String key) throws IOException {
        Pair<MethodSource> source = sources.get(key);
        if (source == null) {
            source = new Pair<>(oldSource.find(SourceTree.classOf(matches.oldKey(key)), matches.oldKey(key)),
                    newSource.find(SourceTree.classOf(key), key));
            sources.put(key, source);
        }
        return source;
    }

    /** Counts all recorded calls. The rows leave out those around a common start of two requests. */
    private Map<String, Integer> countCalls(List<Call> requests, boolean ofOldRun) throws IOException {
        Map<String, Integer> calls = new HashMap<>();
        Deque<Call> open = new ArrayDeque<>(requests);
        while (!open.isEmpty()) {
            Call call = open.pop();
            Pair<MethodSource> source = sourceOf(keyOf(call));
            MethodSource method = ofOldRun ? source.before() : source.now();
            if (method != null) calls.merge(method.key(), 1, Integer::sum);
            open.addAll(call.children);
        }
        return calls;
    }

    /** Number of recorded calls of a method in all requests of the old or the new run. */
    public int recordedCalls(MethodSource method, boolean inOldRun) {
        return method == null ? 0 : (inOldRun ? callsBefore : callsNow).getOrDefault(method.key(), 0);
    }

    /** Old and new source of a changed method, by its key in the new version. */
    public Pair<MethodSource> sourceOfChange(String key) throws IOException {
        return new Pair<>(oldSource.findExactly(matches.oldKey(key)), newSource.findExactly(key));
    }

    private void compareValues(Row row, Recorded valuesBefore, Recorded valuesNow) {
        Map<String, String> newNames = Facts.renamedParameters(valuesBefore, valuesNow);
        Facts before = Facts.of(row.before, valuesBefore, newNames);
        Facts now = Facts.of(row.now, valuesNow, Map.of());
        row.received = changes(row, before.received, now.received);
        row.left = changes(row, before.left, now.left);
        if (row.onBothSides()) row.changedParameters = changedParameters(row.left, valuesBefore, valuesNow, newNames);
        row.hasMissingValues = before.hasMissingValues() || now.hasMissingValues();
        row.differs = !row.onBothSides() || row.isMatched() || row.codeChanged || row.resultDiffers() || row.inputDiffers();
    }

    private static Map<String, Instance> changedParameters(Changes left, Recorded before, Recorded now, Map<String, String> newNames) {
        Set<String> changed = new HashSet<>();
        for (Change change : left.shown()) {
            if (change.differs()) changed.add(Facts.rootOf(change.path()));
        }
        Map<String, Instance> instances = new LinkedHashMap<>();
        before.received().fields().forEachRemaining(parameter -> {
            String name = newNames.getOrDefault(parameter.getKey(), parameter.getKey());
            JsonNode object = now.received().get(name);
            long idBefore = Values.objectId(parameter.getValue());
            long idNow = Values.objectId(object);
            if (changed.contains(name) && idBefore != 0 && idNow != 0) instances.put(name, new Instance(Values.simpleClassName(object), idBefore, idNow));
        });
        return instances;
    }

    private void compareChangedObjects(Row row, Pair<Map<String, String>> changed) {
        if (row.differentStart) return;
        row.changedInside = changes(row, changed.before(), changed.now());
        row.differs |= row.changedInside.different() > 0;
    }

    private Changes changes(Row row, Map<String, String> before, Map<String, String> now) {
        Set<String> paths = new LinkedHashSet<>(before.keySet());
        paths.addAll(now.keySet());
        Call call = row.before != null ? row.before : row.now; // noise was learned from the old code
        List<Change> changes = new ArrayList<>();
        for (String path : paths) {
            if (!noise.contains(call, path, before.get(path), now.get(path))) changes.add(new Change(path, before.get(path), now.get(path)));
        }
        return Changes.of(changes);
    }

    private static List<Call> children(Call call) {
        return call == null ? List.of() : call.children;
    }

    private void conclude(Row row, List<Row> below) {
        row.differsInside = row.differs || below.stream().anyMatch(inner -> inner.differs);
        if (!row.onBothSides()) return;
        row.caughtError = newlyCaughtError(row);
        if (!row.resultDiffers()) return;
        if (row.codeChanged) {
            boolean startsBelow = below.stream().anyMatch(inner -> inner.starts);
            row.starts = !row.inputDiffers() && !startsBelow || reorders(row);
            row.mayStart = !row.starts;
        } else {
            row.unexplained = !row.inputDiffers()
                    && below.stream().noneMatch(inner -> inner.starts || inner.mayStart || inner.unexplained);
        }
    }

    /** A list that came in the same order leaves in a different one: that is this method's own doing. */
    private static boolean reorders(Row row) {
        Set<String> differentInput = new HashSet<>();
        for (Change change : row.received.shown()) {
            if (change.differs()) differentInput.add(change.path());
        }
        return row.left.shown().stream().anyMatch(change -> change.differs() && Facts.isOrder(change.path())
                && !change.path().startsWith(Facts.RETURNS) && !differentInput.contains(change.path()));
    }

    private String newlyCaughtError(Row row) {
        if (row.now.failed()) return null;
        Set<String> known = new HashSet<>();
        for (Call child : row.before.children) {
            if (child.failed()) known.add(keyOf(child) + child.errorMessage());
        }
        for (Call child : row.now.children) {
            if (child.failed() && !known.contains(keyOf(child) + child.errorMessage())) return child.errorMessage();
        }
        return null;
    }

    /** All values of a large recording do not fit into the memory. */
    private void forgetValuesNotShown(Row row) {
        boolean listed = row.differsInside || row.parent < 0 || rows.size() <= MAX_ROWS_WITH_EQUAL_CALLS;
        int limit = row.differsInside ? MAX_VALUES : MAX_VALUES_OF_EQUAL_CALL;
        row.received = listed ? row.received.shortened(limit) : Changes.NONE;
        row.left = listed ? row.left.shortened(limit) : Changes.NONE;
        row.changedInside = listed ? row.changedInside.shortened(limit) : Changes.NONE;
    }

    private void markMoved(List<Integer> siblings) {
        Map<String, List<Row>> onlyBefore = new HashMap<>();
        for (int index : siblings) {
            Row row = rows.get(index);
            if (row.now == null) onlyBefore.computeIfAbsent(row.key, key -> new ArrayList<>()).add(row);
        }
        for (int index : siblings) {
            Row row = rows.get(index);
            List<Row> candidates = row.before == null ? onlyBefore.get(row.key) : null;
            if (candidates == null || candidates.isEmpty()) continue;
            Row other = candidates.stream()
                    .filter(candidate -> Objects.equals(candidate.before.argumentSummary(), row.now.argumentSummary()))
                    .findFirst().orElse(candidates.get(0));
            candidates.remove(other);
            row.moved = true;
            other.moved = true;
        }
    }
}
