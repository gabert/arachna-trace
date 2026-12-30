package com.github.gabert.arachna.trace.review.source;

import org.w3c.dom.Document;
import org.w3c.dom.Node;

import javax.xml.parsers.DocumentBuilderFactory;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** Finds out which module of the project a class belongs to, from the place the JVM loaded it from. */
public final class Modules {

    private static final Pattern ARCHIVE = Pattern.compile("\\.(jar|war)$");

    /** Folder of each module, e.g. {@code modules/rating-core/}, to the names its archive can have. */
    private final Map<String, Set<String>> names = new TreeMap<>();
    private final Map<String, Optional<String>> folders = new ConcurrentHashMap<>();

    public Modules(SourceTree... versions) {
        for (SourceTree version : versions) {
            for (String folder : version.allModules()) {
                if (folder.isEmpty()) continue; // code in the top folder does not belong to a module
                Set<String> known = names.computeIfAbsent(folder, unknown -> new TreeSet<>());
                known.add(Path.of(folder).getFileName().toString());
                String artifact = artifactId(version.root().resolve(folder).resolve("pom.xml"));
                if (artifact != null) known.add(artifact);
            }
        }
    }

    /**
     * Folder of the module, or null when the location does not tell it.
     *
     * @param location URL of a folder with classes or of an archive, which can be inside of another
     *                 archive: {@code jar:nested:/shop/app.jar/!BOOT-INF/lib/rating-core-1.0.jar!/}
     */
    public String folderOf(String location) {
        return folders.computeIfAbsent(location, this::find).orElse(null);
    }

    private Optional<String> find(String location) {
        String[] parts = decoded(location).split("!");
        String last = withoutSlash(parts[parts.length - 1]);
        if (last.isEmpty() && parts.length > 1) last = withoutSlash(parts[parts.length - 2]);
        // Classes that are directly in an archive belong to the module that built the archive.
        String place = ARCHIVE.matcher(last).find() ? last : withoutSlash(parts[0]);
        if (!ARCHIVE.matcher(place).find()) {
            return Optional.ofNullable(containing(place + "/", List.of("target/", "build/", "bin/", "out/"), false));
        }
        String byName = named(place.substring(place.lastIndexOf('/') + 1).replaceAll(ARCHIVE.pattern(), ""));
        return Optional.ofNullable(byName != null ? byName : containing(place, List.of("target/", "build/libs/"), true));
    }

    /** The module in whose build folder the place is. */
    private String containing(String place, List<String> buildFolders, boolean directly) {
        String found = null;
        for (String folder : names.keySet()) {
            for (String build : buildFolders) {
                int start = place.lastIndexOf("/" + folder + build);
                if (start < 0 || directly && place.indexOf('/', start + 1 + folder.length() + build.length()) >= 0) continue;
                if (found == null || folder.length() > found.length()) found = folder;
            }
        }
        return found;
    }

    /** The module that builds an archive with this name, e.g. {@code rating-core-1.0}; null when it could be several. */
    private String named(String archive) {
        List<String> found = names.entrySet().stream().filter(module -> module.getValue().stream()
                .anyMatch(name -> archive.equals(name) || archive.matches(Pattern.quote(name) + "-\\d.*"))).map(Map.Entry::getKey).toList();
        return found.size() == 1 ? found.get(0) : null;
    }

    private static String decoded(String location) {
        try {
            return URLDecoder.decode(location.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException notEncoded) {
            return location;
        }
    }

    private static String withoutSlash(String place) {
        return place.replaceAll("/+$", "");
    }

    /** Maven names an archive after the artifact, which can differ from the folder. */
    private static String artifactId(Path pom) {
        if (!Files.isRegularFile(pom)) return null;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document document = factory.newDocumentBuilder().parse(pom.toFile());
            for (Node node = document.getDocumentElement().getFirstChild(); node != null; node = node.getNextSibling()) {
                if (node.getNodeName().equals("artifactId")) return node.getTextContent().trim();
            }
        } catch (Exception unreadable) {
            // The name of the folder is still known.
        }
        return null;
    }
}
