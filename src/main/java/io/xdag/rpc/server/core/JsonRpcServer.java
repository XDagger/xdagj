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
package io.xdag.rpc.server.core;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.logging.LogLevel;
import io.netty.handler.logging.LoggingHandler;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.xdag.config.spec.RPCSpec;
import io.xdag.rpc.api.XdagApi;
import io.xdag.rpc.server.handler.CorsHandler;
import io.xdag.rpc.server.handler.JsonRequestHandler;
import io.xdag.rpc.server.handler.JsonRpcHandler;
import io.xdag.rpc.server.handler.JsonRpcRequestHandler;
import io.xdag.rpc.server.handler.RpcSecurityHandler;
import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;

@Slf4j
public class JsonRpcServer {
    private final RPCSpec rpcSpec;
    private final XdagApi xdagApi;
    private Channel channel;
    private EventLoopGroup bossGroup;
    private EventLoopGroup workerGroup;
    private SslContext sslContext;


    public JsonRpcServer(final RPCSpec rpcSpec, final XdagApi xdagApi) {
        this.rpcSpec = rpcSpec;
        this.xdagApi = xdagApi;
    }

    public void start() {
        try {
            // Create request handlers
            List<JsonRpcRequestHandler> handlers = new ArrayList<>();
            handlers.add(new JsonRequestHandler(xdagApi));

            // Refuse to expose an unauthenticated plaintext endpoint on a public interface. The
            // default configuration binds to loopback, so this only affects operators who
            // deliberately widen the bind address.
            validateExposure();

            // Create the TLS context (if HTTPS is enabled)
            if (rpcSpec.isRpcEnableHttps()) {
                File certFile = new File(rpcSpec.getRpcHttpsCertFile());
                File keyFile = new File(rpcSpec.getRpcHttpsKeyFile());
                if (!certFile.isFile() || !keyFile.isFile()) {
                    throw new IllegalStateException("RPC TLS is enabled but the certificate ("
                            + certFile + ") or key (" + keyFile + ") file does not exist");
                }
                sslContext = SslContextBuilder.forServer(certFile, keyFile).build();
            }

            // Sharable handlers are created once: the security handler owns the per-client token
            // buckets, so creating one per channel would reset the rate limit for every connection.
            CorsHandler corsHandler = new CorsHandler(rpcSpec.getRpcHttpCorsOrigins());
            RpcSecurityHandler securityHandler = new RpcSecurityHandler(rpcSpec);
            JsonRpcHandler jsonRpcHandler = new JsonRpcHandler(rpcSpec, handlers);

            // Create event loop groups
            bossGroup = new MultiThreadIoEventLoopGroup(rpcSpec.getRpcHttpBossThreads(),
                NioIoHandler.newFactory());
            workerGroup = new MultiThreadIoEventLoopGroup(rpcSpec.getRpcHttpWorkerThreads(),
                NioIoHandler.newFactory());

            ServerBootstrap b = new ServerBootstrap();
            b.group(bossGroup, workerGroup)
                    .channel(NioServerSocketChannel.class)
                    .handler(new LoggingHandler(LogLevel.INFO))
                    .childOption(ChannelOption.SO_KEEPALIVE, true)
                    .childHandler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(SocketChannel ch) {
                            ChannelPipeline p = ch.pipeline();

                            // TLS
                            if (sslContext != null) {
                                p.addLast(sslContext.newHandler(ch.alloc()));
                            }

                            // HTTP codec
                            p.addLast(new HttpServerCodec());
                            // HTTP message aggregator
                            p.addLast(new HttpObjectAggregator(rpcSpec.getRpcHttpMaxContentLength()));
                            // CORS handler
                            p.addLast(corsHandler);
                            // Authentication and rate limiting
                            p.addLast(securityHandler);
                            // JSON-RPC handler
                            p.addLast(jsonRpcHandler);
                        }
                    });
            String scheme = sslContext == null ? "http" : "https";
            log.info("---------JSON-RPC {} Host:{}, Port:{}, auth:{}, cors:{}", scheme,
                    rpcSpec.getRpcHttpHost(), rpcSpec.getRpcHttpPort(),
                    isAuthEnabled() ? "bearer token" : "disabled",
                    rpcSpec.getRpcHttpCorsOrigins() == null || rpcSpec.getRpcHttpCorsOrigins().isBlank()
                            ? "same-origin only" : rpcSpec.getRpcHttpCorsOrigins());
            channel = b.bind(InetAddress.getByName(rpcSpec.getRpcHttpHost()), rpcSpec.getRpcHttpPort()).sync().channel();
        } catch (Exception e) {
            stop();
            throw new RuntimeException("Failed to start JSON-RPC server", e);
        }
    }

    /**
     * Whether the configured token enables request authentication.
     */
    public boolean isAuthEnabled() {
        String token = rpcSpec.getRpcAuthToken();
        return token != null && !token.isBlank();
    }

    /**
     * Rejects a public bind that would expose an unauthenticated plaintext JSON-RPC endpoint.
     * Loopback binds, TLS endpoints and authenticated endpoints are allowed.
     */
    private void validateExposure() throws java.net.UnknownHostException {
        InetAddress address = InetAddress.getByName(rpcSpec.getRpcHttpHost());
        if (address.isLoopbackAddress()) {
            return;
        }
        if (!rpcSpec.isRpcEnableHttps()) {
            throw new IllegalStateException("Refusing to bind the JSON-RPC server to the public "
                    + "address " + rpcSpec.getRpcHttpHost() + " without TLS. Set rpc.enableHttps "
                    + "with rpc.https.certFile/rpc.https.keyFile, or bind rpc.http.host to 127.0.0.1 "
                    + "and put the node behind an authenticating reverse proxy.");
        }
        if (!isAuthEnabled()) {
            throw new IllegalStateException("Refusing to bind the JSON-RPC server to the public "
                    + "address " + rpcSpec.getRpcHttpHost() + " without rpc.auth.token");
        }
    }

    /**
     * The port the server is actually listening on, or the configured port before startup.
     */
    public int getBoundPort() {
        if (channel != null && channel.localAddress() instanceof InetSocketAddress address) {
            return address.getPort();
        }
        return rpcSpec.getRpcHttpPort();
    }

    public void stop() {
        if (channel != null) {
            channel.close();
            channel = null;
        }
        if (bossGroup != null) {
            bossGroup.shutdownGracefully();
            bossGroup = null;
        }
        if (workerGroup != null) {
            workerGroup.shutdownGracefully();
            workerGroup = null;
        }
        sslContext = null;
    }
}
