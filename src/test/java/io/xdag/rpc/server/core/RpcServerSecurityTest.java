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

import io.xdag.config.spec.RPCSpec;
import io.xdag.rpc.api.XdagApi;
import io.xdag.rpc.server.handler.RpcSecurityHandler;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Exercises the real Netty JSON-RPC pipeline: authentication, rate limiting, CORS, body limits,
 * malformed parameters and concurrent calls.
 */
public class RpcServerSecurityTest {

    private static final String TOKEN = "test-bearer-token";

    private JsonRpcServer server;
    private XdagApi api;
    private HttpClient client;
    private String endpoint;

    @Before
    public void setUp() throws Exception {
        api = mock(XdagApi.class);
        when(api.xdag_blockNumber()).thenReturn("42");
        when(api.xdag_getBalance(anyString())).thenReturn("1.000000000");
        RPCSpec spec = spec("127.0.0.1", TOKEN, 1000, 1000, 4096, "https://wallet.example");
        server = new JsonRpcServer(spec, api);
        server.start();
        endpoint = "http://127.0.0.1:" + server.getBoundPort() + "/";
        client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    @After
    public void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private static RPCSpec spec(String host, String token, int perSecond, int burst,
                                int maxContentLength, String cors) {
        RPCSpec spec = mock(RPCSpec.class);
        when(spec.getRpcHttpHost()).thenReturn(host);
        when(spec.getRpcHttpPort()).thenReturn(0);
        when(spec.getRpcHttpBossThreads()).thenReturn(1);
        when(spec.getRpcHttpWorkerThreads()).thenReturn(2);
        when(spec.getRpcHttpMaxContentLength()).thenReturn(maxContentLength);
        when(spec.getRpcAuthToken()).thenReturn(token);
        when(spec.getRpcRateLimitPerSecond()).thenReturn(perSecond);
        when(spec.getRpcRateLimitBurst()).thenReturn(burst);
        when(spec.getRpcPersonalRateLimitPerSecond()).thenReturn(1000);
        when(spec.getRpcPersonalRateLimitBurst()).thenReturn(1000);
        when(spec.getRpcHttpCorsOrigins()).thenReturn(cors);
        when(spec.isRpcEnableHttps()).thenReturn(false);
        return spec;
    }

    /**
     * A fresh client per request avoids a Java HttpClient keep-alive race: the server answers with
     * {@code Connection: close}, so a reused pooled connection can be closed before the client
     * writes the next request.
     */
    private static HttpClient newClient() {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    private HttpResponse<String> post(String body, String... headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        for (int i = 0; i + 1 < headers.length; i += 2) {
            builder.header(headers[i], headers[i + 1]);
        }
        return newClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String call(String method, String id) {
        return "{\"jsonrpc\":\"2.0\",\"method\":\"" + method + "\",\"params\":[],\"id\":\"" + id + "\"}";
    }

    @Test
    public void rejectsMissingToken() throws Exception {
        HttpResponse<String> response = post(call("xdag_blockNumber", "1"));
        assertEquals(401, response.statusCode());
        assertEquals("Bearer", response.headers().firstValue("www-authenticate").orElse(""));
        assertTrue(response.body().contains("\"code\":" + RpcSecurityHandler.ERR_UNAUTHORIZED));
        assertFalse(response.body().contains("42"));
    }

    @Test
    public void rejectsWrongToken() throws Exception {
        HttpResponse<String> response = post(call("xdag_blockNumber", "1"),
                "Authorization", "Bearer not-the-token");
        assertEquals(401, response.statusCode());
        assertTrue(response.body().contains("\"code\":" + RpcSecurityHandler.ERR_UNAUTHORIZED));
    }

    @Test
    public void acceptsValidToken() throws Exception {
        HttpResponse<String> response = post(call("xdag_blockNumber", "7"),
                "Authorization", "Bearer " + TOKEN);
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("\"result\":\"42\""));
        assertTrue(response.body().contains("\"id\":7"));
    }

    @Test
    public void rejectsOversizedBody() throws Exception {
        JsonRpcServer small = null;
        try {
            RPCSpec spec = spec("127.0.0.1", TOKEN, 1000, 1000, 256, "");
            small = new JsonRpcServer(spec, api);
            small.start();
            String url = "http://127.0.0.1:" + small.getBoundPort() + "/";
            String big = "{\"jsonrpc\":\"2.0\",\"method\":\"xdag_blockNumber\",\"id\":\"1\",\"params\":[\""
                    + "x".repeat(2048) + "\"]}";
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + TOKEN)
                    .POST(HttpRequest.BodyPublishers.ofString(big, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = newClient().send(request,
                    HttpResponse.BodyHandlers.ofString());
            // The aggregator answers 413 before the JSON-RPC handler sees the body.
            assertEquals(413, response.statusCode());
            assertFalse("an oversized request must not be echoed",
                    response.body().contains("xxxx"));
        } finally {
            if (small != null) {
                small.stop();
            }
        }
    }

    @Test
    public void rejectsMalformedParameters() throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"method\":\"xdag_getBlockByHash\",\"params\":[],\"id\":\"9\"}";
        HttpResponse<String> response = post(body, "Authorization", "Bearer " + TOKEN);
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("\"code\":-32602"));
        assertFalse(response.body().contains("\"result\""));
    }

    @Test
    public void rejectsMalformedJsonWithoutLeakingParserDetails() throws Exception {
        HttpResponse<String> response = post("{ not json }", "Authorization", "Bearer " + TOKEN);
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("\"code\":-32700"));
        assertFalse(response.body().contains("not json"));
    }

