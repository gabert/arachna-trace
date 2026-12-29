package com.github.gabert.arachna.trace.review;

import com.github.gabert.arachna.trace.review.run.ReviewException;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;

/** Command line options; {@code arachna-review.properties} in the project supplies defaults. */
final class ReviewOptions {

    static final String FILE = "arachna-review.properties";

    private static final String AGENT_PREFIX = "agent.";

    static final String HELP = """
            Shows what a code change does when the program runs.

            With a test, everything runs by itself:
              java -jar arachna-review.jar --scenario "mvn test -Dtest=RenewalTest"

            By clicking through the application yourself, once in the old and once in the new version:
              java -jar arachna-review.jar --app "mvn spring-boot:run"

            Earlier reviews:
              java -jar arachna-review.jar list

            Options
              --base <commit>       compare with this commit or branch
                                    (default: where your branch left the main branch)
              --packages <a.b,c.d>  packages to record (default: the project's own packages)
              --project <folder>    where to run the command (default: current folder)
              --copy <a,b>          files the scenario needs but git does not have, e.g. local settings
              --title <text>        title of the page
              --old-tests           keep the old tests for the old code
              --once                do not run the old code a second time to find values that always differ
              --trust-build         do not check that the changed modules were built by the command
              --no-open             do not open the page in the browser

            Defaults can be kept in arachna-review.properties in the project, e.g. scenario=mvn test
            Lines starting with "agent." are passed to the agent, e.g. agent.jpa_proxy_resolver=hibernate
            Recordings contain real values in plain text. Use test data only.""";

    private static final Set<String> SWITCHES = Set.of("old-tests", "once", "trust-build", "no-open", "help");
    private static final Set<String> VALUES = Set.of("scenario", "app", "base", "packages", "project", "copy", "title");

    private final Map<String, String> given = new HashMap<>();
    private final Properties defaults = new Properties();

    ReviewOptions(String[] arguments) throws IOException {
        for (int i = 0; i < arguments.length; i++) {
            String name = arguments[i].replaceFirst("^--", "");
            if (arguments[i].startsWith("--") && SWITCHES.contains(name)) {
                given.put(name, "true");
            } else if (arguments[i].startsWith("--") && VALUES.contains(name) && i + 1 < arguments.length) {
                given.put(name, arguments[++i]);
            } else {
                throw new ReviewException("I do not understand '" + arguments[i] + "'. Use --help to see the options.");
            }
        }
        Path file = project().resolve(FILE);
        if (Files.exists(file)) {
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                defaults.load(reader);
            }
        }
        if (given.containsKey("scenario")) defaults.remove("app");
        if (given.containsKey("app")) defaults.remove("scenario");
    }

    boolean isSet(String name) {
        return Boolean.parseBoolean(get(name));
    }

    String get(String name) {
        return given.getOrDefault(name, defaults.getProperty(name));
    }

    List<String> list(String name) {
        String value = get(name);
        return value == null ? List.of() : Arrays.stream(value.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    /** Lines such as {@code agent.jpa_proxy_resolver=hibernate} in the properties file. */
    Map<String, String> agentSettings() {
        Map<String, String> settings = new TreeMap<>();
        for (String name : defaults.stringPropertyNames()) {
            if (name.startsWith(AGENT_PREFIX)) settings.put(name.substring(AGENT_PREFIX.length()), defaults.getProperty(name));
        }
        return settings;
    }

    Path project() throws IOException {
        Path project = Path.of(given.getOrDefault("project", "."));
        if (!Files.isDirectory(project)) throw new ReviewException("There is no folder " + project + ".");
        return project.toRealPath();
    }
}
