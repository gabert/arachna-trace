package com.github.gabert.arachna.trace.review.run;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * One of the two versions that are compared, as the user knows it from git.
 *
 * @param name   branch, or what the user asked for
 * @param commit full hash, null when the code was not committed
 * @param time   of the commit; for code that was not committed, when it ran
 */
public record CodeVersion(String name, String commit, String time) {

    /** @param ranAt date and time, used when there is no commit */
    public static CodeVersion of(Path repository, String name, String commit, String ranAt) throws IOException, InterruptedException {
        if (commit == null) return new CodeVersion(name, null, ranAt);
        String time = Shell.git(repository, "show", "-s", "--format=%cd", "--date=format-local:%Y-%m-%d %H:%M", commit);
        return new CodeVersion(name, commit, time == null ? "" : time);
    }

    public static String now() {
        return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
    }

    public String description() {
        if (commit == null) return name + " with uncommitted changes of " + time;
        return commit.startsWith(name) ? name : name + " (" + commit.substring(0, 7) + ")";
    }
}