    @Test
    public void blocksCrossOriginRequestsUnlessAllowListed() throws Exception {
        HttpResponse<String> blocked = post(call("xdag_blockNumber", "1"),
                "Authorization", "Bearer " + TOKEN,
                "Origin", "https://attacker.example");
        assertEquals(403, blocked.statusCode());

        HttpResponse<String> allowed = post(call("xdag_blockNumber", "2"),
                "Authorization", "Bearer " + TOKEN,
                "Origin", "https://wallet.example");
        assertEquals(200, allowed.statusCode());
        assertEquals("https://wallet.example",
                allowed.headers().firstValue("access-control-allow-origin").orElse(""));
    }

    @Test
    public void limitsRequestRate() throws Exception {
        JsonRpcServer limited = null;
        try {
            RPCSpec spec = spec("127.0.0.1", TOKEN, 1, 1, 4096, "");
            limited = new JsonRpcServer(spec, api);
            limited.start();
            String url = "http://127.0.0.1:" + limited.getBoundPort() + "/";
            HttpResponse<String> first = newClient().send(HttpRequest.newBuilder(URI.create(url))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + TOKEN)
                    .POST(HttpRequest.BodyPublishers.ofString(call("xdag_blockNumber", "1")))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, first.statusCode());

            HttpResponse<String> second = newClient().send(HttpRequest.newBuilder(URI.create(url))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + TOKEN)
                    .POST(HttpRequest.BodyPublishers.ofString(call("xdag_blockNumber", "2")))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(429, second.statusCode());
            assertTrue(second.body().contains("\"code\":" + RpcSecurityHandler.ERR_RATE_LIMITED));
        } finally {
            if (limited != null) {
                limited.stop();
            }
        }
    }

    @Test
    public void limitsPersonalSigningCalls() throws Exception {
        JsonRpcServer limited = null;
        try {
            RPCSpec spec = spec("127.0.0.1", TOKEN, 1000, 1000, 4096, "");
            when(spec.getRpcPersonalRateLimitPerSecond()).thenReturn(1);
            when(spec.getRpcPersonalRateLimitBurst()).thenReturn(2);
            limited = new JsonRpcServer(spec, api);
            limited.start();
            String url = "http://127.0.0.1:" + limited.getBoundPort() + "/";
            String body = "{\"jsonrpc\":\"2.0\",\"method\":\"xdag_personal_deployContract\","
                    + "\"params\":[\"0x600a\"],\"id\":\"1\"}";
            int last = 0;
            for (int i = 0; i < 3; i++) {
                HttpResponse<String> response = newClient().send(HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .header("Authorization", "Bearer " + TOKEN)
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(), HttpResponse.BodyHandlers.ofString());
                last = response.statusCode();
                if (i < 2) {
                    assertEquals(200, last);
                }
            }
            assertEquals(429, last);
        } finally {
            if (limited != null) {
                limited.stop();
            }
        }
    }

    @Test
    public void refusesTlsWithoutCertificates() {
        RPCSpec spec = spec("127.0.0.1", TOKEN, 50, 100, 4096, "");
        when(spec.isRpcEnableHttps()).thenReturn(true);
        when(spec.getRpcHttpsCertFile()).thenReturn("/nonexistent/rpc.crt");
        when(spec.getRpcHttpsKeyFile()).thenReturn("/nonexistent/rpc.key");
        JsonRpcServer tls = new JsonRpcServer(spec, api);
        try {
            tls.start();
            fail("TLS without certificate files must be refused");
        } catch (RuntimeException expected) {
            assertNotNull(expected.getCause());
            assertTrue(expected.getCause().getMessage().contains("TLS"));
        } finally {
            tls.stop();
        }
    }

    @Test
    public void servesConcurrentAuthenticatedCalls() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<HttpResponse<String>>> tasks = new ArrayList<>();
            for (int i = 0; i < 24; i++) {
                String id = Integer.toString(i);
                tasks.add(() -> post(call("xdag_blockNumber", id), "Authorization", "Bearer " + TOKEN));
            }
            List<Future<HttpResponse<String>>> futures = pool.invokeAll(tasks);
            for (int i = 0; i < futures.size(); i++) {
                HttpResponse<String> response = futures.get(i).get();
                assertEquals(200, response.statusCode());
                assertTrue(response.body().contains("\"id\":" + i + ","));
                assertTrue(response.body().contains("\"result\":\"42\""));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void refusesPublicPlaintextBind() throws Exception {
        RPCSpec spec = spec("0.0.0.0", TOKEN, 50, 100, 4096, "");
        JsonRpcServer publicServer = new JsonRpcServer(spec, api);
        try {
            publicServer.start();
            fail("a public bind without TLS must be refused");
        } catch (RuntimeException expected) {
            assertNotNull(expected.getCause());
            assertTrue(expected.getCause() instanceof IllegalStateException);
            assertTrue(expected.getCause().getMessage().contains("TLS"));
        } finally {
            publicServer.stop();
        }
    }
}
