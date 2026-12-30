package com.github.gabert.arachna.trace.review.report;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.github.gabert.arachna.trace.review.run.OldVersion;
import com.github.gabert.arachna.trace.review.run.ReviewedCode;
import com.github.gabert.arachna.trace.review.run.ReviewException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * The folder where chosen reviews stay for years: {@code <project>/<year>/<ticket and name>/}.
 * It can be a git repository of its own.
 */
public final class Evidence {

    /** One kept review; the first three parts are the names of its folders. */
    public record Kept(String project, String year, String name, ReviewFacts facts) {}

    public static final String CHANGE = "change.diff";
    public static final String RECORDINGS = "recordings.zip";
    /** In the order in which they are stored; a folder without the last one is not a finished copy. */
    public static final List<String> FILES = List.of(ReviewStore.PAGE, CHANGE, RECORDINGS, ReviewFacts.FILE);

    private static final int MAX_NAME = 80;
    /** Branches whose name says nothing about the change. */
    private static final Set<String> GENERAL_BRANCHES = Set.of("main", "master", "develop", "the current commit");

    private final Path root;
    /** Kept reviews never change, so each file is read once. */
    private final Map<Path, ReviewFacts> known = new ConcurrentHashMap<>();

    public Evidence(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) {
            throw new ReviewException("There is no folder " + folder.normalize() + ". Create it first.");
        }
        this.root = folder.toRealPath();
    }

    /** Recorded values must not become part of the code repository. */
    public Evidence outsideOf(Path repository) {
        if (root.startsWith(repository)) {
            throw new ReviewException("The evidence contains recorded values and must not become part of the code repository. "
                    + "Choose a folder outside of " + repository + ".");
        }
        return this;
    }

    /** Copies what has to be kept of a review into an empty folder. */
    public static void collect(Path review, Path repository, String ticket, String pullRequest, boolean withRecordings,
                               Path target) throws IOException, InterruptedException {
        ReviewFacts facts = kept(review, repository, ticket, pullRequest);
        Files.copy(review.resolve(ReviewStore.PAGE), target.resolve(ReviewStore.PAGE));
        Files.copy(review.resolve(CHANGE), target.resolve(CHANGE));
        if (withRecordings) {
            Path recordings = review.resolve("recordings");
            if (!Files.exists(recordings)) {
                throw new ReviewException("The recordings of this review are on the server. Keep it there, or add --without-recordings.");
            }
            Zip.pack(recordings, target.resolve(RECORDINGS));
        }
        facts.write(target);
    }

    /** The same for the server, by the names it expects. The recordings are there already. */
    public static Map<String, Object> collect(Path review, Path repository, String ticket, String pullRequest)
            throws IOException, InterruptedException {
        ReviewFacts facts = kept(review, repository, ticket, pullRequest);
        // The changed files can have any encoding, so the difference is not always valid text.
        String diff = new String(Files.readAllBytes(review.resolve(CHANGE)), StandardCharsets.UTF_8);
        return Map.of("project", projectName(facts), "year", facts.created().substring(0, 4), "name", nameOf(facts),
                "facts", facts, "page", Files.readString(review.resolve(ReviewStore.PAGE)), "diff", diff);
    }

    /** The facts with the commit in which the reviewed code can be found. */
    private static ReviewFacts kept(Path review, Path repository, String ticket, String pullRequest)
            throws IOException, InterruptedException {
        ReviewFacts facts = ReviewFacts.read(review);
        if (facts == null) {
            throw new ReviewException("This review was made by an older version that did not note the commits. Run it again.");
        }
        if (!OldVersion.addressOf(repository).equals(facts.repository())) {
            throw new ReviewException("This review belongs to " + facts.repository() + ". Run keep in that project.");
        }
        ReviewedCode committed = facts.code().withCommits(repository);
        if (!committed.hasCommits()) {
            throw new ReviewException("There is no commit with exactly the code of this review, so nobody could find it later. "
                    + "Commit the code, or run the review again if it has changed since.");
        }
        return facts.kept(committed, ticket, pullRequest);
    }

    /** The place where these files are already kept, or null. */
    public Kept find(Path collected) throws IOException {
        ReviewFacts facts = checked(collected);
        String project = projectName(facts);
        return list().stream().filter(kept -> kept.project().equals(project) && facts.review().equals(kept.facts().review()))
                .findFirst().orElse(null);
    }

    /** Moves the collected files to their place. */
    public synchronized Kept add(Path collected) throws IOException {
        Kept earlier = find(collected);
        if (earlier != null) throw new ReviewException("This review is already kept in " + folderOf(earlier) + ".");
        ReviewFacts facts = checked(collected);
        String project = projectName(facts);
        String year = facts.created().substring(0, 4);
        Path target = createFolder(Files.createDirectories(root.resolve(project).resolve(year)), nameOf(facts));
        for (String file : FILES) {
            if (Files.exists(collected.resolve(file))) Files.move(collected.resolve(file), target.resolve(file));
        }
        return new Kept(project, year, target.getFileName().toString(), facts);
    }

    /** All kept reviews, the newest first. */
    public List<Kept> list() throws IOException {
        List<Kept> all = new ArrayList<>();
        for (Path project : foldersIn(root)) {
            for (Path year : foldersIn(project)) {
                for (Path folder : foldersIn(year)) {
                    ReviewFacts facts = factsOf(folder);
                    if (facts == null) continue;
                    all.add(new Kept(project.getFileName().toString(), year.getFileName().toString(),
                            folder.getFileName().toString(), facts));
                }
            }
        }
        all.sort(Comparator.comparing((Kept kept) -> kept.facts().created()).reversed());
        return all;
    }

    public Path folderOf(Kept kept) {
        return root.resolve(kept.project()).resolve(kept.year()).resolve(kept.name());
    }

    private ReviewFacts factsOf(Path folder) {
        ReviewFacts facts = known.get(folder);
        if (facts != null || !Files.exists(folder.resolve(ReviewFacts.FILE))) return facts;
        try {
            facts = checked(folder);
            known.put(folder, facts);
            return facts;
        } catch (IOException | ReviewException damaged) {
            System.err.println("Not listed: " + folder + " (" + damaged.getMessage() + ")");
            return null;
        }
    }

    /** The facts can come from another computer, and folder names are made of them. */
    private static ReviewFacts checked(Path folder) throws IOException {
        ReviewFacts facts;
        try {
            facts = ReviewFacts.read(folder);
        } catch (JsonProcessingException damaged) {
            throw new ReviewException(ReviewFacts.FILE + " cannot be read.");
        }
        if (facts == null || facts.review() == null || facts.repository() == null || facts.code() == null
                || facts.code().branch() == null || facts.base() == null
                || facts.created() == null || !facts.created().matches("\\d{4}-\\d{2}-\\d{2}T.*")) {
            throw new ReviewException(ReviewFacts.FILE + " is missing or not complete.");
        }
        return facts;
    }

    /** Without hidden ones, such as .git. */
    private static List<Path> foldersIn(Path parent) throws IOException {
        try (Stream<Path> found = Files.list(parent)) {
            return found.filter(path -> !path.getFileName().toString().startsWith(".") && Files.isDirectory(path)).toList();
        }
    }

    private static String projectName(ReviewFacts facts) {
        String address = facts.repository().replaceFirst("(\\.git)?/*$", "");
        String name = fileName(address.substring(Math.max(address.lastIndexOf('/'), address.lastIndexOf(':')) + 1));
        return name.isEmpty() ? "project" : name;
    }

    /** For example INS-1234-renewal-discount; the date when there is nothing better. */
    private static String nameOf(ReviewFacts facts) {
        String ticket = facts.ticket();
        String pullRequest = facts.pullRequest();
        List<String> parts = new ArrayList<>();
        if (ticket != null) parts.add(ticket);
        if (ticket == null && pullRequest != null) parts.add("pr-" + pullRequest.replaceFirst("^.*/(?=\\d+/?$)", ""));
        String branch = facts.code().branch();
        String subject = facts.title() != null ? facts.title()
                : GENERAL_BRANCHES.contains(branch) ? null : branch.substring(branch.lastIndexOf('/') + 1);
        if (subject != null && ticket != null && subject.toLowerCase().startsWith(ticket.toLowerCase())) {
            subject = subject.substring(ticket.length());
        }
        if (parts.isEmpty()) parts.add(facts.created().substring(0, 10));
        if (subject != null) parts.add(subject);
        String name = fileName(String.join("-", parts));
        return name.isEmpty() ? facts.created().substring(0, 10) : name;
    }

    private static String fileName(String text) {
        String name = text.replaceAll("[^\\p{L}\\p{N}._]+", "-").replaceAll("^[-.]+", "");
        return name.substring(0, Math.min(name.length(), MAX_NAME)).replaceAll("[-.]+$", "");
    }

    private static Path createFolder(Path parent, String name) throws IOException {
        for (int i = 1; ; i++) {
            Path folder = parent.resolve(i == 1 ? name : name + "-" + i);
            if (!Files.exists(folder)) return Files.createDirectory(folder);
        }
    }
}
