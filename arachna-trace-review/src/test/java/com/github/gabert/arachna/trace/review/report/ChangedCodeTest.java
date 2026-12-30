package com.github.gabert.arachna.trace.review.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.gabert.arachna.trace.review.RecordingText;
import com.github.gabert.arachna.trace.review.compare.Comparison;
import com.github.gabert.arachna.trace.review.compare.Noise;
import com.github.gabert.arachna.trace.review.recording.Recording;
import com.github.gabert.arachna.trace.review.run.CodeVersion;
import com.github.gabert.arachna.trace.review.run.Scenario;
import com.github.gabert.arachna.trace.review.source.CodeDiff;
import com.github.gabert.arachna.trace.review.source.MethodMatches;
import com.github.gabert.arachna.trace.review.source.Modules;
import com.github.gabert.arachna.trace.review.source.SourceTree;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** The page lists every changed method, also those that did not run. */
class ChangedCodeTest {

    private static final String TAX = "int tax(int x) { int rate = 8; return x * rate / 100; }";

    @TempDir
    Path folder;

    @Test
    void listsAllChangesWithTheirRecordedCalls() throws Exception {
        write("old/policy", "Policy", "int limit = 1; Policy() { limit = 2; } int run(int x) { return x; } int stop(int x) { return x; }"
                + " int same(int x) { return x; } int getLimit() { return limit; } " + TAX);
        write("new/policy", "Policy", "int limit = 3; Policy() { limit = 4; } int run(int x) { return x + 1; } int stop(int x) { return x + 1; }"
                + " int same(int x) { return x; } int getLimit() { return limit + 1; }");
        write("new/rating", "Calculator", TAX);
        Recording before = new RecordingText().enter("1", null, "a::Policy.run(int) -> int []", "{\"x\":5}")
                .enter("2", "1", "a::Policy.tax(int) -> int []", "{\"x\":5}").leave("2", "VALUE", "0", null).leave("1", "VALUE", "5", null)
                .read(folder.resolve("before"));
        Recording now = new RecordingText().enter("1", null, "a::Policy.run(int) -> int []", "{\"x\":5}")
                .enter("2", "1", "a::Calculator.tax(int) -> int []", "{\"x\":5}").leave("2", "VALUE", "0", null)
                .enter("3", "1", "a::Calculator.tax(int) -> int []", "{\"x\":6}").leave("3", "VALUE", "0", null).leave("1", "VALUE", "6", null)
                .read(folder.resolve("now"));

        Map<String, JsonNode> changes = changes(before, now);

        assertEquals(Set.of("Policy.<fields>", "Policy.<init>", "Policy.run", "Policy.stop", "Policy.getLimit", "Calculator.tax"), changes.keySet());
        assertEquals("[1,1]", changes.get("Policy.run").get("ran").toString());
        assertEquals("[0,0]", changes.get("Policy.stop").get("ran").toString());
        for (String neverRecorded : List.of("Policy.<fields>", "Policy.<init>", "Policy.getLimit")) {
            assertFalse(changes.get(neverRecorded).has("ran"), neverRecorded);
        }
        JsonNode moved = changes.get("Calculator.tax");
        assertEquals("[1,2]", moved.get("ran").toString());
        assertEquals("rating", moved.get("mod").asText());
        assertEquals("{\"name\":\"tax\",\"cls\":\"Policy\",\"mod\":\"policy\",\"maybe\":false}", moved.get("was").toString());
        assertFalse(moved.has("cc") || moved.has("added"), "moved, but the code is the same");
    }

    /** Two requests are compared from the call they have in common. The calls around it are not in the rows. */
    @Test
    void countsCallsAroundTheCommonStart() throws Exception {
        write("old/m", "C", "int outer(int x) { return run(x); } int run(int x) { return x; }");
        write("new/m", "C", "int run(int x) { return x; }");
        Recording before = new RecordingText().enter("1", null, "a::C.outer(int) -> int []", "{\"x\":5}")
                .enter("2", "1", "a::C.run(int) -> int []", "{\"x\":5}").leave("2", "VALUE", "5", null).leave("1", "VALUE", "5", null)
                .read(folder.resolve("before"));
        Recording now = new RecordingText().enter("1", null, "a::C.run(int) -> int []", "{\"x\":5}").leave("1", "VALUE", "5", null)
                .read(folder.resolve("now"));

        JsonNode outer = changes(before, now).get("C.outer");

        assertEquals("[1,0]", outer.get("ran").toString());
        assertEquals(true, outer.get("removed").asBoolean());
    }

    @Test
    void namesTheOldModuleOfAnUnchangedClassThatMoved() throws Exception {
        write("old/policy", "Calculator", TAX);
        write("new/rating", "Calculator", TAX);
        Recording same = new RecordingText().enter("1", null, "a::Calculator.tax(int) -> int []", "{\"x\":5}").leave("1", "VALUE", "0", null)
                .read(folder.resolve("same"));

        JsonNode tax = changes(same, same).get("Calculator.tax");

        assertEquals("policy", tax.get("was").get("mod").asText());
        assertFalse(tax.has("cc") || tax.has("added") || tax.has("removed"));
    }

    private Map<String, JsonNode> changes(Recording before, Recording now) throws Exception {
        try (before; now) {
            SourceTree oldSource = new SourceTree(folder.resolve("old"));
            SourceTree newSource = new SourceTree(folder.resolve("new"));
            Noise noise = Noise.byForm(before, now);
            Report report = Report.about(null, new CodeVersion("main", null, ""), new CodeVersion("feature", null, ""));
            report.before = report.now = new Scenario.Run(null, null, 0, 0);
            Path old = Files.createDirectories(folder.resolve("old"));
            Path current = Files.createDirectories(folder.resolve("new"));
            report.codeDiff = CodeDiff.between(old, CodeDiff.filesIn(old), current, CodeDiff.filesIn(current));
            report.projectModules = newSource.allModules();
            report.noise = noise.values();
            MethodMatches matches = MethodMatches.between(oldSource, newSource, newSource.changedSince(oldSource));
            report.moduleOf = className -> moduleOf(className, oldSource, newSource);
            report.modules = new Modules();
            report.comparison = new Comparison(before.roots(), now.roots(), noise, oldSource, newSource, matches);
            String line = report.page(false, List.of()).lines().filter(text -> text.startsWith("const D = ")).findFirst().orElseThrow();
            Map<String, JsonNode> changes = new TreeMap<>();
            for (JsonNode change : new ObjectMapper().readTree(line.substring("const D = ".length())).get("changes")) {
                if (change.has("around")) continue;
                changes.put(change.get("cls").asText() + "." + change.get("name").asText(), change);
            }
            return changes;
        }
    }

    private static String moduleOf(String className, SourceTree oldSource, SourceTree newSource) {
        String module = newSource.moduleOf(className);
        return module != null ? module : oldSource.moduleOf(className);
    }

    private void write(String module, String type, String members) throws IOException {
        Path file = folder.resolve(module).resolve("src/main/java/a/" + type + ".java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "package a; public class " + type + " {\n" + members.replace("} ", "}\n").replace("; Policy(", ";\nPolicy(") + "\n}\n");
    }
}
