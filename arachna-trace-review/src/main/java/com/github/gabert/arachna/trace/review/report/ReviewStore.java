package com.github.gabert.arachna.trace.review.report;

import com.github.gabert.arachna.trace.review.run.OldVersion;
import com.github.gabert.arachna.trace.review.run.ReviewException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/** Keeps every review in a folder of its own, outside of the project and of git. */
public final class ReviewStore {

    public static final String PAGE = "review.html";
    static final String TITLE = "title.txt";

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final Path root;

    public ReviewStore(Path root) {
        this.root = root;
    }

    public static ReviewStore inHomeDirectory() {
        return new ReviewStore(Path.of(System.getProperty("user.home"), ".arachna-trace", "review"));
    }

    public Path create(String project) throws IOException {
        return createFolder(root, project);
    }

    /** The name starts with the time, so that sorting by name gives the order in which they were made. */
    static Path createFolder(Path root, String project) throws IOException {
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
                lines.add(titleOf(folder) + "\n    " + folder.resolve(PAGE));
            }
        }
        return lines.isEmpty() ? List.of("There are no reviews yet.") : lines;
    }

    /** The named review, or the last finished one of this project. */
    public Path find(String name, Path repository, Path project) throws IOException, InterruptedException {
        if (name != null) {
            Path folder = root.resolve(name).normalize();
            if (!root.equals(folder.getParent()) || !Files.exists(folder.resolve(PAGE))) {
                throw new ReviewException("There is no review " + name + ". \"list\" shows all of them.");
            }
            return folder;
        }
        List<Path> all = of(repository, project);
        if (!all.isEmpty()) return all.get(all.size() - 1);
        throw new ReviewException("There is no review of this project that can be kept. Run one first.");
    }

    /** Folders of the finished reviews of this project, the oldest first. */
    public List<Path> of(Path repository, Path project) throws IOException, InterruptedException {
        List<Path> found = new ArrayList<>();
        if (!Files.isDirectory(root)) return found;
        String address = OldVersion.addressOf(repository);
        String place = ReviewFacts.folder(repository, project);
        try (Stream<Path> folders = Files.list(root)) {
            for (Path folder : folders.sorted().toList()) {
                if (!Files.exists(folder.resolve(PAGE))) continue;
                ReviewFacts facts = ReviewFacts.read(folder);
                if (facts != null && address.equals(facts.repository()) && Objects.equals(place, facts.folder())) found.add(folder);
            }
        }
        return found;
    }

    public static String titleOf(Path review) throws IOException {
        return Files.readString(review.resolve(TITLE)).trim();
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
