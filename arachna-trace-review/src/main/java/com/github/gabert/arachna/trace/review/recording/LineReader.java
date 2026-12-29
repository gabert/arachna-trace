package com.github.gabert.arachna.trace.review.recording;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** Reads the lines of a file and knows where each one starts, so that it can be found again. */
final class LineReader implements AutoCloseable {

    private final InputStream file;
    private final byte[] buffer = new byte[256 * 1024];
    private int next;
    private int filled;
    private long position;

    LineReader(Path file) throws IOException {
        this.file = Files.newInputStream(file);
    }

    /** Where the next line starts. */
    long position() {
        return position;
    }

    /** The next line without its line break, null at the end. */
    byte[] read() throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(128);
        while (true) {
            if (next == filled) {
                filled = file.read(buffer);
                next = 0;
                if (filled <= 0) {
                    filled = 0;
                    return line.size() == 0 ? null : line.toByteArray();
                }
            }
            int end = next;
            while (end < filled && buffer[end] != '\n') end++;
            line.write(buffer, next, end - next);
            boolean complete = end < filled;
            position += end - next + (complete ? 1 : 0);
            next = complete ? end + 1 : end;
            if (complete) return line.toByteArray();
        }
    }

    @Override
    public void close() throws IOException {
        file.close();
    }
}
