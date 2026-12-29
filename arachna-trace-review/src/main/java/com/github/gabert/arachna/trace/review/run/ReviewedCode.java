package com.github.gabert.arachna.trace.review.run;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Identifies the new code a review ran on, so that it can still be found years later.
 *
 * @param branch what the user would call it
 * @param commit full hash, or null when the code was not committed at that time
 * @param tree   git's fingerprint of all files; the same files have the same one in every commit.
 *               Null when git could not make one, for example during a merge
 */
public record ReviewedCode(String branch, String commit, String tree) {

    /** New files that can matter for a run. Others, such as notes, must not make the code look uncommitted. */
    private static final List<String> NEW_FILES = List.of("*.java", "src", ":(glob)**/src/**");
    private static final int COMMITS_TO_SEARCH = 1000;

    public static ReviewedCode of(Path repository) throws IOException, InterruptedException {
        String branch = OldVersion.branchOf(repository);
        String tree = treeOfWorkingFiles(repository);
        boolean committed = tree != null && tree.equals(Shell.git(repository, "rev-parse", "HEAD^{tree}"));
        return new ReviewedCode(branch, committed ? Shell.git(repository, "rev-parse", "HEAD") : null, tree);
    }

    /** For the title of the page. */
    public String description() {
        return branch + (commit == null ? " with uncommitted changes" : " (" + commit.substring(0, 7) + ")");
    }

    /** The commit with exactly this code, also when it was committed after the review; null if there is none. */
    public String findCommit(Path repository) throws IOException, InterruptedException {
        if (commit != null) return commit;
        if (tree == null) return null;
        String commits = Shell.git(repository, "log", "-n", String.valueOf(COMMITS_TO_SEARCH), "--format=%T %H", "HEAD");
        if (commits == null) return null;
        return commits.lines().filter(line -> line.startsWith(tree + " "))
                .map(line -> line.substring(tree.length() + 1)).findFirst().orElse(null);
    }

    /** Works on a copy of git's index and in a temporary object folder; the repository is only read. */
    private static String treeOfWorkingFiles(Path repository) throws IOException, InterruptedException {
        Path index = gitPath(repository, "index");
        Path objects = gitPath(repository, "objects");
        Path temporary = Files.createTempDirectory("arachna-review");
        try {
            Path copy = temporary.resolve("index");
            if (Files.exists(index)) Files.copy(index, copy);
            Map<String, String> environment = Map.of(
                    "GIT_INDEX_FILE", copy.toString(),
                    "GIT_OBJECT_DIRECTORY", Files.createDirectory(temporary.resolve("objects")).toString(),
                    "GIT_ALTERNATE_OBJECT_DIRECTORIES", objects.toString());
            if (Shell.git(repository, environment, "add", "--update", ".") == null) return null;
            for (String pattern : NEW_FILES) {
                String found = Shell.git(repository, environment, "ls-files", "--others", "--exclude-standard", "--", pattern);
                if (found == null || found.isEmpty()) continue;
                if (Shell.git(repository, environment, "add", "--", pattern) == null) return null;
            }
            return Shell.git(repository, environment, "write-tree");
        } finally {
            deleteTemporary(temporary);
        }
    }

    private static Path gitPath(Path repository, String name) throws IOException, InterruptedException {
        String path = Shell.git(repository, "rev-parse", "--git-path", name);
        if (path == null) throw new ReviewException("git could not read the state of the project.");
        return repository.resolve(path).toAbsolutePath().normalize();
    }

    private static void deleteTemporary(Path folder) throws IOException {
        try (Stream<Path> files = Files.walk(folder)) {
            // git writes its objects read-only, which Windows refuses to delete.
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                file.toFile().setWritable(true);
                Files.deleteIfExists(file);
            }
        }
    }
}
