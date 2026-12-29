package com.github.gabert.arachna.trace.server;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** Where the collector hands over the batches it receives. */
public interface RecordForwarder extends AutoCloseable {
    /**
     * Take over one HTTP batch. {@code agentHeaders} carries the agent-run
     * identity ({@link com.github.gabert.arachna.trace.codec.AgentRun.Headers})
     * lifted from the HTTP request.
     *
     * <p>The sender is answered when the result is there, and only then sends
     * its next batch. That keeps the batches of a run in their order, also when
     * several collectors receive them.</p>
     *
     * @return {@code true} when the batch is safe; {@code false} when it cannot
     *         be taken now, so that the sender sends it again; an exception when
     *         it is too large and never can be taken
     */
    CompletableFuture<Boolean> send(byte[] rawRecords, Map<String, String> agentHeaders);

    @Override
    void close();
}
