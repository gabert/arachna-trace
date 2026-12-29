package com.github.gabert.arachna.trace.review.run;

import com.github.gabert.arachna.trace.review.recording.RecordReceiver;
import com.github.gabert.arachna.trace.review.recording.RecordStore;
import com.github.gabert.arachna.trace.review.recording.RecordingReader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs the user's command with the agent attached. The agent travels in
 * JAVA_TOOL_OPTIONS, so every JVM the command starts is recorded without any
 * change to the build: test forks, application servers and plain programs.
 */
public final class Scenario {

    /** @param failedCaptures calls the agent could not record */
    public record Run(RecordStore recorded, Path log, int exitCode, long failedCaptures) {}

    private static final String JAVA_OPTIONS = "JAVA_TOOL_OPTIONS";

    private final String command;
    private final Collection<String> packages;
    private final Map<String, String> agentSettings;
    private final Path agent;
    private final Path output;

    /** @param agentSettings further settings of the agent, such as jpa_proxy_resolver */
    public Scenario(String command, Collection<String> packages, Map<String, String> agentSettings, Path output) throws IOException {
        this.command = command;
        this.packages = packages;
        this.agentSettings = agentSettings;
        this.output = output;
        this.agent = unpackAgent(output);
    }

    /** Runs the command until it ends, or until {@code finished} says that the user is done. */
    public Run record(Path directory, String name, RecordStore store, Shell.WaitForUser finished)
            throws IOException, InterruptedException {
        Path log = logOf(name);
        Path config = output.resolve(name + ".cfg");
        String options = "\"-javaagent:" + agent + "=config=" + config + "\"";
        String existing = System.getenv(JAVA_OPTIONS);
        int exitCode;
        try (RecordReceiver receiver = new RecordReceiver(store, output)) {
            Files.write(config, agentConfig(receiver.agentSettings()), StandardCharsets.UTF_8);
            exitCode = Shell.run(directory, command,
                    Map.of(JAVA_OPTIONS, existing == null ? options : existing + " " + options), log.toFile(), finished);
        }
        return new Run(store, log, exitCode, countFailedCaptures(log));
    }

    /** The agent is only needed while programs run; the evidence does not include it. */
    public void removeAgent() {
        if (!agent.toFile().delete()) agent.toFile().deleteOnExit();
    }

    /** Where the output of the program goes while it runs. */
    public Path logOf(String name) {
        return output.resolve(name + ".log");
    }

    private static Path unpackAgent(Path output) throws IOException {
        Path target = output.resolve("arachna-trace-agent.jar");
        try (InputStream agent = Scenario.class.getResourceAsStream("/review/arachna-trace-agent.jar")) {
            if (agent == null) throw new IOException("The agent is missing from this build of the review tool.");
            Files.copy(agent, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return target;
    }

    private List<String> agentConfig(Map<String, String> destination) {
        List<String> patterns = new ArrayList<>();
        for (String name : packages) patterns.add(name.trim().replace(".", "\\.") + "\\..*");
        Map<String, String> settings = new LinkedHashMap<>(agentSettings);
        settings.putAll(destination);
        settings.put("matchers_include", String.join(",", patterns));
        settings.put("emit_tags", RecordingReader.REQUIRED_TAGS);
        settings.put("expand_this", "false");
        settings.put("serialize_values", "true");
        return settings.entrySet().stream().map(setting -> setting.getKey() + "=" + setting.getValue()).toList();
    }

    private static long countFailedCaptures(Path log) throws IOException {
        try (var lines = Files.lines(log, StandardCharsets.ISO_8859_1)) {
            return lines.filter(line -> line.contains("[ArachnaTrace] Error recording")
                    || line.contains("[ArachnaTrace] HTTP destination")).count();
        }
    }
}
