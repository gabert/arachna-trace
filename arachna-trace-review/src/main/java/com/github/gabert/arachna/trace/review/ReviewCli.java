package com.github.gabert.arachna.trace.review;

import com.github.gabert.arachna.trace.review.compare.Comparison;
import com.github.gabert.arachna.trace.review.compare.Noise;
import com.github.gabert.arachna.trace.review.recording.Recording;
import com.github.gabert.arachna.trace.review.recording.RecordingReader;
import com.github.gabert.arachna.trace.review.report.Report;
import com.github.gabert.arachna.trace.review.report.ReviewStore;
import com.github.gabert.arachna.trace.review.run.BuildCheck;
import com.github.gabert.arachna.trace.review.run.OldVersion;
import com.github.gabert.arachna.trace.review.run.ReviewException;
import com.github.gabert.arachna.trace.review.run.Scenario;
import com.github.gabert.arachna.trace.review.run.Shell;
import com.github.gabert.arachna.trace.review.source.MethodMatches;
import com.github.gabert.arachna.trace.review.source.SourceTree;

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Set;
import java.util.TreeSet;

/** Runs a scenario on the old and the new code and writes the page that compares them. */
public final class ReviewCli {

    private final ReviewOptions options;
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

    private void review() throws IOException, InterruptedException {
        Path project = options.project();
        Path repository = OldVersion.repositoryOf(project);
        OldVersion.Base base = OldVersion.find(repository, options.get("base"));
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
                    Report.about(options.get("title"), OldVersion.branchOf(repository), base));
            say("Done: " + page);
            if (!options.isSet("no-open")) open(page);
        } finally {
            ReviewStore.delete(old);
            ReviewStore.deleteIfEmpty(output);
        }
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
            report.before = record(scenario, oldProject, "before", "the old code", byHand);
            before = read(report.before, "the old code");
            checkModules(report, before, changed, old, oldSource, newSource);
            report.now = record(scenario, newProject, "now", "your code", byHand);
            now = read(report.now, "your code");
            if (byHand || options.isSet("once")) {
                noise = Noise.byForm(before, now);
            } else {
                Scenario.Run again = record(scenario, oldProject, "before-again", "the old code again, to find values that always differ", false);
                noise = Noise.between(before, read(again, "the old code"));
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

    private Scenario.Run record(Scenario scenario, Path project, String name, String what, boolean byHand)
            throws IOException, InterruptedException {
        say("Running " + what);
        Shell.WaitForUser user = !byHand ? null : program -> {
            say("  Wait until the application is ready, then click through your case.");
            say("  Press Enter here when you are done. (Its output: " + scenario.logOf(name) + ")");
            waitForEnter(program);
            say("  Stopping it");
        };
        Scenario.Run run = scenario.record(project, name, user);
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

    private static Recording read(Scenario.Run run, String what) throws IOException {
        Recording recording = RecordingReader.read(run.recording());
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
