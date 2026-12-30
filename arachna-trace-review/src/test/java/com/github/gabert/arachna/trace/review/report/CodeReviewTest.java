package com.github.gabert.arachna.trace.review.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.gabert.arachna.trace.review.run.ReviewException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

/** A project with a module that has a repository of its own. Both have a branch "change", nothing was recorded. */
class CodeReviewTest {

    @TempDir
    Path project;

    private Path core;
    private CodeReview review;

    @BeforeEach
    void commit() throws Exception {
        core = project.resolve("core");
        write("shop/src/main/java/a/Shop.java", "package a;\nclass Shop {\n    int price() {\n        return 1;\n    }\n}\n");
        write("README.md", "old\n");
        write(".gitignore", "core/\n");
        write("core/src/main/java/b/Core.java", "package b;\nclass Core {\n    int rate() {\n        return 1;\n    }\n}\n");
        for (Path repository : List.of(project, core)) {
            git(repository, "init", "-q", "-b", "main");
            commitAll(repository, "First");
            git(repository, "checkout", "-q", "-b", "change");
        }
        write("shop/src/main/java/a/Shop.java", "package a;\nclass Shop {\n    int price() {\n        return 2;\n    }\n}\n");
        write("README.md", "new\n");
        write("core/src/main/java/b/Core.java", "package b;\nclass Core {\n    int rate() {\n        return 2;\n    }\n}\n");
        commitAll(project, "Second");
        commitAll(core, "Second in core");
        review = new CodeReview(project);
    }

    @Test
    void offersTheBranchesAndCommitsOfEachRepository() throws Exception {
        JsonNode repositories = review.commits();

        assertEquals(List.of("", "core"), texts(repositories, "folder"));
        for (JsonNode repository : repositories) {
            assertEquals(List.of("change", "main"), texts(repository.get("branches"), "name").stream().sorted().toList());
            assertEquals(2, repository.get("commits").size());
            assertEquals("main", repository.get("from").get("name").asText());
            assertEquals("change", repository.get("to").get("name").asText());
        }
        assertEquals("Second in core", repositories.get(1).get("commits").get(0).get("text").asText());
    }

    @Test
    void comparesTheCommitsSelectedInEachRepository() throws Exception {
        // Not part of any commit.
        write("shop/src/main/java/a/Shop.java", "package a;\nclass Shop {\n}\n");
        String first = hash(core, "main");

        JsonNode both = review.compare(wanted(first, hash(core, "change"))).get("changes");
        assertEquals(List.of("README.md", "src/main/java/a/Shop.java", "src/main/java/b/Core.java"), texts(both, "file").stream().sorted().toList());
        for (JsonNode change : both) assertEquals(change.get("mod").asText().equals("core") ? "core" : "", change.get("repo").asText());

        JsonNode onlyProject = review.compare(wanted(first, first)).get("changes");
        assertEquals(List.of("", ""), texts(onlyProject, "repo"));
    }

    @Test
    void takesOnlyCommitsOfTheRepository() throws Exception {
        for (String unknown : List.of("", "--output=x", "0".repeat(40), hash(project, "change"))) {
            assertThrows(ReviewException.class, () -> review.compare(wanted(hash(core, "main"), unknown)), unknown);
        }
    }

    private JsonNode wanted(String from, String to) throws Exception {
        return new ObjectMapper().valueToTree(Map.of("", Map.of("from", hash(project, "main"), "to", hash(project, "change")),
                "core", Map.of("from", from, "to", to)));
    }

    private static List<String> texts(JsonNode list, String field) {
        return StreamSupport.stream(list.spliterator(), false).map(node -> node.get(field).asText()).toList();
    }

    private void write(String path, String text) throws Exception {
        Path file = project.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private static void commitAll(Path repository, String message) throws Exception {
        git(repository, "add", ".");
        git(repository, "-c", "user.name=Test", "-c", "user.email=test@example.com", "commit", "-q", "-m", message);
    }

    private static String hash(Path repository, String branch) throws Exception {
        return git(repository, "rev-parse", branch);
    }

    private static String git(Path repository, String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).directory(repository.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        assertEquals(0, process.waitFor(), output);
        return output;
    }
}
