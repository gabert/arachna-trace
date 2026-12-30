package com.github.gabert.arachna.trace.review.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MappingIterator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.github.gabert.arachna.trace.codec.AgentRun;
import com.github.gabert.arachna.trace.recorder.record.ArgumentsExitRecord;
import com.github.gabert.arachna.trace.recorder.record.ArgumentsRecord;
import com.github.gabert.arachna.trace.recorder.record.ExceptionRecord;
import com.github.gabert.arachna.trace.recorder.record.MethodEndRecord;
import com.github.gabert.arachna.trace.recorder.record.MethodStartRecord;
import com.github.gabert.arachna.trace.recorder.record.RecordReader;
import com.github.gabert.arachna.trace.recorder.record.ReturnRecord;
import com.github.gabert.arachna.trace.recorder.record.TraceRecord;
import com.github.gabert.arachna.trace.review.recording.CallTree;
import com.github.gabert.arachna.trace.review.recording.RecordStore;
import com.github.gabert.arachna.trace.review.recording.RecordedRun;
import com.github.gabert.arachna.trace.review.recording.Recording;
import com.github.gabert.arachna.trace.review.recording.ValueFile;
import com.github.gabert.arachna.trace.review.run.ReviewException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Stores the records on the company's server, as they are: the server makes
 * calls of them and puts these into its database. From there they are loaded
 * for the comparison, but only when every one of them has arrived.
 */
public final class ServerStore implements RecordStore {

    /** Small enough for the default limit of a Kafka message. */
    private static final int BATCH_BYTES = 512 * 1024;
    private static final Duration SEND_AGAIN_FOR = Duration.ofMinutes(5);
    private static final Duration WAIT_WITHOUT_PROGRESS = Duration.ofMinutes(3);
    private static final int LOAD_ATTEMPTS = 3;

    private static final ObjectMapper JSON = JsonMapper.builder(JsonFactory.builder().streamReadConstraints(
            StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build()).build()).build();

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ReviewClient server;
    private final URI records;
    private final String password;
    private final Path folder;
    /** By run id. */
    private final Map<String, Run> runs = new LinkedHashMap<>();
    private final ByteArrayOutputStream batch = new ByteArrayOutputStream();
    private Run batchOwner;

    /**
     * @param records  address for recordings
     * @param password null when the server has none
     * @param folder   for the loaded values while they are compared
     */
    public ServerStore(ReviewClient server, URI records, String password, Path folder) {
        this.server = server;
        this.records = records;
        this.password = password;
        this.folder = folder;
    }

    /** Continues with recordings that were stored earlier. */
    public ServerStore with(List<RecordedRun> stored) {
        for (RecordedRun one : stored) {
            Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            headers.putAll(one.headers());
            Run run = new Run(headers);
            run.calls = one.calls();
            run.values = one.values();
            runs.put(headers.get(AgentRun.Headers.AGENT_RUN_ID), run);
        }
        return this;
    }

    /** What is needed to load these recordings later. */
    public List<RecordedRun> stored() {
        return runs.values().stream().map(run -> new RecordedRun(run.headers, run.calls, run.values)).toList();
    }

    /** The recorded JVMs. */
    public Set<String> runIds() {
        return runs.keySet();
    }

    @Override
    public void add(Map<String, String> headers, byte[] added) throws IOException, InterruptedException {
        Run run = runs.computeIfAbsent(headers.get(AgentRun.Headers.AGENT_RUN_ID), id -> new Run(headers));
        if (run != batchOwner || batch.size() + added.length > BATCH_BYTES) sendBatch();
        batchOwner = run;
        batch.write(added);
        run.count(RecordReader.readAll(added));
    }

    @Override
    public void finish() throws IOException, InterruptedException {
        sendBatch();
        for (Run run : runs.values()) send(run, new byte[0], true);
    }

    @Override
    public Recording load() throws IOException, InterruptedException {
        for (Map.Entry<String, Run> run : runs.entrySet()) waitUntilStored(run.getKey(), run.getValue());
        List<Map.Entry<String, Run>> oldestFirst = new ArrayList<>(runs.entrySet());
        oldestFirst.sort(Comparator.comparing((Map.Entry<String, Run> run) -> run.getValue().startedAt()).thenComparing(Map.Entry::getKey));
        List<CallTree> trees = new ArrayList<>();
        List<ValueFile> files = new ArrayList<>();
        for (Map.Entry<String, Run> run : oldestFirst) trees.add(load(run.getKey(), run.getValue(), files));
        return CallTree.recording(trees, 0, files);
    }

    private void sendBatch() throws IOException, InterruptedException {
        if (batch.size() > 0) send(batchOwner, batch.toByteArray(), false);
        batch.reset();
    }

