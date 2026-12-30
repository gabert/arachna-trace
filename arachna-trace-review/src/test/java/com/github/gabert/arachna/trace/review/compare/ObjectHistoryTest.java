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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Requests of the kind: approve() loads a claim, changes it and gives it to pay(). */
class ObjectHistoryTest {

    private static final String LOAD = "a::C.load() -> a::Claim [private]";
    private static final String PAY = "a::C.pay(a::Claim) -> void [public]";

    @TempDir
    Path folder;

    @Test
    void anObjectThatWasLoadedAndChangedIsADifferenceOfTheMethodThatDidIt() throws Exception {
        List<Row> rows = compare(approval(claim(7, "null"), claim(7, "100.50")), approval(claim(9, "null"), claim(9, "120.00")), "1", "2");

        assertEquals(List.of("Claim CLM-1 › payout: 100.50 → 120.00"), changedInside(rows.get(0)));
        assertTrue(rows.get(0).starts, "the changed method made something else of the same input");
        assertTrue(rows.get(2).inputDiffers());
        assertEquals(List.of(), changedInside(rows.get(2)));
    }

    @Test
    void sameCodeWithADifferentObjectIsNotExplained() throws Exception {
        List<Row> rows = compare(approval(claim(7, "null"), claim(7, "100.50")), approval(claim(9, "null"), claim(9, "120.00")), "1", "1");

        assertTrue(rows.get(0).unexplained);
    }

    @Test
    void theSameChangeInBothRunsIsNoDifference() throws Exception {
        List<Row> rows = compare(approval(claim(7, "null"), claim(7, "100.50")), approval(claim(9, "null"), claim(9, "100.50")), "1", "2");

        assertEquals(List.of("Claim CLM-1 › payout: 100.50 → 100.50"), changedInside(rows.get(0)));
        assertFalse(rows.get(0).resultDiffers());
    }

    @Test
    void aChangeInOneRunIsComparedWithTheUnchangedObject() throws Exception {
        List<Row> rows = compare(approval(claim(7, "50"), claim(7, "50")), approval(claim(9, "50"), claim(9, "60")), "1", "2");

        assertEquals(List.of("Claim CLM-1 › payout: 50 → 60"), changedInside(rows.get(0)));
    }

    /** What a method received or returned is shown there already. */
    @Test
    void objectsThatWereHandedOverAreNotRepeated() throws Exception {
        RecordingText[] runs = new RecordingText[2];
        for (int i = 0; i < 2; i++) {
            runs[i] = new RecordingText().enter("1", null, "a::C.approve() -> a::Claim [public]", "{}").enter("2", "1", LOAD, "{}")
                    .leave("2", "VALUE", claim(7, "null"), null).leave("1", "VALUE", claim(7, "10" + i), null);
        }
        List<Row> rows = compare(runs[0], runs[1], "1", "2");

        assertEquals(List.of(), changedInside(rows.get(0)));
        assertEquals("returns › payout", rows.get(0).left.shown().get(0).path());
    }

    /** The change is seen only after change() has ended; the method around it is the one that is certain. */
    @Test
    void aChangeBelongsToTheInnermostCallThatRanAllTheTime() throws Exception {
        RecordingText[] runs = new RecordingText[2];
        for (int i = 0; i < 2; i++) {
            runs[i] = new RecordingText().enter("1", null, "a::C.approve() -> void [public]", "{}")
                    .enter("2", "1", "a::C.change() -> void [public]", "{}").enter("3", "2", LOAD, "{}")
                    .leave("3", "VALUE", claim(7, "null"), null).leave("2", "VOID", null, null)
                    .enter("4", "1", PAY, "{\"claim\":" + claim(7, "10" + i) + "}").leave("4", "VOID", null, null).leave("1", "VOID", null, null);
        }
        List<Row> rows = compare(runs[0], runs[1], "1", "1");

        assertEquals(List.of("Claim CLM-1 › payout: 100 → 101"), changedInside(rows.get(0)));
        assertEquals(List.of(), changedInside(rows.get(1)));
    }

