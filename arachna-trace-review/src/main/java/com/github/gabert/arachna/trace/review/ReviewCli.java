package com.github.gabert.arachna.trace.review;

import com.github.gabert.arachna.trace.review.compare.Noise;
import com.github.gabert.arachna.trace.review.recording.RecordStore;
import com.github.gabert.arachna.trace.review.recording.Recording;
import com.github.gabert.arachna.trace.review.report.Evidence;
import com.github.gabert.arachna.trace.review.report.Report;
import com.github.gabert.arachna.trace.review.report.ReviewFacts;
import com.github.gabert.arachna.trace.review.report.ReviewStore;
import com.github.gabert.arachna.trace.review.report.RunStore;
import com.github.gabert.arachna.trace.review.report.RunStore.Stored;
import com.github.gabert.arachna.trace.review.report.SavedRun;
import com.github.gabert.arachna.trace.review.run.Application;
import com.github.gabert.arachna.trace.review.run.BuildCheck;
import com.github.gabert.arachna.trace.review.run.CodeVersion;
import com.github.gabert.arachna.trace.review.run.OldVersion;
import com.github.gabert.arachna.trace.review.run.ReviewException;
import com.github.gabert.arachna.trace.review.run.ReviewedCode;
import com.github.gabert.arachna.trace.review.run.Scenario;
import com.github.gabert.arachna.trace.review.run.Snapshot;
import com.github.gabert.arachna.trace.review.server.ReviewClient;
import com.github.gabert.arachna.trace.review.server.ServerStore;
import com.github.gabert.arachna.trace.review.server.TemporaryFolder;
import com.github.gabert.arachna.trace.review.source.CodeDiff;
import com.github.gabert.arachna.trace.review.source.SourceTree;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/** Runs a program on the old and the new code and writes the page that compares them. */
public final class ReviewCli {

    private final ReviewOptions options;
    private final ReviewStore store = ReviewStore.inHomeDirectory();

    private ReviewCli(ReviewOptions options) {
        this.options = options;
    }

    public static void main(String[] arguments) throws Exception {
        String command = arguments.length > 0 && !arguments[0].startsWith("--") ? arguments[0] : "";
        try {
            ReviewOptions options = new ReviewOptions(command.isEmpty() ? arguments : Arrays.copyOfRange(arguments, 1, arguments.length));
            if (options.isSet("help")) {
                System.out.println(ReviewOptions.HELP);
                return;
            }
            switch (command) {
                case "list" -> ReviewStore.inHomeDirectory().list().forEach(System.out::println);
                case "keep" -> keep(options);
                case "before" -> new ReviewCli(options).before();
                case "after" -> new ReviewCli(options).after();
                case "" -> {
                    if (options.get("scenario") != null || options.isGiven("app")) new ReviewCli(options).review();
                    else if (System.console() != null) Cockpit.run(options);
                    else System.out.println(ReviewOptions.HELP);
                }
                default -> throw new ReviewException("I do not understand '" + command + "'. Use --help to see the options.");
            }
        } catch (ReviewException problem) {
            System.err.println(problem.getMessage());
            System.exit(1);
        }
    }

    private static void keep(ReviewOptions options) throws IOException, InterruptedException {
        Path project = options.project();
        Path repository = OldVersion.repositoryOf(project);
        String server = options.get("server");
        if (server == null && options.get("evidence") == null) {
            throw new ReviewException("Say where to keep it, with --server <address> or --evidence <folder>, "
                    + "or once with a line server=<address> or evidence=<folder> in " + ReviewOptions.FILE + ".");
        }
        Path review = ReviewStore.inHomeDirectory().find(options.get("review"), repository, project);
        say("Keeping " + ReviewStore.titleOf(review));
        String ticket = options.get("ticket") != null ? options.get("ticket") : ReviewFacts.ticketOf(review);
        if (ticket != null) say("Ticket: " + ticket);
        String pullRequest = options.get("pull-request");
        boolean withRecordings = !options.isSet("without-recordings");
        if (server != null) {
            say("Done: " + new ReviewClient(server, System.getenv(ReviewClient.PASSWORD)).keep(review, repository, ticket, pullRequest));
            if (Files.exists(review.resolve("recordings"))) say("Its recordings were made without the server and stay on this computer.");
            return;
        }
        Evidence evidence = new Evidence(project.resolve(options.get("evidence"))).outsideOf(repository);
        try (TemporaryFolder folder = TemporaryFolder.create()) {
            Evidence.collect(review, repository, ticket, pullRequest, withRecordings, folder.path());
            say("Done: " + evidence.folderOf(evidence.add(folder.path())));
        }
        say("It contains recorded values in plain text. If the folder is a git repository, commit and push it there.");
    }

