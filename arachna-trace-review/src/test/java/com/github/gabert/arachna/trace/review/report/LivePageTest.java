package com.github.gabert.arachna.trace.review.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.gabert.arachna.trace.review.RecordingText;
import com.github.gabert.arachna.trace.review.compare.Comparison;
import com.github.gabert.arachna.trace.review.compare.Noise;
import com.github.gabert.arachna.trace.review.recording.Recording;
import com.github.gabert.arachna.trace.review.run.CodeVersion;
import com.github.gabert.arachna.trace.review.report.RunStore.Stored;
import com.github.gabert.arachna.trace.review.run.ReviewException;
import com.github.gabert.arachna.trace.review.run.Scenario;
import com.github.gabert.arachna.trace.review.source.MethodMatches;
import com.github.gabert.arachna.trace.review.source.Modules;
import com.github.gabert.arachna.trace.review.source.SourceTree;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.LongStream;

class LivePageTest {

    @TempDir
    Path folder;
    private Recording before;
    private Recording now;
    private Report report;
    private LivePage page;
    private final List<String> asked = new ArrayList<>();
    private final LivePage.Runs runs = new LivePage.Runs() {
        @Override public List<ShownRun> list() {
            return List.of(new ShownRun("run-1", "2026-12-30 08:00", "Old rules", new CodeVersion("main", null, "")));
        }
        @Override public void name(String id, String name) {
            asked.add("name " + id + " " + name);
        }
        @Override public void nameRequest(String id, long startedAt, long sequence, String name) {
            asked.add("request of " + id + " " + name);
        }
        @Override public URI compare(String before, String now) {
            if (before.equals(now)) throw new ReviewException("Select two different sessions.");
            return URI.create("http://localhost/" + before + "-" + now);
        }
    };

    @BeforeEach
    void start() throws Exception {
        before = requests(3).read(folder.resolve("before"));
        now = requests(2).read(folder.resolve("now"));
        SourceTree source = new SourceTree(Files.createDirectories(folder.resolve("source")));
        MethodMatches matches = MethodMatches.between(source, source, Set.of());
        Noise noise = Noise.byForm(before, now);
        LivePage.Comparer comparer = chosen -> new Comparison(before.roots(), now.roots(), noise, source, source, matches, chosen);

        report = Report.about(null, new CodeVersion("main", "0000000000", "2026-12-30 09:00"), new CodeVersion("feature", null, "2026-12-30 10:00"));
        report.before = report.now = new Scenario.Run(null, null, 0, 0);
        report.changed = Set.of();
        report.noise = noise.values();
        report.matches = matches;
        report.moduleOf = className -> null;
        report.modules = new Modules();
        report.comparison = comparer.compare(List.of());
        page = new LivePage(report, folder, comparer, runs);
    }

    @AfterEach
    void stop() throws Exception {
        page.close();
        before.close();
        now.close();
    }

    @Test
    void onlyTheRunningPageCanBeChanged() throws Exception {
        assertTrue(send("", null).body().contains("\"live\":true"));
        send("name", "{\"text\":\"Renewal\",\"now\":1}");
        assertTrue(saved().contains("\"live\":false"));
    }

    @Test
    void listsAndComparesTheSavedRuns() throws Exception {
        assertTrue(send("", null).body().contains("\"runs\":[{\"id\":\"run-1\",\"time\":\"2026-12-30 08:00\",\"name\":\"Old rules\","));
        assertEquals("http://localhost/run-1-run-2", send("compare", "{\"before\":\"run-1\",\"now\":\"run-2\"}").body());
        HttpResponse<String> same = send("compare", "{\"before\":\"run-1\",\"now\":\"run-1\"}");
        assertEquals(400, same.statusCode());
        assertEquals("Select two different sessions.", same.body());
    }

    @Test
    void namesTheRunsAndTheirRequests() throws Exception {
        report.use(new Stored(folder.resolve("run-1"), marked()), new Stored(folder.resolve("run-2"), marked()));
        assertEquals(200, send("name-run", "{\"id\":\"run-2\",\"text\":\"New rules\"}").statusCode());
        assertEquals(200, send("name", "{\"before\":3,\"text\":\"Renewal\"}").statusCode());
        assertEquals(List.of("name run-2 New rules", "request of run-1 Renewal"), asked);
        assertTrue(saved().contains("\"a\":{\"id\":\"run-2\",\"time\":\"\",\"name\":\"New rules\","));
        assertTrue(saved().contains("\"runs\":[]"), "a saved page knows only its own two runs");
    }

    @Test
    void savesPairsAndNames() throws Exception {
        assertEquals(200, send("name", "{\"before\":3,\"text\":\"Renewal\"}").statusCode());
        assertEquals(200, send("name", "{\"now\":1,\"text\":\"Same step\"}").statusCode());
        assertEquals(200, send("pair", "{\"before\":3,\"now\":1}").statusCode());
        assertTrue(saved().contains("\"names\":{\"b\":{\"3\":\"Renewal\"},\"a\":{\"1\":\"Same step\"}}"));
        assertTrue(comparedWithNew1("3"));

        send("pair", "{\"before\":1,\"now\":1}");
        assertTrue(comparedWithNew1("1"), "a request belongs to one pair only");
        send("name", "{\"before\":3,\"text\":\"\"}");
        assertTrue(saved().contains("\"names\":{\"b\":{},"));
    }

