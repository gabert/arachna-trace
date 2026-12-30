package com.github.gabert.arachna.trace.review.compare;

import com.github.gabert.arachna.trace.review.compare.Alignment.Pair;
import com.github.gabert.arachna.trace.review.recording.Call;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Decides which request of the new run belongs to which request of the old run.
 * The runs can have different numbers of requests, and the method where a
 * request enters the program says little about it. So requests are compared by
 * everything that ran inside. Pairs chosen by the user always win.
 */
final class RequestPairs {

    /** Beyond this many possible pairs, only the entry method and its arguments are looked at. */
    private static final int MAX_POSSIBLE_PAIRS = 250_000;
    /** Enough to recognise a request; very long ones are not read to the end. */
    private static final int MAX_CALLS = 5_000;
    /** Small: what is left over is still paired, but never at the cost of a good pair. */
    private static final float SAME_ENTRY = 0.01f;
    /** Smaller still: decides only between requests that are equally alike. */
    private static final float NEIGHBOURS = 0.001f;

    private final List<Call> before;
    private final List<Call> now;
    private final Function<Call, String> method;

    /** @param method names the method of a call, the same for both versions of a renamed one */
    RequestPairs(List<Call> before, List<Call> now, Function<Call, String> method) {
        this.before = before;
        this.now = now;
        this.method = method;
    }

    /** @param chosen positions in the two lists, for the pairs the user selected */
    List<Pair<Call>> align(List<Pair<Integer>> chosen) {
        Set<Integer> takenBefore = new HashSet<>();
        Set<Integer> takenNow = new HashSet<>();
        List<Pair<Call>> pairs = new ArrayList<>();
        for (Pair<Integer> pair : chosen) {
            takenBefore.add(pair.before());
            takenNow.add(pair.now());
            pairs.add(new Pair<>(before.get(pair.before()), now.get(pair.now())));
        }
        pairs.addAll(alignByContent(without(before, takenBefore), without(now, takenNow)));
        return pairs;
    }

    private static List<Call> without(List<Call> requests, Set<Integer> taken) {
        List<Call> rest = new ArrayList<>();
        for (int i = 0; i < requests.size(); i++) if (!taken.contains(i)) rest.add(requests.get(i));
        return rest;
    }

    /** Keeps the order of both runs and makes the sum of all likenesses as large as possible. */
    private List<Pair<Call>> alignByContent(List<Call> a, List<Call> b) {
        if ((long) a.size() * b.size() > MAX_POSSIBLE_PAIRS) return CallPairs.of(a, b, method);
        List<Content> contentA = a.stream().map(this::contentOf).toList();
        List<Content> contentB = b.stream().map(this::contentOf).toList();
        List<Content> all = Stream.concat(contentA.stream(), contentB.stream()).toList();
        weighByRarity(all.stream().map(Content::methods).toList());
        weighByRarity(all.stream().map(Content::calls).toList());
        // best: from here on, whatever is done; together: from here on, when these two are a pair
        float[][] best = new float[a.size() + 1][b.size() + 1];
        float[][] together = new float[a.size() + 1][b.size() + 1];
        for (int i = a.size() - 1; i >= 0; i--) {
            for (int j = b.size() - 1; j >= 0; j--) {
                float alike = contentA.get(i).likeness(contentB.get(j));
                together[i][j] = alike == 0 ? 0 : alike + Math.max(best[i + 1][j + 1], followed(together, i + 1, j + 1));
                best[i][j] = Math.max(Math.max(best[i + 1][j], best[i][j + 1]), together[i][j]);
            }
        }
        List<Pair<Call>> pairs = new ArrayList<>();
        int i = 0;
        int j = 0;
        boolean follows = false;
        while (i < a.size() || j < b.size()) {
            boolean inside = i < a.size() && j < b.size();
            if (inside && (follows || together[i][j] > 0 && together[i][j] == best[i][j])) {
                pairs.add(new Pair<>(a.get(i++), b.get(j++)));
                follows = followed(together, i, j) > best[i][j];
            } else if (j == b.size() || i < a.size() && best[i][j] == best[i + 1][j]) {
                pairs.add(new Pair<>(a.get(i++), null));
            } else {
                pairs.add(new Pair<>(null, b.get(j++)));
            }
        }
        return pairs;
    }