    /** Records the program as it is now. The code can be changed afterwards, in the same folder. */
    private void before() throws IOException, InterruptedException {
        if (options.get("app") == null && options.get("scenario") == null) {
            throw new ReviewException("Say how to start the application, e.g. before --app \"mvn spring-boot:run\".");
        }
        Recordings where = connect();
        boolean byHand = options.get("app") != null;
        Stored saved = recordRun(SavedRun.BEFORE, byHand ? options.get("app") : options.get("scenario"), byHand, where, Set.of());
        int requests = saved.run().requests().size();
        say("Recorded " + requests + (requests == 1 ? " request." : " requests."));
        say("Now the code can be changed. Then record it again and compare, in this folder:");
        say("  java -jar arachna-review.jar after");
    }

    /** Records the changed program and compares it with the last recording from before. */
    private void after() throws IOException, InterruptedException {
        Path project = options.project();
        Path repository = OldVersion.repositoryOf(project);
        Stored before = RunStore.inHomeDirectory().lastBefore(project);
        SavedRun earlier = before.run();
        SourceTree oldSource = new SourceTree(before.folder().resolve(SavedRun.CODE));
        say("Comparing your code with " + earlier.base().description() + ", recorded " + earlier.created());
        if (new SourceTree(repository).changedSince(oldSource).isEmpty()) {
            throw new ReviewException("The Java code has not changed since the recording of " + earlier.created() + ".");
        }
        Recordings where = connect();
        where.open(earlier, before.folder(), before.folder()); // says at once when it is stored elsewhere
        Stored now = recordRun(SavedRun.AFTER, earlier.command(), earlier.byHand(), where, oldSource.mainPackages());
        say("Comparing");
        try (OpenReview review = OpenReview.of(before, now, options.get("title"), where, store, repository, project)) {
            show(review, where);
        }
    }

    private Stored recordRun(String name, String command, boolean byHand, Recordings where, Set<String> morePackages)
            throws IOException, InterruptedException {
        Path project = options.project();
        Path repository = OldVersion.repositoryOf(project);
        Path folder = RunStore.inHomeDirectory().create(project.getFileName().toString());
        try {
            ReviewedCode code = ReviewedCode.of(repository);
            SourceTree source = new SourceTree(repository);
            Snapshot.take(repository, source, folder.resolve(SavedRun.CODE));
            Scenario scenario = new Scenario(command, packages(source, morePackages), options.agentSettings(), folder);
            RecordStore recorded = where.create(folder.resolve(SavedRun.RECORDINGS), folder);
            Scenario.Run run;
            try {
                run = record(scenario, project, "output", "your code", recorded, byHand);
            } finally {
                scenario.removeAgent();
            }
            SavedRun saved = SavedRun.of(run, project, name, code, command, byHand, Recordings.onServer(recorded));
            saved.write(folder);
            return new Stored(folder, saved);
        } finally {
            if (!SavedRun.isIn(folder)) {
                ReviewStore.delete(folder.resolve(SavedRun.CODE));
                ReviewStore.deleteIfEmpty(folder);
            }
        }
    }

