package com.github.gabert.arachna.trace.review.source;

import com.github.gabert.arachna.trace.review.compare.Alignment;
import com.github.gabert.arachna.trace.review.compare.Alignment.Pair;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Everything that differs between two versions of a project, whether it ran or not. A Java file is split
 * into its methods, constructors and fields and into what stands around them, any other file is compared
 * as a whole. Only blank lines and the order of methods in a class do not count.
 */
public final class CodeDiff {

    public enum Kind { ADDED, REMOVED, CHANGED, ONLY_NAMES, ONLY_TEXT, MOVED }

    /** @param sign "-", "+", " ", or "…" where equal lines are left out */
    public record Line(String sign, int before, int now, String text) {}

    /**
     * @param path      the file, in the new version if it is there
     * @param oldPath   the file in the old version; differs for code that was moved
     * @param className class the change belongs to, null for a file that is not Java
     * @param around    true for what stands around the methods of a class
     * @param before    source of a method, constructor or the fields, null where missing
     * @param uncertain the method was probably renamed or moved, but its code changed as well
     * @param lines     null for a binary file
     */
    public record Change(String path, String oldPath, String className, boolean around, MethodSource before, MethodSource now,
                         Kind kind, boolean uncertain, List<Line> lines) {}

    private static final int CONTEXT = 3;
    /** Longer differences are generated files. */
    private static final int MAX_LINES = 2_000;

    /** A method, constructor or the fields of a class in one version of a file. */
    private record Member(String path, MethodSource source, List<Numbered> lines) {}

    private record Numbered(int number, String text) {}

    private final SourceTree oldTree;
    private final SourceTree newTree;
    private final Path oldRoot;
    private final Path newRoot;
    private final List<Change> changes = new ArrayList<>();
    private final Map<String, List<String>> textsBefore = new HashMap<>();
    private final Map<String, List<String>> textsNow = new HashMap<>();

    private CodeDiff(Path oldRoot, Path newRoot) throws IOException {
        this.oldRoot = oldRoot;
        this.newRoot = newRoot;
        this.oldTree = new SourceTree(oldRoot);
        this.newTree = new SourceTree(newRoot);
    }

    /** @param oldFiles files that belong to the version, relative and with forward slashes */
    public static List<Change> between(Path oldRoot, Collection<String> oldFiles, Path newRoot, Collection<String> newFiles) throws IOException {
        CodeDiff diff = new CodeDiff(oldRoot, newRoot);
        List<String> production = new ArrayList<>();
        List<String> tests = new ArrayList<>();
        Set<String> paths = new TreeSet<>(oldFiles);
        paths.addAll(newFiles);
        for (String path : paths) {
            Path before = oldFiles.contains(path) && Files.isRegularFile(oldRoot.resolve(path)) ? oldRoot.resolve(path) : null;
            Path now = newFiles.contains(path) && Files.isRegularFile(newRoot.resolve(path)) ? newRoot.resolve(path) : null;
            if (SourceTree.sameText(before, now)) continue;
            if (before != null) diff.textsBefore.put(path, textOf(before));
            if (now != null) diff.textsNow.put(path, textOf(now));
            if (!path.endsWith(".java")) diff.addFile(path);
            else (SourceTree.isTest(path) ? tests : production).add(path);
        }
        diff.addJava(production);
        diff.addJava(tests);
        return diff.changes;
    }

