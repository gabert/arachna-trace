package com.github.gabert.arachna.trace.review.recording;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

/** One recorded method call. What identifies it is in memory, its values are read from the disk. */
public final class Call {

    public enum Outcome { VOID, VALUE, EXCEPTION, UNFINISHED }

    /** @param key identifies the method, overloads included; matches the source side's key */
    record Method(String className, String name, List<String> parameterTypes, boolean isPublic, String key) {}

    private static final int MAX_RESULT_TEXT = 1000;

    /** Class name as the JVM knows it, e.g. {@code com.acme.Outer$Inner}. */
    public final String className;
    public final String method;
    public final boolean isPublic;
    /** Line in the calling method, 0 when unknown. */
    public final int callerLine;
    /** Position in the recording of its JVM; identifies the call within a request. */
    public final long sequence;
    /** When it started, in milliseconds since 1970; 0 when unknown. */
    public final long startedAt;
    /** Where the JVM loaded the class from, empty when unknown. */
    public final String codeSource;
    public final List<Call> children = new ArrayList<>();

    private final String key;
    private final Outcome outcome;
    private ValueFile file;
    private long position;
    private int length;
    private String summary = "";
    private String result = "null";
    private long resultId;
    private String error;

    Call(Method method, long startedAt, long sequence, int callerLine, Outcome outcome, String codeSource) {
        this.startedAt = startedAt;
        this.sequence = sequence;
        this.className = method.className();
        this.method = method.name();
        this.isPublic = method.isPublic();
        this.key = method.key();
        this.callerLine = callerLine;
        this.outcome = outcome;
        this.codeSource = codeSource;
    }

    /** Remembers where the values are, and the few short texts that are needed again and again. */
    void setValues(ValueFile file, long position, int length, Recorded values) {
        this.file = file;
        this.position = position;
        this.length = length;
        this.summary = Values.summarize(values.received());
        if (failed()) error = errorMessage(values.result());
        else if (outcome == Outcome.VALUE) {
            result = shortText(values.result());
            resultId = Values.objectId(values.result());
        }
    }

    /** Identifies the method, overloads included. Matches the source side's key. */
    public String methodKey() {
        return key;
    }

    /** Reads the recorded values. They are not kept, because all of them together can be too large. */
    public Recorded values() {
        try {
            return Recorded.read(file == null ? new byte[0] : file.read(position, length));
        } catch (IOException problem) {
            throw new UncheckedIOException(problem);
        }
    }

    public Outcome outcome() {
        return outcome;
    }

    public boolean failed() {
        return outcome == Outcome.EXCEPTION;
    }

    public String errorMessage() {
        return error == null ? errorMessage(null) : error;
    }

    /** The returned value for display, shortened if it is very long. An object is named by its class. */
    public String resultText() {
        return result;
    }

    /** Identity of the returned object within its run, 0 for a simple value. */
    public long resultId() {
        return resultId;
    }

    /** Short text that tells two calls of one method apart, e.g. a title or an ID. */
    public String argumentSummary() {
        return summary;
    }

    private static String errorMessage(JsonNode error) {
        JsonNode message = error == null ? null : error.get("message");
        return message == null || message.isNull() ? "without a message" : message.asText();
    }

    private static String shortText(JsonNode value) {
        if (value != null && !value.isValueNode()) {
            String className = Values.simpleClassName(value);
            return className.isEmpty() ? "object" : className;
        }
        String text = Values.text(value);
        return text.length() > MAX_RESULT_TEXT ? text.substring(0, MAX_RESULT_TEXT) : text;
    }
}
