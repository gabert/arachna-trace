package com.github.gabert.arachna.trace.review.report;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Keeps every review in a folder of its own, outside of the project and of git. */
public final class ReviewStore {

    static final String PAGE = "review.html";
    static final String TITLE = "title.txt";

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final Path root;

    ReviewStore(Path root) {
        this.root = root;
    }

    public static ReviewStore inHomeDirectory() {
        return new ReviewStore(Path.of(System.getProperty("user.home"), ".arachna-trace", "review"));
    }

    public Path create(String project) throws IOException {
        Files.createDirectories(root);
        String name = LocalDateTime.now().format(TIME) + "-" + project.replaceAll("[^\\w.-]", "_");
        for (int i = 1; ; i++) {
            Path folder = root.resolve(i == 1 ? name : name + "-" + i);
            if (!Files.exists(folder)) return Files.createDirectory(folder);
        }
    }

    /** Finished reviews, newest first, one line each. */
    public List<String> list() throws IOException {
        if (!Files.isDirectory(root)) return List.of("There are no reviews yet.");
        List<String> lines = new ArrayList<>();
        try (Stream<Path> folders = Files.list(root)) {
            for (Path folder : folders.sorted(Comparator.reverseOrder()).toList()) {
                if (!Files.exists(folder.resolve(PAGE))) continue;
                lines.add(Files.readString(folder.resolve(TITLE)).trim() + "\n    " + folder.resolve(PAGE));
            }
        }
        return lines.isEmpty() ? List.of("There are no reviews yet.") : lines;
    }

    /** A review that never got as far as running anything leaves no trace. */
    public static void deleteIfEmpty(Path folder) throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            if (files.findAny().isPresent()) return;
        }
        Files.delete(folder);
    }

    /** Removes a folder this tool created. Links are removed, not followed. */
    public static void delete(Path folder) throws IOException {
        if (!Files.exists(folder)) return;
        try (Stream<Path> files = Files.walk(folder)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                try {
                    Files.delete(file);
                } catch (IOException inUse) {
                    file.toFile().deleteOnExit();
                }
            }
        }
    }
}
