package com.github.gabert.arachna.trace.review.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.gabert.arachna.trace.review.compare.Alignment.Pair;
import com.github.gabert.arachna.trace.review.compare.Comparison;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/**
 * The page while the review tool still runs. The user names requests and
 * selects which ones to compare; every decision is saved in the page's file,
 * so what is shared later looks the same. Reachable from this computer only.
 */
public final class LivePage implements AutoCloseable {

    /** Compares the recordings again with the pairs the user selected. */
    public interface Comparer {
        Comparison compare(List<Pair<Integer>> chosen) throws IOException;
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_NAME = 80;

    private final Report report;
    private final Path folder;
    private final Comparer comparer;
    private final HttpServer server;
    /** Other programs and web pages cannot guess the address. */
    private final String path = "/" + UUID.randomUUID() + "/";

    public LivePage(Report report, Path folder, Comparer comparer) throws IOException {
        this.report = report;
        this.folder = folder;
        this.comparer = comparer;
        this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext(path, this::answer);
        server.start();
    }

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
                text = report.page(true);
            } else if (post && action.equals("pair")) {
                pair(JSON.readTree(content));
            } else if (post && action.equals("name")) {
                name(JSON.readTree(content));
            } else {
                status = 404;
            }
        } catch (IllegalArgumentException wrong) {
            status = 400;
            text = wrong.getMessage();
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

    /** {"before": 3, "now": 5} compares these two; the other requests are paired again without them. */
    private void pair(JsonNode wanted) throws IOException {
        List<Pair<Integer>> earlier = report.choices.pairs();
        report.choices.pair(position(wanted, "before", report.comparison.requestsBefore), position(wanted, "now", report.comparison.requestsNow));
        try {
            report.comparison = comparer.compare(report.choices.pairs());
        } catch (IOException | RuntimeException failed) {
            report.choices.setPairs(earlier);
            throw failed;
        }
        report.write(folder);
    }

    /** {"before": 3, "text": "Renewal"} names a request of the old run, "now" one of the new run; an empty text removes the name. */
    private void name(JsonNode wanted) throws IOException {
        String text = wanted.path("text").asText().strip();
        if (text.length() > MAX_NAME) throw new IllegalArgumentException("The name is too long.");
        boolean ofOldRun = wanted.has("before");
        int request = ofOldRun ? position(wanted, "before", report.comparison.requestsBefore) : position(wanted, "now", report.comparison.requestsNow);
        report.choices.name(ofOldRun, request, text);
        report.write(folder);
    }

    private static int position(JsonNode wanted, String run, List<?> requests) {
        int number = wanted.path(run).asInt();
        if (number < 1 || number > requests.size()) throw new IllegalArgumentException("There is no such request.");
        return number - 1;
    }
}
