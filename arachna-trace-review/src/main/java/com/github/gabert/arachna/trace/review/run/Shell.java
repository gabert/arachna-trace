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

    /** Blocks until the user has finished clicking through the running program. */
    public interface WaitForUser {
        void untilDone(Process program) throws IOException, InterruptedException;
    }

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
        ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().putAll(environment);
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return process.waitFor() == 0 ? output.trim() : null;
    }

    /**
     * Runs a command line the way a terminal would and returns its exit code.
     * With {@code finished} the program is stopped as soon as the user is done.
     */
    static int run(Path directory, String commandLine, Map<String, String> environment, File log,
                   WaitForUser finished)
            throws IOException, InterruptedException {
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        ProcessBuilder builder = new ProcessBuilder(windows
                ? List.of("cmd", "/c", commandLine) : List.of("sh", "-c", commandLine));
        builder.environment().putAll(environment);
        Process process = builder.directory(directory.toFile()).redirectErrorStream(true).redirectOutput(log).start();
        process.getOutputStream().close();
        Thread stop = new Thread(() -> stop(process));
        Runtime.getRuntime().addShutdownHook(stop);
        try {
            if (finished == null) return process.waitFor();
            finished.untilDone(process);
            if (!process.isAlive()) return process.exitValue();
            stop(process);
            return 0;
        } finally {
            Runtime.getRuntime().removeShutdownHook(stop);
        }
    }

    /** Stops the program and everything it started, which is where the application really runs. */
    private static void stop(Process process) {
        List<ProcessHandle> family = new ArrayList<>(process.descendants().toList());
        family.add(process.toHandle());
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
