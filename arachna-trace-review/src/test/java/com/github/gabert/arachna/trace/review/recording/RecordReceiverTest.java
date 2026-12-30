package com.github.gabert.arachna.trace.review.recording;

import com.github.gabert.arachna.trace.codec.AgentRun;
import com.github.gabert.arachna.trace.codec.Codec;
import com.github.gabert.arachna.trace.recorder.record.ArgumentsRecord;
import com.github.gabert.arachna.trace.recorder.record.MethodEndRecord;
import com.github.gabert.arachna.trace.recorder.record.MethodStartRecord;
import com.github.gabert.arachna.trace.recorder.record.RecordWriter;
import com.github.gabert.arachna.trace.recorder.record.ReturnRecord;
import com.github.gabert.arachna.trace.recorder.record.SequenceRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecordReceiverTest {

    private static final String RUN = "a.b::C.run(int) -> java.lang::String [public]";

    @TempDir
    Path folder;
    @TempDir
    Path waiting;

    private final HttpClient http = HttpClient.newHttpClient();
    private final UUID outer = UUID.randomUUID();
    private final UUID inner = UUID.randomUUID();

    @Test
    void storesCompleteCallsAlsoWhenTheirPartsArriveSeparately() throws Exception {
        UUID run = UUID.randomUUID();
        try (RecordReceiver receiver = new RecordReceiver(new LocalStore(folder), waiting)) {
            assertEquals(200, send(receiver, run, join(RecordWriter.version(), start(outer, null, 1))));
            assertEquals(200, send(receiver, run, join(start(inner, outer, 2), end(inner, "two\nlines; and ľ"))));
            assertEquals(200, send(receiver, run, end(outer, "done")));
        }
        Recording recording = RecordingReader.read(folder);
        Call root = recording.roots().get(0);
        assertEquals(1, recording.roots().size());
        assertEquals("done", root.values().result().asText());
        assertEquals(5, root.values().received().get("x").asInt());
        assertEquals("two\nlines; and ľ", root.children.get(0).values().result().asText());
        assertEquals(0, recording.damaged());

        List<String> lines = Files.readAllLines(onlyFile());
        assertEquals("VR;1.5", lines.get(0));
        assertEquals(2, lines.stream().filter(line -> line.startsWith("MS;")).count());
        assertEquals(2, lines.stream().filter(line -> line.startsWith("TE;")).count());
    }

    @Test
    void callsWithoutAnEndAreKeptAsUnfinished() throws Exception {
        try (RecordReceiver receiver = new RecordReceiver(new LocalStore(folder), waiting)) {
            send(receiver, UUID.randomUUID(), join(start(outer, null, 1), start(inner, outer, 2), end(inner, "done")));
        }
        Call root = RecordingReader.read(folder).roots().get(0);
        assertEquals(Call.Outcome.UNFINISHED, root.outcome());
        assertEquals(Call.Outcome.VALUE, root.children.get(0).outcome());
    }

    @Test
    void showsRequestsAndRunningCallsWhileTheProgramRuns() throws Exception {
        LiveCalls live = new LiveCalls();
        assertFalse(live.anyRunning());
        live.add(join(RecordWriter.version(), start(outer, null, 1), start(inner, outer, 2), end(inner, "done")));
        assertTrue(live.anyRunning());
        live.add(join(end(outer, "done"), start(UUID.randomUUID(), null, 3)));

        assertEquals(List.of(new LiveCalls.Request(1001, 1), new LiveCalls.Request(1003, 3)), live.requests());
        assertEquals(3, live.calls());
    }

    @Test
    void eachProgramHasItsOwnFile() throws Exception {
        try (RecordReceiver receiver = new RecordReceiver(new LocalStore(folder), waiting)) {
            send(receiver, UUID.randomUUID(), join(start(outer, null, 1), end(outer, "first")));
            send(receiver, UUID.randomUUID(), join(start(inner, null, 1), end(inner, "second")));
        }
        assertEquals(2, RecordingReader.read(folder).roots().size());
        try (Stream<Path> files = Files.list(folder)) {
            assertEquals(2, files.count());
        }
    }

    @Test
    void refusesOtherSendersAndReportsWhatCannotBeStored() throws Exception {
        try (RecordReceiver receiver = new RecordReceiver(new LocalStore(folder), waiting)) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(receiver.agentSettings().get("http_server_url")))
                    .header(AgentRun.Headers.AGENT_RUN_ID, "x").POST(HttpRequest.BodyPublishers.noBody()).build();
            assertEquals(401, http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
        }
        RecordReceiver receiver = new RecordReceiver(new LocalStore(folder), waiting);
        send(receiver, UUID.randomUUID(), new byte[] {1, 0, 0, 0, 1, 9});
        assertTrue(assertThrows(IOException.class, receiver::close).getMessage().contains("could not be stored"));
    }

    private int send(RecordReceiver receiver, UUID run, byte[] records) throws Exception {
        Map<String, String> settings = receiver.agentSettings();
        return http.send(HttpRequest.newBuilder(URI.create(settings.get("http_server_url")))
                .header("Authorization", "Bearer " + settings.get("http_token"))
                .header(AgentRun.Headers.AGENT_RUN_ID, run.toString()).header(AgentRun.Headers.STARTED_AT_MS, "1798546477395")
                .POST(HttpRequest.BodyPublishers.ofByteArray(records)).build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private Path onlyFile() throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            return files.findFirst().orElseThrow();
        }
    }

    private static byte[] join(byte[]... parts) throws IOException {
        var all = new java.io.ByteArrayOutputStream();
        for (byte[] part : parts) all.write(part);
        return all.toByteArray();
    }

    private static byte[] start(UUID call, UUID parent, long sequence) throws IOException {
        return RecordWriter.frames(new MethodStartRecord(null, RUN, "main", 1000 + sequence, 7, 1, call, parent),
                new SequenceRecord(call, sequence), new ArgumentsRecord(Codec.encode(Map.of("x", 5))));
    }

    private static byte[] end(UUID call, String result) throws IOException {
        return RecordWriter.frames(new MethodEndRecord(null, "main", 2000, 1, call), new ReturnRecord(Codec.encode(result)));
    }
}
