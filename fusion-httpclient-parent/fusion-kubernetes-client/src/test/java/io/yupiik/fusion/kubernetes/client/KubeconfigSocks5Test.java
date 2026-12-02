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
package io.yupiik.fusion.kubernetes.client;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KubeconfigSocks5Test {
    @ParameterizedTest
    @ValueSource(strings = {"yaml", "json"})
    void forwardsWithRemoteDnsAndSeparateCredentials(final String format, @TempDir final Path work) throws Exception {
        final var received = new CopyOnWriteArrayList<String>();
        final var origin = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        origin.createContext("/", exchange -> {
            try (exchange) {
                received.add(exchange.getRequestHeaders().getFirst("Authorization"));
                received.add(exchange.getRequestHeaders().getFirst("Proxy-Authorization") == null ? "absent" : "leaked");
                final var body = exchange.getRequestURI().toString().getBytes(UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        origin.start();
        try (final var socks = new SocksServer(origin.getAddress().getPort())) {
            final var config = configuration(work, format, "socks5://u%40ser+name:p%3Ass%2Bword@127.0.0.1:" + socks.port())
                    .setTokenEvaluator(() -> "api-token");
            final ProxySelector selector;
            try (final var client = new KubernetesClient(config)) {
                assertTrue(client.authenticator().isEmpty());
                selector = client.proxy().orElseThrow();
                final var listener = (InetSocketAddress) selector.select(URI.create("http://cluster.invalid")).get(0).address();
                assertTrue(listener.getAddress().isLoopbackAddress());
                for (var mode = 0; mode < 3; mode++) {
                    final var request = HttpRequest.newBuilder(URI.create("http://kubernetes.api/watch?stream=true"))
                            .timeout(Duration.ofSeconds(10)).build();
                    final var response = switch (mode) {
                        case 0 -> client.send(request, HttpResponse.BodyHandlers.ofString());
                        case 1 -> client.sendAsync(request, HttpResponse.BodyHandlers.ofString()).get(10, SECONDS);
                        default -> client.sendAsync(request, HttpResponse.BodyHandlers.ofString(), null).get(10, SECONDS);
                    };
                    assertEquals(200, response.statusCode());
                    assertEquals("/watch?stream=true", response.body());
                }
                assertEquals(List.of("cluster.invalid", "cluster.invalid", "cluster.invalid"), socks.destinations);
                assertEquals(List.of("u@ser+name:p:ss+word", "u@ser+name:p:ss+word", "u@ser+name:p:ss+word"), socks.credentials);
                assertEquals(List.of("Bearer api-token", "absent", "Bearer api-token", "absent", "Bearer api-token", "absent"), received);
            }
            assertListenerClosed(selector);
        } finally {
            origin.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"yaml", "json"})
    void customizerAndSuppliedClientRetainPrecedence(final String format, @TempDir final Path work) throws Exception {
        final var override = ProxySelector.of(InetSocketAddress.createUnresolved("override.invalid", 1234));
        final var config = configuration(work, format, "socks5://user:secret@unused.invalid:1080")
                .setClientCustomizer(builder -> builder.proxy(override));
        try (final var client = new KubernetesClient(config)) {
            assertSame(override, client.proxy().orElseThrow());
            assertFalse(client.prepare(HttpRequest.newBuilder(URI.create("http://kubernetes.api/test")).build())
                    .headers().firstValue("Proxy-Authorization").isPresent());
        }
        // Even malformed unused URLs must not affect a supplied client.
        final var supplied = HttpClient.newBuilder().proxy(override).build();
        try (final var client = new KubernetesClient(configuration(work, format, "socks5://user:secret@/invalid").setClient(supplied))) {
            assertSame(override, client.proxy().orElseThrow());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"yaml", "json"})
    void closesStartedBridgeOnConstructionFailure(final String format, @TempDir final Path work) throws Exception {
        final var listener = new AtomicReference<ProxySelector>();
        final var config = configuration(work, format, "socks5://127.0.0.1:1080").setClientCustomizer(builder -> {
            listener.set(builder.build().proxy().orElseThrow());
            listener.get().select(URI.create("https://cluster.invalid"));
            throw new IllegalStateException("customizer failed");
        });
        assertEquals("customizer failed", assertThrows(IllegalStateException.class, () -> new KubernetesClient(config)).getMessage());
        assertNotNull(listener.get());
        assertListenerClosed(listener.get());
    }

    private void assertListenerClosed(final ProxySelector selector) {
        // A recently released ephemeral port can already belong to another parallel test.
        assertThrows(IllegalStateException.class, () -> selector.select(URI.create("http://cluster.invalid")));
    }

    private KubernetesClientConfiguration configuration(final Path work, final String format, final String proxy) throws IOException {
        final var path = work.resolve("socks." + format);
        Files.writeString(path, "json".equals(format) ? """
                {"current-context":"selected",
                 "contexts":[{"name":"selected","context":{"cluster":"selected"}}],
                 "clusters":[{"name":"unused","cluster":{"server":"http://unused.invalid","proxy-url":"http://unused.invalid:3128"}},
                             {"name":"selected","cluster":{"server":"http://cluster.invalid","proxy-url":"%s"}}]}
                """.formatted(proxy) : """
                current-context: selected
                contexts:
                - name: selected
                  context:
                    cluster: selected
                clusters:
                - name: unused
                  cluster:
                    server: http://unused.invalid
                    proxy-url: http://unused.invalid:3128
                - name: selected
                  cluster:
                    server: http://cluster.invalid
                    proxy-url: "%s"
                """.formatted(proxy));
        return new KubernetesClientConfiguration().setKubeconfig(path).setToken("none");
    }

    private static final class SocksServer implements AutoCloseable {
        private final ServerSocket listener;
        private final int originPort;
        private final ExecutorService executor = Executors.newCachedThreadPool();
        private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
        private final List<String> destinations = new CopyOnWriteArrayList<>();
        private final List<String> credentials = new CopyOnWriteArrayList<>();

        private SocksServer(final int originPort) throws IOException {
            this.originPort = originPort;
            listener = new ServerSocket();
            listener.bind(new InetSocketAddress("127.0.0.1", 0));
            executor.submit(() -> {
                while (!listener.isClosed()) {
                    try {
                        final var client = listener.accept();
                        sockets.add(client);
                        executor.submit(() -> serve(client));
                    } catch (final IOException stopped) {
                        return;
                    }
                }
            });
        }

        private int port() {
            return listener.getLocalPort();
        }

        private void serve(final Socket client) {
            try (client; final var upstream = new Socket()) {
                sockets.add(upstream);
                client.setSoTimeout(10000);
                final var input = client.getInputStream();
                final var output = client.getOutputStream();
                if (input.read() != 5) {
                    return;
                }
                input.readNBytes(input.read());
                output.write(new byte[]{5, 2});
                output.flush();
                if (input.read() != 1) {
                    return;
                }
                final var username = new String(input.readNBytes(input.read()), UTF_8);
                final var password = new String(input.readNBytes(input.read()), UTF_8);
                credentials.add(username + ':' + password);
                output.write(new byte[]{1, 0});
                output.flush();
                if (input.read() != 5 || input.read() != 1 || input.read() != 0 || input.read() != 3) {
                    return;
                }
                destinations.add(new String(input.readNBytes(input.read()), UTF_8));
                input.readNBytes(2);
                upstream.connect(new InetSocketAddress("127.0.0.1", originPort), 5000);
                output.write(new byte[]{5, 0, 0, 1, 127, 0, 0, 1, 0, 0});
                output.flush();
                final var upload = executor.submit(() -> {
                    try {
                        input.transferTo(upstream.getOutputStream());
                        upstream.shutdownOutput();
                    } catch (final IOException ignored) {
                        // The client or bridge can cancel and close an exchange.
                    }
                });
                upstream.getInputStream().transferTo(output);
                client.shutdownOutput();
                upload.get(10, SECONDS);
            } catch (final Exception stopped) {
                // Test assertions are on observable requests rather than handler timing.
            } finally {
                sockets.remove(client);
            }
        }

        @Override
        public void close() throws IOException {
            listener.close();
            for (final var socket : sockets) {
                socket.close();
            }
            executor.shutdownNow();
        }
    }
}