    /** A pair that directly follows another one is a little better: steps that were done together stay together. */
    private static float followed(float[][] together, int i, int j) {
        return together[i][j] == 0 ? 0 : together[i][j] + NEIGHBOURS;
    }

    private Content contentOf(Call request) {
        Map<Integer, Float> methods = new HashMap<>();
        Map<Integer, Float> calls = new HashMap<>();
        int count = 0;
        Deque<Call> open = new ArrayDeque<>(List.of(request));
        while (!open.isEmpty() && count++ < MAX_CALLS) {
            Call call = open.poll();
            int name = method.apply(call).hashCode();
            methods.merge(name, 1f, Float::sum);
            calls.merge(31 * name + call.argumentSummary().hashCode(), 1f, Float::sum);
            open.addAll(call.children);
        }
        return new Content(method.apply(request), methods, calls);
    }

    /** What runs in every request says nothing about one of them: the rarer, the more it counts. */
    private static void weighByRarity(List<Map<Integer, Float>> requests) {
        Map<Integer, Integer> spread = new HashMap<>();
        for (Map<Integer, Float> request : requests) request.keySet().forEach(what -> spread.merge(what, 1, Integer::sum));
        for (Map<Integer, Float> request : requests) request.replaceAll((what, count) -> count / spread.get(what));
    }

    /**
     * What ran inside a request.
     *
     * @param methods how much each method counts
     * @param calls   how much each method together with its arguments counts
     */
    private record Content(String entry, Map<Integer, Float> methods, Map<Integer, Float> calls) {

        /** 0 for requests that are never paired without the user, about 1 when the same calls ran with the same arguments. */
        float likeness(Content other) {
            if (!entry.equals(other.entry)) return 0;
            float share = (share(methods, other.methods) + share(calls, other.calls)) / 2;
            return SAME_ENTRY + share * share; // one very good pair is worth more than two mediocre ones
        }

        private static float share(Map<Integer, Float> a, Map<Integer, Float> b) {
            if (a.size() > b.size()) return share(b, a);
            float common = 0;
            for (Map.Entry<Integer, Float> entry : a.entrySet()) {
                common += Math.min(entry.getValue(), b.getOrDefault(entry.getKey(), 0f));
            }
            return 2 * common / (sum(a) + sum(b));
        }

        private static float sum(Map<Integer, Float> amounts) {
            float sum = 0;
            for (float amount : amounts.values()) sum += amount;
            return sum;
        }
    }

    /**
     * Where the comparison of two requests can begin. If they entered the program
     * at different places, and one contains the entry of the other, it begins there.
     */
    Pair<Call> commonStart(Pair<Call> pair) {
        if (pair.before() == null || pair.now() == null) return pair;
        String entryBefore = method.apply(pair.before());
        String entryNow = method.apply(pair.now());
        if (entryBefore.equals(entryNow)) return pair;
        Call insideNow = firstInside(pair.now(), entryBefore);
        if (insideNow != null) return new Pair<>(pair.before(), insideNow);
        Call insideBefore = firstInside(pair.before(), entryNow);
        return insideBefore != null ? new Pair<>(insideBefore, pair.now()) : pair;
    }

    /** The outermost call of a method, the earliest one if there are several. */
    private Call firstInside(Call request, String name) {
        Deque<Call> open = new ArrayDeque<>(request.children);
        while (!open.isEmpty()) {
            Call call = open.poll();
            if (method.apply(call).equals(name)) return call;
            open.addAll(call.children);
        }
        return null;
    }
}
