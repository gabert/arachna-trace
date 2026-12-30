package com.github.gabert.arachna.trace.review.run;

import com.github.gabert.arachna.trace.review.source.SourceTree;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Set;
import java.util.TreeSet;

/** Modules of a project can have git repositories of their own, each with its own branch and commits. */
final class Repositories {

    private Repositories() {}

    /** Folders inside of the repository that are repositories themselves, relative and with forward slashes. */
    static Set<String> inside(Path repository) throws IOException {
        Set<String> found = new TreeSet<>();
        Files.walkFileTree(repository, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path folder, BasicFileAttributes attributes) {
                if (folder.equals(repository)) return FileVisitResult.CONTINUE;
                if (SourceTree.isSkipped(folder)) return FileVisitResult.SKIP_SUBTREE;
                if (Files.exists(folder.resolve(".git"))) found.add(repository.relativize(folder).toString().replace('\\', '/'));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException problem) {
                return FileVisitResult.CONTINUE;
            }
        });
        return found;
    }
}
