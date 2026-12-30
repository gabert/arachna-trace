package com.github.gabert.arachna.trace.review.report;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.github.gabert.arachna.trace.review.recording.LiveCalls;
import com.github.gabert.arachna.trace.review.recording.RecordedRun;
import com.github.gabert.arachna.trace.review.recording.Recording;
import com.github.gabert.arachna.trace.review.run.OldVersion;
import com.github.gabert.arachna.trace.review.run.ReviewException;
import com.github.gabert.arachna.trace.review.run.ReviewedCode;
import com.github.gabert.arachna.trace.review.run.Scenario;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * One logged part of a program's work, with the code that ran. It is kept in a
 * folder of its own until the user deletes it, so any two runs can be compared.
 *
 * @param project     working folder it was recorded in
 * @param name        given by the user, empty when there is none
 * @param created     date and time, for the user
 * @param command     how the program was started
 * @param byHand      true when a person clicked through it
 * @param onServer    recorded JVMs on the server, null when the recordings are on this computer
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SavedRun(String project, String name, String created, ReviewedCode code, String command, boolean byHand,
                       int exitCode, long failedCaptures, List<RecordedRun> onServer,
                       List<Request> requests, List<Checkpoint> checkpoints) {

    /** @param name given by the user, empty when there is none */
    public record Request(long startedAt, long sequence, String name) {}

    /** A mark the user set between two clicks. */
    public record Checkpoint(long time, String name) {}

    /** The name of runs made with the command "before". */
    public static final String BEFORE = "before";
    /** The name of runs made with the command "after". */
    public static final String AFTER = "after";

    /** What is in the folder of a run: the code as it was, the recorded calls and the output of the program. */
    public static final String CODE = "code";
    public static final String RECORDINGS = "recordings";
    public static final String LOG = "output.log";

    private static final String FILE = "run.json";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    /** Every request of the recording is noted, so that it can be shown and named without loading the recording. */
    public static SavedRun of(Scenario.Run run, Path project, String name, ReviewedCode code, String command, boolean byHand,
                              List<RecordedRun> onServer) throws IOException, InterruptedException {
        List<Request> requests;
        try (Recording recording = run.recorded().load()) {
            requests = recording.roots().stream().map(call -> new Request(call.startedAt, call.sequence, "")).toList();
        }
        if (requests.isEmpty()) {
            throw new ReviewException("Nothing was recorded.\n"
                    + "Either the command failed, or the recorded packages are not the ones it uses (--packages),\n"
                    + "or nothing was clicked while logging was on.\nThe output of the program is in " + run.log());
        }
        return new SavedRun(project.toString(), name, LocalDateTime.now().format(TIME), code, command, byHand,
                run.exitCode(), run.failedCaptures(), onServer, requests, List.of());
    }

    public OldVersion.Base base() {
        return base(code);
    }

    private OldVersion.Base base(ReviewedCode version) {
        Map<String, OldVersion.Base> modules = null;
        if (version.modules() != null) {
            modules = new TreeMap<>();
            for (Map.Entry<String, ReviewedCode> module : version.modules().entrySet()) modules.put(module.getKey(), base(module.getValue()));
        }
        return new OldVersion.Base(version.commit(), version.commit() != null ? version.branch() : "the uncommitted code of " + created, modules);
    }

    /** Adds what the user said while the run was logged. */
    public SavedRun with(Map<LiveCalls.Request, String> names, List<Checkpoint> marks) {
        List<Request> named = requests.stream().map(request -> new Request(request.startedAt(), request.sequence(),
                names.getOrDefault(new LiveCalls.Request(request.startedAt(), request.sequence()), ""))).toList();
        return new SavedRun(project, name, created, code, command, byHand, exitCode, failedCaptures, onServer, named, List.copyOf(marks));
    }

    /** Empty when the user gave no name. */
    public String nameByUser() {
        return name.equals(BEFORE) || name.equals(AFTER) ? "" : name;
    }

    public SavedRun named(String newName) {
        return new SavedRun(project, newName, created, code, command, byHand, exitCode, failedCaptures, onServer, requests, checkpoints);
    }

    public SavedRun withRequestNamed(int position, String newName) {
        List<Request> renamed = new ArrayList<>(requests);
        Request request = requests.get(position);
        renamed.set(position, new Request(request.startedAt(), request.sequence(), newName));
        return new SavedRun(project, name, created, code, command, byHand, exitCode, failedCaptures, onServer, renamed, checkpoints);
    }

    public void write(Path folder) throws IOException {
        Files.writeString(folder.resolve(FILE), JSON.writeValueAsString(this) + "\n");
    }

    public static boolean isIn(Path folder) {
        return Files.exists(folder.resolve(FILE));
    }

    public static SavedRun read(Path folder) throws IOException {
        return JSON.readValue(folder.resolve(FILE).toFile(), SavedRun.class);
    }
}
