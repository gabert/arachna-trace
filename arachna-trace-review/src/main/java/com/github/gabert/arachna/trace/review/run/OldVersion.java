package com.github.gabert.arachna.trace.review.run;

import com.github.gabert.arachna.trace.review.source.SourceTree;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The code the change is compared with, unpacked from git into its own folder.
 * The user's repository, branch and working files are only read.
 */
public final class OldVersion {

    /**
     * @param commit  full hash, null for code that was not committed
     * @param name    what the user would call it, e.g. a branch
     * @param modules the same for modules that have a repository of their own, by folder; null when there are none
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Base(String commit, String name, Map<String, Base> modules) {

        public String description() {
            StringBuilder text = new StringBuilder(commit == null || commit.startsWith(name) ? name : name + " (" + commit.substring(0, 7) + ")");
            if (modules != null) modules.forEach((folder, base) -> text.append(", ").append(folder).append(": ").append(base.description()));
            return text.toString();
        }
    }

    private static final List<String> MAIN_BRANCHES = List.of("origin/HEAD", "origin/main", "origin/master", "main", "master");

    private OldVersion() {}

    public static Path repositoryOf(Path project) throws IOException, InterruptedException {
        String root = Shell.git(project, "rev-parse", "--show-toplevel");
        if (root == null) throw new ReviewException(project + " is not inside a git repository.");
        return Path.of(root).toRealPath();
    }

    public static String branchOf(Path repository) throws IOException, InterruptedException {
        String branch = Shell.git(repository, "rev-parse", "--abbrev-ref", "HEAD");
        return branch == null || branch.equals("HEAD") ? "the current commit" : branch;
    }

    /**
     * Where the repository comes from, or its folder when it has no origin.
     * A login that is part of the address is left out.
     */
    public static String addressOf(Path repository) throws IOException, InterruptedException {
        String address = Shell.git(repository, "remote", "get-url", "origin");
        return address == null || address.isEmpty() ? repository.getFileName().toString()
                : address.replaceFirst("(?<=://)[^/@]*@", "");
    }

    /** The name git knows for the person at this computer, or null. */
    public static String userOf(Path repository) throws IOException, InterruptedException {
        return Shell.git(repository, "config", "user.name");
    }

    /**
     * The requested commit, or the point where the current branch left the main branch.
     * That point is also used for modules whose own repository does not know the request.
     */
    public static Base find(Path repository, String requested) throws IOException, InterruptedException {
        Map<String, Base> modules = new TreeMap<>();
        for (String folder : Repositories.inside(repository)) {
            Path module = repository.resolve(folder);
            String commit = requested == null ? null : commitOf(module, requested);
            modules.put(folder, commit != null ? new Base(commit, requested, null) : branchPoint(module));
        }
        Base own;
        if (requested == null) {
            own = branchPoint(repository);
        } else {
            String commit = commitOf(repository, requested);
            if (commit == null) throw new ReviewException("git does not know '" + requested + "'.");
            own = new Base(commit, requested, null);
        }
        return new Base(own.commit(), own.name(), modules.isEmpty() ? null : modules);
    }

    private static String commitOf(Path repository, String requested) throws IOException, InterruptedException {
        return Shell.git(repository, "rev-parse", "--verify", "--quiet", requested + "^{commit}");
    }

    private static Base branchPoint(Path repository) throws IOException, InterruptedException {
        String head = Shell.git(repository, "rev-parse", "HEAD");
        if (head == null) throw new ReviewException("The repository in " + repository + " has no commit yet, so there is nothing to compare with.");
        for (String branch : MAIN_BRANCHES) {
            String commit = Shell.git(repository, "merge-base", "HEAD", branch);
            if (commit != null && !commit.equals(head)) return new Base(commit, branch, null);
        }
        return new Base(head, "the last commit", null);
    }

    public static void unpack(Path repository, Base base, Path target) throws IOException, InterruptedException {
        unpackOne(repository, base, target);
        if (base.modules() == null) return;
        for (Map.Entry<String, Base> module : base.modules().entrySet()) {
            unpackOne(repository.resolve(module.getKey()), module.getValue(), Files.createDirectories(target.resolve(module.getKey())));
        }
    }

