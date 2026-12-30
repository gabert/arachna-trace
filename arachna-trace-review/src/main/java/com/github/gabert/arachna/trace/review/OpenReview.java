package com.github.gabert.arachna.trace.review;

import com.github.gabert.arachna.trace.review.compare.Comparison;
import com.github.gabert.arachna.trace.review.compare.Noise;
import com.github.gabert.arachna.trace.review.recording.RecordStore;
import com.github.gabert.arachna.trace.review.recording.RecordedRun;
import com.github.gabert.arachna.trace.review.recording.Recording;
import com.github.gabert.arachna.trace.review.report.CodeReview;
import com.github.gabert.arachna.trace.review.report.Evidence;
import com.github.gabert.arachna.trace.review.report.LivePage;
import com.github.gabert.arachna.trace.review.report.Report;
import com.github.gabert.arachna.trace.review.report.ReviewFacts;
import com.github.gabert.arachna.trace.review.report.ReviewStore;
import com.github.gabert.arachna.trace.review.report.RunStore.Stored;
import com.github.gabert.arachna.trace.review.report.SavedRun;
import com.github.gabert.arachna.trace.review.run.CodeVersion;
import com.github.gabert.arachna.trace.review.run.OldVersion;
import com.github.gabert.arachna.trace.review.run.ReviewException;
import com.github.gabert.arachna.trace.review.run.ReviewedCode;
import com.github.gabert.arachna.trace.review.run.Scenario;
import com.github.gabert.arachna.trace.review.run.Snapshot;
import com.github.gabert.arachna.trace.review.source.CodeDiff;
import com.github.gabert.arachna.trace.review.source.MethodMatches;
import com.github.gabert.arachna.trace.review.source.Modules;
import com.github.gabert.arachna.trace.review.source.SourceTree;

import com.github.gabert.arachna.trace.codec.AgentRun;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * A finished review that can still be changed: on its page the user names
 * requests and runs, until the review is closed.
 */
final class OpenReview implements AutoCloseable {

    final Path folder;
    private final Report report;
    private final List<Recording> recordings = new ArrayList<>();
    /** Copies of the code that are needed only while the review is open. */
    private final List<Path> temporary = new ArrayList<>();
    private LivePage.Comparer comparer;
    private LivePage live;
    private LivePage.Runs runs;
    private CodeReview code;

    OpenReview(Path folder, Report report) {
        this.folder = folder;
        this.report = report;
    }

    /** Compares two saved runs. The review gets everything it needs, so the runs can be deleted later. */
    static OpenReview of(Stored before, Stored now, String title, Recordings where, ReviewStore reviews, Path repository, Path project)
            throws IOException, InterruptedException {
        SavedRun first = before.run();
        SavedRun second = now.run();
        Path folder = reviews.create(project.getFileName().toString());
        OpenReview review = new OpenReview(folder, Report.about(title, version(first, repository), version(second, repository)));
        try {
            Path oldCode = review.copyOfCode(before, "a");
            Path newCode = review.copyOfCode(now, "b");
            Snapshot.saveDifference(folder, folder.resolve(Evidence.CHANGE));
            SourceTree oldSource = new SourceTree(oldCode);
            SourceTree newSource = new SourceTree(newCode);
            Set<String> changed = newSource.changedSince(oldSource);
            review.report.codeDiff = CodeDiff.between(oldCode, CodeDiff.filesIn(oldCode), newCode, CodeDiff.filesIn(newCode));
            review.report.scenario = second.command();
            review.report.byHand = second.byHand();
            review.report.before = review.open(before, "before", where);
            review.report.now = review.open(now, "now", where);
            Recording old = review.load(review.report.before);
            Recording current = review.load(review.report.now);
            review.compare(old, current, Noise.byForm(old, current), changed, oldSource, newSource);
            review.report.use(before, now);
            review.describe(title, repository, project, second.code(), first.base(), !where.onServer() ? null
                    : Stream.of(first, second).flatMap(run -> ids(run.onServer()).stream()).toList());
            return review;
        } catch (IOException | InterruptedException | RuntimeException failed) {
            review.close();
            ReviewStore.delete(folder);
            throw failed;
        }
    }

