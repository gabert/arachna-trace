package com.github.gabert.arachna.trace.processor;

import com.github.gabert.arachna.trace.codec.AgentRun;
import com.github.gabert.arachna.trace.recorder.record.TraceRecord;

import java.util.List;

public interface RecordSink extends AutoCloseable {
    /**
     * Process one batch, already decoded to typed records.
     *
     * @param records   the batch's trace records, in wire order
     * @param agentRun  agent-run identity carried in the transport
     *                  headers — never {@code null}. Batches without the
     *                  required headers are rejected by
     *                  {@link RecordIntake} before any sink is called.
     */
    void accept(List<TraceRecord> records, AgentRun agentRun);

    /** Nothing more will come from this run. */
    default void runEnded(AgentRun agentRun) {}

    @Override
    void close();
}
