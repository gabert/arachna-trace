package com.github.gabert.arachna.trace.review.run;

import com.github.gabert.arachna.trace.review.source.SourceTree;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/** A copy of the working files at one moment, committed or not. */
public final class Snapshot {

    private Snapshot() {}

    /** Files known to git and all Java files. Other new files are left out, they can contain passwords. */
    public static void take(Path repository, SourceTree source, Path target) throws IOException, InterruptedException {
        Files.createDirectories(target);
        for (String file : files(repository, source)) {
            if (!Files.isRegularFile(repository.resolve(file))) continue;
            Files.createDirectories(target.resolve(file).getParent());
            Files.copy(repository.resolve(file), target.resolve(file), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
        }
    }

    /** The files that {@link #take} copies, relative and with forward slashes. */
    public static Set<String> files(Path repository, SourceTree source) throws IOException, InterruptedException {
        Set<String> files = new TreeSet<>(source.paths());
        addTracked(repository, "", files);
        for (String folder : Repositories.inside(repository)) addTracked(repository.resolve(folder), folder + "/", files);
        return files;
    }

    private static void addTracked(Path repository, String place, Set<String> files) throws IOException, InterruptedException {
        String tracked = Shell.git(repository, "-c", "core.quotepath=off", "ls-files", "--cached");
        if (tracked != null) tracked.lines().forEach(file -> files.add(place + file));
    }

    /** Number of Java files outside of tests that are not the same as in the copy. Files with the same time are not read. */
    public static int changedFiles(Path repository, Path copy) throws IOException {
        Set<String> now = new SourceTree(repository).paths();
        Set<String> all = new TreeSet<>(new SourceTree(copy).paths());
        all.addAll(now);
        int changed = 0;
        for (String file : all) {
            if (!SourceTree.isTest(file) && differs(repository.resolve(file), copy.resolve(file))) changed++;
        }
        return changed;
    }

    private static boolean differs(Path file, Path copy) throws IOException {
        if (!Files.exists(file) || !Files.exists(copy)) return Files.exists(file) != Files.exists(copy);
        return !Files.getLastModifiedTime(file).equals(Files.getLastModifiedTime(copy)) && Files.mismatch(file, copy) >= 0;
    }

    /** The same files at a second place. They share the space on the disk where that is possible. */
    public static void link(Path from, Path to) throws IOException {
        try (Stream<Path> files = Files.walk(from)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path target = to.resolve(from.relativize(file).toString());
                Files.createDirectories(target.getParent());
                try {
                    Files.createLink(target, file);
                } catch (IOException | UnsupportedOperationException notPossible) {
                    Files.copy(file, target);
                }
            }
        }
    }

    /** What changed from the folder {@code a} to the folder {@code b}, both inside the given one. */
    public static void saveDifference(Path folder, Path target) throws IOException, InterruptedException {
        Files.writeString(target, Shell.gitDifference(folder, "a", "b") + "\n");
    }
}
