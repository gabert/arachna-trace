package com.github.gabert.arachna.trace.review.recording;

import com.github.gabert.arachna.trace.codec.AgentRun;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Receives the raw records of the agent. They are written to the disk at once
 * and stored one after the other from there: the agent keeps what it cannot
 * send in the memory of the recorded program, so it must never have to wait
 * for the processing or for the network.
 */
public final class RecordReceiver implements AutoCloseable {

    private static final long QUIET_MILLIS = 300;
    private static final long STOP_TIMEOUT_SECONDS = 60;

    private final RecordStore store;
    private final String token = UUID.randomUUID().toString();
    private final HttpServer server;
    private final ExecutorService threads = Executors.newCachedThreadPool();
    /** One thread keeps the batches in their order. */
    private final ExecutorService storing = Executors.newSingleThreadExecutor();
    private final ValueFile waiting;
    private volatile long lastBatch = System.nanoTime();
    private volatile Exception failure;

    /** @param folder for the records that wait to be stored */
    public RecordReceiver(RecordStore store, Path folder) throws IOException {
        this.store = store;
        this.waiting = ValueFile.temporary(folder);
        // Only programs on this computer can reach this address.
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.setExecutor(threads);
        server.createContext("/records", this::receive);
        server.start();
    }

    /** What the agent needs to send its records here. */
    public Map<String, String> agentSettings() {
        return Map.of("destination", "http",
                "http_server_url", "http://127.0.0.1:" + server.getAddress().getPort() + "/records",
                "http_token", token);
    }

    /**
     * Everything that has arrived is stored when this returns.
     *
     * @param millis how long to wait for more records of a program that does not stop sending them
     */
    public void drain(long millis) throws IOException, InterruptedException {
        waitUntilQuiet(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis));
        try {
            storing.submit(() -> {}).get();
        } catch (ExecutionException impossible) {
            throw new IllegalStateException(impossible);
        }
        failIfNotStored();
    }

    /** Call it when the recorded programs have ended. Fails if a record could not be stored. */
    @Override
    public void close() throws IOException, InterruptedException {
        waitUntilQuiet(Long.MAX_VALUE);
        threads.shutdown();
        if (!threads.awaitTermination(STOP_TIMEOUT_SECONDS, TimeUnit.SECONDS) && failure == null) {
            failure = new IOException("the last records did not arrive completely");
        }
        server.stop(0);
        storing.execute(() -> attempt(store::finish));
        storing.shutdown();
        // Takes as long as it needs; after a failure nothing more is stored.
        storing.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
        waiting.close();
        failIfNotStored();
    }

    private void failIfNotStored() throws IOException {
        if (failure != null) throw new IOException("The recording could not be stored: " + failure.getMessage(), failure);
    }

    private void receive(HttpExchange exchange) throws IOException {
        try (exchange) {
            byte[] given = String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")).getBytes(StandardCharsets.UTF_8);
            Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            exchange.getRequestHeaders().forEach((name, values) -> {
                if (name.toLowerCase().startsWith("x-arachna-trace-")) headers.put(name, values.get(0));
            });
            if (!headers.containsKey(AgentRun.Headers.AGENT_RUN_ID)
                    || !MessageDigest.isEqual(given, ("Bearer " + token).getBytes(StandardCharsets.UTF_8))) {
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            byte[] records = exchange.getRequestBody().readAllBytes();
            keep(headers, records);
            lastBatch = System.nanoTime();
            // Confirmed before it is stored: a batch that fails once would fail again, and close() reports it.
            exchange.sendResponseHeaders(200, -1);
        }
    }

    private void keep(Map<String, String> headers, byte[] records) {
        try {
            long position = waiting.add(records);
            storing.execute(() -> attempt(() -> store.add(headers, waiting.read(position, records.length))));
        } catch (IOException diskFull) {
            if (failure == null) failure = diskFull;
        }
    }

    private void attempt(Step step) {
        if (failure != null) return;
        try {
            step.run();
        } catch (Exception problem) {
            failure = problem;
        }
    }

    /** The command can end a moment before the last records of its programs arrive. */
    private void waitUntilQuiet(long giveUp) throws InterruptedException {
        long start = System.nanoTime();
        long quiet = TimeUnit.MILLISECONDS.toNanos(QUIET_MILLIS);
        while (System.nanoTime() - Math.max(start, lastBatch) < quiet && System.nanoTime() < giveUp) Thread.sleep(20);
    }

    private interface Step {
        void run() throws Exception;
    }
}
