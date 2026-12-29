package com.github.gabert.arachna.trace.review.run;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.github.gabert.arachna.trace.review.source.SourceTree;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

class BuildCheckTest {

    @TempDir
    Path folder;

    @Test
    void namesModulesWithoutBuildOutput() throws Exception {
        write("rating-core/src/main/java/com/acme/Rate.java", "package com.acme; class Rate { }");
        write("policy/src/main/java/com/acme/Policy.java", "package com.acme; class Policy { }");
        write("policy/target/classes/com/acme/Policy.class", "");
        SourceTree source = new SourceTree(folder);

        assertEquals("rating-core/", source.moduleOf("com.acme.Rate$Inner"));
        assertEquals(Set.of("rating-core/"), BuildCheck.modulesNotBuilt(folder, source, List.of("policy/", "rating-core/", "new/")));
    }

    @Test
    void aProjectWithoutModulesIsOneModule() throws Exception {
        write("src/main/java/com/acme/Rate.java", "package com.acme; class Rate { }");
        write("out/com/acme/Rate.class", "");
        SourceTree source = new SourceTree(folder);

        assertEquals("", source.moduleOf("com.acme.Rate"));
        assertEquals(Set.of(), BuildCheck.modulesNotBuilt(folder, source, List.of("")));
    }

    @Test
    void refusesCommandsThatInstall() {
        for (String command : List.of("mvn clean install", "mvnw.cmd -q install -DskipTests", "./gradlew publishToMavenLocal", "mvn deploy")) {
            assertThrows(ReviewException.class, () -> BuildCheck.refuseInstall(command), command);
        }
        for (String command : List.of("mvn test -Dtest=InstallTest", "npm install && mvn test", "mvn package && java -jar install.jar",
                "mvn install -Dmaven.repo.local=/tmp/repo")) {
            assertDoesNotThrow(() -> BuildCheck.refuseInstall(command), command);
        }
    }

    private void write(String path, String text) throws IOException {
        Path file = folder.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }
}
