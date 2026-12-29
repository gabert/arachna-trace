package com.github.gabert.arachna.trace.review.recording;

import com.github.gabert.arachna.trace.codec.AgentRun;
import com.github.gabert.arachna.trace.processor.ParsedCall;
import com.github.gabert.arachna.trace.processor.RecordParser;
import com.github.gabert.arachna.trace.recorder.record.RecordReader;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** Does on this computer what the server does in the company: the processor code makes complete calls of the records. */
public final class LocalStore implements RecordStore {

    private final Path directory;
    /** One for each recorded JVM, by its run id. */
    private final Map<String, Run> runs = new HashMap<>();

    public LocalStore(Path directory) {
        this.directory = directory;
    }

    @Override
    public void add(Map<String, String> headers, byte[] records) throws IOException {
        String id = headers.get(AgentRun.Headers.AGENT_RUN_ID);
        Run run = runs.get(id);
        if (run == null) {
            run = new Run(new RecordParser(), CallFile.create(directory, headers.get(AgentRun.Headers.STARTED_AT_MS), id));
            runs.put(id, run);
        }
        for (ParsedCall call : run.parser.parse(RecordReader.readAll(records))) run.file.write(call);
    }

    @Override
    public void finish() throws IOException {
        for (Run run : runs.values()) {
            for (ParsedCall call : run.parser.unfinished()) run.file.write(call);
            run.file.close();
        }
    }

    @Override
    public Recording load() throws IOException {
        return RecordingReader.read(directory);
    }

    private record Run(RecordParser parser, CallFile file) {}
}
