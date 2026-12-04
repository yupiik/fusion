/*
 * Copyright (c) 2022 - present - Yupiik SAS - https://www.yupiik.com
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package io.yupiik.fusion.socks5.bridge.api;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static java.util.Objects.requireNonNull;
import static java.util.stream.Collectors.toMap;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class BridgeOrigin implements AutoCloseable {
    record Request(String path, Map<String, List<String>> headers, byte[] body) {
        String header(final String name) {
            return headers.entrySet().stream().filter(it -> it.getKey().equalsIgnoreCase(name))
                    .flatMap(it -> it.getValue().stream()).findFirst().orElse(null);
        }
    }

    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final BlockingQueue<Request> requests = new LinkedBlockingQueue<>();
    private final CountDownLatch streaming = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final boolean tls;

    BridgeOrigin(final boolean tls) throws Exception {
        this.tls = tls;
        final var address = new InetSocketAddress("127.0.0.1", 0);
        if (tls) {
            final var https = HttpsServer.create(address, 0);
            https.setHttpsConfigurator(new HttpsConfigurator(serverContext()));
            server = https;
        } else {
            server = HttpServer.create(address, 0);
        }
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        server.start();
    }

    URI uri(final String hostname, final String path) {
        return URI.create((tls ? "https" : "http") + "://" + hostname + ':' + port() + path);
    }

    int port() {
        return server.getAddress().getPort();
    }

    int requestCount() {
        return requests.size();
    }

    Request request() throws InterruptedException {
        final var request = requests.poll(10, TimeUnit.SECONDS);
        assertTrue(request != null, "Origin did not receive a request");
        return request;
    }

    void awaitStreaming() throws InterruptedException {
        assertTrue(streaming.await(10, TimeUnit.SECONDS), "Origin did not begin streaming");
    }

    void release() {
        release.countDown();
    }

    private void handle(final HttpExchange exchange) throws IOException {
        try (exchange) {
            final var body = exchange.getRequestBody().readAllBytes();
            requests.add(new Request(exchange.getRequestURI().getPath(), exchange.getRequestHeaders().entrySet()
                    .stream().collect(toMap(Map.Entry::getKey, it -> List.copyOf(it.getValue()))), body));
            exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
            // Zero requests chunked transfer encoding, not an empty response.
            exchange.sendResponseHeaders(200, 0);
            final var out = exchange.getResponseBody();
            if (exchange.getRequestURI().getPath().equals("/stream")) {
                out.write("first-".getBytes(StandardCharsets.US_ASCII));
                out.flush();
                streaming.countDown();
                try {
                    if (!release.await(15, TimeUnit.SECONDS)) {
                        throw new IOException("Test never released streaming response");
                    }
                } catch (final InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
                out.write("last".getBytes(StandardCharsets.US_ASCII));
            } else if (body.length > 0) {
                for (int offset = 0; offset < body.length; offset += 4096) {
                    out.write(body, offset, Math.min(4096, body.length - offset));
                    out.flush();
                }
            } else {
                out.write("through-socks".getBytes(StandardCharsets.US_ASCII));
            }
        }
    }

    static SSLContext serverContext() throws Exception {
        final var store = store();
        final var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store, "changeit".toCharArray());
        final var context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), null, null);
        return context;
    }

    static SSLContext clientContext() throws Exception {
        final var certificate = (X509Certificate) store().getCertificate("localhost");
        // This is the existing Kubernetes test identity. It is expired, so pin that exact
        // certificate rather than disable TLS globally or trust arbitrary certificates.
        final var context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[]{new X509TrustManager() {
            @Override
            public void checkClientTrusted(final X509Certificate[] chain, final String authType) throws CertificateException {
                checkServerTrusted(chain, authType);
            }

            @Override
            public void checkServerTrusted(final X509Certificate[] chain, final String authType) throws CertificateException {
                if (chain.length != 1 || !Arrays.equals(certificate.getEncoded(), chain[0].getEncoded())) {
                    throw new CertificateException("Unexpected test server certificate");
                }
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[]{certificate};
            }
        }}, null);
        return context;
    }

    private static KeyStore store() throws Exception {
        final var store = KeyStore.getInstance("PKCS12");
        try (final var input = requireNonNull(BridgeOrigin.class.getResourceAsStream("/localhost.p12"))) {
            store.load(input, "changeit".toCharArray());
        }
        return store;
    }

    @Override
    public void close() throws InterruptedException {
        release();
        server.stop(0);
        executor.shutdownNow();
        assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS), "Origin workers leaked");
    }
}
