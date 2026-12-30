package com.github.gabert.arachna.trace.review.report;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.gabert.arachna.trace.review.compare.Alignment.Pair;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** What the user decided on the page: which requests belong together, and what they are called. */
public final class Choices {

    /** Positions of the requests in the two runs. */
    private final List<Pair<Integer>> pairs = new ArrayList<>();
    /** By position of the request, for each run on its own: names stay when the pairs change. */
    private final Map<Integer, String> namesBefore = new TreeMap<>();
    private final Map<Integer, String> namesNow = new TreeMap<>();

    public List<Pair<Integer>> pairs() {
        return List.copyOf(pairs);
    }

    /** A request belongs to one pair only, so earlier pairs with one of the two are given up. */
    void pair(int before, int now) {
        pairs.removeIf(pair -> pair.before() == before || pair.now() == now);
        pairs.add(new Pair<>(before, now));
    }

    void setPairs(List<Pair<Integer>> earlier) {
        pairs.clear();
        pairs.addAll(earlier);
    }

    /** @param name empty to remove it */
    void name(boolean ofOldRun, int request, String name) {
        Map<Integer, String> names = ofOldRun ? namesBefore : namesNow;
        if (name.isEmpty()) names.remove(request); else names.put(request, name);
    }

    void addTo(ObjectNode data) {
        ObjectNode names = data.putObject("names");
        add(names.putObject("b"), namesBefore);
        add(names.putObject("a"), namesNow);
    }

    private static void add(ObjectNode target, Map<Integer, String> names) {
        names.forEach((request, name) -> target.put(String.valueOf(request + 1), name));
    }
}
