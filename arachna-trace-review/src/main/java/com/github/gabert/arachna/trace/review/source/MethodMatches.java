package com.github.gabert.arachna.trace.review.source;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Recognises methods that were renamed, moved to another class or given other
 * parameters. Only a method that is gone can match one that is new.
 */
public final class MethodMatches {

    private static final double MIN_SIMILARITY = 0.6;
    private static final int MIN_TOKENS = 8;
    private static final Pattern TOKEN = Pattern.compile("\\w+|[^\\s\\w]");
    private static final Pattern VISIBILITY = Pattern.compile("\\b(public|private|protected) ");

    private final Map<String, String> newKeys = new HashMap<>();
    private final Map<String, String> oldKeys = new HashMap<>();
    private final Set<String> uncertain = new HashSet<>();

    private MethodMatches() {}

    /** @param changed keys from {@link SourceTree#changedSince} */
    public static MethodMatches between(SourceTree oldSource, SourceTree newSource, Set<String> changed) throws IOException {
        List<Candidate> gone = new ArrayList<>();
        List<Candidate> added = new ArrayList<>();
        for (String key : changed) {
            if (key.contains(".<")) continue;
            MethodSource before = oldSource.findExactly(key);
            MethodSource now = newSource.findExactly(key);
            if (now == null && before != null) gone.add(new Candidate(before));
            if (before == null && now != null) added.add(new Candidate(now));
        }
        MethodMatches matches = new MethodMatches();
        matches.pairBest(gone, added);
        return matches;
    }

    /** Key in the new version of a method of the old version. */
    public String newKey(String oldKey) {
        return newKeys.getOrDefault(oldKey, oldKey);
    }

    public String oldKey(String newKey) {
        return oldKeys.getOrDefault(newKey, newKey);
    }

    /** False when the code was changed as well, so that the match is only likely. */
    public boolean isCertain(String newKey) {
        return !uncertain.contains(newKey);
    }

    /** Compares two versions of a method; new names of parameters and of moved or renamed methods do not count. */
    public boolean sameCode(MethodSource before, MethodSource now) {
        if (before == null || now == null) return before == now;
        return SourceTree.sameCode(before, now) || withoutNames(before, true).equals(withoutNames(now, false));
    }

    private void pairBest(List<Candidate> gone, List<Candidate> added) {
        List<Match> all = new ArrayList<>();
        for (Candidate before : gone) {
            for (Candidate now : added) {
                double score = score(before, now);
                if (score > 0) all.add(new Match(before, now, score));
            }
        }
        all.sort(Comparator.comparingDouble((Match match) -> -match.score)
                .thenComparing(match -> match.before.source.key()).thenComparing(match -> match.now.source.key()));
        for (Match match : all) {
            String oldKey = match.before.source.key();
            String newKey = match.now.source.key();
            if (newKeys.containsKey(oldKey) || oldKeys.containsKey(newKey)) continue;
            newKeys.put(oldKey, newKey);
            oldKeys.put(newKey, oldKey);
            boolean ambiguous = all.stream().anyMatch(other -> other != match && other.score == match.score
                    && (other.before == match.before || other.now == match.now));
            boolean sameNameAndClass = match.before.name.equals(match.now.name) && match.before.type.equals(match.now.type);
            if (ambiguous || !sameNameAndClass && !match.before.body.equals(match.now.body)) uncertain.add(newKey);
        }
    }

    /** 0 means no match. A kept name says more than similar code. */
    private static double score(Candidate before, Candidate now) {
        boolean sameName = before.name.equals(now.name);
        boolean sameParameters = before.parameters.equals(now.parameters);
        if (!sameName && !sameParameters) return 0;
        double similarity = similarity(before, now);
        if (sameName && before.type.equals(now.type)) return 3 + similarity;
        if (sameName) return similarity >= MIN_SIMILARITY ? 1 + similarity : 0;
        boolean telling = Math.min(before.size, now.size) >= MIN_TOKENS;
        return telling && similarity >= MIN_SIMILARITY ? similarity : 0;
    }

    /** Share of words and symbols that both bodies have in common, from 0 to 1. */
    private static double similarity(Candidate before, Candidate now) {
        int common = 0;
        for (Map.Entry<String, Integer> token : before.tokens.entrySet()) {
            common += Math.min(token.getValue(), now.tokens.getOrDefault(token.getKey(), 0));
        }
        return before.size + now.size == 0 ? 1 : 2.0 * common / (before.size + now.size);
    }

    private String withoutNames(MethodSource source, boolean old) {
        String text = VISIBILITY.matcher(withoutParameterNames(source)).replaceAll("");
        for (Map.Entry<String, String> match : newKeys.entrySet()) {
            String oldName = nameOf(match.getKey());
            String newName = nameOf(match.getValue());
            String name = old ? oldName : newName;
            if (!text.contains(name + "(")) continue;
            boolean moved = !SourceTree.classOf(match.getKey()).equals(SourceTree.classOf(match.getValue()));
            String owner = moved ? "(?:\\b\\w+\\.)*" : "";
            text = text.replaceAll(owner + "\\b" + Pattern.quote(name) + "\\(", Matcher.quoteReplacement(newName + "("));
        }
        return text;
    }

    /** Leaves fields and methods of the same name alone: {@code this.premium} is not the parameter. */
    private static String withoutParameterNames(MethodSource source) {
        String text = source.canonical();
        for (int i = 0; i < source.parameters().size(); i++) {
            text = text.replaceAll("(?<![.\\w])" + Pattern.quote(source.parameters().get(i)) + "\\b(?!\\()", "#" + i);
        }
        return text;
    }

    static String nameOf(String key) {
        return key.substring(SourceTree.classOf(key).length() + 1, key.indexOf('('));
    }

    private record Match(Candidate before, Candidate now, double score) {}

    private static final class Candidate {
        final MethodSource source;
        final String type;
        final String name;
        final String parameters;
        final String body;
        final Map<String, Integer> tokens = new HashMap<>();
        int size;

        Candidate(MethodSource source) {
            this.source = source;
            this.type = SourceTree.classOf(source.key());
            this.name = nameOf(source.key());
            this.parameters = source.key().substring(source.key().indexOf('('));
            String text = withoutParameterNames(source);
            int start = text.indexOf('{');
            this.body = start < 0 ? "" : text.substring(start);
            Matcher matcher = TOKEN.matcher(body);
            while (matcher.find()) {
                tokens.merge(matcher.group(), 1, Integer::sum);
                size++;
            }
        }
    }
}
