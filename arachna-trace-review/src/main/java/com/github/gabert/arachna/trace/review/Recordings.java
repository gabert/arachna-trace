package com.github.gabert.arachna.trace.review;

import com.github.gabert.arachna.trace.review.recording.LocalStore;
import com.github.gabert.arachna.trace.review.recording.RecordStore;
import com.github.gabert.arachna.trace.review.recording.RecordedRun;
import com.github.gabert.arachna.trace.review.report.SavedRun;
import com.github.gabert.arachna.trace.review.run.ReviewException;
import com.github.gabert.arachna.trace.review.server.ReviewClient;
import com.github.gabert.arachna.trace.review.server.ServerStore;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;

/** Knows where recordings are stored: on this computer or, with a server in the options, there. */
final class Recordings {

    /** Null when everything stays on this computer. */
    private final ReviewClient server;
    private final URI address;

    private Recordings(ReviewClient server, URI address) {
        this.server = server;
        this.address = address;
    }

    /** The server is checked before anything takes time. */
    static Recordings connect(ReviewOptions options) throws IOException, InterruptedException {
        if (options.get("server") == null) return new Recordings(null, null);
        ReviewClient server = new ReviewClient(options.get("server"), System.getenv(ReviewClient.PASSWORD));
        return new Recordings(server, server.connect());
    }

    boolean onServer() {
        return server != null;
    }

    /**
     * @param folder    for recordings on this computer
     * @param temporary for values that are loaded from the server
     */
    RecordStore create(Path folder, Path temporary) {
        return server == null ? new LocalStore(folder) : new ServerStore(server, address, System.getenv(ReviewClient.PASSWORD), temporary);
    }

    RecordStore open(SavedRun run, Path folder, Path temporary) {
        if ((run.onServer() == null) == onServer()) {
            throw new ReviewException("The recording of " + run.created() + " is " + (onServer()
                    ? "on this computer. Leave out the server, or record it again." : "on the server. Name the same one with --server."));
        }
        RecordStore store = create(folder, temporary);
        return store instanceof ServerStore onServer ? onServer.with(run.onServer()) : store;
    }

    /** What is needed to find a recording on the server again; null for one on this computer. */
    static List<RecordedRun> onServer(RecordStore store) {
        return store instanceof ServerStore server ? server.stored() : null;
    }
}
