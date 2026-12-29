package com.github.gabert.arachna.trace.review.compare;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.gabert.arachna.trace.review.RecordingText;
import com.github.gabert.arachna.trace.review.recording.Recording;
import com.github.gabert.arachna.trace.review.source.MethodMatches;
import com.github.gabert.arachna.trace.review.source.SourceTree;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

class ComparisonTest {

    private static final String RUN = "a::C.run(int) -> int [public]";
    private static final String STEP = "a::C.step(int) -> int [private]";
    private static final String FILL = "a::C.fill(java.util::List) -> void [public]";

    @TempDir
    Path folder;

    @Test
    void findsTheChangedMethodAndNotItsCaller() throws Exception {
        Comparison comparison = compare("return x + 1;", "return x + 2;", steps("6"), steps("7"));

        assertFalse(comparison.rows.get(0).starts);
        assertFalse(comparison.rows.get(0).unexplained);
        assertTrue(comparison.rows.get(0).differsInside);
        assertTrue(comparison.rows.get(1).starts);
    }

    @Test
    void saysSoWhenNothingRecordedExplainsADifference() throws Exception {
        Comparison comparison = compare("return x + 1;", "return x + 1;", steps("6"), steps("7"));

        assertTrue(comparison.rows.get(1).unexplained);
        assertFalse(comparison.rows.get(0).unexplained, "the inner call already carries the warning");
    }

    @Test
    void formattingAndCommentsAreNoCodeChange() throws Exception {
        Comparison comparison = compare("return x + 1;", "/* why */ return x\n   + 1;", steps("6"), steps("6"));

        assertTrue(comparison.rows.stream().noneMatch(row -> row.differsInside));
    }

    @Test
    void seesResultsWrittenIntoAParameter() throws Exception {
        String empty = list("");
        Comparison comparison = compare("return 1;", "return 1;",
                call(FILL, empty, "VOID", null, list(book(1, "A", "10.00"))),
                call(FILL, empty, "VOID", null, list(book(1, "A", "12.00"))));

        Row.Change price = comparison.rows.get(0).left.shown().stream().filter(change -> change.path().endsWith("price")).findFirst().orElseThrow();
        assertEquals("10.00", price.before());
        assertEquals("12.00", price.now());
    }

    @Test
    void aReorderedListIsAnOrderChangeAndNothingElse() throws Exception {
        String original = list(book(1, "A", "10.00") + "," + book(2, "B", "20.00"));
        String reordered = list(book(2, "B", "20.00") + "," + book(1, "A", "10.00"));
        Comparison comparison = compare("return 1;", "return 1;",
                call(FILL, original, "VOID", null, original), call(FILL, original, "VOID", null, reordered));

        List<Row.Change> differences = comparison.rows.get(0).left.shown().stream().filter(Row.Change::differs).toList();
        assertEquals(1, differences.size());
        assertEquals("books › order", differences.get(0).path());
    }

    @Test
    void theCallsOfATestAreTheRequests() throws Exception {
        Path test = folder.resolve("same/src/test/java/a/CTest.java");
        SourceTree production = source("same", "return 1;");
        Files.createDirectories(test.getParent());
        Files.writeString(test, "package a; class CTest { void works() { new C().run(5); } }");
        assertFalse(production.isTestClass("a.C"));
        SourceTree source = new SourceTree(folder.resolve("same"));
        Recording recording = new RecordingText().enter("0", null, "a::CTest.works() -> void []", "{}")
                .enter("1", "0", RUN, "{\"x\":5}").leave("1", "VALUE", "6", null).leave("0", "VOID", null, null)
                .read(folder.resolve("r"));

        Comparison comparison = new Comparison(recording.roots(), recording.roots(), Noise.between(recording, recording),
                source, source, MethodMatches.between(source, source, Set.of()));

        assertEquals(1, comparison.rows.size());
        assertEquals("run", comparison.rows.get(0).now.method);
    }

