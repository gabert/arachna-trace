package com.github.gabert.arachna.trace.reviews;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

/** Sends queries to the database. Values always travel as parameters, never inside the SQL text. */
final class ClickHouse {

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final String address;
    private final String login;

    ClickHouse(String url, String database, String user, String password) {
        this.address = url + "/?database=" + encode(database);
        this.login = "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    /** The answer is read while it arrives; it can be larger than the memory. */
    InputStream query(String sql, Map<String, String> parameters) throws IOException {
        return send(address + parameters(parameters), sql);
    }

    void execute(String sql, Map<String, String> parameters) throws IOException {
        try (InputStream answer = query(sql, parameters)) {
            answer.readAllBytes();
        }
    }

    void insert(String table, String jsonRow) throws IOException {
        try (InputStream answer = send(address + "&query=" + encode("INSERT INTO " + table + " FORMAT JSONEachRow"), jsonRow)) {
            answer.readAllBytes();
        }
    }

    private InputStream send(String target, String body) throws IOException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(target)).header("Authorization", login)
                .timeout(Duration.ofMinutes(5)).POST(HttpRequest.BodyPublishers.ofString(body)).build();
        try {
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() == 200) return response.body();
            try (InputStream problem = response.body()) {
                throw new IOException("ClickHouse: " + new String(problem.readNBytes(2000), StandardCharsets.UTF_8));
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IOException("Stopped while waiting for ClickHouse", stopped);
        }
    }

    private static String parameters(Map<String, String> parameters) {
        StringBuilder text = new StringBuilder();
        parameters.forEach((name, value) -> text.append("&param_").append(name).append('=').append(encode(value)));
        return text.toString();
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8);
    }
}
