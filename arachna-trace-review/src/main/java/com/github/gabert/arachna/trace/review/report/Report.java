package com.github.gabert.arachna.trace.review.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.gabert.arachna.trace.review.compare.Alignment;
import com.github.gabert.arachna.trace.review.compare.Alignment.Pair;
import com.github.gabert.arachna.trace.review.compare.Comparison;
import com.github.gabert.arachna.trace.review.compare.Row;
import com.github.gabert.arachna.trace.review.compare.Row.Change;
import com.github.gabert.arachna.trace.review.recording.Call;
import com.github.gabert.arachna.trace.review.recording.Values;
import com.github.gabert.arachna.trace.review.run.OldVersion;
import com.github.gabert.arachna.trace.review.run.Scenario;
import com.github.gabert.arachna.trace.review.source.MethodMatches;
import com.github.gabert.arachna.trace.review.source.MethodSource;
import com.github.gabert.arachna.trace.review.source.SourceTree;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/** Turns a comparison into one self-contained HTML page. */
public final class Report {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_TEXT = 240;
    private static final int MAX_VALUES = 200;
    private static final int MAX_VALUES_OF_EQUAL_CALL = 20;
    /** Above this size, calls without any difference are counted but not listed. */
    private static final int MAX_ROWS_WITH_EQUAL_CALLS = 5_000;

    public String scenario;
    public boolean byHand;
    public Scenario.Run before;
    public Scenario.Run now;
    public int damaged;
    public Set<String> changed;
    public Set<String> noise;
    /** Modules that ran, but not from this project's sources. */
    public Set<String> modulesFromOutside = Set.of();
    /** Changed modules that the command neither built nor used. */
    public Set<String> changedModulesNotBuilt = Set.of();
    public Comparison comparison;
    public MethodMatches matches;
    /** Folders of all modules of the project, so that each keeps its color from review to review. */
    public Set<String> projectModules = Set.of();
    /** Folder of the module a class belongs to, or null. */
    public UnaryOperator<String> moduleOf;

    private final String title;
    private final String subtitle;

    private Report(String title, String subtitle) {
        this.title = title;
        this.subtitle = subtitle;
    }

    public static Report about(String title, String branch, OldVersion.Base base) {
        String compared = branch + " compared with " + base.name() + " (" + base.commit().substring(0, 7) + ")";
        String time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        return title == null ? new Report("Changes on " + compared, time) : new Report(title, compared + ", " + time);
    }

    public Path write(Path folder) throws IOException {
        String data = JSON.writeValueAsString(data()).replace("</", "<\\/").replace("<!--", "<\\!--");
        String page;
        try (InputStream template = Report.class.getResourceAsStream("/review/page.html")) {
            page = new String(template.readAllBytes(), StandardCharsets.UTF_8);
        }
        Path file = folder.resolve(ReviewStore.PAGE);
        Files.writeString(file, page.replace("/*DATA*/null", data));
        Files.writeString(folder.resolve(ReviewStore.TITLE), title + ", " + subtitle);
        return file;
    }

    private ObjectNode data() {
        ObjectNode data = JSON.createObjectNode();
        data.put("title", title).put("subtitle", subtitle).put("scenario", scenario).put("byHand", byHand);
        data.put("exitBefore", before.exitCode()).put("exitNow", now.exitCode());
        data.put("lost", before.failedCaptures() + now.failedCaptures() + damaged);
        addChangedMethods(data);
        noise.forEach(data.putArray("noise")::add);
        ArrayNode outside = data.putArray("outside");
        modulesFromOutside.forEach(folder -> outside.add(folderName(folder)));
        ArrayNode projectNames = data.putArray("allModules");
        projectModules.forEach(folder -> projectNames.add(folderName(folder)));
        ArrayNode notBuilt = data.putArray("notBuilt");
        changedModulesNotBuilt.forEach(folder -> notBuilt.add(folderName(folder)));
        Set<String> used = addRows(data);
        ObjectNode code = data.putObject("code");
        comparison.sources.forEach((key, source) -> {
            if (used.contains(key)) code.set(key, code(source));
        });
        return data;
    }

