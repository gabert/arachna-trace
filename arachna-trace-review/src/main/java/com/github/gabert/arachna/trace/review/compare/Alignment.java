package com.github.gabert.arachna.trace.review.compare;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Pairs two lists in order, so that as many equal elements as possible meet. */
public final class Alignment {

    /** One side is null when the element exists only on the other side. */
    public record Pair<T>(T before, T now) {}

    private static final long MAX_TABLE = 16_000_000;

    private Alignment() {}

    public static <T> List<Pair<T>> align(List<T> before, List<T> now, Function<T, String> key) {
        List<String> a = before.stream().map(key).toList();
        List<String> b = now.stream().map(key).toList();
        int start = 0;
        while (start < a.size() && start < b.size() && a.get(start).equals(b.get(start))) start++;
        int endA = a.size();
        int endB = b.size();
        while (endA > start && endB > start && a.get(endA - 1).equals(b.get(endB - 1))) {
            endA--;
            endB--;
        }
        List<Pair<T>> pairs = new ArrayList<>();
        for (int i = 0; i < start; i++) pairs.add(new Pair<>(before.get(i), now.get(i)));
        List<int[]> matches = (long) (endA - start) * (endB - start) <= MAX_TABLE
                ? longestCommon(a.subList(start, endA), b.subList(start, endB))
                : nextEqual(a.subList(start, endA), b.subList(start, endB));
        int i = start;
        int j = start;
        for (int[] match : matches) {
            while (i < start + match[0]) pairs.add(new Pair<>(before.get(i++), null));
            while (j < start + match[1]) pairs.add(new Pair<>(null, now.get(j++)));
            pairs.add(new Pair<>(before.get(i++), now.get(j++)));
        }
        while (i < endA) pairs.add(new Pair<>(before.get(i++), null));
        while (j < endB) pairs.add(new Pair<>(null, now.get(j++)));
        for (int k = 0; endA + k < a.size(); k++) pairs.add(new Pair<>(before.get(endA + k), now.get(endB + k)));
        return pairs;
    }

    private static List<int[]> longestCommon(List<String> a, List<String> b) {
        int[][] length = new int[a.size() + 1][b.size() + 1];
        for (int i = a.size() - 1; i >= 0; i--) {
            for (int j = b.size() - 1; j >= 0; j--) {
                length[i][j] = a.get(i).equals(b.get(j))
                        ? length[i + 1][j + 1] + 1 : Math.max(length[i + 1][j], length[i][j + 1]);
            }
        }
        List<int[]> matches = new ArrayList<>();
        int i = 0;
        int j = 0;
        while (i < a.size() && j < b.size()) {
            if (a.get(i).equals(b.get(j))) matches.add(new int[] {i++, j++});
            else if (length[i + 1][j] >= length[i][j + 1]) i++;
            else j++;
        }
        return matches;
    }

    /** Less exact but linear: takes the next equal element that is still free. */
    private static List<int[]> nextEqual(List<String> a, List<String> b) {
        Map<String, List<Integer>> positions = new HashMap<>();
        for (int j = 0; j < b.size(); j++) positions.computeIfAbsent(b.get(j), k -> new ArrayList<>()).add(j);
        Map<String, Integer> used = new HashMap<>();
        List<int[]> matches = new ArrayList<>();
        int last = -1;
        for (int i = 0; i < a.size(); i++) {
            List<Integer> candidates = positions.getOrDefault(a.get(i), List.of());
            int next = used.getOrDefault(a.get(i), 0);
            while (next < candidates.size() && candidates.get(next) <= last) next++;
            if (next < candidates.size()) {
                last = candidates.get(next);
                matches.add(new int[] {i, last});
                next++;
            }
            used.put(a.get(i), next);
        }
        return matches;
    }
}
