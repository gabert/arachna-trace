package com.github.gabert.arachna.trace.review.run;

import com.github.gabert.arachna.trace.review.source.SourceTree;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnapshotTest {

    private static final String RULE = "src/main/java/a/Rule.java";

    @TempDir
    Path repository;
    @TempDir
    Path review;

    @Test
    void keepsTheCodeAsItWasWhileTheWorkingFilesChange() throws Exception {
        Shell.git(repository, "init");
        write("application.properties", "limit=1");
        Shell.git(repository, "add", ".");
        write(RULE, "package a; class Rule { int limit() { return 1; } }");
        write("password.txt", "secret");
        Snapshot.take(repository, new SourceTree(repository), review.resolve("code"));

        write(RULE, "package a; class Rule { int limit() { return 2; } }");
        write("application.properties", "limit=2");
        Snapshot.link(review.resolve("code"), review.resolve("a"));
        Snapshot.take(repository, new SourceTree(repository), review.resolve("b"));
        Snapshot.saveDifference(review, review.resolve("change.diff"));

        assertEquals(Set.of("a.Rule.limit()"), new SourceTree(review.resolve("b")).changedSince(new SourceTree(review.resolve("a"))));
        assertFalse(Files.exists(review.resolve("code/password.txt")));
        String difference = Files.readString(review.resolve("change.diff"));
        assertTrue(difference.contains("--- a/" + RULE) && difference.contains("+++ b/" + RULE), difference);
        assertTrue(difference.contains("-limit=1") && difference.contains("+limit=2"), difference);
    }

    private void write(String file, String text) throws Exception {
        Files.createDirectories(repository.resolve(file).getParent());
        Files.writeString(repository.resolve(file), text + "\n");
    }
}
