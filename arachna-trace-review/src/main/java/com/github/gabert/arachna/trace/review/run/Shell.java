package com.github.gabert.arachna.trace.review.run;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Starts other programs. */
public final class Shell {

    private static final long STOP_TIMEOUT_SECONDS = 20;

    private Shell() {}

    /** Runs git and returns its output, or null when git reports an error. */
    static String git(Path directory, String... arguments) throws IOException, InterruptedException {
        return git(directory, Map.of(), arguments);
    }

    static String git(Path directory, Map<String, String> environment, String... arguments)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        return output(directory, environment, command, 0);
    }

    /** Compares two folders that do not have to belong to a repository. */
    static String gitDifference(Path directory, String before, String now) throws IOException, InterruptedException {
        String difference = output(directory, Map.of(), List.of("git", "-c", "core.quotepath=off", "diff", "--no-index", "--no-color",
                "--no-ext-diff", "--no-prefix", "--ignore-cr-at-eol", before, now), 1); // 1: there are differences
        if (difference == null) throw new ReviewException("git could not compare the two versions of the code.");
        return difference;
    }

    private static String output(Path directory, Map<String, String> environment, List<String> command, int highestGoodCode)
            throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().putAll(environment);
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return process.waitFor() <= highestGoodCode ? output.trim() : null;
    }

    /** A command that is running. Closing stops it and everything it started; that also happens when this tool is stopped. */
    static final class Program implements AutoCloseable {
        private final Process process;
        private final Process guard;
        private final Thread stop;

        private Program(Process process) throws IOException {
            this.process = process;
            this.guard = Guard.over(process);
            this.stop = new Thread(() -> stop(process.toHandle()));
            Runtime.getRuntime().addShutdownHook(stop);
        }

        boolean isRunning() {
            return process.isAlive();
        }

        int exitCode() {
            return process.exitValue();
        }

        @Override
        public void close() {
            if (process.isAlive()) stop(process.toHandle());
            guard.destroy();
            try {
                Runtime.getRuntime().removeShutdownHook(stop);
            } catch (IllegalStateException stoppingAnyway) {
                // The hook is running.
            }
        }
    }

    /** Runs a command line the way a terminal would and returns its exit code. */
    static int run(Path directory, String commandLine, Map<String, String> environment, File log) throws IOException, InterruptedException {
        try (Program program = start(directory, commandLine, environment, log)) {
            return program.process.waitFor();
        }
    }

    static Program start(Path directory, String commandLine, Map<String, String> environment, File log) throws IOException {
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        ProcessBuilder builder = new ProcessBuilder(windows
                ? List.of("cmd", "/c", commandLine) : List.of("sh", "-c", commandLine));
        builder.environment().putAll(environment);
        Process process = builder.directory(directory.toFile()).redirectErrorStream(true).redirectOutput(log).start();
        process.getOutputStream().close();
        try {
            return new Program(process);
        } catch (IOException noGuard) {
            stop(process.toHandle());
            throw noGuard;
        }
    }

    /** Stops the program and everything it started, which is where the application really runs. */
    static void stop(ProcessHandle program) {
        List<ProcessHandle> family = new ArrayList<>(program.descendants().toList());
        family.add(program);
        family.forEach(ProcessHandle::destroy);
        for (ProcessHandle member : family) {
            try {
                member.onExit().get(STOP_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (Exception stillRunning) {
                member.destroyForcibly();
            }
        }
    }
}