    /** All files of a folder that contains nothing but one version. */
    public static Set<String> filesIn(Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile).map(file -> root.relativize(file).toString().replace('\\', '/'))
                    .collect(Collectors.toCollection(TreeSet::new));
        }
    }

    private void addFile(String path) {
        List<String> before = textsBefore.get(path);
        List<String> now = textsNow.get(path);
        boolean binary = before != null && before.contains(null) || now != null && now.contains(null);
        changes.add(new Change(path, path, null, false, null, null, kindOf(before, now), false,
                binary ? null : aroundChanges(align(all(before), all(now)))));
    }

    private void addJava(List<String> paths) throws IOException {
        Map<String, List<Member>> gone = new TreeMap<>();
        Map<String, List<Member>> added = new TreeMap<>();
        Set<String> changedKeys = new TreeSet<>();
        List<Pair<Member>> pairs = new ArrayList<>();
        for (String path : paths) {
            Map<String, Member> before = members(path, oldTree, oldRoot, textsBefore);
            Map<String, Member> now = members(path, newTree, newRoot, textsNow);
            addAround(path, before.values(), now.values());
            Set<String> keys = new LinkedHashSet<>(before.keySet());
            keys.addAll(now.keySet());
            for (String key : keys) {
                Member old = before.get(key);
                Member current = now.get(key);
                if (old != null && current != null) {
                    if (textsOf(old).equals(textsOf(current))) continue;
                    pairs.add(new Pair<>(old, current));
                } else {
                    (old != null ? gone : added).computeIfAbsent(key, unused -> new ArrayList<>()).add(old != null ? old : current);
                }
                changedKeys.add(key);
            }
        }
        MethodMatches matches = MethodMatches.between(oldTree, newTree, changedKeys);
        added.forEach((key, members) -> members.forEach(member -> {
            List<Member> old = gone.getOrDefault(matches.oldKey(key), List.of());
            pairs.add(new Pair<>(old.isEmpty() ? null : old.remove(0), member));
        }));
        gone.values().forEach(members -> members.forEach(member -> pairs.add(new Pair<>(member, null))));
        for (Pair<Member> pair : pairs) addMember(pair.before(), pair.now(), matches);
    }

    private void addMember(Member before, Member now, MethodMatches matches) {
        Member any = now != null ? now : before;
        MethodSource old = before == null ? null : before.source;
        MethodSource current = now == null ? null : now.source;
        Kind kind = kindOf(before, now);
        if (kind == Kind.CHANGED && matches.sameCode(old, current)) {
            kind = !SourceTree.sameCode(old, current) ? Kind.ONLY_NAMES : textsOf(before).equals(textsOf(now)) ? Kind.MOVED : Kind.ONLY_TEXT;
        }
        boolean uncertain = before != null && now != null && !old.key().equals(current.key()) && !matches.isCertain(current.key());
        changes.add(new Change(any.path, (before != null ? before : now).path, SourceTree.classOf(any.source.key()), false, old, current, kind, uncertain,
                shortened(align(before == null ? List.of() : before.lines, now == null ? List.of() : now.lines))));
    }

    /** Package, imports, headers of classes and comments that belong to no method. */
    private void addAround(String path, Collection<Member> before, Collection<Member> now) {
        List<Line> lines = align(without(before, all(textsBefore.get(path))), without(now, all(textsNow.get(path))));
        if (lines.stream().allMatch(line -> line.sign.equals(" "))) return;
        changes.add(new Change(path, path, mainClassOf(path), true, null, null, kindOf(textsBefore.get(path), textsNow.get(path)), false, aroundChanges(lines)));
    }

    private static List<Numbered> without(Collection<Member> members, List<Numbered> lines) {
        Set<Integer> known = members.stream().flatMap(member -> member.lines.stream()).map(Numbered::number).collect(Collectors.toSet());
        return lines.stream().filter(line -> !known.contains(line.number) && !line.text.isBlank()).toList();
    }

    private static Kind kindOf(Object before, Object now) {
        return before == null ? Kind.ADDED : now == null ? Kind.REMOVED : Kind.CHANGED;
    }

    private static Map<String, Member> members(String path, SourceTree tree, Path root, Map<String, List<String>> texts) throws IOException {
        Map<String, Member> members = new LinkedHashMap<>();
        List<String> text = texts.get(path);
        if (text == null) return members;
        Map<String, MethodSource> sources = tree.methods(root.resolve(path));
        Set<Integer> code = new HashSet<>();
        for (MethodSource source : sources.values()) code.addAll(source.numbers());
        for (MethodSource source : sources.values()) {
            List<Numbered> lines = withComments(source.numbers(), code, text).stream()
                    .map(number -> new Numbered(number, text.get(number - 1))).toList();
            members.put(source.key(), new Member(path, source, lines));
        }
        return members;
    }

    /** A comment directly above belongs to the method or field. */
    private static Set<Integer> withComments(List<Integer> numbers, Set<Integer> code, List<String> text) {
        Set<Integer> all = new TreeSet<>(numbers);
        for (int number : numbers) {
            boolean inside = false;
            for (int above = number - 1; above > 0 && !code.contains(above); above--) {
                String line = text.get(above - 1).strip();
                if (line.endsWith("*/")) inside = true;
                if (!inside && !line.startsWith("//")) break;
                all.add(above);
                if (line.contains("/*")) inside = false;
            }
        }
        return all;
    }

    private static List<String> textsOf(Member member) {
        return member.lines.stream().map(Numbered::text).toList();
    }

    private static List<Numbered> all(List<String> text) {
        List<Numbered> lines = new ArrayList<>();
        for (int i = 0; text != null && i < text.size(); i++) lines.add(new Numbered(i + 1, text.get(i)));
        return lines;
    }

    private static List<Line> align(List<Numbered> before, List<Numbered> now) {
        return Alignment.align(before, now, Numbered::text).stream().map(pair -> new Line(
                pair.now() == null ? "-" : pair.before() == null ? "+" : " ",
                pair.before() == null ? 0 : pair.before().number, pair.now() == null ? 0 : pair.now().number,
                (pair.now() != null ? pair.now() : pair.before()).text)).toList();
    }

    /** The changed lines with a few equal ones around them. */
    private static List<Line> aroundChanges(List<Line> lines) {
        boolean[] shown = new boolean[lines.size()];
        for (int i = 0; i < shown.length; i++) {
            if (lines.get(i).sign.equals(" ")) continue;
            for (int k = Math.max(0, i - CONTEXT); k <= Math.min(shown.length - 1, i + CONTEXT); k++) shown[k] = true;
        }
        List<Line> result = new ArrayList<>();
        for (int i = 0; i < shown.length; i++) {
            if (shown[i]) result.add(lines.get(i));
            else if (i == 0 || shown[i - 1]) result.add(new Line("…", 0, 0, ""));
        }
        return shortened(result);
    }

    private static List<Line> shortened(List<Line> lines) {
        if (lines.size() <= MAX_LINES) return lines;
        List<Line> result = new ArrayList<>(lines.subList(0, MAX_LINES));
        result.add(new Line("…", 0, 0, lines.size() - MAX_LINES + " more lines"));
        return result;
    }

    /** A single null stands for the content of a binary file. */
    private static List<String> textOf(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        for (int i = 0; i < Math.min(bytes.length, 8_000); i++) {
            if (bytes[i] == 0) {
                List<String> binary = new ArrayList<>();
                binary.add(null);
                return binary;
            }
        }
        return new String(bytes, StandardCharsets.UTF_8).lines().toList();
    }

    private static String mainClassOf(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1).replaceAll("\\.java$", "");
        int sources = path.indexOf("/java/");
        String folder = sources < 0 ? "" : path.substring(sources + "/java/".length(), path.length() - name.length() - ".java".length());
        return folder.replace('/', '.') + name;
    }
}
