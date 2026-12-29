package com.github.gabert.arachna.trace.review.report;

import com.github.gabert.arachna.trace.review.run.OldVersion;
import com.github.gabert.arachna.trace.review.run.ReviewException;
import com.github.gabert.arachna.trace.review.run.ReviewedCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Uses real git repositories, because the evidence is only worth something if its commit is right. */
class EvidenceTest {

    @TempDir
    Path temporary;

    private Path repository;
    private Path evidence;
    private Path store;

    @BeforeEach
    void createRepository() throws Exception {
        repository = Files.createDirectory(temporary.toRealPath().resolve("policy-service"));
        evidence = Files.createDirectory(temporary.toRealPath().resolve("review-evidence"));
        store = Files.createDirectory(temporary.toRealPath().resolve("store"));
        git("init", "-q");
        git("config", "user.name", "Reviewer");
        git("config", "user.email", "reviewer@example.invalid");
        git("config", "core.autocrlf", "false");
        write("src/Rate.java", "class Rate { int value = 1; }");
        commit("first");
        git("checkout", "-q", "-b", "feature/INS-1234-renewal-discount");
    }

    @Test
    void keepsEverythingUnderTicketAndYear() throws Exception {
        write("src/Rate.java", "class Rate { int value = 2; }");
        commit("second");

        Path kept = keep(review("r1", null), "INS-1234", "17", true);

        assertEquals(evidence.resolve("policy-service/2026/INS-1234-renewal-discount"), kept);
        assertEquals("page", Files.readString(kept.resolve("review.html")));
        assertEquals("diff", Files.readString(kept.resolve("change.diff")));
        try (ZipFile zip = new ZipFile(kept.resolve("recordings.zip").toFile())) {
            assertEquals("now", new String(zip.getInputStream(zip.getEntry("now/SESSION/main.dft")).readAllBytes(), StandardCharsets.UTF_8));
        }
        ReviewFacts facts = ReviewFacts.read(kept);
        assertEquals("INS-1234", facts.ticket());
        assertEquals("17", facts.pullRequest());
        assertEquals("Reviewer", facts.runBy());
        assertEquals(git("rev-parse", "HEAD"), facts.code().commit());
        assertNotNull(facts.base().commit());
    }

    @Test
    void codeReviewedBeforeTheCommitIsFoundAfterIt() throws Exception {
        write("src/Rate.java", "class Rate { int value = 2; }");
        write("module/src/main/New.java", "class New { }");
        write("notes.txt", "not part of the change");
        Path review = review("r1", null);
        assertNull(ReviewFacts.read(review).code().commit());

        assertThrows(ReviewException.class, () -> keep(review, null, null, false), "not committed yet");

        git("add", "src", "module");
        git("commit", "-q", "-m", "second");
        String commit = git("rev-parse", "HEAD");
        write("src/Rate.java", "class Rate { int value = 3; }");
        commit("third, after the review");

        Path kept = keep(review, null, null, false);
        assertEquals(commit, ReviewFacts.read(kept).code().commit());
        assertFalse(Files.exists(kept.resolve("recordings.zip")));
    }

