package com.github.gabert.arachna.trace.review.report;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;

/** Where a review starts: only the saved runs. The user selects two of them, and the page of their comparison follows. */
public final class SessionsPage extends PageServer {

    private final String repository;
    private final Runs runs;

    /** @param repository name of the folder with the project's own repository */
    public SessionsPage(String repository, Runs runs) throws IOException {
        super(runs);
        this.repository = repository;
        this.runs = runs;
        start();
    }

    @Override
    String page() throws IOException, InterruptedException {
        return Report.pageOfRuns(repository, runs.list());
    }

    @Override
    boolean change(String action, JsonNode wanted) {
        return false;
    }

    @Override
    void runWasNamed(String id, String name) {
        // The page reads the runs again whenever it is opened.
    }
}
