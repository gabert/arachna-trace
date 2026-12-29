package com.github.gabert.arachna.trace.processor;

import com.github.gabert.arachna.trace.codec.AgentRun;
import com.github.gabert.arachna.trace.recorder.record.RecordReader;

import java.util.UUID;
import java.util.function.UnaryOperator;

/**
 * Turns one raw batch and its transport headers into typed records for the
 * {@link RecordSink}. The same for every transport: Kafka in the full setup,
 * HTTP in the standalone server.
 */
public class RecordIntake implements AutoCloseable {
    private final RecordSink sink;

    public RecordIntake(RecordSink sink) {
        this.sink = sink;
    }

    /** @param header value of a transport header by name, or {@code null} if it is absent */
    public void accept(byte[] rawRecords, UnaryOperator<String> header) {
        try {
            AgentRun agentRun = agentRun(header);
            if (agentRun == null) {
                // Agent-run identity travels at the transport layer. A batch
                // without it is malformed — almost certainly a misconfigured
                // producer. We cannot attribute the calls, so drop the batch
                // and surface the error operationally.
                System.err.println("[ArachnaTrace] Dropping batch: missing agent-run headers (expected "
                        + AgentRun.Headers.AGENT_RUN_ID + ")");
                return;
            }
            sink.accept(RecordReader.readAll(rawRecords), agentRun);
            if ("true".equals(header.apply(AgentRun.Headers.RUN_ENDED))) sink.runEnded(agentRun);
        } catch (Exception e) {
            System.err.println("[ArachnaTrace] Failed to process record batch: " + e.getMessage());
        }
    }

    @Override
    public void close() {
        sink.close();
    }

    /**
     * Build an {@link AgentRun} from transport headers, or {@code null} if the
     * {@code agent_run_id} header is absent or not a UUID.
     */
    static AgentRun agentRun(UnaryOperator<String> header) {
        String runIdString = header.apply(AgentRun.Headers.AGENT_RUN_ID);
        if (runIdString == null) return null;

        UUID runId;
        try {
            runId = UUID.fromString(runIdString);
        } catch (IllegalArgumentException e) {
            return null;
        }

        return new AgentRun(runId,
                header.apply(AgentRun.Headers.HOSTNAME),
                header.apply(AgentRun.Headers.AGENT_VERSION),
                header.apply(AgentRun.Headers.CODE_VERSION),
                header.apply(AgentRun.Headers.ENV),
                number(header.apply(AgentRun.Headers.PROCESS_PID)),
                number(header.apply(AgentRun.Headers.STARTED_AT_MS)));
    }

    private static long number(String value) {
        if (value == null) return 0L;
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
