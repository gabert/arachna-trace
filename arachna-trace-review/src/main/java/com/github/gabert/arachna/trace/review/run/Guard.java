package com.github.gabert.arachna.trace.review.run;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.List;

/**
 * A small process of its own that stops the application when this tool is gone.
 *
 * <p>The tool stops it by itself when it can. But when its window is closed or
 * it is killed, there is no time for that, and the application would keep
 * running with its port in use. The guard notices it because the pipe from the
 * tool ends.
 */
final class Guard {

    private Guard() {}

    /** Ends by itself when the program does. */
    static Process over(Process program) throws IOException {
        Path code;
        try {
            code = Path.of(Guard.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException impossible) {
            throw new IOException(impossible);
        }
        ProcessBuilder builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx16m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-cp", code.toString(), Guard.class.getName(), String.valueOf(program.pid()));
        builder.environment().keySet().removeAll(List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"));
        return builder.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
    }

    public static void main(String[] pid) throws IOException {
        ProcessHandle program = ProcessHandle.of(Long.parseLong(pid[0])).orElse(null);
        if (program == null) return;
        program.onExit().thenRun(() -> Runtime.getRuntime().halt(0));
        while (System.in.read() >= 0) { }
        Shell.stop(program);
    }
}