    /** The server can be busy or restarted. Records that arrive twice are recognised by their ids. */
    private void send(Run run, byte[] content, boolean last) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(records).timeout(Duration.ofMinutes(1))
                .header("Content-Type", "application/octet-stream").POST(HttpRequest.BodyPublishers.ofByteArray(content));
        run.headers.forEach(request::header);
        if (last) request.header(AgentRun.Headers.RUN_ENDED, "true");
        if (password != null) request.header("Authorization", "Bearer " + password);
        long giveUp = System.nanoTime() + SEND_AGAIN_FOR.toNanos();
        for (long pause = 100; ; pause = Math.min(pause * 2, 5_000)) {
            String problem;
            int status = 0;
            try {
                HttpResponse<String> answer = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
                status = answer.statusCode();
                problem = "it answered " + status + " " + answer.body();
            } catch (IOException notReached) {
                problem = notReached.toString();
            }
            if (status == 200) return;
            if (status == 413) throw new IOException("a recorded value is larger than the server accepts, see max_content_length there, and max.message.bytes of the Kafka topic if there is one");
            if (status >= 300 && status < 500) throw new IOException(records + " refused it, " + problem);
            if (System.nanoTime() > giveUp) throw new IOException(records + " cannot be used, " + problem);
            Thread.sleep(pause);
        }
    }

    private void waitUntilStored(String id, Run run) throws IOException, InterruptedException {
        long stored = -1;
        long lastProgress = System.nanoTime();
        for (long pause = 100; ; pause = Math.min(pause * 2, 2_000)) {
            long calls = 0;
            long values = 0;
            try (InputStream answer = server.read(id, "counts")) {
                JsonNode counts = JSON.readTree(answer);
                calls = counts.path("calls").asLong();
                values = counts.path("values").asLong();
            } catch (IOException tryAgain) {
                // Counts as no progress.
            }
            if (calls >= run.calls && values >= run.values) return;
            if (calls + values > stored) {
                stored = calls + values;
                lastProgress = System.nanoTime();
            } else if (System.nanoTime() - lastProgress > WAIT_WITHOUT_PROGRESS.toNanos()) {
                throw incomplete(calls, values, run);
            }
            Thread.sleep(pause);
        }
    }

    private CallTree load(String id, Run run, List<ValueFile> files) throws IOException, InterruptedException {
        for (int attempt = 1; ; attempt++) {
            ValueFile file = ValueFile.temporary(folder);
            try {
                CallTree tree = new CallTree();
                loadCalls(id, tree);
                long values = loadValues(id, tree, file);
                if (tree.size() < run.calls || values < run.values) throw incomplete(tree.size(), values, run);
                files.add(file);
                return tree;
            } catch (IOException interrupted) {
                file.close();
                if (attempt == LOAD_ATTEMPTS) throw interrupted;
            }
        }
    }

    private void loadCalls(String id, CallTree tree) throws IOException, InterruptedException {
        try (InputStream answer = server.read(id, "calls"); MappingIterator<JsonNode> calls = JSON.readerFor(JsonNode.class).readValues(answer)) {
            while (calls.hasNextValue()) {
                JsonNode call = calls.nextValue();
                JsonNode parent = call.path("parent_call_id");
                tree.add(UUID.fromString(call.path("call_id").asText()), parent.isTextual() ? UUID.fromString(parent.asText()) : null,
                        call.path("ts_in").asLong(), call.path("seq").asLong(), call.path("signature").asText(), call.path("caller_line").asInt(),
                        call.path("return_type").asText(), call.path("code_source").asText());
                tree.noteTime(call.path("ts_in").asLong());
                tree.noteTime(call.path("ts_out").asLong());
            }
        }
    }

    /** The values of one call arrive one after the other. Returns how many different ones there were. */
    private long loadValues(String id, CallTree tree, ValueFile file) throws IOException, InterruptedException {
        long count = 0;
        try (InputStream answer = server.read(id, "values"); MappingIterator<JsonNode> values = JSON.readerFor(JsonNode.class).readValues(answer)) {
            String call = null;
            Map<String, String> ofCall = new LinkedHashMap<>();
            while (values.hasNextValue()) {
                JsonNode value = values.nextValue();
                if (!value.path("call_id").asText().equals(call)) {
                    count += store(call, ofCall, tree, file);
                    call = value.path("call_id").asText();
                }
                ofCall.put(value.path("kind").asText(), value.path("value").asText());
            }
            count += store(call, ofCall, tree, file);
        }
        return count;
    }

    private static int store(String call, Map<String, String> values, CallTree tree, ValueFile file) throws IOException {
        if (call == null) return 0;
        StringBuilder lines = new StringBuilder();
        values.forEach((kind, value) -> lines.append(kind).append(';').append(value.replace('\n', ' ').replace('\r', ' ')).append('\n'));
        byte[] bytes = lines.toString().getBytes(StandardCharsets.UTF_8);
        tree.setValues(UUID.fromString(call), file, file.add(bytes), bytes);
        int count = values.size();
        values.clear();
        return count;
    }

    /** An incomplete recording would show differences that do not exist. */
    private static ReviewException incomplete(long calls, long values, Run run) {
        return new ReviewException("The server has stored only " + calls + " of " + run.calls + " calls and " + values + " of "
                + run.values + " values, so nothing was compared. The log of the server shows the reason.");
    }

    private static final class Run {
        final Map<String, String> headers;
        /** What the server must have in the end: every started call, and the values that belong to one. */
        long calls;
        long values;
        private final Set<UUID> open = new HashSet<>();

        Run(Map<String, String> headers) {
            this.headers = headers;
        }

        String startedAt() {
            return String.format("%20s", headers.getOrDefault(AgentRun.Headers.STARTED_AT_MS, ""));
        }

        void count(List<TraceRecord> records) {
            boolean known = false;
            for (TraceRecord record : records) {
                if (record instanceof MethodStartRecord start) {
                    known = open.add(start.callId());
                    calls++;
                } else if (record instanceof MethodEndRecord end) {
                    known = open.remove(end.callId()); // the agent could not record the start of the others
                } else if (known && (record instanceof ArgumentsRecord || record instanceof ArgumentsExitRecord
                        || record instanceof ExceptionRecord || record instanceof ReturnRecord result && !result.isVoid())) {
                    values++;
                }
            }
        }
    }
}
