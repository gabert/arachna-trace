package com.github.gabert.arachna.trace.review.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.gabert.arachna.trace.review.compare.Alignment;
import com.github.gabert.arachna.trace.review.compare.Alignment.Pair;
import com.github.gabert.arachna.trace.review.compare.Changes;
import com.github.gabert.arachna.trace.review.compare.Comparison;
import com.github.gabert.arachna.trace.review.compare.Row;
import com.github.gabert.arachna.trace.review.compare.Row.Change;
import com.github.gabert.arachna.trace.review.recording.Call;
import com.github.gabert.arachna.trace.review.run.CodeVersion;
import com.github.gabert.arachna.trace.review.run.Scenario;
import com.github.gabert.arachna.trace.review.source.MethodMatches;
import com.github.gabert.arachna.trace.review.source.MethodSource;
import com.github.gabert.arachna.trace.review.source.Modules;
import com.github.gabert.arachna.trace.review.source.SourceTree;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/** Turns a comparison into one self-contained HTML page. */
public final class Report {

    private static final DateTimeFormatter REQUEST_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());
    private static final ObjectMapper JSON = new ObjectMapper();
    /** A browser cannot open a page with all values of very many calls. */
    private static final int MANY_ROWS = 5_000;
    private static final int MAX_VALUES_OF_MANY_ROWS = 20;
    /** Of more changed methods without a recorded call only the names are listed. */
    private static final int MAX_CODE_NOT_RECORDED = 500;

    /**
     * @param request number of the first request that started after the checkpoint
     * @param time    in milliseconds since 1970
     */
    private record Mark(int request, long time, String name) {}

    /** The command that was run. Kept with the facts of the review, not shown on the page. */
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
    public final Choices choices = new Choices();
    private final List<Mark> checkpointsBefore = new ArrayList<>();
    private final List<Mark> checkpointsNow = new ArrayList<>();
    public MethodMatches matches;
    /** Folders of all modules of the project, so that each keeps its color from review to review. */
    public Set<String> projectModules = Set.of();
    /** Name of the folder with the project's own repository. */
    public String repository = "";
    /** Folder of the module with the source of a class, or null. Used for calls whose location does not tell the module. */
    public UnaryOperator<String> moduleOf;
    /** The same in the old version only. */
    public UnaryOperator<String> oldModuleOf = className -> null;
    public Modules modules;

    private final String title;
    private final String time = CodeVersion.now();
    /** False when the title only repeats what is compared. */
    private final boolean ownTitle;
    private final CodeVersion versionBefore;
    private final CodeVersion versionNow;
    /** The two runs that are compared. */
    private ShownRun runBefore;
    private ShownRun runNow;
    /** True when the title is made of the names of the runs, which the page shows anyway. */
    private boolean titleFromRuns;

    private Report(String title, CodeVersion versionBefore, CodeVersion versionNow) {
        this.ownTitle = title != null;
        this.title = ownTitle ? title : "Changes on " + versionNow.description() + " compared with " + versionBefore.description();
        this.versionBefore = versionBefore;
        this.versionNow = versionNow;
        this.runBefore = new ShownRun(null, "", "", versionBefore);
        this.runNow = new ShownRun(null, "", "", versionNow);
    }

    public static Report about(String title, CodeVersion before, CodeVersion now) {
        return new Report(title, before, now);
    }

    /** Shows the names and checkpoints that were given while the runs were recorded. */
    public void use(RunStore.Stored ofBefore, RunStore.Stored ofNow) {
        runBefore = ShownRun.of(ofBefore, versionBefore);
        runNow = ShownRun.of(ofNow, versionNow);
        titleFromRuns = !runBefore.name().isEmpty() || !runNow.name().isEmpty();
        use(ofBefore.run(), comparison.requestsBefore, true, checkpointsBefore);
        use(ofNow.run(), comparison.requestsNow, false, checkpointsNow);
    }

    ShownRun run(boolean ofBefore) {
        return ofBefore ? runBefore : runNow;
    }

    /** The user gave a run another name. Returns false when it is not one of the two that are compared. */
    boolean nameRun(String id, String name) {
        boolean first = id.equals(runBefore.id());
        boolean second = id.equals(runNow.id());
        if (first) runBefore = runBefore.named(name);
        if (second) runNow = runNow.named(name);
        return first || second;
    }

    private void use(SavedRun run, List<Call> requests, boolean ofOldRun, List<Mark> marks) {
        Map<List<Long>, String> names = new HashMap<>();
        run.requests().forEach(request -> names.put(List.of(request.startedAt(), request.sequence()), request.name()));
        for (int i = 0; i < requests.size(); i++) {
            String name = names.get(List.of(requests.get(i).startedAt, requests.get(i).sequence));
            if (name != null) choices.name(ofOldRun, i, name);
        }
        for (SavedRun.Checkpoint checkpoint : run.checkpoints()) {
            int next = 0;
            while (next < requests.size() && requests.get(next).startedAt < checkpoint.time()) next++;
            marks.add(new Mark(next + 1, checkpoint.time(), checkpoint.name()));
        }
    }

    public Path write(Path folder) throws IOException {
        Path file = folder.resolve(ReviewStore.PAGE);
        Files.writeString(file, page(false, List.of()));
        Files.writeString(folder.resolve(ReviewStore.TITLE), title + (ownTitle ? ", " + versionNow.description() + " compared with " + versionBefore.description() : "") + ", " + time);
        return file;
    }

    /**
     * @param live true while the review tool runs: then runs and requests can be named on the page
     * @param runs all saved runs, of which any two can be compared; empty when the page shows only its own two
     */
    String page(boolean live, List<ShownRun> runs) throws IOException {
        return html(data().put("live", live), runs);
    }

    /** The page before two runs are selected: it has the runs and nothing that is compared. */
    static String pageOfRuns(String repository, List<ShownRun> runs) throws IOException {
        ObjectNode data = JSON.createObjectNode().put("title", "Sessions of " + repository).put("repository", repository).put("live", true);
        for (String empty : List.of("rows", "requests", "allModules", "changes", "repositories", "noise")) data.putArray(empty);
        ObjectNode checkpoints = data.putObject("checkpoints");
        checkpoints.putArray("b");
        checkpoints.putArray("a");
        return html(data, runs);
    }

    private static String html(ObjectNode content, List<ShownRun> runs) throws IOException {
        ArrayNode all = content.putArray("runs");
        runs.forEach(run -> all.add(run.data()));
        String data = JSON.writeValueAsString(content).replace("</", "<\\/").replace("<!--", "<\\!--");
        try (InputStream template = Report.class.getResourceAsStream("/review/page.html")) {
            return new String(template.readAllBytes(), StandardCharsets.UTF_8).replace("/*DATA*/null", data);
        }
    }

    private ObjectNode data() throws IOException {
        ObjectNode data = JSON.createObjectNode();
        data.put("title", title).put("repository", repository).put("byHand", byHand);
        if (ownTitle && !titleFromRuns) data.put("heading", title);
        ObjectNode compared = data.putObject("compared");
        compared.set("b", runBefore.data());
        compared.set("a", runNow.data());
        data.put("exitBefore", before.exitCode()).put("exitNow", now.exitCode());
        data.put("lost", before.failedCaptures() + now.failedCaptures() + damaged);
        noise.forEach(data.putArray("noise")::add);
        ArrayNode outside = data.putArray("outside");
        modulesFromOutside.forEach(folder -> outside.add(folderName(folder)));
        ArrayNode projectNames = data.putArray("allModules");
        projectModules.forEach(folder -> projectNames.add(folderName(folder)));
        addRepositories(data);
        ArrayNode notBuilt = data.putArray("notBuilt");
        changedModulesNotBuilt.forEach(folder -> notBuilt.add(folderName(folder)));
        Set<String> used = addRows(data);
        choices.addTo(data);
        ObjectNode code = data.putObject("code");
        comparison.sources.forEach((key, source) -> {
            if (used.contains(key)) code.set(key, code(source));
        });
        addChangedCode(data, code);
        return data;
    }

    /** Which modules belong to which repository, with the version of both runs. Only for projects with several repositories. */
    private void addRepositories(ObjectNode data) {
        Set<String> folders = new TreeSet<>(versionBefore.modules().keySet());
        folders.addAll(versionNow.modules().keySet());
        ArrayNode repositories = data.putArray("repositories");
        if (folders.isEmpty()) return;
        folders.add("");
        for (String folder : folders) {
            ObjectNode repository = repositories.addObject().put("folder", folder);
            ArrayNode names = repository.putArray("modules");
            projectModules.stream().filter(module -> folder.equals(repositoryOf(module, folders))).forEach(module -> names.add(folderName(module)));
            addVersion(repository, "b", versionBefore, folder);
            addVersion(repository, "a", versionNow, folder);
        }
    }

    /** Nothing is added when the run did not have this repository. A commit is never shown for a repository it is not in. */
    private static void addVersion(ObjectNode repository, String side, CodeVersion version, String folder) {
        CodeVersion own = folder.isEmpty() ? version : version.modules().get(folder);
        if (own != null) ShownRun.describe(repository.putObject(side), own);
    }

    /** The innermost repository that contains the module. */
    private static String repositoryOf(String module, Set<String> repositories) {
        return repositories.stream().filter(folder -> folder.isEmpty() || module.startsWith(folder + "/"))
                .max(Comparator.comparingInt(String::length)).orElse("");
    }

    /** Every changed method, constructor and block of fields, whether it ran or not. */
    private void addChangedCode(ObjectNode data, ObjectNode code) throws IOException {
        Map<String, String> moduleOfClass = new HashMap<>();
        for (Row row : comparison.rows) moduleOfClass.putIfAbsent(row.either().className, moduleName(row.either()));
        Map<String, String> shown = new HashMap<>();
        code.fieldNames().forEachRemaining(key -> {
            Pair<MethodSource> source = comparison.sources.get(key);
            if (source.now() != null) shown.put(source.now().key(), key);
            else if (source.before() != null) shown.put(source.before().key(), key);
        });
        ArrayNode changes = data.putArray("changes");
        int codeAdded = 0;
        for (String key : changed) {
            if (!matches.newKey(key).equals(key)) continue; // listed under its new name
            Pair<MethodSource> source = shown.containsKey(key) ? comparison.sources.get(shown.get(key)) : comparison.sourceOfChange(key);
            ObjectNode change = change(key, source, moduleOfClass);
            if (shown.containsKey(key)) change.put("key", shown.get(key));
            else if (codeAdded++ < MAX_CODE_NOT_RECORDED) change.set("lines", code(source).get("lines"));
            changes.add(change);
        }
    }

    /** The same names as in a row. ran: number of recorded calls, old and new; missing when the agent does not record such code. */
    private ObjectNode change(String key, Pair<MethodSource> source, Map<String, String> moduleOfClass) {
        String className = SourceTree.classOf(key);
        String module = moduleOfClass.containsKey(className) ? moduleOfClass.get(className) : moduleName(className);
        ObjectNode node = JSON.createObjectNode().put("mod", module).put("cls", simpleName(className)).put("name", SourceTree.nameOf(key));
        if (source.before() == null) node.put("added", true);
        else if (source.now() == null) node.put("removed", true);
        else if (!matches.sameCode(source.before(), source.now())) node.put("cc", true);
        else if (!SourceTree.sameCode(source.before(), source.now())) node.put("names", true);
        String oldKey = matches.oldKey(key);
        String oldFolder = oldModuleOf.apply(SourceTree.classOf(oldKey));
        boolean otherModule = source.before() != null && source.now() != null && oldFolder != null && !oldFolder.equals(moduleOf.apply(className));
        if (!oldKey.equals(key) || otherModule) {
            node.putObject("was").put("name", SourceTree.nameOf(oldKey)).put("cls", simpleName(SourceTree.classOf(oldKey)))
                    .put("mod", oldFolder == null || oldFolder.isEmpty() ? "" : folderName(oldFolder)).put("maybe", !matches.isCertain(key));
        }
        int before = comparison.recordedCalls(source.before(), true);
        int now = comparison.recordedCalls(source.now(), false);
        if (before + now > 0 || !SourceTree.isNeverRecorded(key)) node.putArray("ran").add(before).add(now);
        return node;
    }

    /** Name of the module's folder; empty for a project without modules. */
    private String moduleName(Call call) {
        String folder = modules.folderOf(call.codeSource);
        return folder == null ? moduleName(call.className) : folderName(folder);
    }

    private String moduleName(String className) {
        String folder = moduleOf.apply(className);
        return folder == null || folder.isEmpty() ? "" : folderName(folder);
    }

    /** "modules/rating-core/" becomes "rating-core". */
    private static String folderName(String folder) {
        if (folder.isEmpty()) return "top folder";
        return folder.substring(folder.lastIndexOf('/', folder.length() - 2) + 1, folder.length() - 1);
    }

    private Set<String> addRows(ObjectNode data) {
        List<Row> rows = comparison.rows;
        long listed = rows.stream().filter(row -> row.differsInside || row.parent < 0).count();
        int limit = listed > MANY_ROWS ? MAX_VALUES_OF_MANY_ROWS : Integer.MAX_VALUE;
        boolean all = rows.size() <= Comparison.MAX_ROWS_WITH_EQUAL_CALLS;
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
            target.add(row(row, row.parent < 0 ? -1 : newIndex[row.parent], limit));
        }
        addRequests(data, newIndex, equalInRoot);
        ObjectNode checkpoints = data.putObject("checkpoints");
        addCheckpoints(checkpoints.putArray("b"), checkpointsBefore, true, newIndex);
        addCheckpoints(checkpoints.putArray("a"), checkpointsNow, false, newIndex);
        data.put("equalCallsLeftOut", !all);
        return used;
    }

    private void addRequests(ObjectNode data, int[] newIndex, int[] equalInRoot) {
        ArrayNode requests = data.putArray("requests");
        ObjectNode last = null;
        for (Comparison.Request request : comparison.requests) {
            int from = newIndex[request.firstRow()];
            if (last != null) last.put("to", from);
            last = requests.addObject().put("from", from).put("equal", equalInRoot[request.firstRow()]);
            if (request.before() >= 0) last.set("b", entry(request.before(), comparison.requestsBefore));
            if (request.now() >= 0) last.set("a", entry(request.now(), comparison.requestsNow));
        }
        if (last != null) last.put("to", data.get("rows").size());
    }

    /** n: number of the request that follows, row: the call that follows, when the checkpoint was set while a request ran. */
    private void addCheckpoints(ArrayNode target, List<Mark> marks, boolean ofOldRun, int[] newIndex) {
        for (Mark mark : marks) {
            ObjectNode node = target.addObject().put("n", mark.request()).put("name", mark.name());
            int row = rowAfter(mark, ofOldRun, newIndex);
            if (row >= 0) node.put("row", row);
        }
    }

    /** The first listed call after the checkpoint, in a request that started before it; -1 when there is none. */
    private int rowAfter(Mark mark, boolean ofOldRun, int[] newIndex) {
        List<Comparison.Request> requests = comparison.requests;
        for (int i = 0; i < requests.size(); i++) {
            int position = ofOldRun ? requests.get(i).before() : requests.get(i).now();
            if (position < 0 || position + 1 >= mark.request()) continue;
            int end = i + 1 < requests.size() ? requests.get(i + 1).firstRow() : newIndex.length;
            for (int index = requests.get(i).firstRow(); index < end; index++) {
                Row row = comparison.rows.get(index);
                Call call = ofOldRun ? row.before : row.now;
                if (call != null && call.startedAt >= mark.time() && newIndex[index] >= 0) return newIndex[index];
            }
        }
        return -1;
    }

    /** n: number of the request in its run, and the call with which it entered the program. */
    private static ObjectNode entry(int position, List<Call> requests) {
        Call call = requests.get(position);
        return JSON.createObjectNode().put("n", position + 1).put("cls", simpleName(call.className))
                .put("name", call.method).put("arg", call.argumentSummary()).put("seq", call.sequence)
                .put("time", call.startedAt == 0 ? "" : REQUEST_TIME.format(Instant.ofEpochMilli(call.startedAt)));
    }

    private static String simpleName(String className) {
        return className.substring(className.lastIndexOf('.') + 1);
    }

    private ObjectNode row(Row row, int parent, int limit) {
        Call call = row.either();
        ObjectNode node = JSON.createObjectNode();
        node.put("p", parent).put("key", row.key).put("mod", moduleName(call)).put("pub", call.isPublic);
        node.put("cls", simpleName(call.className)).put("name", call.method);
        if (row.before != null) node.set("b", side(row.before));
        if (row.now != null) node.set("a", side(row.now));
        if (row.differsInside) node.put("tree", true);
        if (row.differs) node.put("diff", true);
        if (row.resultDiffers()) node.put("res", true);
        if (row.inputDiffers()) node.put("inp", true);
        if (row.codeChanged) node.put("cc", true);
        if (row.onlyNamesChanged) node.put("names", true);
        if (row.isMatched()) {
            node.putObject("was").put("name", row.before.method).put("mod", moduleName(row.before))
                    .put("cls", simpleName(row.before.className))
                    .put("maybe", row.probablyMatched);
        }
        if (row.methodAdded) node.put("added", true);
        if (row.methodRemoved) node.put("removed", true);
        if (row.starts) node.put("start", true);
        if (row.mayStart) node.put("may", true);
        if (row.unexplained) node.put("unk", true);
        if (row.moved) node.put("moved", true);
        if (row.differentStart) node.put("otherStart", true);
        if (row.hasMissingValues) node.put("missing", true);
        if (row.caughtError != null) node.put("caught", Changes.cut(row.caughtError));
        addChanges(node, "in", row.received, limit);
        addChanges(node, "out", row.left, limit);
        addChanges(node, "obj", row.changedInside, limit);
        if (!row.changedParameters.isEmpty()) {
            ObjectNode instances = node.putObject("given");
            row.changedParameters.forEach((name, instance) ->
                    instances.putArray(name).add(instance.className()).add(instance.idBefore()).add(instance.idNow()));
        }
        return node;
    }

    /** arg: tells calls apart, line: where it was called, seq: identifies it, ret: short result, id: identity of a returned object. */
    private static ObjectNode side(Call call) {
        ObjectNode side = JSON.createObjectNode();
        side.put("arg", call.argumentSummary()).put("line", call.callerLine).put("seq", call.sequence);
        String result = switch (call.outcome()) {
            case VOID -> "";
            case UNFINISHED -> "did not finish";
            case EXCEPTION -> "throws";
            case VALUE -> call.resultText();
        };
        side.put("ret", Changes.cut(result));
        if (call.resultId() != 0) side.put("id", call.resultId());
        if (call.failed()) side.put("error", Changes.cut(call.errorMessage()));
        return side;
    }

    private static void addChanges(ObjectNode node, String name, Changes changes, int limit) {
        if (changes.total() == 0) return;
        ArrayNode list = node.putArray(name);
        List<Change> shown = changes.shown().subList(0, Math.min(limit, changes.shown().size()));
        for (Change change : shown) list.addArray().add(change.path()).add(change.before()).add(change.now());
        if (changes.total() > shown.size()) node.put(name + "More", changes.total() - shown.size());
        node.put(name + "Diff", changes.different());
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
