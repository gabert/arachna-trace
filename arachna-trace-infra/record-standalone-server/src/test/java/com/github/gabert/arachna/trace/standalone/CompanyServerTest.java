package com.github.gabert.arachna.trace.standalone;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.gabert.arachna.trace.codec.AgentRun;
import com.github.gabert.arachna.trace.codec.Codec;
import com.github.gabert.arachna.trace.processor.ClickHouseSink;
import com.github.gabert.arachna.trace.processor.ProcessorConfig;
import com.github.gabert.arachna.trace.processor.RecordIntake;
import com.github.gabert.arachna.trace.recorder.record.ArgumentsRecord;
import com.github.gabert.arachna.trace.recorder.record.MethodEndRecord;
import com.github.gabert.arachna.trace.recorder.record.MethodStartRecord;
import com.github.gabert.arachna.trace.recorder.record.RecordWriter;
import com.github.gabert.arachna.trace.recorder.record.ReturnRecord;
import com.github.gabert.arachna.trace.recorder.record.SequenceRecord;
import com.github.gabert.arachna.trace.reviews.ReviewServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** From raw records to the shared page, with the real database and its real tables. */
@Testcontainers
class CompanyServerTest {

    private static final String PASSWORD = "sečret:1";
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Recordings expire, so they must be new. */
    private static final long NOW = System.currentTimeMillis();

    @Container
    private static final GenericContainer<?> CLICKHOUSE = new GenericContainer<>("clickhouse/clickhouse-server:24.12")
            .withEnv(Map.of("CLICKHOUSE_DB", "arachna_trace", "CLICKHOUSE_USER", "arachna_trace", "CLICKHOUSE_PASSWORD", "arachna_trace"))
            .withCopyFileToContainer(MountableFile.forHostPath("../clickhouse-init/01-schema.sql"), "/docker-entrypoint-initdb.d/01-schema.sql")
            .withExposedPorts(8123)
            .waitingFor(Wait.forHttp("/ping").forPort(8123).withStartupTimeout(Duration.ofMinutes(2)));

    private final HttpClient http = HttpClient.newHttpClient();
    private ReviewServer server;
    private String address;
    private String project;

