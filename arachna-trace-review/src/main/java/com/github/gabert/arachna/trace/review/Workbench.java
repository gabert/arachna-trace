package com.github.gabert.arachna.trace.review;

import com.github.gabert.arachna.trace.review.recording.LiveCalls;
import com.github.gabert.arachna.trace.review.recording.RecordStore;
import com.github.gabert.arachna.trace.review.report.ReviewStore;
import com.github.gabert.arachna.trace.review.report.RunStore;
import com.github.gabert.arachna.trace.review.report.RunStore.Stored;
import com.github.gabert.arachna.trace.review.report.SavedRun;
import com.github.gabert.arachna.trace.review.run.Application;
import com.github.gabert.arachna.trace.review.run.OldVersion;
import com.github.gabert.arachna.trace.review.run.ReviewException;
import com.github.gabert.arachna.trace.review.run.ReviewedCode;
import com.github.gabert.arachna.trace.review.run.Scenario;
import com.github.gabert.arachna.trace.review.run.Snapshot;
import com.github.gabert.arachna.trace.review.source.SourceTree;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * What the cockpit works with: the application that is running, what is being
 * logged, and the runs and reviews that exist already.
 */
final class Workbench implements AutoCloseable {

    /** Folders of the running application, deleted when it is stopped. */
    private static final String RUNNING = "running";
    /** Names the process that uses such a folder. */
    private static final String OWNER = "pid";

    final Path project;
    private final Path repository;
    private final ReviewOptions options;
    private final Recordings where;
    private final RunStore runs;
    private final ReviewStore reviews;
    private final Path home;
    /** Reviews whose pages can still be changed, by their folder. */
    private final Map<Path, OpenReview> open = new HashMap<>();

    /** Also read by the thread that watches the code. */
    private volatile Application application;
    private Path applicationFolder;
    private String command;
    private ReviewedCode code;

    private String name = "";
    private Path runFolder;
    private RecordStore recorded;
    private final Map<LiveCalls.Request, String> names = new HashMap<>();
    private final List<SavedRun.Checkpoint> checkpoints = new ArrayList<>();

    /** @param home folder in which everything is stored */
    Workbench(ReviewOptions options, Path home) throws IOException, InterruptedException {
        this.options = options;
        this.home = home;
        this.project = options.project();
        this.repository = OldVersion.repositoryOf(project);
        this.where = Recordings.connect(options);
        this.runs = new RunStore(home.resolve("runs"));
        this.reviews = new ReviewStore(home.resolve("review"));
        deleteLeftovers();
        this.command = options.get("app");
        if (command == null) {
            List<Stored> earlier = runs();
            command = earlier.isEmpty() ? "" : earlier.get(earlier.size() - 1).run().command();
        }
    }

    /** Folders of an earlier cockpit that was closed without quitting. */
    private void deleteLeftovers() throws IOException {
        Path running = home.resolve(RUNNING);
        if (!Files.isDirectory(running)) return;
        List<Path> folders;
        try (Stream<Path> found = Files.list(running)) {
            folders = found.toList();
        }
        for (Path folder : folders) {
            Path owner = folder.resolve(OWNER);
            if (Files.exists(owner) && ProcessHandle.of(Long.parseLong(Files.readString(owner))).isEmpty()) ReviewStore.delete(folder);
        }
    }

    // ---- The application ----------------------------------------------------

    /** The command that starts it, empty when it is not known yet. */
    String command() {
        return command;
    }

    /** Null when it was not started. It can have ended by itself. */
    Application application() {
        return application;
    }

    /** The version of the code the application runs. */
    String codeDescription() {
        return code.description();
    }

    void startApplication(String givenCommand) throws IOException, InterruptedException {
        if (givenCommand.isBlank()) throw new ReviewException("There is no command to start the application with.");
        command = givenCommand.strip();
        applicationFolder = new RunStore(home.resolve(RUNNING)).create(project.getFileName().toString());
        try {
            Files.writeString(applicationFolder.resolve(OWNER), String.valueOf(ProcessHandle.current().pid()));
            code = ReviewedCode.of(repository);
            SourceTree source = new SourceTree(repository);
            Snapshot.take(repository, source, applicationFolder.resolve(SavedRun.CODE));
            Scenario scenario = new Scenario(command, options.packages(source, Set.of()), options.agentSettings(), applicationFolder);
            application = scenario.start(project, "output");
        } finally {
            if (application == null) ReviewStore.delete(applicationFolder);
        }
    }

