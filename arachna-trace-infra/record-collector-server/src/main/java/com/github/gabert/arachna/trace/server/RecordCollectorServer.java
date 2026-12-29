package com.github.gabert.arachna.trace.server;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;

import java.net.InetSocketAddress;

public class RecordCollectorServer {
    private final ServerConfig config;
    private final RecordForwarder forwarder;
    private EventLoopGroup bossGroup;
    private EventLoopGroup workerGroup;
    private Channel serverChannel;

    public RecordCollectorServer(ServerConfig config) {
        this(config, new KafkaRecordForwarder(config));
    }

    public RecordCollectorServer(ServerConfig config, RecordForwarder forwarder) {
        this.config = config;
        this.forwarder = forwarder;
    }

    public void start() throws InterruptedException {
        bossGroup = new NioEventLoopGroup(1);
        workerGroup = new NioEventLoopGroup();

        ServerBootstrap bootstrap = new ServerBootstrap();
        bootstrap.group(bossGroup, workerGroup)
                .channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        ch.pipeline().addLast(
                                new HttpServerCodec(),
                                new HttpObjectAggregator(config.getMaxContentLength()),
                                new RecordHandler(forwarder, config.getAccessToken()));
                    }
                });

        serverChannel = bootstrap.bind(config.getServerPort()).sync().channel();
        System.out.println("RecordCollectorServer started on port " + getPort()
                + (config.getAccessToken().isEmpty() ? ", no access token required" : ", access token required"));
    }

    public int getPort() {
        return ((InetSocketAddress) serverChannel.localAddress()).getPort();
    }

    /** Blocks until the server has been stopped. */
    public void awaitStop() throws InterruptedException {
        serverChannel.closeFuture().sync();
    }

    public void stop() {
        if (serverChannel != null) {
            serverChannel.close();
        }
        if (bossGroup != null) {
            bossGroup.shutdownGracefully().syncUninterruptibly();
        }
        if (workerGroup != null) {
            workerGroup.shutdownGracefully().syncUninterruptibly();
        }
        forwarder.close();
    }

    public static void main(String[] args) throws Exception {
        ServerConfig config = ServerConfig.load(args);
        RecordCollectorServer server = new RecordCollectorServer(config);

        Runtime.getRuntime().addShutdownHook(new Thread(server::stop));

        server.start();
        server.awaitStop();
    }
}
