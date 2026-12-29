package com.github.gabert.arachna.trace.review.recording;

import java.io.IOException;
import java.util.Map;

/**
 * Where one run of the scenario is stored before it is compared: on this
 * computer ({@link LocalStore}) or on the company's server.
 */
public interface RecordStore {

    /**
     * Takes the records in the order in which they were sent.
     *
     * @param headers what the agent tells about its JVM, by header name in any case
     */
    void add(Map<String, String> headers, byte[] records) throws IOException, InterruptedException;

    /** All programs have ended, nothing more will be added. */
    void finish() throws IOException, InterruptedException;

    Recording load() throws IOException, InterruptedException;
}
