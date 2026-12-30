package com.github.gabert.arachna.trace.review.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.gabert.arachna.trace.review.run.ReviewException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/** Shows a page in the browser and does what the user asks for on it. Reachable from this computer only. */
abstract class PageServer implements AutoCloseable {

    /** The saved runs, for the user to select two of them. */
    public interface Runs {
        /** The oldest first. */
        List<ShownRun> list() throws IOException, InterruptedException;

        void name(String id, String name) throws IOException;

        /** Notes the name also in the run, so that its other comparisons have it too. */
        void nameRequest(String id, long startedAt, long sequence, String name) throws IOException;

        /** Returns the address of the page with the comparison. */
        URI compare(String before, String now) throws IOException, InterruptedException;
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_NAME = 80;

    private final Runs runs;
    private final CodeReview code;
    private final HttpServer server;
    /** Other programs and web pages cannot guess the address. */
    private final String path = "/" + UUID.randomUUID() + "/";

    /** @param runs null when runs can be neither named nor selected */
    PageServer(Runs runs, CodeReview code) throws IOException {
        this.runs = runs;
        this.code = code;
        this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext(path, this::answer);
    }

    /** Called when the page is ready to be shown. */
    final void start() {
        server.start();
    }

    abstract String page() throws IOException, InterruptedException;

    /** Does what only this page offers. Returns false when there is no such action. */
    abstract boolean change(String action, JsonNode wanted) throws IOException;

    /** The run has its new name already. */
    abstract void runWasNamed(String id, String name) throws IOException;

    public URI address() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
    }

    @Override
    public void close() {
        server.stop(0);
    }

    /** One request at a time: the server has a single thread. */
    private void answer(HttpExchange exchange) throws IOException {
        int status = 200;
        String type = "text/plain";
        String text = "";
        try {
            String action = exchange.getRequestURI().getPath().substring(path.length());
            boolean post = exchange.getRequestMethod().equals("POST");
            // Always read, even when it is refused: otherwise the connection can be cut before the answer arrives.
            byte[] content = exchange.getRequestBody().readAllBytes();
            if (!post && action.isEmpty()) {
                type = "text/html";
                text = page();
            } else if (post && action.equals("name-run") && runs != null) {
                nameRun(JSON.readTree(content));
            } else if (post && action.equals("compare") && runs != null) {
                JsonNode wanted = JSON.readTree(content);
                text = runs.compare(wanted.path("before").asText(), wanted.path("now").asText()).toString();
            } else if (post && action.equals("commits")) {
                text = code.commits().toString();
            } else if (post && action.equals("compare-commits")) {
                text = code.compare(JSON.readTree(content)).toString();
            } else if (!post || !change(action, JSON.readTree(content))) {
                status = 404;
            }
        } catch (IllegalArgumentException wrong) {
            status = 400;
            text = wrong.getMessage();
        } catch (ReviewException problem) {
            status = 400;
            text = problem.getMessage();
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            status = 500;
        } catch (IOException | RuntimeException problem) {
            status = 500;
            text = problem.toString();
        }
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) exchange.getResponseBody().write(body);
        exchange.close();
    }

    /** {"id": "20261230-140136-shop", "text": "Old rules"} names a saved run. */
    private void nameRun(JsonNode wanted) throws IOException {
        String id = wanted.path("id").asText();
        String text = nameIn(wanted);
        runs.name(id, text);
        runWasNamed(id, text);
    }

    static String nameIn(JsonNode wanted) {
        String text = wanted.path("text").asText().strip();
        if (text.length() > MAX_NAME) throw new IllegalArgumentException("The name is too long.");
        return text;
    }
}