    private boolean comparedWithNew1(String before) throws Exception {
        return saved().matches("(?s).*\"b\":\\{\"n\":" + before + ",[^}]*},\"a\":\\{\"n\":1,.*");
    }

    /** The checkpoint belongs to the moment in the program: here one between two calls of a request, and one between two requests. */
    @Test
    void placesCheckpointsWhereTheyWereSet() throws Exception {
        RecordingText text = new RecordingText().enter("1", null, "a::C.run(int) -> int [public]", "{}")
                .enter("2", "1", "a::C.first() -> void [public]", "{}").enter("3", "1", "a::C.second() -> void [public]", "{}");
        for (String id : List.of("3", "2", "1")) text.leave(id, "VOID", null, null);
        text.enter("4", null, "a::C.run(int) -> int [public]", "{}").leave("4", "VOID", null, null);
        SourceTree source = new SourceTree(folder.resolve("source"));
        try (Recording recording = text.read(folder.resolve("checkpoints"))) {
            report.comparison = new Comparison(recording.roots(), recording.roots(), Noise.byForm(recording, recording), source, source,
                    report.matches, List.of());
            report.use(new Stored(folder.resolve("run-1"), marked(1002, 1003)), new Stored(folder.resolve("run-2"), marked(1003)));
            assertTrue(report.page(true, List.of()).contains("\"compared\":{\"b\":{\"id\":\"run-1\",\"time\":\"\",\"name\":\"old rules\","
                    + "\"version\":{\"name\":\"main\",\"commit\":\"0000000000\",\"time\":\"2026-12-30 09:00\",\"modules\":{}}},"));
            assertTrue(report.page(true, List.of()).contains("\"checkpoints\":{\"b\":[{\"n\":2,\"name\":\"at 1002\",\"row\":2},{\"n\":2,\"name\":\"at 1003\"}],"
                    + "\"a\":[{\"n\":2,\"name\":\"at 1003\"}]}"));
        }
    }

    /** A module got its own repository between the two runs. The commit of the project is not one of that repository. */
    @Test
    void showsACommitOnlyForTheRepositoryItIsIn() throws Exception {
        Report split = Report.about(null, new CodeVersion("main", "1111111111", ""),
                new CodeVersion("main", "2222222222", "", Map.of("tariff", new CodeVersion("rates", "3333333333", ""))));
        split.before = split.now = report.before;
        split.changed = Set.of();
        split.noise = Set.of();
        split.matches = report.matches;
        split.moduleOf = report.moduleOf;
        split.modules = report.modules;
        split.comparison = report.comparison;
        split.projectModules = Set.of("shop/", "tariff/");

        assertTrue(split.page(true, List.of()).contains("\"repositories\":["
                + "{\"folder\":\"\",\"modules\":[\"shop\"],\"b\":{\"name\":\"main\",\"commit\":\"1111111111\",\"time\":\"\"},"
                + "\"a\":{\"name\":\"main\",\"commit\":\"2222222222\",\"time\":\"\"}},"
                + "{\"folder\":\"tariff\",\"modules\":[\"tariff\"],\"a\":{\"name\":\"rates\",\"commit\":\"3333333333\",\"time\":\"\"}}]"));
    }

    private static SavedRun marked(long... times) {
        return new SavedRun("", "old rules", "", null, "", true, 0, 0, List.of(), List.of(),
                LongStream.of(times).mapToObj(time -> new SavedRun.Checkpoint(time, "at " + time)).toList());
    }

    @Test
    void refusesWhatDoesNotExist() throws Exception {
        assertEquals(400, send("pair", "{\"before\":9,\"now\":1}").statusCode());
        assertEquals(400, send("name", "{\"text\":\"x\",\"now\":3}").statusCode());
        assertEquals(404, send("other", "{}").statusCode());
        assertEquals(404, HttpClient.newHttpClient().send(HttpRequest.newBuilder(page.address().resolve("/")).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertFalse(Files.exists(folder.resolve("review.html")), "nothing was changed");
    }

    private HttpResponse<String> send(String action, String content) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(page.address() + action));
        if (content != null) request.POST(HttpRequest.BodyPublishers.ofString(content));
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String saved() throws Exception {
        return Files.readString(folder.resolve("review.html"));
    }

    private static RecordingText requests(int count) {
        RecordingText text = new RecordingText();
        for (int i = 1; i <= count; i++) {
            text.enter(String.valueOf(i), null, "a::C.run(int) -> int [public]", "{\"x\":5}").leave(String.valueOf(i), "VALUE", "6", null);
        }
        return text;
    }
}
