package com.github.gabert.arachna.trace.review.compare;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.gabert.arachna.trace.review.RecordingText;
import com.github.gabert.arachna.trace.review.compare.Alignment.Pair;
import com.github.gabert.arachna.trace.review.recording.Recording;
import com.github.gabert.arachna.trace.review.source.MethodMatches;
import com.github.gabert.arachna.trace.review.source.SourceTree;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** A request is written as "entry: step step"; a step may have an argument, as in "load(7)". */
class RequestPairsTest {

    @TempDir
    Path folder;

    @Test
    void theNewRunCanStartLater() throws Exception {
        assertEquals(List.of("1-", "2-", "3-1", "4-2"), pairs(
                List.of("open: menu", "open: search", "open: policy", "renew: rate"),
                List.of("open: policy", "renew: rate")));
    }

    @Test
    void theOldRunCanStartLater() throws Exception {
        assertEquals(List.of("-1", "-2", "1-3"), pairs(
                List.of("open: policy"), List.of("open: menu", "open: search", "open: policy")));
    }

    @Test
    void whatRanInsideCountsMoreThanTheArgumentsAtTheStart() throws Exception {
        assertEquals(List.of("1-", "2-1"), pairs(
                List.of("open(1): menu", "open(2): policy rate discount"), List.of("open(1): policy rate discount")));
    }

    @Test
    void valuesInsideTellRequestsWithTheSameMethodsApart() throws Exception {
        assertEquals(List.of("1-", "2-1", "3-2"), pairs(
                List.of("open: load(1)", "open: load(2)", "open: load(3)"), List.of("open: load(2)", "open: load(3)")));
    }

    /** The same screens for three policies, all through one entry; the new run begins with the second policy. */
    @Test
    void whatEveryRequestCallsDoesNotMakeThemAlike() throws Exception {
        String always = "next: advance show screen policy ";
        assertEquals(List.of("1-", "2-", "3-", "4-", "5-1", "6-2", "7-3", "-4", "8-5"), pairs(
                List.of(always + "menu", always + "search", always + "open(200) load(200) describe",
                        always + "load(200) renew validate risk(2) tax(200)", always + "search", always + "open(100) load(100) describe",
                        always + "load(100) renew validate risk(5) tax(100)", always + "load(300) renew validate risk(9) tax(300)"),
                List.of(always + "search", always + "open(100) load(100) describe", always + "load(100) renew validate risk(5) tax(105)",
                        always + "menu", always + "load(300) renew validate risk(9) tax(300)")));
    }

    @Test
    void repeatedStepsStayWithTheirNeighbours() throws Exception {
        assertEquals(List.of("1-", "2-1", "3-2"), pairs(List.of("open: a", "open: a", "renew: b"), List.of("open: a", "renew: b")));
        assertEquals(List.of("1-1", "2-2", "3-"), pairs(List.of("renew: b", "open: a", "open: a"), List.of("renew: b", "open: a")));
    }

    @Test
    void changedCodeInsideDoesNotSeparateARequest() throws Exception {
        assertEquals(List.of("1-1", "2-2"), pairs(
                List.of("open: menu", "renew: old"), List.of("open: menu", "renew: other another")));
    }

    @Test
    void differentEntriesArePairedOnlyByTheUser() throws Exception {
        List<String> before = List.of("open: menu", "save: rate(1)");
        List<String> now = List.of("open: menu", "store: rate(1)");

        assertEquals(List.of("1-1", "2-", "-2"), pairs(before, now));
        Comparison chosen = compare(before, now, new Pair<>(1, 1));
        assertEquals(List.of("2-2", "1-1"), pairs(chosen));
        assertTrue(chosen.rows.get(0).differentStart);
        assertFalse(chosen.rows.get(0).isMatched(), "it was not renamed");
        assertTrue(chosen.rows.get(1).onBothSides(), "what both call is compared");
    }

    @Test
    void theChoiceOfTheUserWinsAndTheRestIsPairedAgain() throws Exception {
        List<String> requests = List.of("open: load(1)", "open: load(2)", "open: load(3)");

        assertEquals(List.of("3-1", "1-", "2-2", "-3"), pairs(compare(requests, requests, new Pair<>(2, 0))));
    }

    @Test
    void aRequestInsideALongerOneIsComparedFromItsStart() throws Exception {
        Comparison comparison = compare(List.of("screen: menu renew"), List.of("renew: rate"), new Pair<>(0, 0));

        assertEquals("renew", comparison.rows.get(0).before.method);
        assertEquals("renew", comparison.rows.get(0).now.method);
        assertFalse(comparison.rows.get(0).differentStart);
        assertEquals("screen", comparison.requestsBefore.get(0).method);
    }

    @Test
    void manyRequestsArePairedWithEitherMethod() throws Exception {
        for (int count : new int[] {490, 1100}) {
            String steps = IntStream.range(0, 3).mapToObj(i -> " step" + i + "(" + i + ")").collect(Collectors.joining());
            List<String> many = IntStream.range(0, count).mapToObj(i -> "open: load(" + i + ")" + steps).toList();
            assertTrue(compare(many, many).requests.stream().allMatch(request -> request.before() == request.now()));
        }
    }

    private List<String> pairs(List<String> before, List<String> now) throws Exception {
        return pairs(compare(before, now));
    }

    private static List<String> pairs(Comparison comparison) {
        return comparison.requests.stream().map(request -> (request.before() < 0 ? "" : request.before() + 1) + "-"
                + (request.now() < 0 ? "" : request.now() + 1)).toList();
    }

    @SafeVarargs
    private Comparison compare(List<String> before, List<String> now, Pair<Integer>... chosen) throws Exception {
        SourceTree source = new SourceTree(Files.createDirectories(folder.resolve("source")));
        Recording a = record("before", before);
        Recording b = record("now", now);
        return new Comparison(a.roots(), b.roots(), Noise.byForm(a, b), source, source,
                MethodMatches.between(source, source, Set.of()), List.of(chosen));
    }

    private Recording record(String name, List<String> requests) throws Exception {
        RecordingText text = new RecordingText();
        int id = 0;
        for (String request : requests) {
            String[] parts = request.split(": ");
            String root = String.valueOf(++id);
            enter(text, root, null, parts[0]);
            for (String step : parts[1].split(" ")) {
                String child = String.valueOf(++id);
                enter(text, child, root, step);
                text.leave(child, "VOID", null, null);
            }
            text.leave(root, "VOID", null, null);
        }
        return text.read(folder.resolve(name));
    }

    private static void enter(RecordingText text, String id, String parent, String call) {
        String argument = call.contains("(") ? call.substring(call.indexOf('(') + 1, call.length() - 1) : "0";
        text.enter(id, parent, "a::C." + call.replaceFirst("\\(.*", "") + "(int) -> void [public]", "{\"x\":" + argument + "}");
    }
}
