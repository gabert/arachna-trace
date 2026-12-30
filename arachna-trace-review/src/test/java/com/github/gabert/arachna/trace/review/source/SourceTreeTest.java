package com.github.gabert.arachna.trace.review.source;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

class SourceTreeTest {

    @TempDir
    Path folder;

    @Test
    void knowsWhatTheAgentDoesNotRecord() {
        for (String key : List.of("a.C.getName()", "a.C.isOpen()", "a.C.setName(String)", "a.C.<init>(int,int)", "a.C.<fields>", "a.C.toString()")) {
            assertTrue(SourceTree.isNeverRecorded(key), key);
        }
        for (String key : List.of("a.C.settle(String)", "a.C.issue()", "a.C.getaway()", "a.C.setPeriod(int,int)", "a.C.getName(int)", "a.C.run()")) {
            assertFalse(SourceTree.isNeverRecorded(key), key);
        }
    }

    @Test
    void findsOverloadsGenericsNestedAndNeighbouringClasses() throws Exception {
        write("a", "src/main/java/a/b/C.java", """
                package a.b;
                import java.util.*;
                class C {
                    void run(int x) { }
                    void run(@Deprecated final Map<String, List<Long>> x, String... names) { }
                    <T> T same(T value) { return value; }
                    static class Inner { void go(int[] all) { } }
                }
                class Neighbour { void help() { } }
                """);
        SourceTree tree = new SourceTree(folder.resolve("a"));

        assertEquals(4, tree.find("a.b.C", "a.b.C.run(int)").firstLine());
        assertEquals(5, tree.find("a.b.C", "a.b.C.run(Map,String[])").firstLine());
        assertNotNull(tree.find("a.b.C", "a.b.C.same(Object)"));
        assertNotNull(tree.find("a.b.C$Inner", "a.b.C$Inner.go(int[])"));
        assertNotNull(tree.find("a.b.Neighbour", "a.b.Neighbour.help()"));
    }

    @Test
    void showsALineWithSeveralFieldsOnce() throws Exception {
        write("f", "src/main/java/a/R.java", "package a;\nrecord R(int x, String y, long z) { }");
        write("f", "src/main/java/a/C.java", """
                package a;
                class C {
                    int a, b; int c = List.of(
                            1).size(); int d;
                    int e;
                }
                """);
        SourceTree tree = new SourceTree(folder.resolve("f"));

        assertEquals(List.of("record R(int x, String y, long z) { }"), tree.findExactly("a.R.<fields>").lines());
        assertEquals(List.of("    int a, b; int c = List.of(", "            1).size(); int d;", "    int e;"),
                tree.findExactly("a.C.<fields>").lines());
    }

    @Test
    void listsChangedMethodsConstructorsAndFieldsButNoTestsOrFormatting() throws Exception {
        write("old", "src/main/java/a/C.java", "package a; class C { int f = 1; C() { f = 2; } int x() { return 1; } int y() { return 1; } }");
        write("new", "src/main/java/a/C.java", "package a; class C { int f = 3; C() { f = 4; } int x() { return 2; } int y() {\n return 1; } }");
        write("old", "src/test/java/a/T.java", "package a; class T { void t() { } }");
        write("new", "src/test/java/a/T.java", "package a; class T { void t() { int i; } }");

        Set<String> changed = new SourceTree(folder.resolve("new")).changedSince(new SourceTree(folder.resolve("old")));

        assertEquals(Set.of("a.C.<fields>", "a.C.<init>()", "a.C.x()"), changed);
    }

    @Test
    void knowsWhichCallsTheAgentWouldHaveRecorded() throws Exception {
        write("c", "src/main/java/a/C.java", """
                package a;
                abstract class C {
                    int run(Book book) {
                        return isOld(book.getYear())
                                ? this.old(book)
                                : later(() -> fresh(book)) + getSize() + many(1, 2) + open() + other(1);
                    }
                    boolean isOld(int year) { return true; }
                    int old(Book book) { return 1; }
                    int fresh(Book book) { return 1; }
                    int later(Runnable work) { return 1; }
                    int getSize() { return 1; }
                    int many(int... all) { return 1; }
                    abstract int open();
                    int other(int a, int b) { return 1; }
                }
                """);
        MethodSource run = new SourceTree(folder.resolve("c")).find("a.C", "a.C.run(Book)");

        assertEquals(List.of(new MethodSource.OwnCall(4, "isOld"), new MethodSource.OwnCall(5, "old"),
                new MethodSource.OwnCall(6, "later")), run.ownCalls());
    }

    @Test
    void namesTheProjectsPackages() throws Exception {
        write("p", "x/src/main/java/com/acme/rating/A.java", "package com.acme.rating; class A { }");
        write("p", "y/src/main/java/com/acme/renewal/B.java", "package com.acme.renewal; class B { }");
        write("p", "y/src/main/java/org/other/tools/C.java", "package org.other.tools; class C { }");

        assertEquals(Set.of("com.acme", "org.other.tools"), new SourceTree(folder.resolve("p")).mainPackages());
        assertEquals(Set.of("x/", "y/"), new SourceTree(folder.resolve("p")).allModules());
    }

    private void write(String version, String path, String code) throws IOException {
        Path file = folder.resolve(version).resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, code);
    }
}
