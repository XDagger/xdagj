/*
 * The MIT License (MIT)
 *
 * Copyright (c) 2020-2030 The XdagJ Developers
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package io.xdag.rpc.server.handler;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.xdag.config.spec.RPCSpec;
import lombok.extern.slf4j.Slf4j;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Authentication and rate limiting for the JSON-RPC HTTP endpoint.
 *
 * <p>When {@code rpc.auth.token} is configured every request must carry a matching
 * {@code Authorization: Bearer <token>} header. Tokens are compared in constant time and repeated
 * failures temporarily lock the source address. Independent of authentication, each source address
 * is limited to a token bucket so that a single client cannot exhaust the RPC thread pool.</p>
 */
@Slf4j
@ChannelHandler.Sharable
public class RpcSecurityHandler extends SimpleChannelInboundHandler<FullHttpRequest> {

    /** Unauthorized: the request did not present a valid bearer token. */
    public static final int ERR_UNAUTHORIZED = -32001;
    /** Rate limited: the source address exceeded its request budget. */
    public static final int ERR_RATE_LIMITED = -32005;

    private static final String BEARER_PREFIX = "bearer ";
    private static final int MAX_TRACKED_CLIENTS = 4096;
    private static final long CLIENT_IDLE_NANOS = 10L * 60L * 1_000_000_000L;
    private static final int MAX_AUTH_FAILURES = 10;
    private static final long AUTH_FAILURE_WINDOW_NANOS = 5L * 60L * 1_000_000_000L;
    private static final long AUTH_LOCKOUT_NANOS = 15L * 60L * 1_000_000_000L;

    private final byte[] expectedToken;
    private final int permitsPerSecond;
    private final int burst;
    private final int personalPermitsPerSecond;
    private final int personalBurst;
    private final Map<String, TokenBucket> buckets = new ConcurrentHashMap<>();
    private final Map<String, TokenBucket> personalBuckets = new ConcurrentHashMap<>();
    private final Map<String, AuthFailures> failures = new ConcurrentHashMap<>();

    public RpcSecurityHandler(RPCSpec rpcSpec) {
        String token = rpcSpec.getRpcAuthToken();
        this.expectedToken = token == null || token.isBlank()
                ? null : token.trim().getBytes(StandardCharsets.UTF_8);
        this.permitsPerSecond = Math.max(1, rpcSpec.getRpcRateLimitPerSecond());
        this.burst = Math.max(this.permitsPerSecond, rpcSpec.getRpcRateLimitBurst());
        this.personalPermitsPerSecond = Math.max(1, rpcSpec.getRpcPersonalRateLimitPerSecond());
        this.personalBurst = Math.max(this.personalPermitsPerSecond,
                rpcSpec.getRpcPersonalRateLimitBurst());
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest request) {
        String client = clientId(ctx);
        long now = System.nanoTime();

        if (isLockedOut(client, now)) {
            reject(ctx, HttpResponseStatus.TOO_MANY_REQUESTS, ERR_RATE_LIMITED,
                    "too many failed authentication attempts; retry later");
            return;
        }
        if (!consume(client, now)) {
            reject(ctx, HttpResponseStatus.TOO_MANY_REQUESTS, ERR_RATE_LIMITED,
                    "request rate limit exceeded");
            return;
        }
        if (expectedToken != null && !hasValidToken(request)) {
            recordFailure(client, now);
            log.warn("Rejected unauthenticated JSON-RPC request from {}", client);
            reject(ctx, HttpResponseStatus.UNAUTHORIZED, ERR_UNAUTHORIZED, "authentication required");
            return;
        }
        // Wallet-signing calls get a much tighter budget: they are the operations that can move
        // funds, and a compromised token should not be able to drain a wallet at full RPC speed.
        if (isPersonalMethod(request) && !consumePersonal(client, now)) {
            recordFailure(client, now);
            log.warn("Rejected personal JSON-RPC call from {}: personal rate limit exceeded", client);
            reject(ctx, HttpResponseStatus.TOO_MANY_REQUESTS, ERR_RATE_LIMITED,
                    "personal RPC rate limit exceeded");
            return;
        }

        ctx.fireChannelRead(request.retain());
    }

    private String clientId(ChannelHandlerContext ctx) {
        SocketAddress remote = ctx.channel().remoteAddress();
        if (remote instanceof InetSocketAddress inet && inet.getAddress() != null) {
            return inet.getAddress().getHostAddress();
        }
        return remote == null ? "unknown" : remote.toString();
    }