    private static void unpackOne(Path repository, Base base, Path target) throws IOException, InterruptedException {
        Path zip = target.resolveSibling(target.getFileName() + ".zip");
        if (Shell.git(repository, "archive", "--format=zip", "-o", zip.toString(), base.commit()) == null) {
            throw new ReviewException("git could not export " + base.name() + ".");
        }
        try (InputStream file = Files.newInputStream(zip); ZipInputStream entries = new ZipInputStream(file)) {
            for (ZipEntry entry = entries.getNextEntry(); entry != null; entry = entries.getNextEntry()) {
                Path path = target.resolve(entry.getName()).normalize();
                if (!path.startsWith(target)) throw new IOException("Unexpected path in archive: " + entry.getName());
                if (entry.isDirectory()) {
                    Files.createDirectories(path);
                } else {
                    Files.createDirectories(path.getParent());
                    Files.copy(entries, path, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        Files.delete(zip);
        // git archives keep no executable flag that Java restores; wrappers need it.
        for (String wrapper : List.of("mvnw", "gradlew")) target.resolve(wrapper).toFile().setExecutable(true);
    }

    /** Both versions must run the same scenario, so the old code gets today's tests. */
    public static void useCurrentTests(Path repository, Path target) throws IOException, InterruptedException {
        useCurrentTestsOfOne(repository, target);
        for (String folder : Repositories.inside(repository)) useCurrentTestsOfOne(repository.resolve(folder), target.resolve(folder));
    }

    private static void useCurrentTestsOfOne(Path repository, Path target) throws IOException, InterruptedException {
        String tracked = Shell.git(repository, "-c", "core.quotepath=off", "ls-files", "--cached", "--others", "--exclude-standard");
        if (tracked == null) return;
        for (String file : tracked.split("\n")) {
            if (SourceTree.isTest(file) && Files.isRegularFile(repository.resolve(file))) copy(repository, target, file);
        }
    }

    /** For files the scenario needs but git does not have, such as local settings. */
    public static void copyLocalFile(Path repository, Path target, String file) throws IOException {
        Path source = repository.resolve(file);
        if (!Files.exists(source)) throw new ReviewException("Cannot copy " + source + ": it does not exist.");
        try (Stream<Path> files = Files.walk(source)) {
            for (Path found : files.filter(Files::isRegularFile).toList()) {
                copy(repository, target, repository.relativize(found).toString());
            }
        }
    }

    /** The full code difference, uncommitted and new files included, as evidence next to the recordings. */
    public static void saveDifference(Path repository, Base base, Path target) throws IOException, InterruptedException {
        StringBuilder difference = new StringBuilder();
        addDifference(repository, "", base, difference);
        if (base.modules() != null) {
            for (Map.Entry<String, Base> module : base.modules().entrySet()) {
                addDifference(repository.resolve(module.getKey()), module.getKey() + "/", module.getValue(), difference);
            }
        }
        Files.writeString(target, difference);
    }

    /** @param place folder of the repository in the project, empty or with a slash at its end */
    private static void addDifference(Path repository, String place, Base base, StringBuilder difference) throws IOException, InterruptedException {
        String known = Shell.git(repository, "diff", "--no-color", "--no-ext-diff", "--src-prefix=a/" + place, "--dst-prefix=b/" + place, base.commit());
        if (known != null) difference.append(known).append('\n');
        String added = Shell.git(repository, "-c", "core.quotepath=off", "ls-files", "--others", "--exclude-standard");
        for (String file : added == null || added.isEmpty() ? new String[0] : added.split("\n")) {
            if (!file.endsWith(".java")) {
                difference.append("New file, content not included: ").append(place).append(file).append('\n');
                continue;
            }
            difference.append("--- /dev/null\n+++ b/").append(place).append(file).append('\n');
            Files.readString(repository.resolve(file)).lines().forEach(line -> difference.append('+').append(line).append('\n'));
        }
    }

    private static void copy(Path from, Path to, String file) throws IOException {
        Path target = to.resolve(file);
        Files.createDirectories(target.getParent());
        Files.copy(from.resolve(file), target, StandardCopyOption.REPLACE_EXISTING);
    }
}
