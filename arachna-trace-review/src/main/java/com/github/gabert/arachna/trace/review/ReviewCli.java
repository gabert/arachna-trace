package com.github.gabert.arachna.trace.review;

import com.github.gabert.arachna.trace.review.compare.Comparison;
import com.github.gabert.arachna.trace.review.compare.Noise;
import com.github.gabert.arachna.trace.review.recording.LocalStore;
import com.github.gabert.arachna.trace.review.recording.RecordStore;
import com.github.gabert.arachna.trace.review.recording.Recording;
import com.github.gabert.arachna.trace.review.report.Evidence;
import com.github.gabert.arachna.trace.review.report.Report;
import com.github.gabert.arachna.trace.review.report.ReviewFacts;
import com.github.gabert.arachna.trace.review.report.ReviewStore;
import com.github.gabert.arachna.trace.review.run.BuildCheck;
import com.github.gabert.arachna.trace.review.run.OldVersion;
import com.github.gabert.arachna.trace.review.run.ReviewException;
import com.github.gabert.arachna.trace.review.run.ReviewedCode;
import com.github.gabert.arachna.trace.review.run.Scenario;
import com.github.gabert.arachna.trace.review.run.Shell;
import com.github.gabert.arachna.trace.review.server.ReviewClient;
import com.github.gabert.arachna.trace.review.server.ServerStore;
import com.github.gabert.arachna.trace.review.server.TemporaryFolder;
import com.github.gabert.arachna.trace.review.source.MethodMatches;
import com.github.gabert.arachna.trace.review.source.SourceTree;

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** Runs a scenario on the old and the new code and writes the page that compares them. */
public final class ReviewCli {

    private final ReviewOptions options;
    /** Null when everything stays on this computer. */
    private ReviewClient server;
    private URI records;
    private final List<ServerStore> onServer = new ArrayList<>();
    private final List<Recording> opened = new ArrayList<>();
    private final ReviewStore store = ReviewStore.inHomeDirectory();

    private ReviewCli(ReviewOptions options) {
        this.options = options;
    }

    public static void main(String[] arguments) throws Exception {
        try {
            if (arguments.length == 1 && arguments[0].equals("list")) {
                ReviewStore.inHomeDirectory().list().forEach(System.out::println);
                return;
            }
            if (arguments.length > 0 && arguments[0].equals("keep")) {
                keep(new ReviewOptions(Arrays.copyOfRange(arguments, 1, arguments.length)));
                return;
            }
            ReviewOptions options = new ReviewOptions(arguments);
            if (options.isSet("help") || options.get("scenario") == null && options.get("app") == null) {
                System.out.println(ReviewOptions.HELP);
                return;
            }
            new ReviewCli(options).review();
        } catch (ReviewException problem) {
            System.err.println(problem.getMessage());
            System.exit(1);
        }
    }

