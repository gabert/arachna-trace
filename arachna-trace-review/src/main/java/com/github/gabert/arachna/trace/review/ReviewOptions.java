package com.github.gabert.arachna.trace.review;

import com.github.gabert.arachna.trace.review.run.ReviewException;
import com.github.gabert.arachna.trace.review.source.SourceTree;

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
import java.util.TreeSet;

/** Command line options; {@code arachna-review.properties} in the project supplies defaults. */
final class ReviewOptions {

    static final String FILE = "arachna-review.properties";

    private static final String AGENT_PREFIX = "agent.";

    static final String HELP = """
            Shows what a code change does when the program runs.

            Manage everything from one screen: start the application, log parts of its work, compare them:
              java -jar arachna-review.jar

            The same with single commands. Record the application before you change the code,
            and again afterwards, in the same folder:
              java -jar arachna-review.jar before --app "mvn spring-boot:run"
              ... change the code ...
              java -jar arachna-review.jar after

            When the change is already there, the tool can run both versions one after the other.
            With a test, everything runs by itself:
              java -jar arachna-review.jar --scenario "mvn test -Dtest=RenewalTest"
            Or click through the application yourself, first in the old and then in the new version:
              java -jar arachna-review.jar --app "mvn spring-boot:run"

            Earlier reviews:
              java -jar arachna-review.jar list

            Share the last review and keep it as evidence, after its code was committed:
              java -jar arachna-review.jar keep

            Options
              --base <commit>       compare with this commit or branch
                                    (default: where your branch left the main branch)
              --packages <a.b,c.d>  packages to record (default: the project's own packages)
              --project <folder>    where to run the command (default: current folder)
              --copy <a,b>          files the scenario needs but git does not have, e.g. local settings
              --title <text>        title of the page
              --old-tests           keep the old tests for the old code
              --once                do not run the old code a second time to find values that always differ
              --server <address>    store the recordings on the company's server, and share reviews there
                                    (password: environment variable ARACHNA_PASSWORD)
                                    (default: everything stays on this computer)
              --trust-build         do not check that the changed modules were built by the command
              --no-open             do not open the page in the browser

            Options of keep
              --server <address>    share it on the server
              --evidence <folder>   or keep it in a folder outside of the project, e.g. a git repository
              --ticket <id>         ticket the change belongs to (default: taken from the branch name)
              --pull-request <id>   number or address of the pull request
              --review <name>       another review than the last one; "list" shows the names
              --without-recordings  leave the complete recordings out of the folder

            Defaults can be kept in arachna-review.properties in the project, e.g. scenario=mvn test
            or server=http://reviews:8080
            Lines starting with "agent." are passed to the agent, e.g. agent.jpa_proxy_resolver=hibernate
            Recordings contain real values in plain text. Use test data only.""";

    private static final Set<String> SWITCHES = Set.of("old-tests", "once", "trust-build", "no-open", "help", "without-recordings");
    private static final Set<String> VALUES = Set.of("scenario", "app", "base", "packages", "project", "copy", "title",
            "evidence", "ticket", "pull-request", "review", "server");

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
        if (given.containsKey("server")) defaults.remove("evidence");
        if (given.containsKey("evidence")) defaults.remove("server");
    }

    boolean isSet(String name) {
        return Boolean.parseBoolean(get(name));
    }

    /** Named on the command line, not only in the properties file. */
    boolean isGiven(String name) {
        return given.containsKey(name);
    }

    String get(String name) {
        return given.getOrDefault(name, defaults.getProperty(name));
    }

    List<String> list(String name) {
        String value = get(name);
        return value == null ? List.of() : Arrays.stream(value.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    /** The packages to record, for code that may have come from two versions. */
    Set<String> packages(SourceTree source, Set<String> more) {
        Set<String> packages = new TreeSet<>(list("packages"));
        if (packages.isEmpty()) {
            packages.addAll(source.mainPackages());
            packages.addAll(more);
        }
        if (packages.isEmpty()) {
            throw new ReviewException("I could not find the packages of this project. Name them with --packages com.example");
        }
        return packages;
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