    @Test
    void refusesCodeThatWasChangedBeforeTheCommit() throws Exception {
        write("src/Rate.java", "class Rate { int value = 2; }");
        Path review = review("r1", null);
        write("src/Rate.java", "class Rate { int value = 3; }");
        commit("something else");

        assertThrows(ReviewException.class, () -> keep(review, "INS-1234", null, true));
        try (var files = Files.list(evidence)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void readingTheCodeLeavesTheRepositoryAsItWas() throws Exception {
        write("src/Rate.java", "class Rate { int value = 2; }");
        write("src/New.java", "class New { }");
        git("add", "src/Rate.java");
        write("src/Rate.java", "class Rate { int value = 3; }");
        String status = git("status", "--porcelain");
        String objects = git("count-objects");

        assertNotNull(ReviewedCode.of(repository).tree());

        assertEquals(status, git("status", "--porcelain"));
        assertEquals(objects, git("count-objects"));
    }

    @Test
    void keepsAReviewOnceAndASecondReviewOfTheTicketNextToIt() throws Exception {
        write("src/Rate.java", "class Rate { int value = 2; }");
        commit("second");
        Path first = review("r1", null);
        keep(first, "INS-1234", null, true);

        assertThrows(ReviewException.class, () -> keep(first, "INS-1234", null, true));
        Path second = keep(review("r2", null), "INS-1234", null, true);
        assertEquals("INS-1234-renewal-discount-2", second.getFileName().toString());
    }

    @Test
    void namesStaySafeAndReadable() throws Exception {
        git("checkout", "-q", "-b", "develop");
        assertEquals("2026-12-29", keptName("r1", null, null, null));
        assertEquals("pr-17", keptName("r2", null, null, "https://example.com/team/policy/pull/17"));
        assertEquals("outside-Zľava-č.-2", keptName("r3", "Zľava: č. 2?", "../../outside", null));
    }

    @Test
    void readsTheTicketFromTheBranchName() throws Exception {
        assertEquals("INS-1234", ReviewFacts.ticketOf(review("r1", null)));
        git("checkout", "-q", "-b", "feature/faster-java-17");
        assertNull(ReviewFacts.ticketOf(review("r2", null)));
    }

    @Test
    void refusesAFolderInsideTheCodeRepository() throws Exception {
        Path inside = Files.createDirectory(repository.resolve("evidence"));
        assertThrows(ReviewException.class, () -> new Evidence(inside).outsideOf(repository));
        assertThrows(ReviewException.class, () -> new Evidence(temporary.resolve("missing")));
    }

    @Test
    void theAddressIsKeptWithoutTheLogin() throws Exception {
        git("remote", "add", "origin", "https://user:secret@example.com/team/policy.git");
        assertEquals("https://example.com/team/policy.git", OldVersion.addressOf(repository));

        Path kept = keep(review("r1", null), "INS-1", null, false);
        assertTrue(kept.startsWith(evidence.resolve("policy")));
        assertFalse(Files.readString(kept.resolve("review.json")).contains("secret"));
    }

    @Test
    void findsTheLastReviewOfThisProject() throws Exception {
        review("20261229-100000-a", null);
        Path last = review("20261229-110000-a", null);
        Path old = Files.createDirectory(store.resolve("20261229-120000-a"));
        Files.writeString(old.resolve("review.html"), "made before review.json existed");

        assertEquals(last, new ReviewStore(store).find(null, repository, repository));
        assertThrows(ReviewException.class, () -> new ReviewStore(store).find(null, repository, repository.resolve("src")));
        assertThrows(ReviewException.class, () -> new ReviewStore(store).find("../store", repository, repository));
        assertThrows(ReviewException.class, () -> keep(old, null, null, true));
    }

    private Path keep(Path review, String ticket, String pullRequest, boolean withRecordings) throws Exception {
        Path collected = Files.createTempDirectory(temporary, "collected");
        Evidence.collect(review, repository, ticket, pullRequest, withRecordings, collected);
        Evidence kept = new Evidence(evidence);
        return kept.folderOf(kept.add(collected));
    }

    private String keptName(String review, String title, String ticket, String pullRequest) throws Exception {
        return keep(review(review, title), ticket, pullRequest, false).getFileName().toString();
    }

    private Path review(String name, String title) throws Exception {
        Path folder = Files.createDirectory(store.resolve(name));
        Files.writeString(folder.resolve("review.html"), "page");
        Files.writeString(folder.resolve("change.diff"), "diff");
        Path recording = Files.createDirectories(folder.resolve("recordings/now/SESSION"));
        Files.writeString(recording.resolve("main.dft"), "now");
        new ReviewFacts(name, title, "2026-12-29T13:09:22+01:00", OldVersion.userOf(repository),
                OldVersion.addressOf(repository), null, ReviewedCode.of(repository), OldVersion.find(repository, null),
                "mvn test", false, null, null, null).write(folder);
        return folder;
    }

    private void write(String file, String text) throws IOException {
        Path path = repository.resolve(file);
        Files.createDirectories(path.getParent());
        Files.writeString(path, text);
    }

    private void commit(String message) throws Exception {
        git("add", "-A");
        git("commit", "-q", "-m", message);
    }

    private String git(String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).directory(repository.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        assertEquals(0, process.waitFor(), output);
        return output;
    }
}