    @Test
    void loadingAnObjectLaterIsNoChange() throws Exception {
        List<Row> rows = compare(approval(claim(7, "\"<proxy>\""), claim(7, "{\"__meta__\":{\"id\":8,\"class\":\"a.Money\"},\"cents\":1}")),
                approval(claim(9, "\"<proxy>\""), claim(9, "{\"__meta__\":{\"id\":10,\"class\":\"a.Money\"},\"cents\":2}")), "1", "1");

        assertEquals(List.of(), changedInside(rows.get(0)));
    }

    @Test
    void namesTheElementsThatWereAddedToAList() throws Exception {
        String item = "{\"__meta__\":{\"id\":20,\"class\":\"a.Item\"},\"name\":\"Bumper\"}";
        String empty = claim(7, "{\"__meta__\":{\"id\":30,\"class\":\"java.util.ArrayList\"},\"items\":[]}");
        String filled = claim(7, "{\"__meta__\":{\"id\":30,\"class\":\"java.util.ArrayList\"},\"items\":[" + item + "]}");
        List<Row> rows = compare(approval(empty, empty), approval(empty, filled), "1", "2");

        assertEquals(List.of("Claim CLM-1 › payout: (empty) → Item Bumper"), changedInside(rows.get(0)));
    }

    /** The user of a list can be recorded in full first, or be named only as a repetition of itself. */
    @Test
    void whereAnObjectWasRecordedInFullMakesNoDifference() throws Exception {
        String outer = "{\"__meta__\":{\"id\":7,\"class\":\"a.Claim\"},\"number\":\"CLM-1\",\"item\":{\"__meta__\":{\"id\":8,\"class\":\"a.Item\"},"
                + "\"claim\":{\"cycle_ref\":true,\"ref_id\":7}}}";
        String inner = "{\"__meta__\":{\"id\":8,\"class\":\"a.Item\"},\"claim\":{\"__meta__\":{\"id\":7,\"class\":\"a.Claim\"},\"number\":\"CLM-1\","
                + "\"item\":{\"cycle_ref\":true,\"ref_id\":8}}}";
        List<Row> rows = compare(approval(outer, inner), approval(outer, outer), "1", "1");

        assertEquals(List.of(), changedInside(rows.get(0)));
    }

    private static RecordingText approval(String loaded, String paid) {
        return new RecordingText().enter("1", null, "a::C.approve() -> void [public]", "{}")
                .enter("2", "1", LOAD, "{}").leave("2", "VALUE", loaded, null)
                .enter("3", "1", PAY, "{\"claim\":" + paid + "}").leave("3", "VOID", null, null)
                .leave("1", "VOID", null, null);
    }

    private static String claim(int id, String payout) {
        return "{\"__meta__\":{\"id\":" + id + ",\"class\":\"a.Claim\"},\"number\":\"CLM-1\",\"payout\":" + payout + "}";
    }

    private static List<String> changedInside(Row row) {
        return row.changedInside.shown().stream().map(change -> change.path() + ": " + change.before() + " → " + change.now()).toList();
    }

    private List<Row> compare(RecordingText before, RecordingText now, String oldCode, String newCode) throws Exception {
        SourceTree oldSource = source("old", oldCode);
        SourceTree newSource = source("new", newCode);
        List<Row> rows = new ArrayList<>();
        try (Recording a = before.read(folder.resolve("before")); Recording b = now.read(folder.resolve("now"))) {
            rows.addAll(new Comparison(a.roots(), b.roots(), Noise.between(a, a), oldSource, newSource,
                    MethodMatches.between(oldSource, newSource, newSource.changedSince(oldSource))).rows);
        }
        return rows;
    }

    private SourceTree source(String name, String code) throws Exception {
        Path file = folder.resolve(name).resolve("src/main/java/a/C.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "package a; public class C { public void approve() { set(" + code + "); } }");
        return new SourceTree(folder.resolve(name));
    }
}
