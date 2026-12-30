package com.github.gabert.arachna.trace.review.run;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuardTest {

    @TempDir
    Path folder;

    /** Killed, the tool cannot stop anything itself any more. */
    @Test
    void stopsTheProgramWhenTheToolIsKilled() throws Exception {
        Process tool = java(Tool.class, folder.resolve("log").toString()).start();
        List<ProcessHandle> programs;
        try (BufferedReader output = tool.inputReader()) {
            programs = List.of(output.readLine().split(" ")).stream().map(pid -> ProcessHandle.of(Long.parseLong(pid)).orElseThrow()).toList();
        }
        assertTrue(programs.size() >= 2, "the shell and what it started");
        tool.destroyForcibly().waitFor();
        for (ProcessHandle program : programs) program.onExit().get(30, TimeUnit.SECONDS);
        // Windows needs a moment until the output file is free.
        File log = folder.resolve("log").toFile();
        for (int i = 0; i < 100 && !log.delete(); i++) Thread.sleep(50);
        assertFalse(log.exists());
    }

    private static ProcessBuilder java(Class<?> main, String... arguments) {
        ProcessBuilder builder = new ProcessBuilder(command(main));
        builder.command().addAll(List.of(arguments));
        return builder.redirectError(ProcessBuilder.Redirect.INHERIT);
    }

    private static List<String> command(Class<?> main) {
        return new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), main.getName()));
    }

    static final class Tool {
        public static void main(String[] log) throws Exception {
            String sleeper = "\"" + String.join("\" \"", command(Sleeper.class)) + "\"";
            boolean windows = System.getProperty("os.name").startsWith("Windows");
            Path folder = Path.of(log[0]).getParent();
            Shell.Program program = Shell.start(folder, windows ? "cd . && " + sleeper : sleeper + "; true", Map.of(), Path.of(log[0]).toFile());
            List<ProcessHandle> started;
            do {
                Thread.sleep(50);
                started = ProcessHandle.current().descendants().filter(process -> !process.info().command().orElse("").contains("conhost")).toList();
            } while (!Files.readString(Path.of(log[0])).contains("sleeping"));
            ProcessHandle shell = started.stream().filter(process -> process.children().findAny().isPresent()).findFirst().orElseThrow();
            System.out.println(shell.pid() + " " + shell.children().findFirst().orElseThrow().pid());
            Thread.sleep(60_000);
            program.close();
        }
    }

    static final class Sleeper {
        public static void main(String[] none) throws Exception {
            System.out.println("sleeping");
            Thread.sleep(60_000);
        }
    }
}