    @BeforeEach
    void start() throws Exception {
        server = new ReviewServer(settings(PASSWORD));
        server.start();
        address = "http://localhost:" + server.port();
        project = "policy-" + UUID.randomUUID();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void givesBackEveryCallWithItsValuesAlsoWhenTheProgramWasKilled() throws Exception {
        UUID run = UUID.randomUUID();
        UUID outer = UUID.randomUUID();
        UUID inner = UUID.randomUUID();
        String large = "ľ".repeat(12_000_000);
        record(run, false, start(outer, null, 1, "x"));
        record(run, false, RecordWriter.codeSource(outer, "file:/shop/rating-core/target/classes/"));
        record(run, false, start(inner, outer, 2, large));
        record(run, false, RecordWriter.frames(new MethodEndRecord(null, "main", NOW + 9, 1, inner), new ReturnRecord(Codec.encode("two\nlines"))));
        record(run, true);

        JsonNode counts = JSON.readTree(get("/runs/" + run + "/counts", PASSWORD).body());
        assertEquals(2, counts.get("calls").asInt());
        assertEquals(3, counts.get("values").asInt());
        Map<String, JsonNode> calls = new HashMap<>();
        for (JsonNode call : rows(run, "calls")) calls.put(call.get("call_id").asText(), call);
        assertEquals("UNFINISHED", calls.get(outer.toString()).get("return_type").asText());
        assertTrue(calls.get(outer.toString()).get("parent_call_id").isNull());
        assertEquals("file:/shop/rating-core/target/classes/", calls.get(outer.toString()).get("code_source").asText());
        assertEquals("", calls.get(inner.toString()).get("code_source").asText());
        assertEquals("VALUE", calls.get(inner.toString()).get("return_type").asText());
        assertEquals(outer.toString(), calls.get(inner.toString()).get("parent_call_id").asText());
        assertEquals(NOW + 2, calls.get(inner.toString()).get("ts_in").asLong());
        List<JsonNode> values = rows(run, "values");
        assertEquals(List.of("AR", "AR", "RE"), values.stream().map(value -> value.get("kind").asText()).toList());
        assertEquals(large, JSON.readTree(values.get(1).get("value").asText()).get("x").asText());
        assertEquals("\"two\\nlines\"", values.get(2).get("value").asText());
    }

    @Test
    void sharesThePageAndKeepsItsRecordings() throws Exception {
        UUID run = UUID.randomUUID();
        record(run, true, start(UUID.randomUUID(), null, 1, "x"));
        String page = "<html>ľ </script> \\ \n" + "x".repeat(25_000_000);

        HttpResponse<byte[]> answer = share("INS-1234", "Zľava <b>10 %</b>", "r1", page, run);
        assertEquals(201, answer.statusCode(), text(answer));
        String place = answer.headers().firstValue("Location").orElseThrow();

        assertTrue(page.equals(text(get(place, PASSWORD))), "the page is the same");
        assertEquals("diff", text(get(place + "change.diff", PASSWORD)));
        assertEquals("INS-1234", JSON.readTree(get(place + "review.json", PASSWORD).body()).get("ticket").asText());
        String list = text(get("/?q=" + project, PASSWORD));
        assertTrue(list.contains("href=\"" + place + "\"") && list.contains("Zľava &lt;b&gt;10 %&lt;/b&gt;"), list);
        assertTrue(list.contains("<a href=\"https://example.com/pull/17\">17</a>"));
        for (int i = 0; i < 100 && !kept(run); i++) Thread.sleep(100);
        assertTrue(kept(run), "recordings of a shared review do not expire");

        assertEquals(409, share("INS-1234", "Zľava <b>10 %</b>", "r1", page, run).statusCode());
        assertEquals(place.replaceFirst("/$", "-2/"), share("INS-1234", "Second", "r2", "other", run).headers().firstValue("Location").orElseThrow());
    }

    @Test
    void theSearchFindsEveryWordAndTakesNoCode() throws Exception {
        share("INS-1", "First", "r1", "1");
        share("INS-2", "Second", "r2", "2");
        String found = text(get("/?q=" + project + "+ins-2", PASSWORD));
        assertTrue(found.contains("Second") && !found.contains("First") && found.contains("1 review found"), found);
        String hostile = text(get("/?q=%22%3E%3Cscript%3E%7B%7Brows%7D%7D%27%29+OR+1%3D1+--", PASSWORD));
        assertTrue(hostile.contains("0 reviews found"));
        assertFalse(hostile.contains("\"><script>") || hostile.contains("{{rows}}"));
    }

    @Test
    void nothingIsShownOrStoredWithoutThePassword() throws Exception {
        for (String wrong : new String[] {null, "", "wrong"}) {
            for (String path : new String[] {"/", "/connect", "/reviews/a/2026/b/", "/runs/" + UUID.randomUUID() + "/values"}) {
                assertEquals(401, get(path, wrong).statusCode(), path);
            }
        }
        assertEquals(200, get("/health", null).statusCode());
        assertEquals("http://localhost:8099/records", JSON.readTree(get("/connect", PASSWORD).body()).get("records").asText());
        try (ReviewServer open = new ReviewServer(settings(""))) {
            open.start();
            InetAddress other = InetAddress.getLocalHost();
            if (!other.isLoopbackAddress()) assertThrows(java.io.IOException.class, () -> new Socket(other, open.port()).close());
        }
    }

    @Test
    void refusesWhatIsNotAReview() throws Exception {
        Map<String, Object> good = content("INS-1", "First", "r1", "page");
        assertEquals(415, post("text/plain", JSON.writeValueAsBytes(good)).statusCode());
        assertEquals(400, post("application/json", "{\"project\":".getBytes()).statusCode());
        for (String missing : good.keySet()) {
            if (missing.equals("diff")) continue;
            Map<String, Object> damaged = new HashMap<>(good);
            damaged.remove(missing);
            assertEquals(400, post("application/json", JSON.writeValueAsBytes(damaged)).statusCode(), missing);
        }
        Map<String, Object> outside = new HashMap<>(good);
        outside.put("name", "../../x");
        assertEquals(400, post("application/json", JSON.writeValueAsBytes(outside)).statusCode());
        assertEquals(404, get("/reviews/" + project + "/2026/other/", PASSWORD).statusCode());
        assertEquals(404, get("/runs/1/values", PASSWORD).statusCode());
    }

    private static Map<String, String> settings(String password) {
        return Map.of("review_port", "0", "access_token", password,
                "clickhouse_url", "http://" + CLICKHOUSE.getHost() + ":" + CLICKHOUSE.getMappedPort(8123));
    }

    /** One batch as it arrives from the agent; the sink is closed only at the end of the run. */
    private RecordIntake intake;

    private void record(UUID run, boolean last, byte[]... records) throws Exception {
        if (intake == null) {
            intake = new RecordIntake(new ClickHouseSink(ProcessorConfig.load(new String[] {"clickhouse_url=" + settings("").get("clickhouse_url")})));
        }
        var batch = new java.io.ByteArrayOutputStream();
        for (byte[] part : records) batch.write(part);
        Map<String, String> headers = Map.of(AgentRun.Headers.AGENT_RUN_ID, run.toString(), AgentRun.Headers.HOSTNAME, "test",
                AgentRun.Headers.AGENT_VERSION, "test", AgentRun.Headers.RUN_ENDED, String.valueOf(last));
        intake.accept(batch.toByteArray(), headers::get);
        if (last) {
            intake.close();
            intake = null;
        }
    }

    private static byte[] start(UUID call, UUID parent, long sequence, String value) throws Exception {
        return RecordWriter.frames(new MethodStartRecord("s", "a.b::C.run(int) -> int [public]", "main", NOW + sequence, 7, 1, call, parent),
                new SequenceRecord(call, sequence), new ArgumentsRecord(Codec.encode(Map.of("x", value))));
    }

    private List<JsonNode> rows(UUID run, String what) throws Exception {
        List<JsonNode> rows = new ArrayList<>();
        byte[] packed = get("/runs/" + run + "/" + what, PASSWORD).body();
        String text = new String(new GZIPInputStream(new ByteArrayInputStream(packed)).readAllBytes(), StandardCharsets.UTF_8);
        for (String line : text.split("\n")) {
            rows.add(new ObjectMapper(com.fasterxml.jackson.core.JsonFactory.builder().streamReadConstraints(
                    com.fasterxml.jackson.core.StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build()).build()).readTree(line));
        }
        return rows;
    }

    private boolean kept(UUID run) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(settings("").get("clickhouse_url") + "/?param_run=" + run))
                .header("X-ClickHouse-User", "arachna_trace").header("X-ClickHouse-Key", "arachna_trace")
                .POST(HttpRequest.BodyPublishers.ofString("SELECT (SELECT min(retain) FROM arachna_trace.calls WHERE agent_run_id = {run:UUID}) "
                        + "AND (SELECT min(retain) FROM arachna_trace.payloads WHERE agent_run_id = {run:UUID})")).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString()).body().trim().matches("1|true");
    }

    private Map<String, Object> content(String ticket, String title, String review, String page, UUID... runs) {
        return Map.of("project", project, "year", "2026", "name", ticket, "page", page, "diff", "diff",
                "facts", Map.of("review", review, "title", title, "created", "2026-12-29T13:09:22+01:00", "ticket", ticket,
                        "code", Map.of("branch", "main"), "pullRequest", "https://example.com/pull/17", "runs", List.of(runs)));
    }

    private HttpResponse<byte[]> share(String ticket, String title, String review, String page, UUID... runs) throws Exception {
        return post("application/json", JSON.writeValueAsBytes(content(ticket, title, review, page, runs)));
    }

    private HttpResponse<byte[]> post(String type, byte[] body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(address + "/reviews")).header("Content-Type", type)
                .header("Authorization", login(PASSWORD)).POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<byte[]> get(String path, String password) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(address + path));
        if (password != null) request.header("Authorization", login(password));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static String text(HttpResponse<byte[]> answer) {
        return new String(answer.body(), StandardCharsets.UTF_8);
    }

    private static String login(String password) {
        return "Basic " + Base64.getEncoder().encodeToString(("any:" + password).getBytes(StandardCharsets.UTF_8));
    }
}
