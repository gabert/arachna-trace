package com.github.gabert.arachna.trace.review.recording;

import com.github.gabert.arachna.trace.recorder.record.MethodEndRecord;
import com.github.gabert.arachna.trace.recorder.record.MethodStartRecord;
import com.github.gabert.arachna.trace.recorder.record.RecordReader;
import com.github.gabert.arachna.trace.recorder.record.SequenceRecord;
import com.github.gabert.arachna.trace.recorder.record.TraceRecord;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** What has been recorded so far, while the program is still running. */
public final class LiveCalls {

    /** A call that entered the program. The two numbers identify it. */
    public record Request(long startedAt, long sequence) {}

    private final List<Request> requests = new ArrayList<>();
    private final Set<UUID> running = new HashSet<>();
    private long calls;

    public synchronized void add(byte[] records) {
        MethodStartRecord outermost = null;
        for (TraceRecord record : RecordReader.readAll(records)) {
            if (record instanceof MethodStartRecord start) {
                calls++;
                running.add(start.callId());
                outermost = start.parentCallId() == null ? start : null;
            } else if (record instanceof SequenceRecord sequence && outermost != null) {
                requests.add(new Request(outermost.timestamp(), sequence.seq()));
                outermost = null;
            } else if (record instanceof MethodEndRecord end) {
                running.remove(end.callId());
            }
        }
    }

    /** In the order in which they started. */
    public synchronized List<Request> requests() {
        return requests.stream().sorted(Comparator.comparingLong(Request::startedAt).thenComparingLong(Request::sequence)).toList();
    }

    public synchronized long calls() {
        return calls;
    }

    public synchronized boolean anyRunning() {
        return !running.isEmpty();
    }
}
