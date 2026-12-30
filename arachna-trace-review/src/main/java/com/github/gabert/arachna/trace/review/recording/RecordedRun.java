package com.github.gabert.arachna.trace.review.recording;

import java.util.Map;

/**
 * One recorded JVM whose calls are on the server, so that it can be loaded again later.
 *
 * @param calls  how many calls the server must have
 * @param values how many values the server must have
 */
public record RecordedRun(Map<String, String> headers, long calls, long values) {}
