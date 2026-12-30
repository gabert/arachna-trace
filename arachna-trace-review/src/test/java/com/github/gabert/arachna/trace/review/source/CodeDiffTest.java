package com.github.gabert.arachna.trace.review.source;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.gabert.arachna.trace.review.source.CodeDiff.Change;
import com.github.gabert.arachna.trace.review.source.CodeDiff.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

class CodeDiffTest {

    private static final String C = "m/src/main/java/a/C.java";

    @TempDir
    Path folder;

    @Test
    void splitsAJavaFileIntoItsMethodsAndWhatStandsAroundThem() throws Exception {
        write("old", C, "package a;\nimport x.Old;\npublic class C {\n    /** Adds. */\n    int add(int x) {\n        return x;\n    }\n\n    int same() {\n        return 1;\n    }\n}\n");
        write("new", C, "package a;\nimport x.New;\n@Service\npublic class C {\n    /** Adds one. */\n    int add(int x) {\n        return x + 1;\n    }\n\n\n    int same() {\n        return 1;\n    }\n}\n");
        List<Change> changes = changes();

        assertEquals(2, changes.size());
        assertTrue(changes.get(0).around());
        assertEquals("a.C", changes.get(0).className());
        assertEquals(List.of("-import x.Old;", "+import x.New;", "+@Service"), signed(changes.get(0)));
        assertEquals("a.C.add(int)", changes.get(1).now().key());
        assertEquals(List.of("-    /** Adds. */", "+    /** Adds one. */", "-        return x;", "+        return x + 1;"), signed(changes.get(1)));
        assertEquals(7, changes.get(1).lines().stream().filter(line -> line.text().contains("x + 1")).findFirst().orElseThrow().now());
    }

    @Test
    void aCommentInAMethodIsAChangeOfItsText() throws Exception {
        write("old", C, "package a;\nclass C {\n    int one() {\n        return 1;\n    }\n}\n");
        write("new", C, "package a;\nclass C {\n    int one() {\n        // always\n        return 1;\n    }\n}\n");
        List<Change> changes = changes();

        assertEquals(List.of(Kind.ONLY_TEXT), changes.stream().map(Change::kind).toList());
        assertEquals(List.of("+        // always"), signed(changes.get(0)));
    }

    @Test
    void listsTestsAndOtherFiles() throws Exception {
        write("old", "m/src/test/java/a/CTest.java", "package a;\nclass CTest {\n    void works() {\n        run(1);\n    }\n}\n");
        write("new", "m/src/test/java/a/CTest.java", "package a;\nclass CTest {\n    void works() {\n        run(2);\n    }\n}\n");
        write("old", "README.md", "1\n2\n3\n4\n5\n6\n7\n8\n9\n");
        write("new", "README.md", "1\n2\n3\n4\n5\n6\n7\n8\nnine\n");
        write("old", "gone.sql", "select 1;\n");
        write("new", "logo.png", "\0PNG");
        write("old", "same.txt", "a\r\nb\r\n");
        write("new", "same.txt", "a\nb\n");
        List<Change> changes = changes();

        assertEquals(List.of("README.md", "gone.sql", "logo.png", "m/src/test/java/a/CTest.java"), changes.stream().map(Change::path).toList());
        assertEquals(List.of(Kind.CHANGED, Kind.REMOVED, Kind.ADDED, Kind.CHANGED), changes.stream().map(Change::kind).toList());
        assertEquals(List.of("…", " 6", " 7", " 8", "-9", "+nine"), changes.get(0).lines().stream().map(line -> line.sign() + line.text()).toList());
        assertNull(changes.get(2).lines(), "a binary file has no lines");
    }

    /** Two modules can contain classes of the same name. */
    @Test
    void keepsClassesOfTheSameNameApart() throws Exception {
        for (String module : List.of("m", "n")) {
            write("old", module + "/src/main/java/a/Application.java", "package a;\nclass Application {\n    int run() {\n        return 1;\n    }\n}\n");
            write("new", module + "/src/main/java/a/Application.java", "package a;\nclass Application {\n    int run() {\n        return " + (module.equals("m") ? 2 : 3) + ";\n    }\n}\n");
        }
        List<Change> changes = changes();

        assertEquals(List.of("+        return 2;", "+        return 3;"), changes.stream().map(change -> signed(change).get(1)).toList());
    }

    private static List<String> signed(Change change) {
        return change.lines().stream().filter(line -> line.sign().equals("-") || line.sign().equals("+")).map(line -> line.sign() + line.text()).toList();
    }

    private List<Change> changes() throws IOException {
        Path old = Files.createDirectories(folder.resolve("old"));
        Path now = Files.createDirectories(folder.resolve("new"));
        return CodeDiff.between(old, CodeDiff.filesIn(old), now, CodeDiff.filesIn(now));
    }

    private void write(String version, String path, String text) throws IOException {
        Path file = folder.resolve(version).resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }
}
