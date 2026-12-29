package com.github.gabert.arachna.trace.review.compare;

import com.github.gabert.arachna.trace.review.compare.Alignment.Pair;
import com.github.gabert.arachna.trace.review.recording.Call;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Decides which call of the new run belongs to which call of the old run. */
final class CallPairs {

    private CallPairs() {}

    /**
     * Same method and same arguments first; what is left is paired by method alone.
     *
     * @param method names the method of a call, the same for both versions of a renamed one
     */
    static List<Pair<Call>> of(List<Call> before, List<Call> now, Function<Call, String> method) {
        List<Pair<Call>> result = new ArrayList<>();
        List<Call> restBefore = new ArrayList<>();
        List<Call> restNow = new ArrayList<>();
        for (Pair<Call> pair : Alignment.align(before, now, call -> method.apply(call) + " " + call.argumentSummary())) {
            if (pair.before() != null && pair.now() != null) {
                pairRest(restBefore, restNow, method, result);
                result.add(pair);
            } else if (pair.before() != null) {
                restBefore.add(pair.before());
            } else {
                restNow.add(pair.now());
            }
        }
        pairRest(restBefore, restNow, method, result);
        return result;
    }

    private static void pairRest(List<Call> before, List<Call> now, Function<Call, String> method,
                                 List<Pair<Call>> result) {
        result.addAll(Alignment.align(before, now, method));
        before.clear();
        now.clear();
    }
}
