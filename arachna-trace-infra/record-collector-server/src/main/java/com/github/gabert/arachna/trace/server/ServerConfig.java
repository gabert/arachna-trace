package com.github.gabert.arachna.trace.server;

import com.github.gabert.arachna.trace.config.ConfigLoader;

import java.io.IOException;
import java.util.Map;

public class ServerConfig {
    private static final int DEFAULT_PORT = 8099;
    private static final int DEFAULT_MAX_CONTENT_LENGTH = 64 * 1024 * 1024;
    private static final String DEFAULT_KAFKA_BOOTSTRAP_SERVERS = "localhost:9092";
    private static final String DEFAULT_KAFKA_TOPIC = "arachna-trace-records";

    private final int serverPort;
    private final int maxContentLength;
    private final String kafkaBootstrapServers;
    private final String kafkaTopic;
    private final Map<String, String> kafkaClientSettings;
    private final String accessToken;

    private ServerConfig(Map<String, String> configMap) {
        this.serverPort = Integer.parseInt(
                configMap.getOrDefault("server_port", String.valueOf(DEFAULT_PORT)));
        this.maxContentLength = Integer.parseInt(
                configMap.getOrDefault("max_content_length", String.valueOf(DEFAULT_MAX_CONTENT_LENGTH)));
        this.kafkaBootstrapServers = configMap.getOrDefault(
                "kafka_bootstrap_servers", DEFAULT_KAFKA_BOOTSTRAP_SERVERS);
        this.kafkaTopic = configMap.getOrDefault(
                "kafka_topic", DEFAULT_KAFKA_TOPIC);
        this.kafkaClientSettings = ConfigLoader.settingsWithPrefix(configMap, "kafka.");
        this.accessToken = configMap.getOrDefault("access_token", "");
    }

    public int getServerPort() {
        return serverPort;
    }

    public int getMaxContentLength() {
        return maxContentLength;
    }

    public String getKafkaBootstrapServers() {
        return kafkaBootstrapServers;
    }

    public String getKafkaTopic() {
        return kafkaTopic;
    }

    /** Settings of the Kafka client itself, such as {@code security.protocol}. */
    public Map<String, String> getKafkaClientSettings() {
        return kafkaClientSettings;
    }

    /** Token that agents must send, or an empty text when none is required. */
    public String getAccessToken() {
        return accessToken;
    }

    public static ServerConfig load(String[] args) throws IOException {
        Map<String, String> argMap = ConfigLoader.parseCliArgs(args);
        return new ServerConfig(ConfigLoader.mergeWithFile(argMap));
    }
}
