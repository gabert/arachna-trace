package com.github.gabert.arachna.trace.review.recording;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

/** One recorded method call with everything the agent saw of it. */
public final class Call {

    public enum Outcome { VOID, VALUE, EXCEPTION, UNFINISHED }

    /** Class name as the JVM knows it, e.g. {@code com.acme.Outer$Inner}. */
    public final String className;
    public final String method;
    /** Simple names of the erased parameter types. */
    public final List<String> parameterTypes;
    public final boolean isPublic;
    /** Line in the calling method, 0 when unknown. */
    public final int callerLine;
    public final JsonNode received;
    public final List<Call> children = new ArrayList<>();

    JsonNode receivedAtExit;
    JsonNode result;
    Outcome outcome = Outcome.UNFINISHED;

    private String summary;

    Call(String className, String method, List<String> parameterTypes, boolean isPublic,
         int callerLine, JsonNode received) {
        this.className = className;
        this.method = method;
        this.parameterTypes = parameterTypes;
        this.isPublic = isPublic;
        this.callerLine = callerLine;
        this.received = received;
    }

    /** Identifies the method, overloads included. Matches the source side's key. */
    public String methodKey() {
        return className + "." + method + "(" + String.join(",", parameterTypes) + ")";
    }

    /** The parameters in the state in which the method left them. */
    public JsonNode receivedAtExit() {
        return receivedAtExit == null ? received : receivedAtExit;
    }

    public JsonNode result() {
        return result;
    }

    public Outcome outcome() {
        return outcome;
    }

    public boolean failed() {
        return outcome == Outcome.EXCEPTION;
    }

    public String errorMessage() {
        JsonNode message = result == null ? null : result.get("message");
        return message == null || message.isNull() ? "without a message" : message.asText();
    }

    /** Short text that tells two calls of one method apart, e.g. a title or an ID. */
    public String argumentSummary() {
        if (summary == null) summary = Values.summarize(received);
        return summary;
    }
}
