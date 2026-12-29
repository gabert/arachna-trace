package com.github.gabert.arachna.trace.review.source;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

class MethodMatchesTest {

    private static final String TAX = "int tax(int x) { int rate = 8; return x * rate / 100; }";

    @TempDir
    Path folder;

    @Test
    void findsAMethodThatMovedToAnotherModule() throws Exception {
        write("old/policy", "Policy", TAX + " int run(int x) { return tax(x); }");
        write("new/policy", "Policy", "int run(int x) { return calculator.tax(x); }");
        write("new/rating", "Calculator", "public " + TAX);
        MethodMatches matches = matches();

        assertEquals("a.Calculator.tax(int)", matches.newKey("a.Policy.tax(int)"));
        assertTrue(matches.isCertain("a.Calculator.tax(int)"));
        assertTrue(matches.sameCode(find("old", "a.Policy.run(int)"), find("new", "a.Policy.run(int)")));
        assertTrue(matches.sameCode(find("old", "a.Policy.tax(int)"), find("new", "a.Calculator.tax(int)")));
    }

    @Test
    void aRenamedParameterIsNoCodeChangeButAnotherFieldIs() throws Exception {
        write("old/m", "C", "int a, b; int sum(int x) { return x + 1; } int field(int a) { return this.a + a; }");
        write("new/m", "C", "int a, b; int sum(int y) { return y + 1; } int field(int b) { return this.b + b; }");
        MethodMatches matches = matches();

        assertTrue(matches.sameCode(find("old", "a.C.sum(int)"), find("new", "a.C.sum(int)")));
        assertFalse(matches.sameCode(find("old", "a.C.field(int)"), find("new", "a.C.field(int)")));
    }

    @Test
    void followsAChangedSignature() throws Exception {
        write("old/m", "C", "int tax(int x) { return x; }");
        write("new/m", "C", "int tax(int x, boolean reduced) { return reduced ? 0 : x; }");

        assertEquals("a.C.tax(int,boolean)", matches().newKey("a.C.tax(int)"));
    }

    @Test
    void doesNotMatchDifferentOrTinyMethods() throws Exception {
        write("old/m", "C", "int one(int x) { return x; } int check(int x) { if (x < 0) throw new IllegalStateException(\"negative\"); return x; }");
        write("new/m", "C", "int two(int x) { return x; } int other(int x) { int sum = 0; for (int i = 0; i < x; i++) sum += i * i; return sum; }");
        MethodMatches matches = matches();

        assertEquals("a.C.one(int)", matches.newKey("a.C.one(int)"));
        assertEquals("a.C.check(int)", matches.newKey("a.C.check(int)"));
    }

    @Test
    void saysWhenAMatchIsOnlyLikely() throws Exception {
        write("old/m", "C", TAX);
        write("new/m", "C", "int vat(int x) { int rate = 9; return x * rate / 100; }");
        MethodMatches matches = matches();

        assertEquals("a.C.vat(int)", matches.newKey("a.C.tax(int)"));
        assertFalse(matches.isCertain("a.C.vat(int)"));
    }

    private MethodMatches matches() throws IOException {
        SourceTree old = new SourceTree(folder.resolve("old"));
        SourceTree now = new SourceTree(folder.resolve("new"));
        return MethodMatches.between(old, now, now.changedSince(old));
    }

    private MethodSource find(String version, String key) throws IOException {
        return new SourceTree(folder.resolve(version)).findExactly(key);
    }

    private void write(String module, String type, String members) throws IOException {
        Path file = folder.resolve(module).resolve("src/main/java/a/" + type + ".java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "package a; class " + type + " { " + members + " }");
    }
}
