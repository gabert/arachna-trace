package com.github.gabert.arachna.trace.review.recording;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import java.io.IOException;

/**
 * The values of one call.
 *
 * @param received       the parameters when the method was called
 * @param receivedAtExit the parameters in the state in which the method left them
 * @param result         returned value or exception, null when there is none
 */
public record Recorded(JsonNode received, JsonNode receivedAtExit, JsonNode result) {

    // Exact decimals: 35.00 must not become 35.0 or lose digits.
    private static final ObjectMapper JSON = JsonMapper.builder(JsonFactory.builder().streamReadConstraints(
                    StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build()).build())
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .nodeFactory(JsonNodeFactory.withExactBigDecimals(true)).build();

    /** Reads the lines AR, AX and RE of a call; other lines are ignored. */
    static Recorded read(byte[] lines) throws IOException {
        JsonNode received = JSON.createObjectNode();
        JsonNode receivedAtExit = null;
        JsonNode result = null;
        for (int start = 0; start < lines.length; ) {
            int end = start;
            while (end < lines.length && lines[end] != '\n') end++;
            if (end - start > 3 && lines[start + 2] == ';') {
                String tag = "" + (char) lines[start] + (char) lines[start + 1];
                if (tag.equals("AR")) received = JSON.readTree(lines, start + 3, end - start - 3);
                else if (tag.equals("AX")) receivedAtExit = JSON.readTree(lines, start + 3, end - start - 3);
                else if (tag.equals("RE")) result = JSON.readTree(lines, start + 3, end - start - 3);
            }
            start = end + 1;
        }
        return new Recorded(received, receivedAtExit == null ? received : receivedAtExit, result);
    }
}