    private void addChangedMethods(ObjectNode data) {
        Map<String, Integer> modules = new TreeMap<>();
        Set<String> recorded = new HashSet<>();
        comparison.sources.forEach((key, source) -> {
            if (source.before() != null) recorded.add(source.before().key());
            if (source.now() != null) recorded.add(source.now().key());
        });
        ArrayNode ran = data.putArray("changedRan");
        ArrayNode notRan = data.putArray("changedNotRan");
        ArrayNode notRecordable = data.putArray("changedNotRecordable");
        for (String key : changed) {
            if (!matches.newKey(key).equals(key)) continue; // listed under its new name
            modules.merge(moduleName(SourceTree.classOf(key)), 1, Integer::sum);
            String name = displayName(key);
            if (recorded.contains(key)) ran.add(name);
            else if (key.contains(".<init>(")) notRecordable.add(name.replace(".<init>", "") + " constructor");
            else if (key.endsWith(".<fields>")) notRecordable.add("fields of " + name.replace(".<fields>", ""));
            else notRan.add(name);
        }
        ArrayNode changedModules = data.putArray("modules");
        modules.forEach((module, count) -> changedModules.addArray().add(module).add(count));
    }

    /** Name of the module's folder; empty for a project without modules. */
    private String moduleName(String className) {
        String folder = moduleOf.apply(className);
        return folder == null || folder.isEmpty() ? "" : folderName(folder);
    }

    /** "modules/rating-core/" becomes "rating-core". */
    private static String folderName(String folder) {
        if (folder.isEmpty()) return "top folder";
        return folder.substring(folder.lastIndexOf('/', folder.length() - 2) + 1, folder.length() - 1);
    }

    /** "com.acme.Rating.round(BigDecimal)" becomes "Rating.round". */
    private static String displayName(String key) {
        int open = key.indexOf('(');
        String name = open < 0 ? key : key.substring(0, open);
        int method = name.lastIndexOf('.');
        return name.substring(name.lastIndexOf('.', method - 1) + 1);
    }

