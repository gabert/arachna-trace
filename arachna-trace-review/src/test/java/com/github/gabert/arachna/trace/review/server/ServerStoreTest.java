package com.github.gabert.arachna.trace.review.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.gabert.arachna.trace.codec.AgentRun;
import com.github.gabert.arachna.trace.codec.Codec;
import com.github.gabert.arachna.trace.processor.ParsedCall;
import com.github.gabert.arachna.trace.processor.RecordParser;
import com.github.gabert.arachna.trace.recorder.record.ArgumentsRecord;
import com.github.gabert.arachna.trace.recorder.record.MethodEndRecord;
import com.github.gabert.arachna.trace.recorder.record.MethodStartRecord;
import com.github.gabert.arachna.trace.recorder.record.RecordReader;
import com.github.gabert.arachna.trace.recorder.record.RecordWriter;
import com.github.gabert.arachna.trace.recorder.record.ReturnRecord;
import com.github.gabert.arachna.trace.recorder.record.SequenceRecord;
import com.github.gabert.arachna.trace.review.recording.Call;
import com.github.gabert.arachna.trace.review.recording.Recording;
import com.github.gabert.arachna.trace.review.report.SavedRun;
import com.github.gabert.arachna.trace.review.run.ReviewException;
import com.github.gabert.arachna.trace.review.run.ReviewedCode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The server is a small copy that uses the real processor code; the real one is tested with its database. */
class ServerStoreTest {

    @TempDir
    Path folder;

    private final Map<String, String> headers = Map.of(AgentRun.Headers.AGENT_RUN_ID, UUID.randomUUID().toString(), AgentRun.Headers.STARTED_AT_MS, "1000");
    private final RecordParser parser = new RecordParser();
    private final List<ParsedCall> stored = new ArrayList<>();
    private int busy = 2;
    private int batches;
    private HttpServer http;

    @BeforeEach
    void start() throws IOException {
        http = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        http.createContext("/", this::answer);
        http.start();
    }

    @AfterEach
    void stop() {
        http.stop(0);
    }

    @Test
    void loadsWhatTheServerMadeOfTheRecords() throws Exception {
        UUID outer = UUID.randomUUID();
        UUID inner = UUID.randomUUID();
        ServerStore store = store();
        store.add(headers, start(outer, null, 1));
        store.add(headers, end(UUID.randomUUID(), "its start could not be recorded"));
        for (int i = 0; i < 1000; i++) store.add(headers, start(i == 0 ? inner : UUID.randomUUID(), outer, 2 + i));
        store.add(headers, end(inner, "two\nlines; and ľ"));
        store.finish();

        try (Recording recording = store.load()) {
            Call root = recording.roots().get(0);
            assertEquals(1, recording.roots().size());
            assertEquals(1000, root.children.size());
            assertEquals(Call.Outcome.UNFINISHED, root.outcome());
            assertEquals(5, root.values().received().get("x").asInt());
            assertEquals("two\nlines; and ľ", root.children.get(0).values().result().asText());
            assertEquals("two\nlines; and ľ", root.children.get(0).resultText());
        }
        assertTrue(batches < 10, "small batches are sent together, not in " + batches);
        assertEquals(1, store.runIds().size());
        try (Stream<Path> files = Files.list(folder)) {
            assertEquals(0, files.count(), "the loaded values are removed");
        }
    }

    @Test
    void saysAtOnceWhenTheServerRefusesTheRecords() throws Exception {
        ServerStore wrong = new ServerStore(client(), client().connect(), "wrong", folder);
        wrong.add(headers, start(UUID.randomUUID(), null, 1));
        assertTrue(assertThrows(IOException.class, wrong::finish).getMessage().contains("401"));
        assertThrows(ReviewException.class, () -> new ReviewClient("http://localhost:1", null).connect());
    }

    @Test
    void recordingsFromBeforeAChangeCanBeLoadedLater() throws Exception {
        UUID call = UUID.randomUUID();
        ServerStore first = store();
        first.add(headers, start(call, null, 1));
        first.add(headers, end(call, "done"));
        first.finish();
        new SavedRun("project", "", "2026-12-30 10:00", new ReviewedCode("main", null, "0"), "run", true, 0, 0, first.stored(), List.of(), List.of()).write(folder);

        ServerStore later = store().with(SavedRun.read(folder).onServer());
        assertEquals(first.runIds(), later.runIds());
        try (Recording recording = later.load()) {
            assertEquals("done", recording.roots().get(0).values().result().asText());
        }
    }

    private ReviewClient client() {
        return new ReviewClient("http://localhost:" + http.getAddress().getPort(), "secret");
    }

    private ServerStore store() throws Exception {
        return new ServerStore(client(), client().connect(), "secret", folder);
    }

    private synchronized void answer(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        byte[] body = exchange.getRequestBody().readAllBytes();
        int status = 200;
        StringBuilder answer = new StringBuilder();
        if (path.equals("/connect")) {
            answer.append("{\"records\":\"http://localhost:").append(http.getAddress().getPort()).append("/records\"}");
        } else if (path.equals("/records") && exchange.getRequestMethod().equals("POST")) {
            if (!"Bearer secret".equals(exchange.getRequestHeaders().getFirst("Authorization"))) status = 401;
            else if (busy-- > 0) status = 503;
            else {
                batches++;
                stored.addAll(parser.parse(RecordReader.readAll(body)));
                if (exchange.getRequestHeaders().containsKey(AgentRun.Headers.RUN_ENDED)) stored.addAll(parser.unfinished());
            }
        } else if (path.endsWith("/counts")) {
            answer.append(json(Map.of("calls", stored.size(), "values", stored.stream().mapToLong(call -> values(call).size()).sum())));
        } else if (path.endsWith("/calls")) {
            for (ParsedCall call : stored) {
                Map<String, Object> row = new LinkedHashMap<>(Map.of("call_id", call.callId(), "seq", "" + call.seq(), "signature", call.signature(),
                        "caller_line", call.callerLine(), "return_type", call.returnType(), "ts_in", "1", "ts_out", "2"));
                row.put("parent_call_id", call.parentCallId());
                row.put("code_source", call.codeSource());
                answer.append(json(row)).append('\n');
            }
        } else if (path.endsWith("/values")) {
            for (ParsedCall call : stored) {
                values(call).forEach((kind, value) -> answer.append(json(Map.of("call_id", call.callId(), "kind", kind, "value", value))).append('\n'));
            }
        }
        byte[] text = answer.toString().getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, text.length == 0 ? -1 : text.length);
        exchange.getResponseBody().write(text);
        exchange.close();
    }

    private static Map<String, String> values(ParsedCall call) {
        Map<String, String> values = new LinkedHashMap<>();
        if (call.argsJson() != null) values.put("AR", call.argsJson());
        if (call.argsExitJson() != null) values.put("AX", call.argsExitJson());
        if (call.returnJson() != null) values.put("RE", call.returnJson());
        return values;
    }

    private static String json(Object value) {
        try {
            return new ObjectMapper().writeValueAsString(value);
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static byte[] start(UUID call, UUID parent, long sequence) throws IOException {
        return RecordWriter.frames(new MethodStartRecord(null, "a.b::C.run(int) -> java.lang::String [public]", "main", 1000 + sequence, 7, 1, call, parent),
                new SequenceRecord(call, sequence), new ArgumentsRecord(Codec.encode(Map.of("x", 5))));
    }

    private static byte[] end(UUID call, String result) throws IOException {
        return RecordWriter.frames(new MethodEndRecord(null, "main", 2000, 1, call), new ReturnRecord(Codec.encode(result)));
    }
}
