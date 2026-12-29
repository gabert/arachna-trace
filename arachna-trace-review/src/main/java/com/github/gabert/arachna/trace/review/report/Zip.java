package com.github.gabert.arachna.trace.review.report;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Packs folders. */
public final class Zip {

    private Zip() {}

    public static void pack(Path folder, Path target) throws IOException {
        try (OutputStream file = Files.newOutputStream(target); ZipOutputStream zip = new ZipOutputStream(file);
             Stream<Path> files = Files.walk(folder)) {
            for (Path found : files.filter(Files::isRegularFile).sorted().toList()) {
                zip.putNextEntry(new ZipEntry(folder.relativize(found).toString().replace('\\', '/')));
                Files.copy(found, zip);
                zip.closeEntry();
            }
        }
    }
}
