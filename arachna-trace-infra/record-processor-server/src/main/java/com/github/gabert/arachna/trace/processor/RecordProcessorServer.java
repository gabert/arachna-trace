package com.github.gabert.arachna.trace.processor;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class RecordProcessorServer {
    private static final long STOP_TIMEOUT_SECONDS = 30;

    private final ProcessorConfig config;
    private final CountDownLatch closed = new CountDownLatch(1);
    private volatile KafkaRecordConsumer consumer;

    public RecordProcessorServer(ProcessorConfig config) {
        this.config = config;
    }

    public void start() {
        consumer = new KafkaRecordConsumer(config, new RecordIntake(createSink(config)));

        System.out.println("RecordProcessorServer started — consuming from topic '"
                + config.getKafkaTopic() + "', sink=" + config.getSinkType());

        // The Kafka client belongs to this thread, so it is closed here too.
        try {
            consumer.pollLoop();
        } finally {
            consumer.close();
            closed.countDown();
        }
    }

    public static RecordSink createSink(ProcessorConfig config) {
        return switch (config.getSinkType()) {
            case "logging" -> new LoggingSink();
            case "clickhouse" -> new ClickHouseSink(config);
            default -> throw new IllegalArgumentException(
                    "Unknown sink_type: " + config.getSinkType()
                            + " (expected: clickhouse | logging)");
        };
    }

    /** Ends the poll loop and waits until the calls received so far are stored. */
    public void stop() {
        if (consumer != null) {
            consumer.shutdown();
            try {
                if (!closed.await(STOP_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    System.err.println("[ArachnaTrace] Stopped before all calls were stored");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        System.out.println("RecordProcessorServer stopped.");
    }

    public static void main(String[] args) throws Exception {
        ProcessorConfig config = ProcessorConfig.load(args);
        RecordProcessorServer server = new RecordProcessorServer(config);

        Runtime.getRuntime().addShutdownHook(new Thread(server::stop));

        server.start();
    }
}