    /** Logging has to be ended before. */
    void stopApplication() throws IOException, InterruptedException {
        Application stopped = application;
        application = null;
        try {
            stopped.close();
        } finally {
            ReviewStore.delete(applicationFolder);
        }
    }

    /** Number of Java files that were changed after the application was started, so it does not run them yet. */
    int filesChangedSinceStart() throws IOException {
        return application == null ? 0 : Snapshot.changedFiles(repository, applicationFolder.resolve(SavedRun.CODE));
    }

    // ---- Logging ------------------------------------------------------------

    boolean isLogging() {
        return application != null && application.isLogging();
    }

    String runName() {
        return name;
    }

    void startLogging(String runName) throws IOException, InterruptedException {
        if (application == null || !application.isRunning()) throw new ReviewException("Start the application first.");
        name = runName;
        names.clear();
        checkpoints.clear();
        runFolder = Files.createDirectory(applicationFolder.resolve("run"));
        recorded = where.create(runFolder.resolve(SavedRun.RECORDINGS), runFolder);
        application.startLogging(recorded);
    }

    /** Saves what was logged as a new run. Returns a remark for the user, or null. */
    String endLogging() throws IOException, InterruptedException {
        LiveCalls live = application.live();
        try {
            boolean complete = application.endLogging();
            Files.copy(application.log(), runFolder.resolve(SavedRun.LOG));
            if (live.requests().isEmpty()) return "Nothing was recorded, so no run was saved.";
            Snapshot.link(applicationFolder.resolve(SavedRun.CODE), runFolder.resolve(SavedRun.CODE));
            Scenario.Run run = new Scenario.Run(recorded, runFolder.resolve(SavedRun.LOG), application.exitCode(),
                    Scenario.countFailedCaptures(runFolder.resolve(SavedRun.LOG)));
            SavedRun.of(run, project, name, code, command, true, Recordings.onServer(recorded)).with(names, checkpoints).write(runFolder);
            // Only finished runs get into the store.
            Files.move(runFolder, runs.create(project.getFileName().toString()), StandardCopyOption.REPLACE_EXISTING);
            return complete ? null : "Some calls were still running. They were saved without their end.";
        } finally {
            ReviewStore.delete(runFolder);
        }
    }

    List<LiveCalls.Request> liveRequests() {
        return application.live().requests();
    }

    long liveCalls() {
        return application.live().calls();
    }

    List<SavedRun.Checkpoint> liveCheckpoints() {
        return checkpoints;
    }

    void addCheckpoint(long time, String text) {
        checkpoints.add(new SavedRun.Checkpoint(time, text));
    }

    String nameOf(LiveCalls.Request request) {
        return names.getOrDefault(request, "");
    }

    void nameRequest(LiveCalls.Request request, String text) {
        names.put(request, text);
    }

    void nameThisRun(String text) {
        name = text;
    }

    // ---- What exists already --------------------------------------------------

    List<Stored> runs() throws IOException {
        return runs.list(project);
    }

    void delete(Stored run) throws IOException {
        ReviewStore.delete(run.folder());
    }

    /** Folders of the finished comparisons, the oldest first. */
    List<Path> reviews() throws IOException, InterruptedException {
        return reviews.of(repository, project);
    }

    Path compare(Stored before, Stored now) throws IOException, InterruptedException {
        String title = before.run().name().isEmpty() || now.run().name().isEmpty() ? null
                : before.run().name() + " \u2192 " + now.run().name();
        OpenReview review = OpenReview.of(before, now, title, where, reviews, repository, project);
        open.put(review.folder, review);
        return review.folder;
    }

    /** Address of the page. Names and pairs can be changed on it if it was made since the cockpit was started. */
    URI pageOf(Path review) throws IOException {
        OpenReview changeable = open.get(review);
        return changeable != null ? changeable.live() : review.resolve(ReviewStore.PAGE).toUri();
    }

    void deleteReview(Path review) throws IOException {
        OpenReview changeable = open.remove(review);
        if (changeable != null) changeable.close();
        ReviewStore.delete(review);
    }

    @Override
    public void close() throws IOException, InterruptedException {
        if (application != null) stopApplication();
        for (OpenReview review : open.values()) review.close();
    }
}
