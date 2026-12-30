package com.github.gabert.arachna.trace.review.compare;

import com.github.gabert.arachna.trace.review.compare.Row.Change;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The compared values of one call.
 *
 * @param shown     all values, or the most important ones after {@link #shortened}
 * @param total     number of all values
 * @param different number of all values that differ
 */
public record Changes(List<Change> shown, int total, int different) {

    static final Changes NONE = new Changes(List.of(), 0, 0);

    private static final int MAX_TEXT = 240;

    static Changes of(List<Change> all) {
        return new Changes(all, all.size(), (int) all.stream().filter(Change::differs).count());
    }

    /**
     * Different values first, then those closest to the top of the object, and long texts cut.
     * The most important value of each object comes before all others, so that no object is missing.
     */
    Changes shortened(int limit) {
        List<Change> sorted = new ArrayList<>(shown);
        sorted.sort(Comparator.comparing((Change change) -> !change.differs())
                .thenComparing(change -> change.path().split(" › ").length));
        Set<String> objects = new HashSet<>();
        Set<Change> mostImportant = new HashSet<>();
        for (Change change : sorted) {
            if (objects.add(Facts.rootOf(change.path()))) mostImportant.add(change);
        }
        sorted.sort(Comparator.comparing(change -> !mostImportant.contains(change)));
        List<Change> kept = new ArrayList<>(Math.min(limit, sorted.size()));
        for (Change change : sorted.subList(0, Math.min(limit, sorted.size()))) {
            int start = change.differs() ? firstDifference(change.before(), change.now()) : 0;
            kept.add(new Change(change.path(), cut(change.before(), start), cut(change.now(), start)));
        }
        return new Changes(kept, total, different);
    }

    public static String cut(String text) {
        return cut(text, 0);
    }

    private static int firstDifference(String a, String b) {
        if (a == null || b == null) return 0;
        int same = 0;
        while (same < a.length() && same < b.length() && a.charAt(same) == b.charAt(same)) same++;
        return same;
    }

    /** Shortens long texts around the place where they differ. */
    private static String cut(String text, int difference) {
        if (text == null || text.length() <= MAX_TEXT) return text;
        int start = Math.min(Math.max(0, difference - 40), text.length() - 1);
        int end = Math.min(text.length(), start + MAX_TEXT);
        return (start > 0 ? "…" : "") + text.substring(start, end) + (end < text.length() ? "…" : "");
    }
}
