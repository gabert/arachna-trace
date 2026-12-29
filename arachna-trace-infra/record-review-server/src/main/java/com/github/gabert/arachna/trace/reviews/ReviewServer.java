package com.github.gabert.arachna.trace.reviews;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.github.gabert.arachna.trace.config.ConfigLoader;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

/**
 * Shows the shared reviews to everyone in the company: a list with a search,
 * and for each review the very page the review tool has written. It also gives
 * the review tool the recorded calls it compares, so that nobody but the
 * servers needs access to the database.
 */
public final class ReviewServer implements AutoCloseable {

    private static final int MAX_REVIEW_BYTES = 200 * 1024 * 1024;
    private static final int THREADS = 16;
    private static final String TEXT = "text/plain; charset=utf-8";
    private static final String HTML = "text/html; charset=utf-8";
    private static final String JSON_TYPE = "application/json";
    /** The parts of a review and the columns they are in. */
    private static final Map<String, String[]> FILES = Map.of(
            "", new String[] {"page", HTML}, "change.diff", new String[] {"diff", TEXT}, "review.json", new String[] {"facts", JSON_TYPE});
    private static final Pattern RUN = Pattern.compile("/runs/([0-9a-fA-F-]{36})/(counts|calls|values)");
    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{N}_][\\p{L}\\p{N}._-]{0,119}");
    /** Pages come from other computers: they may show themselves, but not load or send anything. */
    private static final String PAGE_RULES = "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; "
            + "img-src data:; base-uri 'none'; frame-ancestors 'none'; form-action 'self'";

    private final Database database;
    private final byte[] password;
    private final String recordsUrl;
    private final HttpServer server;
    private final ExecutorService threads = Executors.newFixedThreadPool(THREADS);

    /**
     * Settings: {@code review_port}, {@code access_token}, {@code records_url} and
     * {@code clickhouse_url}, {@code _database}, {@code _user}, {@code _password}.
     * Without an access token only this computer can reach the server.
     */
    public ReviewServer(Map<String, String> settings) throws IOException {
        this.database = new Database(new ClickHouse(settings.getOrDefault("clickhouse_url", "http://localhost:8123"),
                settings.getOrDefault("clickhouse_database", "arachna_trace"),
                settings.getOrDefault("clickhouse_user", "arachna_trace"),
                settings.getOrDefault("clickhouse_password", "arachna_trace")));
        String token = settings.getOrDefault("access_token", "");
        this.password = token.isEmpty() ? null : token.getBytes(StandardCharsets.UTF_8);
        this.recordsUrl = settings.get("records_url");
        int port = Integer.parseInt(settings.getOrDefault("review_port", "8080"));
        this.server = HttpServer.create(password == null
                ? new InetSocketAddress(InetAddress.getLoopbackAddress(), port) : new InetSocketAddress(port), 0);
        server.setExecutor(threads);
        server.createContext("/", this::handle);
    }

    public static void main(String[] args) throws IOException {
        ReviewServer server = new ReviewServer(ConfigLoader.mergeWithFile(ConfigLoader.parseCliArgs(args)));
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        server.start();
        System.out.println("Showing the reviews on port " + server.port());
    }

    public void start() {
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    /** Lets running uploads finish. */
    @Override
    public void close() {
        threads.shutdown();
        try {
            threads.awaitTermination(20, TimeUnit.SECONDS);
        } catch (InterruptedException stopNow) {
            Thread.currentThread().interrupt();
        }
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            try {
                answer(exchange);
            } catch (BadRequest problem) {
                sendText(exchange, 400, problem.getMessage());
            } catch (IOException | RuntimeException problem) {
                problem.printStackTrace();
                // Too late when a part of the answer was sent already.
                if (exchange.getResponseCode() == -1) sendText(exchange, 500, "The server has a problem. Its log says more.");
            }
        }
    }

    private void answer(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        boolean read = method.equals("GET") || method.equals("HEAD");
        if (path.equals("/health")) {
            sendText(exchange, 200, "ok");
        } else if (!allowed(exchange)) {
            exchange.getResponseHeaders().set("WWW-Authenticate", "Basic realm=\"Arachna Trace reviews\", charset=\"UTF-8\"");
            sendText(exchange, 401, "Enter the password. The user name does not matter.");
        } else if (read && path.equals("/")) {
            sendList(exchange);
        } else if (read && path.startsWith(Review.PATH + "/")) {
            sendReview(exchange, path.substring(Review.PATH.length() + 1));
        } else if (method.equals("POST") && path.equals(Review.PATH)) {
            receive(exchange);
        } else if (read && path.equals("/connect")) {
            send(exchange, 200, JSON_TYPE, Database.JSON.writeValueAsBytes(Map.of("records", recordsAddress(exchange))));
        } else if (method.equals("GET") && RUN.matcher(path).matches()) {
            sendRun(exchange, RUN.matcher(path));
        } else {
            sendText(exchange, 404, "Not found.");
        }
    }

    private boolean allowed(HttpExchange exchange) {
        if (password == null) return true;
        String login = exchange.getRequestHeaders().getFirst("Authorization");
        if (login == null || !login.startsWith("Basic ")) return false;
        try {
            String decoded = new String(Base64.getDecoder().decode(login.substring(6).trim()), StandardCharsets.UTF_8);
            byte[] given = decoded.substring(decoded.indexOf(':') + 1).getBytes(StandardCharsets.UTF_8);
            return MessageDigest.isEqual(given, password);
        } catch (IllegalArgumentException notBase64) {
            return false;
        }
    }

    private void sendList(HttpExchange exchange) throws IOException {
        String query = exchange.getRequestURI().getRawQuery();
        String search = "";
        for (String part : query == null ? new String[0] : query.split("&")) {
            if (part.startsWith("q=")) search = URLDecoder.decode(part.substring(2), StandardCharsets.UTF_8);
        }
        List<String> words = Stream.of(search.trim().split("\\s+")).filter(word -> !word.isEmpty()).limit(10).toList();
        Database.Found found = database.search(words, ListPage.MAX_SHOWN);
        send(exchange, 200, HTML, ListPage.of(found, search.trim()).getBytes(StandardCharsets.UTF_8));
    }

    /** {@code <project>/<year>/<name>/} is the page; the other files lie next to it. */
    private void sendReview(HttpExchange exchange, String path) throws IOException {
        String[] parts = path.split("/", -1);
        String[] file = parts.length == 4 ? FILES.get(parts[3]) : null;
        byte[] content = file == null ? null : database.read(parts[0], parts[1], parts[2], file[0]);
        if (content == null) sendText(exchange, 404, "There is no such review.");
        else send(exchange, 200, file[1], content);
    }

    /** A run can have gigabytes of values, so they pass through without being collected here. */
    private void sendRun(HttpExchange exchange, Matcher request) throws IOException {
        request.matches();
        UUID run = UUID.fromString(request.group(1));
        if (request.group(2).equals("counts")) {
            send(exchange, 200, JSON_TYPE, database.counts(run));
            return;
        }
        try (InputStream rows = request.group(2).equals("calls") ? database.calls(run) : database.values(run)) {
            exchange.getResponseHeaders().set("Content-Encoding", "gzip");
            head(exchange, 200, JSON_TYPE, 0);
            try (OutputStream packed = new GZIPOutputStream(exchange.getResponseBody(), 64 * 1024)) {
                rows.transferTo(packed);
            }
        }
    }

    /** One answer for all: where the recordings go is a matter of the server, not of each developer. */
    private String recordsAddress(HttpExchange exchange) {
        if (recordsUrl != null && !recordsUrl.isEmpty()) return recordsUrl;
        String host = String.valueOf(exchange.getRequestHeaders().getFirst("Host")).replaceFirst(":\\d+$", "");
        return "http://" + host + ":8099/records";
    }

    private void receive(HttpExchange exchange) throws IOException {
        // Other websites cannot make a browser send this type, so they cannot use its login.
        if (!JSON_TYPE.equals(exchange.getRequestHeaders().getFirst("Content-Type"))) {
            sendText(exchange, 415, "Use the command keep of the review tool.");
            return;
        }
        byte[] body = exchange.getRequestBody().readNBytes(MAX_REVIEW_BYTES + 1);
        if (body.length > MAX_REVIEW_BYTES) throw new BadRequest("The review is too large.");
        JsonNode sent;
        try {
            sent = Database.JSON.readTree(body);
        } catch (JsonProcessingException damaged) {
            throw new BadRequest("The review cannot be read.");
        }
        Review review = new Review(sent.path("project").asText(), sent.path("year").asText(), sent.path("name").asText(), sent.path("facts"));
        check(review, sent);
        synchronized (database) {
            Review earlier = database.find(review.project(), review.fact("/review"));
            if (earlier == null) {
                review = withFreeName(review);
                database.keepRecordings(runs(review));
                database.add(review, sent.get("page").asText(), sent.path("diff").asText());
            }
            String address = (earlier != null ? earlier : review).address();
            exchange.getResponseHeaders().set("Location", address);
            sendText(exchange, earlier != null ? 409 : 201, address);
        }
    }

    private static void check(Review review, JsonNode sent) {
        boolean complete = NAME.matcher(review.project()).matches() && review.year().matches("\\d{4}")
                && NAME.matcher(review.name()).matches() && sent.path("page").isTextual() && review.fact("/review") != null
                && review.fact("/code/branch") != null && review.fact("/created") != null
                && review.fact("/created").matches("\\d{4}-\\d{2}-\\d{2}T.*");
        if (!complete) throw new BadRequest("The review is not complete.");
    }

    private static List<UUID> runs(Review review) {
        List<UUID> runs = new ArrayList<>();
        try {
            for (JsonNode run : review.facts().path("runs")) runs.add(UUID.fromString(run.asText()));
        } catch (IllegalArgumentException noUuid) {
            throw new BadRequest("The review is not complete.");
        }
        return runs;
    }

    private Review withFreeName(Review review) throws IOException {
        for (int i = 1; ; i++) {
            String name = i == 1 ? review.name() : review.name() + "-" + i;
            if (database.read(review.project(), review.year(), name, "name") == null) {
                return new Review(review.project(), review.year(), name, review.facts());
            }
        }
    }

    private static void sendText(HttpExchange exchange, int status, String text) throws IOException {
        send(exchange, status, TEXT, text.getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange exchange, int status, String type, byte[] content) throws IOException {
        boolean empty = exchange.getRequestMethod().equals("HEAD") || content.length == 0;
        head(exchange, status, type, empty ? -1 : content.length);
        if (!empty) exchange.getResponseBody().write(content);
    }

    /** @param length -1 without content, 0 when it is not known yet */
    private static void head(HttpExchange exchange, int status, String type, long length) throws IOException {
        var headers = exchange.getResponseHeaders();
        headers.set("Content-Type", type);
        headers.set("Content-Security-Policy", PAGE_RULES);
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Referrer-Policy", "no-referrer");
        headers.set("Cache-Control", "private, no-cache");
        exchange.sendResponseHeaders(status, length);
    }

    private static final class BadRequest extends RuntimeException {
        BadRequest(String message) {
            super(message);
        }
    }
}
