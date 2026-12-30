package com.github.gabert.arachna.trace.review.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.gabert.arachna.trace.review.compare.Alignment.Pair;
import com.github.gabert.arachna.trace.review.compare.Comparison;
import com.github.gabert.arachna.trace.review.recording.Call;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * The page of a comparison while the review tool still runs. The user names
 * runs and requests and selects two other runs to compare; names are saved in
 * the page's file, so what is shared later looks the same.
 */
public final class LivePage extends PageServer {

    /** Compares the recordings again with the pairs the user selected. */
    public interface Comparer {
        Comparison compare(List<Pair<Integer>> chosen) throws IOException;
    }

    private final Report report;
    private final Path folder;
    private final Comparer comparer;
    private final Runs runs;

    /** @param runs null when only the two runs of this page are known */
    public LivePage(Report report, Path folder, Comparer comparer, Runs runs, CodeReview code) throws IOException {
        super(runs, code);
        this.report = report;
        this.folder = folder;
        this.comparer = comparer;
        this.runs = runs;
        start();
    }

    @Override
    String page() throws IOException, InterruptedException {
        return report.page(true, runs == null ? List.of() : runs.list());
    }

    @Override
    boolean change(String action, JsonNode wanted) throws IOException {
        switch (action) {
            case "pair" -> pair(wanted);
            case "name" -> name(wanted);
            default -> {
                return false;
            }
        }
        return true;
    }

    @Override
    void runWasNamed(String id, String name) throws IOException {
        if (report.nameRun(id, name)) report.write(folder);
    }

    /** {"before": 3, "now": 5} compares these two; the other requests are paired again without them. */
    private void pair(JsonNode wanted) throws IOException {
        List<Pair<Integer>> earlier = report.choices.pairs();
        report.choices.pair(position(wanted, "before", report.comparison.requestsBefore), position(wanted, "now", report.comparison.requestsNow));
        try {
            report.comparison = comparer.compare(report.choices.pairs());
        } catch (IOException | RuntimeException failed) {
            report.choices.setPairs(earlier);
            throw failed;
        }
        report.write(folder);
    }

    /** {"before": 3, "text": "Renewal"} names a request of the old run, "now" one of the new run; an empty text removes the name. */
    private void name(JsonNode wanted) throws IOException {
        String text = nameIn(wanted);
        boolean ofOldRun = wanted.has("before");
        int request = ofOldRun ? position(wanted, "before", report.comparison.requestsBefore) : position(wanted, "now", report.comparison.requestsNow);
        report.choices.name(ofOldRun, request, text);
        report.write(folder);
        String run = report.run(ofOldRun).id();
        if (runs != null && run != null) {
            Call call = (ofOldRun ? report.comparison.requestsBefore : report.comparison.requestsNow).get(request);
            runs.nameRequest(run, call.startedAt, call.sequence, text);
        }
    }

    private static int position(JsonNode wanted, String run, List<?> requests) {
        int number = wanted.path(run).asInt();
        if (number < 1 || number > requests.size()) throw new IllegalArgumentException("There is no such request.");
        return number - 1;
    }
}