    private void review() throws IOException, InterruptedException {
        Recordings where = connect();
        Path project = options.project();
        Path repository = OldVersion.repositoryOf(project);
        OldVersion.Base base = OldVersion.find(repository, options.get("base"));
        ReviewedCode code = ReviewedCode.of(repository);
        Path output = store.create(project.getFileName().toString());
        Path old = Files.createDirectories(output.resolve("old-version"));
        try {
            say("Comparing your code with " + base.description());
            OldVersion.unpack(repository, base, old);
            SourceTree newSource = new SourceTree(repository);
            SourceTree oldSource = new SourceTree(old);
            Set<String> changed = newSource.changedSince(oldSource);
            if (changed.isEmpty()) {
                throw new ReviewException("There is no change in the Java code compared with " + base.name()
                        + ". Use --base to compare with an older commit, for example --base HEAD~1.");
            }
            OldVersion.saveDifference(repository, base, output.resolve("change.diff"));
            // Before the old version gets the tests and local files of the new one.
            List<CodeDiff.Change> codeDiff = CodeDiff.between(old, CodeDiff.filesIn(old), repository, Snapshot.files(repository, newSource));
            if (!options.isSet("old-tests")) OldVersion.useCurrentTests(repository, old);
            for (String file : options.list("copy")) OldVersion.copyLocalFile(repository, old, file);

            try (OpenReview review = new OpenReview(output, Report.about(options.get("title"),
                    CodeVersion.of(repository, base), CodeVersion.of(repository, code, CodeVersion.now())))) {
                review.report().codeDiff = codeDiff;
                recordAndCompare(review, where, project, old.resolve(repository.relativize(project)), old, changed, oldSource, newSource);
                Report report = review.report();
                review.describe(options.get("title"), repository, project, code, base, !where.onServer() ? null
                        : Stream.of(report.before, report.now).flatMap(run -> ((ServerStore) run.recorded()).runIds().stream()).toList());
                show(review, where);
            }
        } finally {
            ReviewStore.delete(old);
            ReviewStore.deleteIfEmpty(output);
        }
    }

    private Recordings connect() throws IOException, InterruptedException {
        Recordings where = Recordings.connect(options);
        if (where.onServer()) say("Storing the recordings on " + options.get("server"));
        return where;
    }

    private Collection<String> packages(SourceTree source, Set<String> more) {
        Collection<String> packages = options.packages(source, more);
        say("Recording " + String.join(", ", packages));
        return packages;
    }

    private void recordAndCompare(OpenReview review, Recordings where, Path newProject, Path oldProject, Path old,
                                  Set<String> changed, SourceTree oldSource, SourceTree newSource) throws IOException, InterruptedException {
        Report report = review.report();
        boolean byHand = options.isGiven("app");
        report.scenario = byHand ? options.get("app") : options.get("scenario");
        report.byHand = byHand;
        BuildCheck.refuseInstall(report.scenario);
        Scenario scenario = new Scenario(report.scenario, packages(newSource, Set.of()), options.agentSettings(), review.folder);
        Path recordings = review.folder.resolve("recordings");
        try {
            report.before = record(scenario, oldProject, "before", "the old code", where.create(recordings.resolve("before"), review.folder), byHand);
            Recording before = review.load(report.before);
            checkModules(report, before, changed, old, oldSource, newSource);
            report.now = record(scenario, newProject, "now", "your code", where.create(recordings.resolve("now"), review.folder), byHand);
            Recording now = review.load(report.now);
            Noise noise;
            if (byHand || options.isSet("once")) {
                noise = Noise.byForm(before, now);
            } else {
                Scenario.Run again = record(scenario, oldProject, "before-again", "the old code again, to find values that always differ",
                        where.create(recordings.resolve("before-again"), review.folder), false);
                try (Recording same = again.recorded().load()) {
                    noise = Noise.between(before, same);
                }
            }
            say("Comparing");
            review.compare(before, now, noise, changed, oldSource, newSource);
        } finally {
            scenario.removeAgent();
        }
    }