    private static void keep(ReviewOptions options) throws IOException, InterruptedException {
        if (options.isSet("help")) {
            System.out.println(ReviewOptions.HELP);
            return;
        }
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

    private void review() throws IOException, InterruptedException {
        connect();
        Path project = options.project();
        Path repository = OldVersion.repositoryOf(project);
        OldVersion.Base base = OldVersion.find(repository, options.get("base"));
        ReviewedCode code = ReviewedCode.of(repository);
        Path output = store.create(project.getFileName().toString());
        Path old = Files.createDirectories(output.resolve("old-version"));
        try {
            say("Comparing your code with " + base.name() + " (" + base.commit().substring(0, 7) + ")");
            OldVersion.unpack(repository, base, old);
            SourceTree newSource = new SourceTree(repository);
            SourceTree oldSource = new SourceTree(old);
            Set<String> changed = newSource.changedSince(oldSource);
            if (changed.isEmpty()) {
                throw new ReviewException("There is no change in the Java code compared with " + base.name()
                        + ". Use --base to compare with an older commit, for example --base HEAD~1.");
            }
            OldVersion.saveDifference(repository, base, output.resolve("change.diff"));
            if (!options.isSet("old-tests")) OldVersion.useCurrentTests(repository, old);
            for (String file : options.list("copy")) OldVersion.copyLocalFile(repository, old, file);

            Path page = recordAndCompare(project, old.resolve(repository.relativize(project)), old, output,
                    packages(newSource), changed, oldSource, newSource,
                    Report.about(options.get("title"), code, base));
            new ReviewFacts(output.getFileName().toString(), options.get("title"), OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString(),
                    OldVersion.userOf(repository), OldVersion.addressOf(repository), ReviewFacts.folder(repository, project),
                    code, base, options.get("app") != null ? options.get("app") : options.get("scenario"),
                    options.get("app") != null, runIds(), null, null).write(output);
            say("Done: " + page);
            if (server != null) say("When the code is committed, share it with: java -jar arachna-review.jar keep");
            if (!options.isSet("no-open")) open(page);
        } finally {
            for (Recording recording : opened) recording.close();
            ReviewStore.delete(old);
            ReviewStore.deleteIfEmpty(output);
        }
    }

    /** With a server in the options, the recordings are stored there. It is checked before anything takes time. */
    private void connect() throws IOException, InterruptedException {
        if (options.get("server") == null) return;
        server = new ReviewClient(options.get("server"), System.getenv(ReviewClient.PASSWORD));
        records = server.connect();
        say("Storing the recordings on " + options.get("server"));
    }

    private RecordStore storeFor(String name, Path output) {
        if (server == null) return new LocalStore(output.resolve("recordings").resolve(name));
        ServerStore store = new ServerStore(server, records, System.getenv(ReviewClient.PASSWORD), output);
        onServer.add(store);
        return store;
    }

    private Collection<String> runIds() {
        return server == null ? null : onServer.stream().flatMap(store -> store.runIds().stream()).toList();
    }

    private Collection<String> packages(SourceTree source) {
        Collection<String> packages = options.list("packages").isEmpty() ? source.mainPackages() : options.list("packages");
        if (packages.isEmpty()) {
            throw new ReviewException("I could not find the packages of this project. Name them with --packages com.example");
        }
        say("Recording " + String.join(", ", packages));
        return packages;
    }

    private Path recordAndCompare(Path newProject, Path oldProject, Path old, Path output, Collection<String> packages,
                                  Set<String> changed, SourceTree oldSource, SourceTree newSource, Report report)
            throws IOException, InterruptedException {
        boolean byHand = options.get("app") != null;
        report.scenario = byHand ? options.get("app") : options.get("scenario");
        report.byHand = byHand;
        BuildCheck.refuseInstall(report.scenario);
        Scenario scenario = new Scenario(report.scenario, packages, options.agentSettings(), output);

        Recording before;
        Recording now;
        Noise noise;
        try {
            report.before = record(scenario, output, oldProject, "before", "the old code", byHand);
            before = read(report.before, "the old code");
            checkModules(report, before, changed, old, oldSource, newSource);
            report.now = record(scenario, output, newProject, "now", "your code", byHand);
            now = read(report.now, "your code");
            if (byHand || options.isSet("once")) {
                noise = Noise.byForm(before, now);
            } else {
                Scenario.Run again = record(scenario, output, oldProject, "before-again", "the old code again, to find values that always differ", false);
                noise = Noise.between(before, read(again, "the old code"));
                opened.remove(opened.size() - 1).close(); // frees the memory of its calls
            }
        } finally {
            scenario.removeAgent();
        }
        say("Comparing");
        report.damaged = before.damaged() + now.damaged();
        report.changed = changed;
        report.matches = MethodMatches.between(oldSource, newSource, changed);
        report.projectModules = newSource.allModules();
        report.moduleOf = className -> moduleOf(className, oldSource, newSource);
        report.comparison = new Comparison(before.roots(), now.roots(), noise, oldSource, newSource, report.matches);
        report.noise = noise.values();
        return report.write(output);
    }

    /** The same command runs on both versions, so the first run already shows whether it uses the right code. */
    private void checkModules(Report report, Recording before, Set<String> changed, Path old,
                              SourceTree oldSource, SourceTree newSource) throws IOException {
        Set<String> used = modules(before.classNames(), oldSource, newSource);
        Set<String> changedModules = modules(changed.stream().map(SourceTree::classOf).toList(), oldSource, newSource);
        Set<String> usedFromOutside = BuildCheck.modulesNotBuilt(old, oldSource, used);
        Set<String> wrong = new TreeSet<>(usedFromOutside);
        wrong.retainAll(changedModules);
        if (!wrong.isEmpty() && !options.isSet("trust-build")) throw BuildCheck.wrongVersion(wrong);
        report.modulesFromOutside = usedFromOutside;
        report.changedModulesNotBuilt = BuildCheck.modulesNotBuilt(old, oldSource, changedModules);
        report.changedModulesNotBuilt.removeAll(usedFromOutside);
    }

    private static Set<String> modules(Collection<String> classNames, SourceTree oldSource, SourceTree newSource) {
        Set<String> modules = new TreeSet<>();
        for (String className : classNames) {
            String module = moduleOf(className, oldSource, newSource);
            if (module != null) modules.add(module);
        }
        return modules;
    }

    private static String moduleOf(String className, SourceTree oldSource, SourceTree newSource) {
        String module = newSource.moduleOf(className);
        return module != null ? module : oldSource.moduleOf(className);
    }

    private Scenario.Run record(Scenario scenario, Path output, Path project, String name, String what, boolean byHand)
            throws IOException, InterruptedException {
        say("Running " + what);
        Shell.WaitForUser user = !byHand ? null : program -> {
            say("  Wait until the application is ready, then click through your case.");
            say("  Press Enter here when you are done. (Its output: " + scenario.logOf(name) + ")");
            waitForEnter(program);
            say("  Stopping it");
        };
        Scenario.Run run = scenario.record(project, name, storeFor(name, output), user);
        if (run.exitCode() != 0) say("  The command ended with an error (exit code " + run.exitCode() + "). See " + run.log());
        return run;
    }

    private static void waitForEnter(Process program) throws IOException, InterruptedException {
        while (program.isAlive()) {
            if (System.in.available() > 0) {
                int typed = System.in.read();
                if (typed == '\n' || typed == '\r') {
                    while (System.in.available() > 0) System.in.read();
                    return;
                }
            } else {
                Thread.sleep(100);
            }
        }
        say("  The application ended by itself.");
    }

    private Recording read(Scenario.Run run, String what) throws IOException, InterruptedException {
        Recording recording = run.recorded().load();
        opened.add(recording);
        if (recording.roots().isEmpty()) {
            throw new ReviewException("Nothing was recorded for " + what + ".\n"
                    + "Either the command failed, or the recorded packages are not the ones it uses (--packages).\n"
                    + "Its output is in " + run.log());
        }
        return recording;
    }

    private static void open(Path page) {
        try {
            if (!GraphicsEnvironment.isHeadless() && Desktop.isDesktopSupported()) Desktop.getDesktop().browse(page.toUri());
        } catch (IOException | UnsupportedOperationException noBrowser) {
            say("Open the page yourself; no browser could be started.");
        }
    }

    private static void say(String text) {
        System.out.println(text);
    }
}
