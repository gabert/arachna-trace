package com.github.gabert.arachna.trace.review;

import com.github.gabert.arachna.trace.review.recording.LiveCalls;
import com.github.gabert.arachna.trace.review.report.RunStore.Stored;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Works with a real program and the real agent. */
class WorkbenchTest {

    private static final String PROGRAM = """
            package a;
            public class App {
                public static void main(String[] none) throws Exception {
                    System.out.println("ready");
                    for (int i = 0; ; i++) { new App().click(i); Thread.sleep(50); }
                }
                int click(int number) { return price(100); }
                int price(int base) { return base + 1; }
            }
            """;

    @TempDir
    Path project;
    @TempDir
    Path home;

    @Test
    void logsPartsOfARunningProgramAndComparesThem() throws Exception {
        write(PROGRAM);
        new ProcessBuilder("git", "init", "-q").directory(project.toFile()).start().waitFor();
        ReviewOptions options = new ReviewOptions(new String[] {"--project", project.toString()});
        try (Workbench work = new Workbench(options, home)) {
            assertEquals("", work.command());
            work.startApplication("javac -g -d out src/main/java/a/App.java && java -cp out a.App");
            log(work, "first");
            log(work, "");
            List<Stored> runs = work.runs();
            assertEquals(List.of("first", ""), runs.stream().map(stored -> stored.run().name()).toList());
            assertEquals("Step", runs.get(0).run().requests().get(0).name());
            assertTrue(runs.get(0).run().requests().get(0).sequence() < runs.get(1).run().requests().get(0).sequence());

            assertEquals(0, work.filesChangedSinceStart());
            write(PROGRAM.replace("base + 1", "base + 2"));
            assertEquals(1, work.filesChangedSinceStart());
            work.stopApplication();
            assertNull(work.application());
            work.startApplication(work.command());
            log(work, "after");
            work.stopApplication();

            runs = work.runs();
            Path review = work.compare(runs.get(0), runs.get(2));
            assertEquals(work.pageOf(review), URI.create(send(work.pageOf(review) + "compare", "{\"before\":\"" + runs.get(0).folder().getFileName()
                    + "\",\"now\":\"" + runs.get(2).folder().getFileName() + "\"}")), "the cockpit compared them already");
            work.delete(runs.get(0));
            String page = Files.readString(review.resolve("review.html"));
            assertTrue(page.contains("first \u2192 after"));
            assertTrue(page.contains("\"names\":{\"b\":{\"1\":\"Step\"},\"a\":{\"1\":\"Step\"}}"));
            assertTrue(page.contains("\"checkpoints\":{\"b\":[{\"n\":"));
            assertTrue(page.contains("\"start\":true"), "the changed method gave another result");
            assertTrue(Files.readString(review.resolve("change.diff")).contains("+    int price(int base) { return base + 2; }"));
            assertEquals(List.of(review), work.reviews());
            comparesOnThePage(work, review);
            assertEquals(2, work.runs().size());
            work.deleteReview(review);
            assertFalse(Files.exists(review));
        }
        try (Workbench later = new Workbench(options, home)) {
            assertTrue(later.command().startsWith("javac"), "the command is remembered");
        }
    }

    /** The page compares the two runs that are left, and names one of them. */
    private static void comparesOnThePage(Workbench work, Path review) throws Exception {
        String before = work.runs().get(0).folder().getFileName().toString();
        String now = work.runs().get(1).folder().getFileName().toString();
        String wanted = "{\"before\":\"" + before + "\",\"now\":\"" + now + "\"}";
        URI page = work.pageOf(review);
        String other = send(page + "compare", wanted);
        assertTrue(send(other, null).contains("\"start\":true"));
        assertEquals(other, send(page + "compare", wanted), "it exists already");
        String sessions = work.sessionsPage().toString();
        assertTrue(send(sessions, null).contains(before));
        assertFalse(send(sessions, null).contains("\"compared\":"), "nothing is compared before two sessions are selected");
        assertEquals(other, send(sessions + "compare", wanted));
        assertEquals(2, work.reviews().size());
        send(other + "name-run", "{\"id\":\"" + before + "\",\"text\":\"Old price\"}");
        send(other + "name", "{\"before\":2,\"text\":\"Second\"}");
        assertEquals("Old price", work.runs().get(0).run().name());
        assertEquals("Second", work.runs().get(0).run().requests().get(1).name());
        assertTrue(work.wasChangedOnPage());
        assertFalse(work.wasChangedOnPage());
        work.deleteReview(work.reviews().stream().filter(folder -> !folder.equals(review)).findFirst().orElseThrow());
        assertEquals(List.of(review), work.reviews());
    }

    private static String send(String address, String content) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(address));
        if (content != null) request.POST(HttpRequest.BodyPublishers.ofString(content));
        HttpResponse<String> answer = HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, answer.statusCode(), answer.body());
        return answer.body();
    }

    private static void log(Workbench work, String name) throws Exception {
        waitForTheProgram(work);
        work.startLogging(name);
        for (int i = 0; i < 200 && work.liveRequests().size() < 3; i++) Thread.sleep(50);
        LiveCalls.Request first = work.liveRequests().get(0);
        work.nameRequest(first, "Step");
        work.addCheckpoint(System.currentTimeMillis(), "Middle");
        assertNull(work.endLogging());
        assertFalse(work.isLogging());
    }

    private static void waitForTheProgram(Workbench work) throws Exception {
        for (int i = 0; i < 400 && !work.application().lastOutput(50).contains("ready"); i++) Thread.sleep(50);
    }

    /** Logging was started before the program, so its main method belongs to it and never ends. */
    @Test
    void endsAlsoWhenARecordedCallNeverDoes() throws Exception {
        write(PROGRAM);
        new ProcessBuilder("git", "init", "-q").directory(project.toFile()).start().waitFor();
        try (Workbench work = new Workbench(new ReviewOptions(new String[] {"--project", project.toString()}), home)) {
            work.startApplication("javac -g -d out src/main/java/a/App.java && java -cp out a.App");
            work.startLogging("");
            waitForTheProgram(work);
            for (int i = 0; i < 200 && work.liveCalls() < 5; i++) Thread.sleep(50);
            assertTrue(work.endLogging().contains("still running"));
            assertEquals(1, work.runs().get(0).run().requests().size());
        }
    }

    private void write(String text) throws Exception {
        Path file = project.resolve("src/main/java/a/App.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }
}