    /** The same command runs on both versions, so the first run already shows whether it uses the right code. */
    private void checkModules(Report report, Recording before, Set<String> changed, Path old,
                              SourceTree oldSource, SourceTree newSource) throws IOException {
        Set<String> used = modules(before.classNames(), oldSource, newSource);
        Set<String> changedModules = changedModules(changed, oldSource, newSource);
        Set<String> usedFromOutside = BuildCheck.modulesNotBuilt(old, oldSource, used);
        Set<String> wrong = new TreeSet<>(usedFromOutside);
        wrong.retainAll(changedModules);
        if (!wrong.isEmpty() && !options.isSet("trust-build")) throw BuildCheck.wrongVersion(wrong);
        report.modulesFromOutside = usedFromOutside;
        report.changedModulesNotBuilt = BuildCheck.modulesNotBuilt(old, oldSource, changedModules);
        report.changedModulesNotBuilt.removeAll(usedFromOutside);
    }

    private static Set<String> changedModules(Set<String> changed, SourceTree oldSource, SourceTree newSource) {
        return modules(changed.stream().map(SourceTree::classOf).toList(), oldSource, newSource);
    }

    private static Set<String> modules(Collection<String> classNames, SourceTree oldSource, SourceTree newSource) {
        Set<String> modules = new TreeSet<>();
        for (String className : classNames) {
            String module = OpenReview.moduleOf(className, oldSource, newSource);
            if (module != null) modules.add(module);
        }
        return modules;
    }

    private Scenario.Run record(Scenario scenario, Path project, String name, String what, RecordStore recorded, boolean byHand)
            throws IOException, InterruptedException {
        say("Running " + what);
        Scenario.Run run = byHand ? recordByHand(scenario, project, name, recorded) : scenario.record(project, name, recorded);
        if (run.exitCode() != 0) say("  The command ended with an error (exit code " + run.exitCode() + "). See " + run.log());
        return run;
    }

    private Scenario.Run recordByHand(Scenario scenario, Path project, String name, RecordStore recorded) throws IOException, InterruptedException {
        int exitCode;
        try (Application application = scenario.start(project, name)) {
            say("  Wait until the application is ready and go to where your case begins. (Its output: " + application.log() + ")");
            say("  Nothing is recorded yet. Press Enter here to start recording.");
            if (waitForEnter(application::isRunning)) {
                application.startLogging(recorded);
                say("  Recording. Click through your case, then press Enter here to end the recording.");
                waitForEnter(application::isRunning);
                if (!application.endLogging() && application.isRunning()) say("  Some calls are still running. They are recorded without their end.");
            }
            say(application.isRunning() ? "  Recording ended, stopping the application" : "  The application ended by itself.");
            exitCode = application.exitCode();
        }
        return new Scenario.Run(recorded, scenario.logOf(name), exitCode, Scenario.countFailedCaptures(scenario.logOf(name)));
    }

    /** With a person at the keyboard, requests can be named on the page until they press Enter. */
    private void show(OpenReview review, Recordings where) throws IOException, InterruptedException {
        say("Done: " + review.page());
        if (where.onServer()) say("When the code is committed, share it with: java -jar arachna-review.jar keep");
        if (options.isSet("no-open")) return;
        if (System.console() == null && !review.report().byHand) {
            Browser.open(review.page().toUri());
            return;
        }
        if (!Browser.open(review.live())) say("Open the page yourself, no browser could be started.");
        say("On the page you can name requests: " + review.live());
        say("Everything is saved at once. Press Enter here when you are done; afterwards the page can only be read.");
        waitForEnter(() -> true);
    }

    /** Returns false when {@code running} ended before the user pressed Enter. */
    private static boolean waitForEnter(BooleanSupplier running) throws IOException, InterruptedException {
        while (running.getAsBoolean()) {
            if (System.in.available() > 0) {
                int typed = System.in.read();
                if (typed == '\n' || typed == '\r') {
                    while (System.in.available() > 0) System.in.read();
                    return true;
                }
            } else {
                Thread.sleep(100);
            }
        }
        return false;
    }

    private static void say(String text) {
        System.out.println(text);
    }
}
