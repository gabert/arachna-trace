package com.github.gabert.arachna.trace.review.run;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.TreeMap;

/**
 * One of the two versions that are compared, as the user knows it from git.
 *
 * @param name    branch, or what the user asked for
 * @param commit  full hash, null when the code was not committed
 * @param time    of the commit; for code that was not committed, when it ran
 * @param modules versions of the modules that have a repository of their own, by folder
 */
public record CodeVersion(String name, String commit, String time, Map<String, CodeVersion> modules) {

    public CodeVersion(String name, String commit, String time) {
        this(name, commit, time, Map.of());
    }

    /** @param ranAt date and time, used where there is no commit */
    public static CodeVersion of(Path repository, ReviewedCode code, String ranAt) throws IOException, InterruptedException {
        Map<String, CodeVersion> modules = new TreeMap<>();
        if (code.modules() != null) {
            for (Map.Entry<String, ReviewedCode> module : code.modules().entrySet()) {
                modules.put(module.getKey(), of(repository.resolve(module.getKey()), module.getValue(), ranAt));
            }
        }
        return new CodeVersion(code.branch(), code.commit(), timeOf(repository, code.commit(), ranAt), modules);
    }

    public static CodeVersion of(Path repository, OldVersion.Base base) throws IOException, InterruptedException {
        Map<String, CodeVersion> modules = new TreeMap<>();
        if (base.modules() != null) {
            for (Map.Entry<String, OldVersion.Base> module : base.modules().entrySet()) {
                modules.put(module.getKey(), of(repository.resolve(module.getKey()), module.getValue()));
            }
        }
        return new CodeVersion(base.name(), base.commit(), timeOf(repository, base.commit(), ""), modules);
    }

    private static String timeOf(Path repository, String commit, String ranAt) throws IOException, InterruptedException {
        if (commit == null) return ranAt;
        if (!Files.isDirectory(repository)) return "";
        String time = Shell.git(repository, "show", "-s", "--format=%cd", "--date=format-local:%Y-%m-%d %H:%M", commit);
        return time == null ? "" : time;
    }

    public static String now() {
        return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
    }

    /** False when some of the code was not committed. */
    public boolean hasCommits() {
        return commit != null && modules.values().stream().allMatch(CodeVersion::hasCommits);
    }

    public String description() {
        StringBuilder text = new StringBuilder(commit == null ? name + " with uncommitted changes of " + time
                : commit.startsWith(name) ? name : name + " (" + commit.substring(0, 7) + ")");
        modules.forEach((folder, version) -> text.append(", ").append(folder).append(": ").append(version.description()));
        return text.toString();
    }
}
