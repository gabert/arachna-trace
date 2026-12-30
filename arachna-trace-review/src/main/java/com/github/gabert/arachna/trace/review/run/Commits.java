package com.github.gabert.arachna.trace.review.run;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The commits of a project, of which the user selects two to compare. Modules can have
 * repositories of their own, so there is a choice for each repository.
 */
public final class Commits {

    private static final int LISTED = 200;

    /** @param name of a branch, empty for a commit that is selected by itself */
    public record Version(String name, String commit, String time, String text) {}

    /**
     * @param folder of the repository in the project, empty for the project's own
     * @param from   selected at first: where the current branch left the main branch
     * @param to     selected at first: the current branch
     */
    public record Repository(String folder, List<Version> branches, List<Version> commits, Version from, Version to) {}

    private Commits() {}

    public static List<Repository> of(Path project) throws IOException, InterruptedException {
        List<Repository> repositories = new ArrayList<>();
        repositories.add(repository(project, ""));
        for (String folder : Repositories.inside(project)) repositories.add(repository(project.resolve(folder), folder));
        return repositories;
    }

    private static Repository repository(Path repository, String folder) throws IOException, InterruptedException {
        OldVersion.Base left = OldVersion.branchPoint(repository);
        List<Version> branches = new ArrayList<>();
        for (String[] branch : table(repository, 3, "for-each-ref", "--sort=-committerdate", "--format=%(refname)%09%(objectname)%09%(refname:short)", "refs/heads", "refs/remotes")) {
            if (!branch[0].endsWith("/HEAD")) branches.add(new Version(branch[2], branch[1], "", ""));
        }
        List<Version> commits = new ArrayList<>();
        // The branch point is named too: on a long branch it is older than the listed commits.
        for (String[] commit : table(repository, 3, "log", "--branches", "--remotes", "HEAD", "--max-count=" + LISTED, "--date=short", "--format=%H%x09%cd%x09%s")) {
            commits.add(new Version("", commit[0], commit[1], commit[2]));
        }
        if (commits.stream().noneMatch(commit -> commit.commit.equals(left.commit()))) {
            for (String[] commit : table(repository, 3, "log", "--max-count=1", "--date=short", "--format=%H%x09%cd%x09%s", left.commit())) {
                commits.add(new Version("", commit[0], commit[1], commit[2]));
            }
        }
        String head = Shell.git(repository, "rev-parse", "HEAD");
        return new Repository(folder, branches, commits, version(branches, left.name(), left.commit()), version(branches, OldVersion.branchOf(repository), head));
    }

    /** The branch, if it still ends with this commit. */
    private static Version version(List<Version> branches, String name, String commit) {
        return branches.stream().filter(branch -> branch.name.equals(name) && branch.commit.equals(commit)).findFirst()
                .orElse(new Version("", commit, "", ""));
    }

    private static List<String[]> table(Path repository, int columns, String... arguments) throws IOException, InterruptedException {
        String output = Shell.git(repository, arguments);
        if (output == null) throw new ReviewException("git could not read the repository in " + repository + ".");
        return output.isEmpty() ? List.of() : output.lines().map(line -> {
            String[] cells = Arrays.copyOf(line.split("\t", columns), columns);
            for (int i = 0; i < columns; i++) if (cells[i] == null) cells[i] = "";
            return cells;
        }).toList();
    }

    /** @param chosen full hash of a commit for each repository, by folder */
    public static void unpack(Path project, Map<String, String> chosen, Path target) throws IOException, InterruptedException {
        Map<String, OldVersion.Base> modules = new TreeMap<>();
        for (String folder : Repositories.inside(project)) modules.put(folder, commit(project.resolve(folder), chosen.get(folder)));
        OldVersion.Base own = commit(project, chosen.get(""));
        OldVersion.unpack(project, new OldVersion.Base(own.commit(), own.name(), modules), target);
    }

    private static OldVersion.Base commit(Path repository, String hash) throws IOException, InterruptedException {
        String known = hash == null || !hash.matches("[0-9a-f]{40,64}") ? null : Shell.git(repository, "rev-parse", "--verify", "--quiet", hash + "^{commit}");
        if (known == null) throw new ReviewException("The repository in " + repository + " does not have the selected commit.");
        return new OldVersion.Base(known, known.substring(0, 7), null);
    }
}
