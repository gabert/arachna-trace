package com.github.gabert.arachna.trace.review.run;

import com.github.gabert.arachna.trace.review.source.SourceTree;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Makes sure that a run used the code it is supposed to show. A build of one
 * module takes the others from the local repository, where any version can be.
 */
public final class BuildCheck {

    private static final Pattern CHANGES_LOCAL_REPOSITORY = Pattern.compile(
            "\\bmvnw?(\\.cmd)?\\b[^&|;]*\\s(install|deploy)\\b|\\bgradlew?(\\.bat)?\\b[^&|;]*\\spublish");

    private BuildCheck() {}

    /** Such a command would leave the old version behind as the installed one. */
    public static void refuseInstall(String command) {
        if (CHANGES_LOCAL_REPOSITORY.matcher(command).find() && !command.contains("-Dmaven.repo.local=")) {
            throw new ReviewException("""
                    This command installs what it builds. It would put the old version of your code into
                    your local repository, where your other builds would pick it up.
                    Use 'mvn package' or 'mvn test' instead.""");
        }
    }

    /**
     * Modules of which nothing was compiled in the old version's folder. That folder
     * starts without build output, so their classes came from somewhere else.
     */
    public static Set<String> modulesNotBuilt(Path oldVersion, SourceTree oldSource, Collection<String> modules)
            throws IOException {
        Set<String> compiled = compiledClasses(oldVersion);
        Set<String> notBuilt = new TreeSet<>();
        for (String module : modules) {
            Set<String> classes = oldSource.classFilesOf(module);
            boolean built = compiled.stream().anyMatch(file -> file.startsWith(module)
                    && classes.stream().anyMatch(name -> file.endsWith("/" + name)));
            if (!classes.isEmpty() && !built) notBuilt.add(module);
        }
        return notBuilt;
    }

    public static ReviewException wrongVersion(Collection<String> modules) {
        return new ReviewException("""
                Stopped, because the comparison would be wrong.

                These modules contain changes, but the command did not build them: %s
                The program used a copy from outside the project, usually from the local Maven repository.
                Both runs would use that same copy, so the page would miss the differences.

                Run the command in the top folder of the project and build the needed modules with it:
                  a test:         mvn test -pl <module> -am -Dtest=<Test> -Dsurefire.failIfNoSpecifiedTests=false
                  an application: mvn package -DskipTests -pl <module> -am && java -jar <module>/target/<name>.jar

                If your build writes its classes outside of the project folder, add --trust-build."""
                .formatted(String.join(", ", modules)));
    }

    private static Set<String> compiledClasses(Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(file -> file.toString().endsWith(".class"))
                    .map(file -> root.relativize(file).toString().replace('\\', '/'))
                    .collect(Collectors.toSet());
        }
    }
}
