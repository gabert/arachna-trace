package com.github.gabert.arachna.trace.standalone;

import com.github.gabert.arachna.trace.codec.AgentRun;
import com.github.gabert.arachna.trace.processor.RecordIntake;
import com.github.gabert.arachna.trace.processor.RecordSink;
import com.github.gabert.arachna.trace.recorder.record.TraceRecord;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DirectForwarderTest {

    @Test
    void batchesReachTheSinkInOrderAndAreWrittenBeforeClose() {
        CapturingSink sink = new CapturingSink();
        DirectForwarder forwarder = new DirectForwarder(new RecordIntake(sink));

        for (int i = 0; i < 50; i++) {
            assertTrue(forwarder.send(new byte[0], run("host-" + i)).join());
        }
        forwarder.close();

        assertEquals(50, sink.hosts.size());
        for (int i = 0; i < 50; i++) assertEquals("host-" + i, sink.hosts.get(i));
        assertTrue(sink.closed);
    }

    @Test
    void refusesABatchWhenTooMuchIsWaitingAndAcceptsAgainLater() {
        CapturingSink sink = new CapturingSink();
        DirectForwarder forwarder = new DirectForwarder(new RecordIntake(sink), 10);
        // Not a valid recording: the intake reports it and goes on.
        byte[] tooMuch = new byte[11];

        assertFalse(forwarder.send(tooMuch, run("refused")).join());
        assertTrue(forwarder.send(new byte[0], run("taken")).join());
        forwarder.close();

        assertEquals(List.of("taken"), sink.hosts);
    }

    @Test
    void aWaitingBatchCountsUntilItIsProcessed() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch working = new CountDownLatch(1);
        CapturingSink sink = new CapturingSink();
        DirectForwarder forwarder = new DirectForwarder(new RecordIntake(sink) {
            @Override
            public void accept(byte[] rawRecords, java.util.function.UnaryOperator<String> header) {
                working.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }, 10);

        assertTrue(forwarder.send(new byte[6], run("a")).join());
        working.await();
        assertFalse(forwarder.send(new byte[6], run("b")).join());
        assertTrue(forwarder.send(new byte[4], run("c")).join());
        release.countDown();
        forwarder.close();
    }

    @Test
    void aBatchWithoutRunIdIsDropped() {
        CapturingSink sink = new CapturingSink();
        DirectForwarder forwarder = new DirectForwarder(new RecordIntake(sink));

        assertTrue(forwarder.send(new byte[0], Map.of(AgentRun.Headers.HOSTNAME, "host")).join());
        forwarder.close();

        assertEquals(List.of(), sink.hosts);
    }

    private static Map<String, String> run(String host) {
        return Map.of(AgentRun.Headers.AGENT_RUN_ID, "11111111-2222-3333-4444-555555555555",
                AgentRun.Headers.HOSTNAME, host);
    }

    private static final class CapturingSink implements RecordSink {
        final List<String> hosts = new ArrayList<>();
        boolean closed;

        @Override
        public void accept(List<TraceRecord> records, AgentRun agentRun) {
            hosts.add(agentRun.hostname());
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
