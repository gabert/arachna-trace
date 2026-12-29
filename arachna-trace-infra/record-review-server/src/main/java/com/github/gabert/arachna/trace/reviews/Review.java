package com.github.gabert.arachna.trace.reviews;

import com.fasterxml.jackson.databind.JsonNode;

import java.net.URI;
import java.net.URISyntaxException;

/**
 * One shared review.
 *
 * @param facts the content of {@code review.json}
 */
record Review(String project, String year, String name, JsonNode facts) {

    static final String PATH = "/reviews";

    /** Where the server shows it. */
    String address() {
        try {
            return new URI(null, null, String.join("/", PATH, project, year, name, ""), null).toASCIIString();
        } catch (URISyntaxException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** A fact by its path, for example {@code /code/branch}; null when it is not known. */
    String fact(String path) {
        JsonNode value = facts.at(path);
        return value.isValueNode() && !value.isNull() ? value.asText() : null;
    }
}
