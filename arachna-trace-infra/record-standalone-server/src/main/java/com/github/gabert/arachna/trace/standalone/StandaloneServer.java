package com.github.gabert.arachna.trace.standalone;

import com.github.gabert.arachna.trace.config.ConfigLoader;
import com.github.gabert.arachna.trace.processor.ProcessorConfig;
import com.github.gabert.arachna.trace.processor.RecordIntake;
import com.github.gabert.arachna.trace.processor.RecordProcessorServer;
import com.github.gabert.arachna.trace.reviews.ReviewServer;
import com.github.gabert.arachna.trace.server.RecordCollectorServer;
import com.github.gabert.arachna.trace.server.ServerConfig;

/**
 * Everything for a small company in one process: collector, processor and
 * review server. There is no Kafka between them; the stored rows are the same
 * as in the cloud setup.
 */
public final class StandaloneServer {

    private StandaloneServer() {}

    public static void main(String[] args) throws Exception {
        RecordIntake intake = new RecordIntake(RecordProcessorServer.createSink(ProcessorConfig.load(args)));
        RecordCollectorServer server = new RecordCollectorServer(ServerConfig.load(args), new DirectForwarder(intake));

        ReviewServer reviews = new ReviewServer(ConfigLoader.mergeWithFile(ConfigLoader.parseCliArgs(args)));

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            reviews.close();
            server.stop();
        }));

        reviews.start();
        server.start();
        server.awaitStop();
    }
}
