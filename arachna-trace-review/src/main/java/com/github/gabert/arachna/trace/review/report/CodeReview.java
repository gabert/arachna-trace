package com.github.gabert.arachna.trace.review.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.gabert.arachna.trace.review.run.Commits;
import com.github.gabert.arachna.trace.review.server.TemporaryFolder;
import com.github.gabert.arachna.trace.review.source.CodeDiff;
import com.github.gabert.arachna.trace.review.source.SourceTree;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Compares two commits of each repository of a project. It needs git only, no recorded session. */
public final class CodeReview {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final Path project;

    /** @param project folder of the project's own repository */
    public CodeReview(Path project) {
        this.project = project;
    }

    /** What can be selected. */
    JsonNode commits() throws IOException, InterruptedException {
        return JSON.valueToTree(Commits.of(project));
    }

    /** {"": {"from": "<hash>", "to": "<hash>"}, "insurance-core": {...}} has the selected commits by the folder of the repository. */
    JsonNode compare(JsonNode wanted) throws IOException, InterruptedException {
        Map<String, String> from = new TreeMap<>();
        Map<String, String> to = new TreeMap<>();
        wanted.fields().forEachRemaining(repository -> {
            from.put(repository.getKey(), repository.getValue().path("from").asText());
            to.put(repository.getKey(), repository.getValue().path("to").asText());
        });
        try (TemporaryFolder folder = TemporaryFolder.create()) {
            Path before = Files.createDirectory(folder.path().resolve("a"));
            Path now = Files.createDirectory(folder.path().resolve("b"));
            Commits.unpack(project, from, before);
            Commits.unpack(project, to, now);
            Set<String> modules = new TreeSet<>(new SourceTree(now).allModules());
            modules.addAll(new SourceTree(before).allModules());
            CodeChanges changes = new CodeChanges(modules, from.keySet());
            ObjectNode result = JSON.createObjectNode();
            ArrayNode list = result.putArray("changes");
            for (CodeDiff.Change change : CodeDiff.between(before, CodeDiff.filesIn(before), now, CodeDiff.filesIn(now))) list.add(changes.describe(change));
            ArrayNode names = result.putArray("allModules");
            modules.forEach(module -> names.add(CodeChanges.folderName(module)));
            return result;
        }
    }
}
