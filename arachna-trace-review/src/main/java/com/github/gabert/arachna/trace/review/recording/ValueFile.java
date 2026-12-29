package com.github.gabert.arachna.trace.review.recording;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Holds the recorded values of many calls. They stay on the disk and are read
 * when a call is compared: together they can be larger than the memory.
 */
public final class ValueFile implements AutoCloseable {

    private final FileChannel channel;
    private long size;

    private ValueFile(FileChannel channel) {
        this.channel = channel;
    }

    static ValueFile open(Path file) throws IOException {
        return new ValueFile(FileChannel.open(file, StandardOpenOption.READ));
    }

    /** A file that disappears when it is closed. */
    public static ValueFile temporary(Path folder) throws IOException {
        Path file = Files.createTempFile(Files.createDirectories(folder), "values", ".tmp");
        return new ValueFile(FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE,
                StandardOpenOption.DELETE_ON_CLOSE));
    }

    /** Returns the position of the added bytes. */
    public synchronized long add(byte[] bytes) throws IOException {
        long position = size;
        ByteBuffer rest = ByteBuffer.wrap(bytes);
        while (rest.hasRemaining()) size += channel.write(rest, size);
        return position;
    }

    public byte[] read(long position, int length) throws IOException {
        ByteBuffer bytes = ByteBuffer.allocate(length);
        while (bytes.hasRemaining()) {
            if (channel.read(bytes, position + bytes.position()) < 0) throw new EOFException("The recording is cut off.");
        }
        return bytes.array();
    }

    @Override
    public void close() throws IOException {
        channel.close();
    }
}
