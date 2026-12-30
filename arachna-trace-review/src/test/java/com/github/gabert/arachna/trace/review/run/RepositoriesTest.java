package com.github.gabert.arachna.trace.review.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.gabert.arachna.trace.review.source.SourceTree;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** A project whose module "tariff" has a repository of its own. */
class RepositoriesTest {

    private static final String SHOP = "shop/src/main/java/Shop.java";
    private static final String RATE = "tariff/src/main/java/Rate.java";

    @TempDir
    Path temporary;
    private Path project;
    private Path tariff;

    @BeforeEach
    void createProject() throws Exception {
        project = Files.createDirectory(temporary.resolve("project"));
        tariff = Files.createDirectory(project.resolve("tariff"));
        write(".gitignore", "tariff/\n");
        write(SHOP, "class Shop { int value = 1; }");
        write(RATE, "class Rate { int value = 1; }");
        write("tariff/pom.xml", "<project/>");
        for (Path repository : List.of(project, tariff)) {
            git(repository, "init", "-q", "-b", "main");
            git(repository, "config", "user.name", "Test");
            git(repository, "config", "user.email", "test@example.com");
            commit(repository);
        }
    }

    @Test
    void everyRepositoryHasItsOwnBranchAndCommit() throws Exception {
        git(tariff, "switch", "-q", "-c", "new-rates");
        write(RATE, "class Rate { int value = 2; }");
        commit(tariff);

        ReviewedCode code = ReviewedCode.of(project);

        assertEquals("main", code.branch());
        assertEquals(git(project, "rev-parse", "HEAD"), code.commit());
        assertEquals("new-rates", code.modules().get("tariff").branch());
        assertEquals(git(tariff, "rev-parse", "HEAD"), code.modules().get("tariff").commit());
        assertTrue(code.description().contains(", tariff: new-rates ("));
        CodeVersion version = CodeVersion.of(project, code, "");
        assertFalse(version.modules().get("tariff").time().isEmpty());
        ObjectMapper json = new ObjectMapper();
        assertEquals(code, json.readValue(json.writeValueAsString(code), ReviewedCode.class));
    }

    @Test
    void anUncommittedChangeBelongsToItsOwnRepository() throws Exception {
        write(RATE, "class Rate { int value = 2; }");
        ReviewedCode code = ReviewedCode.of(project);

        assertNotNull(code.commit());
        assertNull(code.modules().get("tariff").commit());
        assertFalse(code.withCommits(project).hasCommits());

        commit(tariff);
        assertEquals(git(tariff, "rev-parse", "HEAD"), code.withCommits(project).modules().get("tariff").commit());
    }

    @Test
    void theCopyOfTheCodeContainsAllRepositories() throws Exception {
        Path copy = temporary.resolve("copy");
        Snapshot.take(project, new SourceTree(project), copy);

        assertTrue(Files.exists(copy.resolve(SHOP)));
        assertTrue(Files.exists(copy.resolve(RATE)));
        assertTrue(Files.exists(copy.resolve("tariff/pom.xml")));
    }

    @Test
    void theOldVersionComesFromAllRepositories() throws Exception {
        String old = git(tariff, "rev-parse", "HEAD");
        git(tariff, "switch", "-q", "-c", "new-rates");
        write(RATE, "class Rate { int value = 2; }");
        commit(tariff);

        OldVersion.Base base = OldVersion.find(project, null);
        Path target = Files.createDirectory(temporary.resolve("old"));
        OldVersion.unpack(project, base, target);
        OldVersion.saveDifference(project, base, temporary.resolve("change.diff"));

        assertEquals(Map.of("tariff", new OldVersion.Base(old, "main", null)), base.modules());
        assertEquals("class Shop { int value = 1; }", Files.readString(target.resolve(SHOP)));
        assertEquals("class Rate { int value = 1; }", Files.readString(target.resolve(RATE)));
        assertTrue(Files.readString(temporary.resolve("change.diff")).contains("+++ b/" + RATE));
    }

    /** A commit exists in one repository only. The others are compared from where their branch began. */
    @Test
    void aRequestedCommitIsLookedForInEachRepository() throws Exception {
        String requested = git(project, "rev-parse", "HEAD");
        OldVersion.Base base = OldVersion.find(project, requested);

        assertEquals(requested, base.commit());
        assertEquals("the last commit", base.modules().get("tariff").name());
    }

    @Test
    void aProjectWithOneRepositoryHasNoOthers() throws Exception {
        assertNull(ReviewedCode.of(tariff).modules());
        assertNull(OldVersion.find(tariff, null).modules());
    }

    private void write(String file, String text) throws Exception {
        Files.createDirectories(project.resolve(file).getParent());
        Files.writeString(project.resolve(file), text);
    }

    private static void commit(Path repository) throws Exception {
        git(repository, "add", "-A");
        git(repository, "commit", "-q", "-m", "change");
    }

    private static String git(Path repository, String... arguments) throws Exception {
        String output = Shell.git(repository, arguments);
        assertNotNull(output, String.join(" ", arguments));
        return output;
    }
}