    /** Code that was committed only after it ran is known by that commit. */
    static CodeVersion version(SavedRun run, Path repository) throws IOException, InterruptedException {
        return CodeVersion.of(repository, run.code().withCommits(repository), run.created());
    }

    private static List<String> ids(List<RecordedRun> runs) {
        return runs.stream().flatMap(run -> run.headers().entrySet().stream())
                .filter(header -> header.getKey().equalsIgnoreCase(AgentRun.Headers.AGENT_RUN_ID)).map(Map.Entry::getValue).toList();
    }

    private Path copyOfCode(Stored run, String name) throws IOException {
        Path copy = folder.resolve(name);
        temporary.add(copy);
        Snapshot.link(run.folder().resolve(SavedRun.CODE), copy);
        return copy;
    }

    private Scenario.Run open(Stored stored, String name, Recordings where) throws IOException {
        Path log = folder.resolve(name + ".log");
        Files.copy(stored.folder().resolve(SavedRun.LOG), log);
        Path recordings = folder.resolve("recordings").resolve(name);
        if (stored.run().onServer() == null) Snapshot.link(stored.folder().resolve(SavedRun.RECORDINGS), recordings);
        RecordStore store = where.open(stored.run(), recordings, folder);
        return new Scenario.Run(store, log, stored.run().exitCode(), stored.run().failedCaptures());
    }

    /** Loads a recording. It stays open as long as the review. */
    Recording load(Scenario.Run run) throws IOException, InterruptedException {
        Recording recording = run.recorded().load();
        recordings.add(recording);
        if (recording.roots().isEmpty()) {
            throw new ReviewException("Nothing was recorded.\n"
                    + "Either the command failed, or the recorded packages are not the ones it uses (--packages),\n"
                    + "or nothing was clicked while logging was on.\nThe output of the program is in " + run.log());
        }
        return recording;
    }

    /** A copy of code that belongs to this review only while it is open. */
    void deleteWhenClosed(Path copy) {
        temporary.add(copy);
    }

    Report report() {
        return report;
    }

    void compare(Recording before, Recording now, Noise noise, Set<String> changed, SourceTree oldSource, SourceTree newSource)
            throws IOException {
        report.damaged = before.damaged() + now.damaged();
        MethodMatches matches = MethodMatches.between(oldSource, newSource, changed);
        report.projectModules = newSource.allModules();
        report.oldModules = oldSource.allModules();
        report.modules = new Modules(newSource, oldSource);
        report.moduleOf = className -> moduleOf(className, oldSource, newSource);
        comparer = chosen -> new Comparison(before.roots(), now.roots(), noise, oldSource, newSource, matches, chosen);
        report.comparison = comparer.compare(List.of());
        report.noise = noise.values();
    }

    /** Writes the page and the facts next to it. */
    void describe(String title, Path repository, Path project, ReviewedCode code, OldVersion.Base base, Collection<String> runsOnServer)
            throws IOException, InterruptedException {
        report.repository = repository.getFileName().toString();
        this.code = new CodeReview(repository);
        report.write(folder);
        new ReviewFacts(folder.getFileName().toString(), title, OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString(),
                OldVersion.userOf(repository), OldVersion.addressOf(repository), ReviewFacts.folder(repository, project),
                code, base, report.scenario, report.byHand, runsOnServer, null, null).write(folder);
    }

    Path page() {
        return folder.resolve(ReviewStore.PAGE);
    }

    /** Lets the user select any two of these runs on the page. */
    void offer(LivePage.Runs savedRuns) {
        runs = savedRuns;
    }

    /** Address of the page on which names can be changed. */
    URI live() throws IOException {
        if (live == null) live = new LivePage(report, folder, comparer, runs, code);
        return live.address();
    }

    @Override
    public void close() throws IOException {
        if (live != null) live.close();
        for (Recording recording : recordings) recording.close();
        for (Path copy : temporary) ReviewStore.delete(copy);
    }

    static String moduleOf(String className, SourceTree oldSource, SourceTree newSource) {
        String module = newSource.moduleOf(className);
        return module != null ? module : oldSource.moduleOf(className);
    }
}