    private boolean hasValidToken(FullHttpRequest request) {
        String header = request.headers().get(HttpHeaderNames.AUTHORIZATION);
        if (header == null) {
            return false;
        }
        String value = header.trim();
        if (value.length() <= BEARER_PREFIX.length()
                || !value.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return false;
        }
        byte[] presented = value.substring(BEARER_PREFIX.length()).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expectedToken, presented);
    }

    private boolean consume(String client, long now) {
        evictIdleClients(now);
        TokenBucket bucket = buckets.computeIfAbsent(client,
                key -> new TokenBucket(burst, now));
        return bucket.tryConsume(permitsPerSecond, burst, now);
    }

    private boolean consumePersonal(String client, long now) {
        TokenBucket bucket = personalBuckets.computeIfAbsent(client,
                key -> new TokenBucket(personalBurst, now));
        return bucket.tryConsume(personalPermitsPerSecond, personalBurst, now);
    }

    /**
     * Cheap method classification on the aggregated request body. Only {@code xdag_personal_*} is
     * special-cased; a false positive merely applies the stricter budget.
     */
    private boolean isPersonalMethod(FullHttpRequest request) {
        if (!request.content().isReadable()) {
            return false;
        }
        int length = Math.min(request.content().readableBytes(), 32 * 1024);
        String body = request.content().toString(request.content().readerIndex(), length,
                StandardCharsets.UTF_8);
        return body.contains("xdag_personal_");
    }

    private void evictIdleClients(long now) {
        if (buckets.size() <= MAX_TRACKED_CLIENTS && failures.size() <= MAX_TRACKED_CLIENTS) {
            return;
        }
        personalBuckets.entrySet().removeIf(entry -> now - entry.getValue().lastRefillNanos > CLIENT_IDLE_NANOS);
        Iterator<Map.Entry<String, TokenBucket>> bucketsIt = buckets.entrySet().iterator();
        while (bucketsIt.hasNext() && buckets.size() > MAX_TRACKED_CLIENTS / 2) {
            Map.Entry<String, TokenBucket> entry = bucketsIt.next();
            if (now - entry.getValue().lastRefillNanos > CLIENT_IDLE_NANOS) {
                bucketsIt.remove();
            }
        }
        failures.entrySet().removeIf(entry -> now - entry.getValue().lastFailureNanos > AUTH_LOCKOUT_NANOS);
    }

    private boolean isLockedOut(String client, long now) {
        AuthFailures record = failures.get(client);
        return record != null && record.lockedUntilNanos > now;
    }

    private void recordFailure(String client, long now) {
        failures.compute(client, (key, record) -> {
            if (record == null || now - record.lastFailureNanos > AUTH_FAILURE_WINDOW_NANOS) {
                record = new AuthFailures();
            }
            record.failures++;
            record.lastFailureNanos = now;
            if (record.failures >= MAX_AUTH_FAILURES) {
                record.lockedUntilNanos = now + AUTH_LOCKOUT_NANOS;
                log.warn("Locking out JSON-RPC client {} after {} failed authentications",
                        client, record.failures);
            }
            return record;
        });
    }

    private void reject(ChannelHandlerContext ctx, HttpResponseStatus status, int code, String message) {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":" + code
                + ",\"message\":\"" + message + "\"}}";
        ByteBuf content = Unpooled.copiedBuffer(body, StandardCharsets.UTF_8);
        FullHttpResponse response = new DefaultFullHttpResponse(
                HttpVersion.HTTP_1_1, status, content);
        response.headers()
                .set(HttpHeaderNames.CONTENT_TYPE, "application/json")
                .set(HttpHeaderNames.CONTENT_LENGTH, content.readableBytes())
                .set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE)
                .set(HttpHeaderNames.CACHE_CONTROL, "no-store");
        if (status == HttpResponseStatus.UNAUTHORIZED) {
            response.headers().set(HttpHeaderNames.WWW_AUTHENTICATE, "Bearer");
        }
        ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        log.error("Error in RPC security handler", cause);
        ctx.close();
    }

    private static final class TokenBucket {
        private double tokens;
        private long lastRefillNanos;

        private TokenBucket(int burst, long now) {
            this.tokens = burst;
            this.lastRefillNanos = now;
        }

        private boolean tryConsume(int permitsPerSecond, int burst, long now) {
            double elapsedSeconds = (now - lastRefillNanos) / 1_000_000_000.0d;
            lastRefillNanos = now;
            tokens = Math.min(burst, tokens + elapsedSeconds * permitsPerSecond);
            if (tokens < 1.0d) {
                return false;
            }
            tokens -= 1.0d;
            return true;
        }
    }

    private static final class AuthFailures {
        private int failures;
        private long lastFailureNanos;
        private long lockedUntilNanos;
    }
}
