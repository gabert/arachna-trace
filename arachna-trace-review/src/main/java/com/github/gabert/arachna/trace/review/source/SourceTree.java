package com.github.gabert.arachna.trace.review.source;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** The Java files of one version of a project. Files are parsed only when needed. */
public final class SourceTree {

    private static final String MAIN = "src/main/java/";
    private static final Set<String> SKIPPED = Set.of("target", "build", "out", "bin", "node_modules");

    private final Path root;
    /** Relative path with forward slashes to file. */
    private final Map<String, Path> files = new TreeMap<>();
    private final Map<Path, Map<String, MethodSource>> parsed = new HashMap<>();
    private final Map<String, List<Path>> filesOfClass = new HashMap<>();
    private final Map<String, Optional<String>> modules = new HashMap<>();

    public SourceTree(Path root) throws IOException {
        this.root = root;
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                return !directory.equals(root) && isSkipped(directory) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (file.toString().endsWith(".java")) files.put(root.relativize(file).toString().replace('\\', '/'), file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException problem) {
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** True for folders that a build creates and for hidden ones. */
    public static boolean isSkipped(Path directory) {
        String name = directory.getFileName() == null ? "" : directory.getFileName().toString();
        return SKIPPED.contains(name) || name.startsWith(".");
    }

    Path root() {
        return root;
    }

    /** All Java files, relative to the root, with forward slashes. */
    public Set<String> paths() {
        return files.keySet();
    }

    /** The method's source, or null when the project does not contain it. */
    public MethodSource find(String className, String methodKey) throws IOException {
        for (Path file : filesOfClass(className)) {
            Map<String, MethodSource> methods = methods(file);
            MethodSource exact = methods.get(methodKey);
            if (exact != null) return exact;
            // The recording has erased types: "T value" was recorded as Object.
            List<MethodSource> similar = methods.values().stream()
                    .filter(method -> shape(method.key()).equals(shape(methodKey))).toList();
            if (similar.size() == 1) return similar.get(0);
        }
        return null;
    }

    public MethodSource findExactly(String methodKey) throws IOException {
        for (Path file : filesOfClass(classOf(methodKey))) {
            MethodSource method = methods(file).get(methodKey);
            if (method != null) return method;
        }
        return null;
    }

    /** True for test classes and their helpers: they belong to the scenario, not to the program. */
    public boolean isTestClass(String className) throws IOException {
        for (Path file : filesOfClass(className)) {
            if (methods(file).keySet().stream().anyMatch(key -> key.startsWith(className + "."))) {
                return isTest(file.toString().replace('\\', '/'));
            }
        }
        return false;
    }

    /** Methods, constructors and field blocks outside of tests whose code differs from the other version. */
    public Set<String> changedSince(SourceTree old) throws IOException {
        Set<String> changed = new TreeSet<>();
        Set<String> paths = new TreeSet<>(files.keySet());
        paths.addAll(old.files.keySet());
        for (String path : paths) {
            if (isTest(path) || sameText(old.files.get(path), files.get(path))) continue;
            Map<String, MethodSource> before = old.methods(old.files.get(path));
            Map<String, MethodSource> after = methods(files.get(path));
            Set<String> keys = new TreeSet<>(before.keySet());
            keys.addAll(after.keySet());
            for (String key : keys) {
                if (!sameCode(before.get(key), after.get(key))) changed.add(key);
            }
        }
        return changed;
    }

    /** Folder of the module with the production code of a class, e.g. {@code rating-core/}; null when unknown. */
    public String moduleOf(String className) {
        return modules.computeIfAbsent(className, this::findModule).orElse(null);
    }

    /** Folders of all modules with production code. */
    public Set<String> allModules() {
        Set<String> folders = new TreeSet<>();
        for (String path : files.keySet()) {
            int start = path.indexOf(MAIN);
            if (start == 0 || start > 0 && path.charAt(start - 1) == '/') folders.add(path.substring(0, start));
        }
        return folders;
    }

    private Optional<String> findModule(String className) {
        String file = MAIN + className.split("\\$")[0].replace('.', '/') + ".java";
        for (String path : files.keySet()) {
            if (path.equals(file) || path.endsWith("/" + file)) return Optional.of(path.substring(0, path.length() - file.length()));
        }
        return Optional.empty();
    }

    /** Names of the class files that a build of the module's production code creates. */
    public Set<String> classFilesOf(String module) {
        Set<String> classFiles = new TreeSet<>();
        for (String path : files.keySet()) {
            if (path.startsWith(module + MAIN)) {
                classFiles.add(path.substring((module + MAIN).length()).replaceAll("java$", "class"));
            }
        }
        return classFiles;
    }

    /** Class name of a key returned by {@link #changedSince}. */
    public static String classOf(String key) {
        String name = key.contains("(") ? key.substring(0, key.indexOf('(')) : key;
        return name.substring(0, name.lastIndexOf('.'));
    }

    /** Method name of a key returned by {@link #changedSince}; {@code <init>} for constructors, {@code <fields>} for fields. */
    public static String nameOf(String key) {
        return key.substring(classOf(key).length() + 1).replaceAll("\\(.*", "");
    }

    /** True for code the agent does not record: the recording cannot tell whether it ran. */
    public static boolean isNeverRecorded(String key) {
        int open = key.indexOf('(');
        int parameters = open < 0 || key.startsWith("()", open) ? 0 : key.substring(open).split(",").length;
        return SourceParser.isNeverRecorded(nameOf(key), parameters);
    }

    /** Packages of the production code, e.g. {@code com.acme.renewal}. */
    public Set<String> mainPackages() {
        Map<String, String> commonByStart = new TreeMap<>();
        for (String path : files.keySet()) {
            int start = path.indexOf(MAIN);
            int end = path.lastIndexOf('/');
            if (start < 0 || end < start + MAIN.length()) continue;
            String name = path.substring(start + MAIN.length(), end).replace('/', '.');
            String[] parts = name.split("\\.");
            commonByStart.merge(parts.length < 2 ? name : parts[0] + "." + parts[1], name, SourceTree::commonPackage);
        }
        return new TreeSet<>(commonByStart.values());
    }

    public static boolean isTest(String path) {
        return path.contains("src/test/") || path.contains("src/it/") || path.contains("src/integrationTest/");
    }

    public static boolean sameCode(MethodSource a, MethodSource b) {
        return a == null || b == null ? a == b : a.canonical().equals(b.canonical());
    }

    private List<Path> filesOfClass(String className) {
        return filesOfClass.computeIfAbsent(className, name -> {
            int dot = name.lastIndexOf('.');
            String folder = dot < 0 ? "" : name.substring(0, dot).replace('.', '/') + "/";
            String outer = name.substring(dot + 1).split("\\$")[0];
            List<Path> own = new ArrayList<>();
            List<Path> neighbours = new ArrayList<>(); // Java allows several top-level classes in one file
            files.forEach((path, file) -> {
                String directory = path.substring(0, path.lastIndexOf('/') + 1);
                if (!("/" + directory).endsWith("/" + folder)) return;
                (path.endsWith("/" + outer + ".java") || path.equals(outer + ".java") ? own : neighbours).add(file);
            });
            own.addAll(neighbours);
            return own;
        });
    }

    private Map<String, MethodSource> methods(Path file) throws IOException {
        if (file == null) return Map.of();
        Map<String, MethodSource> methods = parsed.get(file);
        if (methods == null) {
            methods = SourceParser.parse(file);
            parsed.put(file, methods);
        }
        return methods;
    }

    /** Class, name and number of parameters. */
    private static String shape(String key) {
        int open = key.indexOf('(');
        if (open < 0) return key;
        String parameters = key.substring(open + 1, key.length() - 1);
        return key.substring(0, open) + "/" + (parameters.isEmpty() ? 0 : parameters.split(",").length);
    }

    private static boolean sameText(Path a, Path b) throws IOException {
        if (a == null || b == null) return a == b;
        if (Files.size(a) == Files.size(b) && Files.mismatch(a, b) < 0) return true;
        return Files.readString(a, StandardCharsets.ISO_8859_1).replace("\r\n", "\n")
                .equals(Files.readString(b, StandardCharsets.ISO_8859_1).replace("\r\n", "\n"));
    }

    private static String commonPackage(String a, String b) {
        String[] left = a.split("\\.");
        String[] right = b.split("\\.");
        int same = 0;
        while (same < left.length && same < right.length && left[same].equals(right[same])) same++;
        return String.join(".", Arrays.copyOf(left, same));
    }
}
