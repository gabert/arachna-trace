package com.github.gabert.arachna.trace.review.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.gabert.arachna.trace.review.report.Evidence;
import com.github.gabert.arachna.trace.review.run.ReviewException;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** The company's server, as the review tool sees it. */
public final class ReviewClient {

    /** Environment variable with the password, so that it is in no file and no command. */
    public static final String PASSWORD = "ARACHNA_PASSWORD";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final URI server;
    private final String password;

    /** @param password null when the server has none */
    public ReviewClient(String address, String password) {
        if (!address.matches("https?://[^/?#]+/?")) {
            throw new ReviewException("The server address must look like http://reviews.example.com:8080.");
        }
        this.server = URI.create(address);
        this.password = password;
    }

    /** Returns the address for recordings. Fails when the server cannot be used, before anything is run. */
    public URI connect() throws IOException, InterruptedException {
        HttpResponse<String> answer = send(request("/connect"));
        check(answer);
        String records = answer.body().startsWith("{") ? JSON.readTree(answer.body()).path("records").asText() : "";
        if (records.isEmpty()) throw new ReviewException(server + " is not a review server.");
        URI address = URI.create(records);
        try {
            http.send(HttpRequest.newBuilder(address).timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.discarding());
        } catch (IOException problem) {
            throw new ReviewException("The server wants recordings at " + address + ", but nothing can be reached there. "
                    + "If the address is wrong, set records_url on the server.");
        }
        return address;
    }

    /** Sends the page with everything that belongs to it, and returns its address. */
    public URI keep(Path review, Path repository, String ticket, String pullRequest) throws IOException, InterruptedException {
        // An upload that is refused early can end as a broken connection, without the reason.
        check(send(request("/connect")));
        Map<String, Object> content = Evidence.collect(review, repository, ticket, pullRequest);
        HttpResponse<String> answer = send(request("/reviews").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(content))));
        check(answer);
        return server.resolve(answer.headers().firstValue("Location")
                .orElseThrow(() -> new ReviewException(server + " is not a review server.")));
    }

    /** What the server has stored of a run: counts, calls or values. */
    InputStream read(String run, String what) throws IOException, InterruptedException {
        HttpResponse<InputStream> answer = http.send(request("/runs/" + run + "/" + what).build(), HttpResponse.BodyHandlers.ofInputStream());
        if (answer.statusCode() != 200) {
            answer.body().close();
            throw new IOException("The server answered " + answer.statusCode());
        }
        boolean packed = answer.headers().firstValue("Content-Encoding").orElse("").equals("gzip");
        return packed ? new GZIPInputStream(answer.body(), 64 * 1024) : answer.body();
    }

    private HttpRequest.Builder request(String path) {
        HttpRequest.Builder request = HttpRequest.newBuilder(server.resolve(path)).timeout(Duration.ofMinutes(10));
        if (password != null) {
            String login = Base64.getEncoder().encodeToString(("review:" + password).getBytes(StandardCharsets.UTF_8));
            request.header("Authorization", "Basic " + login);
        }
        return request;
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws InterruptedException {
        try {
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException problem) {
            throw new ReviewException("Cannot reach " + server + " (" + problem + ").");
        }
    }

    private void check(HttpResponse<String> answer) {
        int status = answer.statusCode();
        if (status == 401) {
            throw new ReviewException(password == null
                    ? "The server needs a password. Set it in the environment variable " + PASSWORD + "."
                    : "The server does not accept the password in " + PASSWORD + ".");
        }
        if (status == 409) {
            throw new ReviewException("This review is already on the server: "
                    + answer.headers().firstValue("Location").map(server::resolve).orElse(server));
        }
        if (status >= 300) throw new ReviewException("The server refused the request (" + status + "). " + answer.body());
    }
}
