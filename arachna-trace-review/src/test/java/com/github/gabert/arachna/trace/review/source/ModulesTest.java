package com.github.gabert.arachna.trace.review.source;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The locations have the form in which the JVM and Spring Boot report them. */
class ModulesTest {

    @TempDir
    Path shop;
    private Modules modules;

    @BeforeEach
    void project() throws Exception {
        for (String folder : new String[] {"web/", "modules/rating-core/", "modules/rating/", "policy/api/", "claims/api/"}) {
            Path file = shop.resolve(folder).resolve("src/main/java/a/Address.java");
            Files.createDirectories(file.getParent());
            Files.writeString(file, "package a; class Address { }");
        }
        Files.writeString(shop.resolve("modules/rating/pom.xml"),
                "<project><parent><artifactId>shop</artifactId></parent><artifactId>shop-rating</artifactId></project>");
        modules = new Modules(new SourceTree(shop));
    }

    @Test
    void foldersWithClasses() {
        assertEquals("web/", at("file:/D:/work/my%20shop/web/target/classes/"));
        assertEquals("modules/rating-core/", at("file:/work/shop/modules/rating-core/build/classes/java/main/"));
        assertEquals("claims/api/", at("file:/work/shop/claims/api/target/classes/"));
        assertEquals("web/", at("file:/work/shop/web/target/web-1.0/WEB-INF/classes/"));
        assertNull(at("file:/work/shop/target/classes/"));
        assertNull(at("file:/work/other-web/target/classes/"));
    }

    @Test
    void archives() {
        assertEquals("modules/rating-core/", at("file:/work/shop/modules/rating-core/target/rating-core-1.0.jar"));
        assertEquals("modules/rating-core/", at("file:/C:/Users/x/.m2/repository/com/acme/rating-core/1.0/rating-core-1.0-SNAPSHOT.jar"));
        assertEquals("modules/rating/", at("file:/C:/Users/x/.m2/repository/com/acme/shop-rating/1.0/shop-rating-1.0.jar"));
        assertEquals("web/", at("file:/work/shop/web/target/portal.jar"));
        assertEquals("claims/api/", at("file:/work/shop/claims/api/build/libs/api-1.0.jar"));
        assertEquals("modules/rating-core/", at("file:/work/shop/web/target/web-1.0/WEB-INF/lib/rating-core-1.0.jar"));
        assertNull(at("file:/work/shop/web/target/web-1.0/WEB-INF/lib/api-1.0.jar"), "two modules have this name");
        assertNull(at("file:/lib/unknown-1.0.jar"));
    }

    @Test
    void archivesInsideOfAnApplication() {
        assertEquals("modules/rating-core/", at("jar:nested:/D:/shop/web/target/portal.jar/!BOOT-INF/lib/rating-core-1.0.jar!/"));
        assertEquals("modules/rating-core/", at("jar:file:/shop/web/target/portal.jar!/BOOT-INF/lib/rating-core-1.0.jar!/"));
        assertEquals("web/", at("jar:nested:/D:/shop/web/target/portal.jar/!BOOT-INF/classes/!/"));
        assertNull(at("jar:nested:/D:/shop/web/target/portal.jar/!BOOT-INF/lib/unknown-1.0.jar!/"));
    }

    @Test
    void unknown() {
        assertNull(at(""));
    }

    private String at(String location) {
        return modules.folderOf(location);
    }
}
