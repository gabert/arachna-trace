package com.github.gabert.arachna.trace.review.run;

import com.github.gabert.arachna.trace.codec.AgentRun;
import com.github.gabert.arachna.trace.review.recording.LiveCalls;
import com.github.gabert.arachna.trace.review.recording.RecordReceiver;
import com.github.gabert.arachna.trace.review.recording.RecordStore;
import com.github.gabert.arachna.trace.review.recording.Recording;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * A program the user clicks through. It keeps running while logging is started
 * and ended, as often as needed; outside of that, nothing is recorded.
 */
public final class Application implements AutoCloseable {

    /** The agent looks for the file ten times a second. */
    private static final long NOTICED_AFTER_MILLIS = 500;
    private static final long FINISH_TIMEOUT_MILLIS = 10_000;
    private static final int TAIL_BYTES = 8192;

    /** The records go to the store of the current logging. Without one they are not needed. */
    private static final class Target implements RecordStore {
        private volatile Logging logging;

        @Override
        public void add(Map<String, String> headers, byte[] records) throws IOException, InterruptedException {
            Logging current = logging;
            if (current == null) return;
            current.live.add(records);
            current.store.add(current.ownRun(headers), records);
        }

        @Override
        public void finish() {
            // Each logging is finished when it ends.
        }

        @Override
        public Recording load() {
            throw new UnsupportedOperationException();
        }
    }

    private record Logging(RecordStore store, LiveCalls live, String id) {
        /** One program can be logged several times, and each time is stored as a run of its own. */
        Map<String, String> ownRun(Map<String, String> headers) {
            Map<String, String> own = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            own.putAll(headers);
            own.computeIfPresent(AgentRun.Headers.AGENT_RUN_ID, (name, run) ->
                    UUID.nameUUIDFromBytes((id + run).getBytes(StandardCharsets.UTF_8)).toString());
            return own;
        }
    }

    private final Shell.Program program;
    private final RecordReceiver receiver;
    private final Target target;
    private final Path whileLogging;
    private final Path log;
    private final long startedAt = System.currentTimeMillis();

    /** @param whileLogging the agent records while this file exists */
    private Application(Shell.Program program, RecordReceiver receiver, Target target, Path whileLogging, Path log) {
        this.program = program;
        this.receiver = receiver;
        this.target = target;
        this.whileLogging = whileLogging;
        this.log = log;
    }

    static Application start(Scenario scenario, Path directory, String name, Path output) throws IOException {
        Target target = new Target();
        RecordReceiver receiver = new RecordReceiver(target, output);
        Path whileLogging = output.resolve(name + ".logging");
        Map<String, String> settings = new TreeMap<>(receiver.agentSettings());
        settings.put("record_while_file_exists", whileLogging.toString());
        Shell.Program program = Shell.start(directory, scenario.command(), scenario.environment(name, settings), scenario.logOf(name).toFile());
        return new Application(program, receiver, target, whileLogging, scenario.logOf(name));
    }

    public boolean isRunning() {
        return program.isRunning();
    }

    public boolean isLogging() {
        return target.logging != null;
    }

    public long startedAt() {
        return startedAt;
    }

    /** 0 when it was still running. */
    public int exitCode() {
        return isRunning() ? 0 : program.exitCode();
    }

    /** What has been recorded since logging was started. */
    public LiveCalls live() {
        return target.logging.live;
    }

    public void startLogging(RecordStore store) throws IOException, InterruptedException {
        target.logging = new Logging(store, new LiveCalls(), UUID.randomUUID().toString());
        Files.createFile(whileLogging);
        Thread.sleep(NOTICED_AFTER_MILLIS);
    }

    /** Waits for the requests that are still running. Returns false when they take too long. */
    public boolean endLogging() throws IOException, InterruptedException {
        Logging ended = target.logging;
        Files.deleteIfExists(whileLogging);
        Thread.sleep(NOTICED_AFTER_MILLIS);
        long start = System.nanoTime();
        long left = FINISH_TIMEOUT_MILLIS;
        do {
            receiver.drain(left);
            left = FINISH_TIMEOUT_MILLIS - (System.nanoTime() - start) / 1_000_000;
        } while (ended.live.anyRunning() && isRunning() && left > 0);
        target.logging = null;
        ended.store.finish();
        return !ended.live.anyRunning();
    }

    public Path log() {
        return log;
    }

    /** The end of what the program wrote. */
    public List<String> lastOutput(int lines) {
        try (RandomAccessFile file = new RandomAccessFile(log.toFile(), "r")) {
            file.seek(Math.max(0, file.length() - TAIL_BYTES));
            byte[] end = new byte[(int) (file.length() - file.getFilePointer())];
            file.readFully(end);
            List<String> all = new String(end, StandardCharsets.UTF_8).lines().filter(line -> !line.isBlank()).toList();
            return all.subList(Math.max(0, all.size() - lines), all.size());
        } catch (IOException notYet) {
            return List.of();
        }
    }

    /** Stops the program. Logging has to be ended before. */
    @Override
    public void close() throws IOException, InterruptedException {
        program.close();
        Files.deleteIfExists(whileLogging);
        target.logging = null;
        receiver.close();
    }
}
