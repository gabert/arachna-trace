package com.github.gabert.arachna.trace.review.recording;

import com.github.gabert.arachna.trace.processor.ParsedCall;
import com.github.gabert.arachna.trace.recorder.record.RecordWriter;
import com.github.gabert.arachna.trace.renderer.RecordRenderer;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * The stored calls of one JVM as readable text: one line for each tag, all
 * lines of a call together, an empty line between two calls.
 */
final class CallFile implements AutoCloseable {

    static final String ENDING = ".dft";

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneId.systemDefault());

    private final BufferedWriter writer;

    private CallFile(BufferedWriter writer) {
        this.writer = writer;
    }

    /** The name starts with the time, so that sorting by name gives the order in which the programs started. */
    static CallFile create(Path directory, String startedAtMillis, String run) throws IOException {
        long started = startedAtMillis != null && startedAtMillis.matches("\\d{1,15}") ? Long.parseLong(startedAtMillis) : 0;
        String name = TIME.format(Instant.ofEpochMilli(started)) + "-" + run.replaceAll("[^A-Za-z0-9-]", "") + ENDING;
        BufferedWriter writer = Files.newBufferedWriter(Files.createDirectories(directory).resolve(name), StandardCharsets.UTF_8);
        for (String line : RecordRenderer.render(RecordWriter.version()).lines()) writer.write(line + "\n");
        return new CallFile(writer);
    }

    void write(ParsedCall call) throws IOException {
        boolean finished = !call.returnType().equals(ParsedCall.UNFINISHED);
        writer.write('\n');
        line("TS", call.tsInMillis());
        line("MS", call.signature());
        line("SI", call.sessionId());
        line("TN", call.threadName());
        line("RI", call.requestId());
        line("CL", call.callerLine());
        line("CI", call.callId());
        line("PI", call.parentCallId());
        line("SQ", call.callId() + "|" + call.seq());
        if (call.codeSource() != null) line("CS", call.callId() + "|" + call.codeSource());
        line("TI", call.thisIdRef() != null ? call.thisIdRef() : call.thisJson());
        line("AR", call.argsJson());
        line("AX", call.argsExitJson());
        line("RT", call.returnType());
        line("RE", call.returnJson());
        if (finished) line("TE", call.tsOutMillis());
    }

    @Override
    public void close() throws IOException {
        writer.close();
    }

    private void line(String tag, Object value) throws IOException {
        if (value == null) return;
        writer.write(tag);
        writer.write(';');
        writer.write(value.toString().replace('\n', ' ').replace('\r', ' '));
        writer.write('\n');
    }
}