    @Test
    void aRenamedMethodIsComparedWithItsOldVersion() throws Exception {
        String step = "private int step(int x) { int y = x + 1; return y * 2; }";
        String next = "private int next(int value) { int y = value + 1; return y * 3; }";
        SourceTree oldSource = classSource("old", "public int run(int x) { return step(x); } " + step);
        SourceTree newSource = classSource("new", "public int run(int x) { return next(x); } " + next);
        Recording before = steps("12").read(folder.resolve("before"));
        Recording now = new RecordingText().enter("1", null, RUN, "{\"x\":5}")
                .enter("2", "1", "a::C.next(int) -> int [private]", "{\"value\":5}")
                .leave("2", "VALUE", "18", null).leave("1", "VALUE", "18", null).read(folder.resolve("now"));

        List<Row> rows = compare(before, now, oldSource, newSource).rows;

        assertEquals(2, rows.size());
        assertFalse(rows.get(0).codeChanged, "only the name of the called method changed");
        assertTrue(rows.get(0).onlyNamesChanged);
        assertFalse(rows.get(0).starts);
        assertTrue(rows.get(1).isMatched());
        assertTrue(rows.get(1).probablyMatched);
        assertFalse(rows.get(1).inputDiffers(), "a renamed parameter is no different input");
        assertTrue(rows.get(1).starts);
    }

    @Test
    void reportsAnErrorThatIsCaughtAndIgnored() throws Exception {
        RecordingText before = steps("6");
        RecordingText now = new RecordingText().enter("1", null, RUN, "{\"x\":5}").enter("2", "1", STEP, "{\"x\":5}")
                .leave("2", "EXCEPTION", "{\"message\":\"broken\"}", null).leave("1", "VALUE", "6", null);

        assertEquals("broken", compare("return x + 1;", "return x + 1;", before, now).rows.get(0).caughtError);
    }

    @Test
    void leavesOutTimesOfTheRunButNotOtherDates() throws Exception {
        Recording before = call(RUN, "{\"at\":\"1970-01-01T00:00:01Z\",\"until\":\"2026-01-31\"}", "VALUE", "1", null).read(folder.resolve("a"));
        Recording now = call(RUN, "{\"at\":\"1970-01-01T00:00:02Z\",\"until\":\"2027-01-31\"}", "VALUE", "1", null).read(folder.resolve("b"));
        Noise noise = Noise.byForm(before, now);
        SourceTree source = source("same", "return 1;");
        Comparison comparison = new Comparison(before.roots(), now.roots(), noise, source, source, MethodMatches.between(source, source, Set.of()));

        assertEquals(List.of("until"), comparison.rows.get(0).received.shown().stream().map(Row.Change::path).toList());
        assertEquals(1, noise.values().size());
    }

    private Comparison compare(String oldCode, String newCode, RecordingText before, RecordingText now) throws IOException {
        Recording a = before.read(folder.resolve("before"));
        Recording b = now.read(folder.resolve("now"));
        return compare(a, b, source("old", oldCode), source("new", newCode));
    }

    private static Comparison compare(Recording before, Recording now, SourceTree oldSource, SourceTree newSource) throws IOException {
        return new Comparison(before.roots(), now.roots(), Noise.between(before, before), oldSource, newSource,
                MethodMatches.between(oldSource, newSource, newSource.changedSince(oldSource)));
    }

    private SourceTree source(String name, String stepCode) throws IOException {
        Path file = folder.resolve(name).resolve("src/main/java/a/C.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "package a; public class C { public int run(int x) { return step(x); } private int step(int x) { "
                + stepCode + " } public void fill(java.util.List<Book> books) { } }");
        return new SourceTree(folder.resolve(name));
    }

    private SourceTree classSource(String name, String members) throws IOException {
        Path file = folder.resolve(name).resolve("src/main/java/a/C.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "package a; public class C { " + members + " }");
        return new SourceTree(folder.resolve(name));
    }

    private static RecordingText steps(String result) {
        return new RecordingText().enter("1", null, RUN, "{\"x\":5}").enter("2", "1", STEP, "{\"x\":5}")
                .leave("2", "VALUE", result, null).leave("1", "VALUE", result, null);
    }

    private static RecordingText call(String signature, String received, String kind, String result, String atExit) {
        return new RecordingText().enter("1", null, signature, received).leave("1", kind, result, atExit);
    }

    private static String list(String items) {
        return "{\"books\":{\"__meta__\":{\"id\":1,\"class\":\"java.util.ArrayList\"},\"items\":[" + items + "]}}";
    }

    private static String book(int id, String title, String price) {
        return "{\"__meta__\":{\"id\":" + (id + 10) + ",\"class\":\"a.Book\"},\"title\":\"" + title + "\",\"price\":" + price + "}";
    }
}
