package com.github.gabert.arachna.trace.agent.recording;

import java.io.File;

/**
 * Turns recording on while a file exists and off while it does not. A file
 * reaches every JVM that a command starts, and needs no network port.
 */
public final class RecordingSwitch {

    private static final long CHECK_EVERY_MILLIS = 100;

    private RecordingSwitch() {}

    /** The state is right when this returns, so nothing is recorded before the first check. */
    public static void follow(File file, RequestRecorder recorder) {
        recorder.setRecording(file.exists());
        Thread thread = new Thread(() -> watch(file, recorder), "arachna-trace-recording-switch");
        thread.setDaemon(true);
        thread.start();
    }

    private static void watch(File file, RequestRecorder recorder) {
        try {
            while (true) {
                Thread.sleep(CHECK_EVERY_MILLIS);
                recorder.setRecording(file.exists());
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }
}
