package com.github.gabert.arachna.trace.server;

import com.github.gabert.arachna.trace.codec.AgentRun;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;

public class KafkaRecordForwarder implements RecordForwarder {
    private final KafkaProducer<String, byte[]> producer;
    private final String topic;

    public KafkaRecordForwarder(ServerConfig config) {
        this.topic = config.getKafkaTopic();

        Properties props = new Properties();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, config.getKafkaBootstrapServers());
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        props.put(ProducerConfig.LINGER_MS_CONFIG, 5);
        props.put(ProducerConfig.BATCH_SIZE_CONFIG, 64 * 1024);
        // The sender waits for the result and repeats the batch itself.
        props.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 10_000);
        props.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 20_000);

        props.putAll(config.getKafkaClientSettings());

        this.producer = new KafkaProducer<>(props);
    }

    /**
     * The agent-run headers are copied verbatim onto the Kafka record, so the
     * processor can attribute the body without parsing it. The run id is also
     * the key: all batches of one run go to the same partition and so to the
     * same processor, which pairs the start and the end of each call.
     */
    @Override
    public CompletableFuture<Boolean> send(byte[] rawRecords, Map<String, String> agentHeaders) {
        ProducerRecord<String, byte[]> record = new ProducerRecord<>(
                topic, agentHeaders.get(AgentRun.Headers.AGENT_RUN_ID), rawRecords);
        Headers headers = record.headers();
        for (Map.Entry<String, String> e : agentHeaders.entrySet()) {
            headers.add(e.getKey(), e.getValue().getBytes(StandardCharsets.UTF_8));
        }
        CompletableFuture<Boolean> stored = new CompletableFuture<>();
        producer.send(record, (metadata, exception) -> {
            if (exception != null) {
                System.err.println("[ArachnaTrace] Kafka send failed: " + exception.getMessage());
            }
            if (exception instanceof RecordTooLargeException) stored.completeExceptionally(exception);
            else stored.complete(exception == null);
        });
        return stored;
    }

    @Override
    public void close() {
        producer.flush();
        producer.close();
    }
}
