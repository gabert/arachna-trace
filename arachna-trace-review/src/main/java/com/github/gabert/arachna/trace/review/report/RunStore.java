package com.github.gabert.arachna.trace.review.report;

import com.github.gabert.arachna.trace.review.run.ReviewException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** The saved runs of all projects, next to the reviews. */
public final class RunStore {

    public record Stored(Path folder, SavedRun run) {}

    private final Path root;

    public RunStore(Path root) {
        this.root = root;
    }

    public static RunStore inHomeDirectory() {
        return new RunStore(Path.of(System.getProperty("user.home"), ".arachna-trace", "runs"));
    }

    public Path create(String project) throws IOException {
        return ReviewStore.createFolder(root, project);
    }

    /** The runs made in this working folder, the oldest first. */
    public List<Stored> list(Path project) throws IOException {
        List<Stored> runs = new ArrayList<>();
        if (!Files.isDirectory(root)) return runs;
        try (Stream<Path> folders = Files.list(root)) {
            for (Path folder : folders.sorted().toList()) {
                if (!SavedRun.isIn(folder)) continue;
                SavedRun run = SavedRun.read(folder);
                if (run.project().equals(project.toString())) runs.add(new Stored(folder, run));
            }
        }
        return runs;
    }

    /** The last run made with the command "before". */
    public Stored lastBefore(Path project) throws IOException {
        List<Stored> found = list(project).stream().filter(stored -> stored.run().name().equals(SavedRun.BEFORE)).toList();
        if (!found.isEmpty()) return found.get(found.size() - 1);
        throw new ReviewException("There is no recording from before the change. Make it first, with the code as it was:\n"
                + "  java -jar arachna-review.jar before --app \"<how you start the application>\"");
    }
}
