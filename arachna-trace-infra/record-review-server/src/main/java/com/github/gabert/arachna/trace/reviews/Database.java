package com.github.gabert.arachna.trace.reviews;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Everything the review server reads and writes. This is the only place with SQL for it. */
final class Database {

    /** @param total number of all reviews that were found, shown or not */
    record Found(List<Review> reviews, long total) {}

    /** A page can be longer than the 20 MB that Jackson accepts by default. */
    static final ObjectMapper JSON = JsonMapper.builder(JsonFactory.builder().streamReadConstraints(
            StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build()).build()).build();

    private final ClickHouse clickHouse;

    Database(ClickHouse clickHouse) {
        this.clickHouse = clickHouse;
    }

    /** The newest reviews that contain every word. */
    Found search(List<String> words, int limit) throws IOException {
        Map<String, String> parameters = new HashMap<>();
        StringBuilder where = new StringBuilder("1");
        for (String word : words) {
            String name = "word" + parameters.size();
            parameters.put(name, word);
            where.append(" AND positionCaseInsensitiveUTF8(concat(project, ' ', name, ' ', facts), {").append(name).append(":String}) > 0");
        }
        List<Review> reviews = new ArrayList<>();
        for (JsonNode row : rows("SELECT project, year, name, facts FROM reviews WHERE " + where
                + " ORDER BY created DESC LIMIT " + limit + " FORMAT JSONEachRow", parameters)) {
            reviews.add(new Review(row.get("project").asText(), row.get("year").asText(), row.get("name").asText(),
                    JSON.readTree(row.get("facts").asText())));
        }
        long total = rows("SELECT count() AS total FROM reviews WHERE " + where + " FORMAT JSONEachRow", parameters)
                .get(0).get("total").asLong();
        return new Found(reviews, total);
    }

    /** @param column page, diff or facts; @return null when there is no such review */
    byte[] read(String project, String year, String name, String column) throws IOException {
        List<JsonNode> rows = rows("SELECT " + column + " AS content FROM reviews WHERE project = {project:String} "
                + "AND year = {year:String} AND name = {name:String} LIMIT 1 FORMAT JSONEachRow",
                Map.of("project", project, "year", year, "name", name));
        return rows.isEmpty() ? null : rows.get(0).get("content").asText().getBytes(StandardCharsets.UTF_8);
    }

    /** The place where the review with this id is stored already, or null. */
    Review find(String project, String review) throws IOException {
        List<JsonNode> rows = rows("SELECT year, name FROM reviews WHERE project = {project:String} "
                + "AND review = {review:String} LIMIT 1 FORMAT JSONEachRow", Map.of("project", project, "review", review));
        return rows.isEmpty() ? null : new Review(project, rows.get(0).get("year").asText(), rows.get(0).get("name").asText(), null);
    }

    void add(Review review, String page, String diff) throws IOException {
        clickHouse.insert("reviews", JSON.writeValueAsString(Map.of("project", review.project(), "year", review.year(),
                "name", review.name(), "review", review.fact("/review"), "created", review.fact("/created"),
                "facts", review.facts().toString(), "page", page, "diff", diff)));
    }

    /** The recordings of a shared review are not deleted after 30 days. */
    void keepRecordings(List<UUID> runs) throws IOException {
        if (runs.isEmpty()) return;
        for (String table : List.of("calls", "payloads")) {
            clickHouse.execute("ALTER TABLE " + table + " UPDATE retain = true WHERE has({runs:Array(UUID)}, agent_run_id)",
                    Map.of("runs", runs.stream().map(run -> "'" + run + "'").toList().toString()));
        }
    }

    /** How many calls and values of a run are stored so far, as one JSON object. A row that was sent twice counts twice. */
    byte[] counts(UUID run) throws IOException {
        try (InputStream answer = clickHouse.query("SELECT "
                + "(SELECT count() FROM calls WHERE agent_run_id = {run:UUID}) AS calls, "
                + "(SELECT count() FROM payloads WHERE agent_run_id = {run:UUID} AND kind != 'TI') AS values "
                + "FORMAT JSONEachRow", Map.of("run", run.toString()))) {
            return answer.readAllBytes();
        }
    }

    /** One JSON object per line. */
    InputStream calls(UUID run) throws IOException {
        return clickHouse.query("SELECT call_id, parent_call_id, signature, caller_line, seq, code_source, toString(return_type) AS return_type, "
                + "toUnixTimestamp64Milli(ts_in) AS ts_in, toUnixTimestamp64Milli(ts_out) AS ts_out "
                + "FROM calls WHERE agent_run_id = {run:UUID} FORMAT JSONEachRow", Map.of("run", run.toString()));
    }

    /** One JSON object per line, the values of one call after each other. */
    InputStream values(UUID run) throws IOException {
        return clickHouse.query("SELECT call_id, toString(kind) AS kind, payload_json AS value "
                + "FROM payloads WHERE agent_run_id = {run:UUID} AND kind != 'TI' "
                + "ORDER BY agent_run_id, session_id, request_id, seq, kind FORMAT JSONEachRow", Map.of("run", run.toString()));
    }

    private List<JsonNode> rows(String sql, Map<String, String> parameters) throws IOException {
        List<JsonNode> rows = new ArrayList<>();
        try (InputStream answer = clickHouse.query(sql, parameters)) {
            JSON.readerFor(JsonNode.class).<JsonNode>readValues(answer).forEachRemaining(rows::add);
        }
        return rows;
    }
}
