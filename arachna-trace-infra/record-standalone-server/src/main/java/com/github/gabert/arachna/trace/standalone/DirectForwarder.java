package com.github.gabert.arachna.trace.standalone;

import com.github.gabert.arachna.trace.processor.RecordIntake;
import com.github.gabert.arachna.trace.server.RecordForwarder;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Hands batches to the processor code in the same process. One thread keeps
 * them in the order they arrived, and a slow database does not hold up the
 * HTTP threads. The waiting batches are kept in memory only: they are written
 * on a normal stop and lost if the process is killed.
 */
final class DirectForwarder implements RecordForwarder {
    private static final long MAX_WAITING_BYTES = 64L * 1024 * 1024;
    private static final long STOP_TIMEOUT_SECONDS = 30;

    private final RecordIntake intake;
    private final long maxWaitingBytes;
    private final AtomicLong waitingBytes = new AtomicLong();
    private final ExecutorService worker =
            Executors.newSingleThreadExecutor(task -> new Thread(task, "arachna-trace-intake"));

    DirectForwarder(RecordIntake intake) {
        this(intake, MAX_WAITING_BYTES);
    }

    DirectForwarder(RecordIntake intake, long maxWaitingBytes) {
        this.intake = intake;
        this.maxWaitingBytes = maxWaitingBytes;
    }

    @Override
    public CompletableFuture<Boolean> send(byte[] rawRecords, Map<String, String> agentHeaders) {
        if (waitingBytes.addAndGet(rawRecords.length) > maxWaitingBytes) {
            waitingBytes.addAndGet(-rawRecords.length);
            return CompletableFuture.completedFuture(false);
        }
        worker.execute(() -> {
            try {
                intake.accept(rawRecords, agentHeaders::get);
            } finally {
                waitingBytes.addAndGet(-rawRecords.length);
            }
        });
        return CompletableFuture.completedFuture(true);
    }

    @Override
    public void close() {
        worker.shutdown();
        try {
            if (!worker.awaitTermination(STOP_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                System.err.println("[ArachnaTrace] Stopped with " + waitingBytes.get() + " bytes not stored");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        intake.close();
    }
}