    private Set<String> addRows(ObjectNode data) {
        List<Row> rows = comparison.rows;
        boolean all = rows.size() <= MAX_ROWS_WITH_EQUAL_CALLS;
        Set<String> used = new HashSet<>();
        int[] newIndex = new int[rows.size()];
        int[] equalInRoot = new int[rows.size()];
        int root = 0;
        ArrayNode target = data.putArray("rows");
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            if (row.parent < 0) root = i;
            if (!row.differsInside) equalInRoot[root]++;
            if (!all && !row.differsInside && row.parent >= 0) {
                newIndex[i] = -1;
                if (newIndex[row.parent] >= 0) ((ObjectNode) target.get(newIndex[row.parent])).put("cut", true);
                continue;
            }
            newIndex[i] = target.size();
            used.add(row.key);
            ObjectNode node = row(row, row.parent < 0 ? -1 : newIndex[row.parent]);
            if (row.unexplained && classStateChanged(row.either().className)) node.put("state", true);
            target.add(node);
        }
        addRequests(data, rows, newIndex, equalInRoot);
        data.put("equalCallsLeftOut", !all);
        return used;
    }

    private boolean classStateChanged(String className) {
        return changed.contains(className + ".<fields>")
                || changed.stream().anyMatch(key -> key.startsWith(className + ".<init>("));
    }

    private static void addRequests(ObjectNode data, List<Row> rows, int[] newIndex, int[] equalInRoot) {
        ArrayNode requests = data.putArray("requests");
        ObjectNode request = null;
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).parent < 0) {
                if (request != null) request.put("to", newIndex[i]);
                request = requests.addObject().put("from", newIndex[i]).put("equal", equalInRoot[i]);
            }
        }
        if (request != null) request.put("to", data.get("rows").size());
    }

    private ObjectNode row(Row row, int parent) {
        Call call = row.either();
        ObjectNode node = JSON.createObjectNode();
        node.put("p", parent).put("key", row.key).put("mod", moduleName(call.className)).put("pub", call.isPublic);
        node.put("cls", call.className.substring(call.className.lastIndexOf('.') + 1)).put("name", call.method);
        if (row.before != null) node.set("b", side(row.before));
        if (row.now != null) node.set("a", side(row.now));
        if (row.differsInside) node.put("tree", true);
        if (row.differs) node.put("diff", true);
        if (row.resultDiffers()) node.put("res", true);
        if (row.inputDiffers()) node.put("inp", true);
        if (row.codeChanged) node.put("cc", true);
        if (row.onlyNamesChanged) node.put("names", true);
        if (row.isMatched()) {
            node.putObject("was").put("name", row.before.method).put("mod", moduleName(row.before.className))
                    .put("cls", row.before.className.substring(row.before.className.lastIndexOf('.') + 1))
                    .put("maybe", row.probablyMatched);
        }
        if (row.methodAdded) node.put("added", true);
        if (row.methodRemoved) node.put("removed", true);
        if (row.starts) node.put("start", true);
        if (row.mayStart) node.put("may", true);
        if (row.unexplained) node.put("unk", true);
        if (row.moved) node.put("moved", true);
        if (row.hasMissingValues) node.put("missing", true);
        if (row.caughtError != null) node.put("caught", cut(row.caughtError, 0));
        int limit = row.differsInside ? MAX_VALUES : MAX_VALUES_OF_EQUAL_CALL;
        addChanges(node, "in", row.received, limit);
        addChanges(node, "out", row.left, limit);
        return node;
    }

    /** arg: tells calls apart, line: where it was called, ret: short result. */
    private static ObjectNode side(Call call) {
        ObjectNode side = JSON.createObjectNode();
        side.put("arg", call.argumentSummary()).put("line", call.callerLine);
        String result = switch (call.outcome()) {
            case VOID -> "";
            case UNFINISHED -> "did not finish";
            case EXCEPTION -> "throws";
            case VALUE -> call.result() == null || call.result().isValueNode() ? Values.text(call.result()) : "object";
        };
        side.put("ret", cut(result, 0));
        if (call.failed()) side.put("error", cut(call.errorMessage(), 0));
        return side;
    }

    /** Different values first, then those closest to the top of the object. */
    private static void addChanges(ObjectNode node, String name, List<Change> changes, int limit) {
        if (changes.isEmpty()) return;
        List<Change> sorted = new ArrayList<>(changes);
        sorted.sort(Comparator.comparing((Change change) -> !change.differs())
                .thenComparing(change -> change.path().split(" › ").length));
        ArrayNode list = node.putArray(name);
        for (Change change : sorted.subList(0, Math.min(limit, sorted.size()))) {
            int start = change.differs() ? firstDifference(change.before(), change.now()) : 0;
            list.addArray().add(change.path()).add(cut(change.before(), start)).add(cut(change.now(), start));
        }
        if (sorted.size() > limit) node.put(name + "More", sorted.size() - limit);
        node.put(name + "Diff", sorted.stream().filter(Change::differs).count());
    }

    private static int firstDifference(String a, String b) {
        if (a == null || b == null) return 0;
        int same = 0;
        while (same < a.length() && same < b.length() && a.charAt(same) == b.charAt(same)) same++;
        return same;
    }

    /** Shortens long texts around the place where they differ. */
    private static String cut(String text, int difference) {
        if (text == null || text.length() <= MAX_TEXT) return text;
        int start = Math.min(Math.max(0, difference - 40), text.length() - 1);
        int end = Math.min(text.length(), start + MAX_TEXT);
        return (start > 0 ? "…" : "") + text.substring(start, end) + (end < text.length() ? "…" : "");
    }

    /** Lines as [sign, old line number, new line number, text, own methods called there]. */
    private static ObjectNode code(Pair<MethodSource> source) {
        ObjectNode node = JSON.createObjectNode();
        MethodSource any = source.now() != null ? source.now() : source.before();
        node.put("file", any == null ? null : any.file());
        ArrayNode lines = node.putArray("lines");
        List<Line> before = lines(source.before());
        List<Line> now = lines(source.now());
        int indent = Math.min(indent(before), indent(now));
        for (Pair<Line> pair : Alignment.align(before, now, line -> line.text)) {
            Line line = pair.now() != null ? pair.now() : pair.before();
            ArrayNode entry = lines.addArray().add(pair.now() == null ? "-" : pair.before() == null ? "+" : " ")
                    .add(pair.before() == null ? 0 : pair.before().number)
                    .add(pair.now() == null ? 0 : pair.now().number)
                    .add(line.text.substring(Math.min(indent, line.text.length())));
            ownCalls(pair.now() != null ? source.now() : source.before(), line.number).forEach(entry.addArray()::add);
        }
        Set<String> getters = new TreeSet<>();
        if (source.before() != null) getters.addAll(source.before().getters());
        if (source.now() != null) getters.addAll(source.now().getters());
        getters.forEach(node.putArray("getters")::add);
        return node;
    }

    private static Set<String> ownCalls(MethodSource source, int line) {
        return source.ownCalls().stream().filter(call -> call.line() == line)
                .map(MethodSource.OwnCall::name).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static List<Line> lines(MethodSource source) {
        List<Line> lines = new ArrayList<>();
        if (source == null) return lines;
        for (int i = 0; i < source.lines().size(); i++) lines.add(new Line(source.firstLine() + i, source.lines().get(i)));
        return lines;
    }

    private static int indent(List<Line> lines) {
        return lines.stream().filter(line -> !line.text.isBlank())
                .mapToInt(line -> line.text.length() - line.text.stripLeading().length()).min().orElse(Integer.MAX_VALUE);
    }

    private record Line(int number, String text) {}
}
