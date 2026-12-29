package com.github.gabert.arachna.trace.server;

import com.github.gabert.arachna.trace.codec.AgentRun;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class RecordHandler extends SimpleChannelInboundHandler<FullHttpRequest> {
    static final String RECORDS_PATH = "/records";

    private static final List<String> AGENT_RUN_HEADER_NAMES = List.of(
            AgentRun.Headers.AGENT_RUN_ID,
            AgentRun.Headers.HOSTNAME,
            AgentRun.Headers.AGENT_VERSION,
            AgentRun.Headers.CODE_VERSION,
            AgentRun.Headers.ENV,
            AgentRun.Headers.PROCESS_PID,
            AgentRun.Headers.STARTED_AT_MS,
            AgentRun.Headers.RUN_ENDED
    );

    private final RecordForwarder forwarder;
    private final byte[] expectedAuthorization;

    /** @param accessToken token that agents must send; empty when none is required */
    public RecordHandler(RecordForwarder forwarder, String accessToken) {
        this.forwarder = forwarder;
        this.expectedAuthorization = accessToken.isEmpty() ? null
                : ("Bearer " + accessToken).getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest request) {
        if (!RECORDS_PATH.equals(request.uri())) {
            sendResponse(ctx, HttpResponseStatus.NOT_FOUND, "Not Found");
            return;
        }

        if (!HttpMethod.POST.equals(request.method())) {
            sendResponse(ctx, HttpResponseStatus.METHOD_NOT_ALLOWED, "Method Not Allowed");
            return;
        }

        if (!isAuthorized(request.headers())) {
            sendResponse(ctx, HttpResponseStatus.UNAUTHORIZED, "Unauthorized, check http_token");
            return;
        }

        byte[] body = new byte[request.content().readableBytes()];
        request.content().readBytes(body);

        forwarder.send(body, extractAgentRunHeaders(request.headers())).whenComplete((taken, tooLarge) -> {
            if (tooLarge != null) {
                sendResponse(ctx, HttpResponseStatus.REQUEST_ENTITY_TOO_LARGE, "Too large");
            } else if (taken) {
                sendResponse(ctx, HttpResponseStatus.OK, "OK");
            } else {
                sendResponse(ctx, HttpResponseStatus.SERVICE_UNAVAILABLE, "Busy, send again");
            }
        });
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        cause.printStackTrace();
        ctx.close();
    }

    private boolean isAuthorized(HttpHeaders httpHeaders) {
        if (expectedAuthorization == null) return true;
        String given = httpHeaders.get(HttpHeaderNames.AUTHORIZATION, "");
        return MessageDigest.isEqual(expectedAuthorization, given.getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, String> extractAgentRunHeaders(HttpHeaders httpHeaders) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String name : AGENT_RUN_HEADER_NAMES) {
            String value = httpHeaders.get(name);
            if (value != null) {
                out.put(name, value);
            }
        }
        return out;
    }

    private static void sendResponse(ChannelHandlerContext ctx, HttpResponseStatus status, String message) {
        ByteBuf content = Unpooled.copiedBuffer(message, StandardCharsets.UTF_8);
        FullHttpResponse response = new DefaultFullHttpResponse(
                HttpVersion.HTTP_1_1, status, content);
        response.headers().set(HttpHeaderNames.CONTENT_TYPE, "text/plain; charset=UTF-8");
        response.headers().setInt(HttpHeaderNames.CONTENT_LENGTH, content.readableBytes());
        // Announced, so that the agent does not send its next batch on a
        // connection that is about to close.
        response.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
        ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
    }
}
