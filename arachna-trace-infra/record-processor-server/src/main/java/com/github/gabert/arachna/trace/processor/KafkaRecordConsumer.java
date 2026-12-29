package com.github.gabert.arachna.trace.processor;

import com.github.gabert.arachna.trace.codec.AgentRun;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;

public class KafkaRecordConsumer implements AutoCloseable {
    private final KafkaConsumer<String, byte[]> consumer;
    private final RecordIntake intake;
    private final AtomicBoolean running = new AtomicBoolean(true);

    public KafkaRecordConsumer(ProcessorConfig config, RecordIntake intake) {
        this.intake = intake;

        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, config.getKafkaBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, config.getKafkaGroupId());
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "true");

        props.putAll(config.getKafkaClientSettings());

        this.consumer = new KafkaConsumer<>(props);
        consumer.subscribe(List.of(config.getKafkaTopic()));
    }

    public void pollLoop() {
        try {
            while (running.get()) {
                ConsumerRecords<String, byte[]> records = consumer.poll(Duration.ofMillis(500));
                for (ConsumerRecord<String, byte[]> record : records) {
                    processRecord(record);
                }
            }
        } catch (WakeupException e) {
            if (running.get()) {
                throw e;
            }
        }
    }

    /** Ends {@link #pollLoop}. The only method that another thread may call. */
    public void shutdown() {
        running.set(false);
        consumer.wakeup();
    }

    @Override
    public void close() {
        consumer.close();
        intake.close();
    }

    private void processRecord(ConsumerRecord<String, byte[]> record) {
        intake.accept(record.value(), name -> headerString(record.headers(), name));
    }

    /** See {@link RecordIntake#agentRun}; {@code null} means the batch is dropped. */
    static AgentRun extractAgentRun(Headers headers) {
        return RecordIntake.agentRun(name -> headerString(headers, name));
    }

    private static String headerString(Headers headers, String name) {
        Header h = headers.lastHeader(name);
        return h != null ? new String(h.value(), StandardCharsets.UTF_8) : null;
    }
}
