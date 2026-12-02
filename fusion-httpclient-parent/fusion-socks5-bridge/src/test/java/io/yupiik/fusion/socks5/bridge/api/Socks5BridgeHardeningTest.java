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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiPredicate;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(20)
class Socks5BridgeHardeningTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deniedPolicyNeverStartsRemoteHandshake(final boolean connect) throws Exception {
        final var destination = new AtomicReference<String>();
        try (final var socks = new Socks5Fixture(null, Socks5Fixture.Reply.SUCCESS);
             final var bridge = new Socks5Bridge(socks.uri(null), Duration.ofSeconds(2), Duration.ofSeconds(5), 1,
                     (host, port) -> {
                         destination.set(host + ':' + port);
                         return false;
                     })) {
            final var target = "denied.invalid:" + socks.uri(null).getPort();
            final var request = (connect ? "CONNECT " + target : "GET http://" + target + "/") +
                    " HTTP/1.1\r\nHost: " + target + "\r\n\r\n";
            assertStatus(403, exchange(bridge, request));
            assertEquals(target, destination.get());
            assertEquals(0, socks.accepted(), "Denied destination initiated a SOCKS connection");
        }
    }

    @ParameterizedTest
    @MethodSource("invalidConfigurations")
    void rejectsInvalidOverloadArgumentsWithoutLeakingCredentials(final Configuration configuration) {
        final var error = assertThrows(IllegalArgumentException.class, () -> {
            try (final var ignored = new Socks5Bridge(URI.create("socks5://private-user:private-password@localhost"),
                    configuration.connect(), configuration.idle(), configuration.maximum(), configuration.policy())) {
                // A valid instance is closed even when a regression makes this assertion fail.
            }
        });
        assertFalse(error.toString().contains("private-user"));
        assertFalse(error.toString().contains("private-password"));
    }

    private static Stream<Configuration> invalidConfigurations() {
        final var valid = Duration.ofSeconds(2);
        final BiPredicate<String, Integer> allow = (host, port) -> true;
        return Stream.concat(
                Stream.of(null, Duration.ZERO, Duration.ofMillis(-1), Duration.ofNanos(1),
                                Duration.ofMillis((long) Integer.MAX_VALUE + 1), Duration.ofSeconds(Long.MAX_VALUE))
                        .flatMap(duration -> Stream.of(new Configuration(duration, valid, 1, allow),
                                new Configuration(valid, duration, 1, allow))),
                Stream.of(new Configuration(valid, valid, 0, allow),
                        new Configuration(valid, valid, -1, allow),
                        new Configuration(valid, valid, 1025, allow),
                        new Configuration(valid, valid, 1, null)));
    }

    @Test
    void connectPreservesOptimisticTunnelBytes() throws Exception {
        try (final var origin = new BridgeOrigin(false);
             final var socks = new Socks5Fixture(null, Socks5Fixture.Reply.SUCCESS);
             final var bridge = new Socks5Bridge(socks.uri(null));
             final var client = connect(bridge)) {
            final var target = "localhost:" + origin.uri("localhost", "/").getPort();
            client.getOutputStream().write(("CONNECT " + target + " HTTP/1.1\r\nHost: " + target + "\r\n\r\n" +
                    "GET /optimistic HTTP/1.1\r\nHost: " + target + "\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            client.getOutputStream().flush();
            assertStatus(200, readHead(client.getInputStream()));
            assertStatus(200, readHead(client.getInputStream()));
            assertEquals("/optimistic", origin.request().path());
        }
    }

    @Test
    void stalledHandshakeHasBoundedDeadlineAndReleasesAdmission() throws Exception {
        try (final var peer = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
             final var bridge = new Socks5Bridge(URI.create("socks5://127.0.0.1:" + peer.getLocalPort()),
                     Duration.ofMillis(500), Duration.ofSeconds(10), 1, (host, port) -> true)) {
            peer.setSoTimeout(5_000);
            final var executor = Executors.newSingleThreadExecutor();
            try {
                final var server = executor.submit(() -> {
                    try (final var stalled = peer.accept()) {
                        stalled.setSoTimeout(5_000);
                        readGreeting(stalled.getInputStream());
                        assertEquals(-1, stalled.getInputStream().read(), "Handshake deadline did not close remote socket");
                    }
                    try (final var next = peer.accept()) {
                        next.setSoTimeout(5_000);
                        final var input = next.getInputStream();
                        final var output = next.getOutputStream();
                        readGreeting(input);
                        output.write(new byte[]{5, 0});
                        output.flush();
                        assertEquals(5, Socks5Fixture.read(input));
                        assertEquals(1, Socks5Fixture.read(input));
                        assertEquals(0, Socks5Fixture.read(input));
                        assertEquals(3, Socks5Fixture.read(input));
                        final var host = new String(Socks5Fixture.bytes(input, Socks5Fixture.read(input)), StandardCharsets.US_ASCII);
                        assertEquals("subsequent.invalid", host);
                        assertEquals(80, (Socks5Fixture.read(input) << 8) | Socks5Fixture.read(input));
                        output.write(new byte[]{5, 0, 0, 1, 127, 0, 0, 1, 0, 0});
                        output.flush();
                        assertTrue(readHead(input).startsWith("GET / HTTP/1.1\r\n"));
                        output.write("HTTP/1.1 200 OK\r\nContent-Length: 8\r\nConnection: close\r\n\r\nadmitted"
                                .getBytes(StandardCharsets.US_ASCII));
                        output.flush();
                    }
                    return null;
                });
                final long start = System.nanoTime();
                // A deadline may close the local socket before it can emit a gateway response.
                try {
                    final var response = exchange(bridge, "GET http://stalled.invalid/ HTTP/1.1\r\nHost: stalled.invalid\r\n\r\n");
                    assertTrue(response.isEmpty() || response.startsWith("HTTP/1.1 502 "), response);
                } catch (final SocketException closedByDeadline) {
                    // A reset is also a bounded, fail-closed result.
                }
                assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(4), "Handshake exceeded its deadline tolerance");

                // Local close and permit release can race. Retry only transport-level rejection,
                // with a bounded window, and require an actual successful subsequent SOCKS handshake.
                final long retryDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                String response = "";
                while (response.isEmpty() && System.nanoTime() < retryDeadline) {
                    try {
                        response = exchange(bridge, "GET http://subsequent.invalid/ HTTP/1.1\r\nHost: subsequent.invalid\r\n\r\n");
                    } catch (final SocketException admissionStillReleasing) {
                        // Admission rejection can reset a socket with an unread request.
                    }
                    if (response.isEmpty()) {
                        Thread.sleep(10);
                    }
                }
                assertStatus(200, response);
                assertTrue(response.endsWith("admitted"), response);
                server.get(5, TimeUnit.SECONDS);
            } finally {
                peer.close();
                executor.shutdownNow();
                assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS), "Stalled peer worker leaked");
            }
        }
    }

    @Test
    void missingProxyDnsReturnsSanitized502WithoutDirectFallback() throws Exception {
        try (final var origin = new BridgeOrigin(false);
             final var bridge = new Socks5Bridge(URI.create("socks5://private-user:private-password@missing-proxy.invalid"),
                     Duration.ofSeconds(2), Duration.ofSeconds(5), 1, (host, port) -> true)) {
            final var target = origin.uri("127.0.0.1", "/must-not-arrive");
            final var response = exchange(bridge, "GET " + target + " HTTP/1.1\r\nHost: 127.0.0.1:" + origin.port() + "\r\n\r\n");
            assertStatus(502, response);
            for (final var secret : new String[]{"private-user", "private-password", "missing-proxy.invalid", "UnknownHostException"}) {
                assertFalse(response.contains(secret), "Gateway response leaked " + secret);
            }
            assertEquals(0, origin.requestCount(), "Proxy DNS failure fell back to the directly reachable origin");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Content-Length: 1\r\nTransfer-Encoding: chunked\r\n",
            "Transfer-Encoding: chunked\r\nContent-Length: 1\r\n",
            "Content-Length: 1\r\nContent-Length: 1\r\n",
            "Content-Length: 1\r\nContent-Length: 2\r\n",
            "Content-Length: 1, 1\r\n",
            "Content-Length: -1\r\n",
            "Transfer-Encoding: gzip\r\n",
            "Transfer-Encoding: chunked\r\nTransfer-Encoding: chunked\r\n",
            "Connection: content-length\r\nContent-Length: 1\r\n"
    })
    void malformedFramingIsRejectedBeforeSocksConnection(final String headers) throws Exception {
        assertRejectedBeforeSocks("POST http://destination.invalid/ HTTP/1.1\r\nHost: destination.invalid\r\n" + headers + "\r\n");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ftp", "https", "file", "gopher"})
    void unsupportedAbsoluteSchemeIsRejectedBeforeSocksConnection(final String scheme) throws Exception {
        assertRejectedBeforeSocks("GET " + scheme + "://destination.invalid/ HTTP/1.1\r\nHost: destination.invalid\r\n\r\n");
    }

    @Test
    void oversizedHeadersAreRejectedBeforeSocksConnection() throws Exception {
        // Exceed the total header budget with individually modest lines; avoid a write/reset race
        // from sending a single enormous line after the proxy has already rejected it.
        assertRejectedBeforeSocks("GET http://destination.invalid/ HTTP/1.1\r\nHost: destination.invalid\r\n" +
                ("X-Padding: " + "x".repeat(1010) + "\r\n").repeat(65) + "\r\n");
    }

    @Test
    void hostHeaderIsRegeneratedFromAbsoluteRequestTarget() throws Exception {
        try (final var origin = new BridgeOrigin(false);
             final var socks = new Socks5Fixture(null, Socks5Fixture.Reply.SUCCESS);
             final var bridge = new Socks5Bridge(socks.uri(null))) {
            final var response = exchange(bridge, "GET " + origin.uri("destination.invalid", "/") +
                    " HTTP/1.1\r\nHost: different.invalid:" + origin.port() + "\r\n\r\n");
            // RFC 9112, section 3.2.2: proxies ignore Host in absolute-form and regenerate it from the target.
            assertStatus(200, response);
            assertEquals(new Socks5Fixture.Connect(3, "destination.invalid", origin.port()), socks.connection());
            assertEquals("destination.invalid:" + origin.port(), origin.request().header("Host"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Host: \r\n", "Host: destination.invalid\r\nHost: different.invalid\r\n"})
    void missingOrDuplicateHostIsRejected(final String host) throws Exception {
        assertRejectedBeforeSocks("GET http://destination.invalid/ HTTP/1.1\r\n" + host + "\r\n");
    }

    @Test
    void expectContinueArrivesBeforeClientSendsBody() throws Exception {
        final var payload = "body-after-continue".getBytes(StandardCharsets.US_ASCII);
        try (final var origin = new BridgeOrigin(false);
             final var socks = new Socks5Fixture(null, Socks5Fixture.Reply.SUCCESS);
             final var bridge = new Socks5Bridge(socks.uri(null));
             final var client = connect(bridge)) {
            final var output = client.getOutputStream();
            output.write(("POST " + origin.uri("origin.invalid", "/echo") +
                    " HTTP/1.1\r\nHost: origin.invalid:" + origin.port() +
                    "\r\nExpect: 100-continue\r\nContent-Length: " + payload.length + "\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            output.flush();
            final var input = client.getInputStream();
            assertStatus(100, readHead(input));
            output.write(payload);
            output.flush();
            final var response = new String(input.readAllBytes(), StandardCharsets.US_ASCII);
            assertStatus(200, response);
            assertTrue(response.contains("body-after-continue"), response);
            assertArrayEquals(payload, origin.request().body());
            assertEquals(1, socks.accepted());
        }
    }

    private void assertRejectedBeforeSocks(final String request) throws Exception {
        try (final var socks = new Socks5Fixture(null, Socks5Fixture.Reply.SUCCESS);
             final var bridge = new Socks5Bridge(socks.uri(null))) {
            assertStatus(400, exchange(bridge, request));
            assertEquals(0, socks.accepted(), "Invalid HTTP request initiated a SOCKS connection");
        }
    }

    private static Socket connect(final Socks5Bridge bridge) throws IOException {
        final var proxy = bridge.proxySelector().select(URI.create("http://selection.invalid/")).get(0);
        final var socket = new Socket();
        try {
            socket.connect((InetSocketAddress) proxy.address(), 2_000);
            socket.setSoTimeout(5_000);
            return socket;
        } catch (final IOException failure) {
            socket.close();
            throw failure;
        }
    }

    private static String exchange(final Socks5Bridge bridge, final String request) throws IOException {
        try (final var socket = connect(bridge)) {
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
        }
    }

    private static String readHead(final InputStream input) throws IOException {
        final var bytes = new ByteArrayOutputStream();
        while (bytes.size() < 65536) {
            bytes.write(Socks5Fixture.read(input));
            final var head = bytes.toString(StandardCharsets.US_ASCII);
            if (head.endsWith("\r\n\r\n")) {
                return head;
            }
        }
        throw new IOException("Test peer received oversized headers");
    }

    private static void readGreeting(final InputStream input) throws IOException {
        assertEquals(5, Socks5Fixture.read(input));
        final var methods = Socks5Fixture.bytes(input, Socks5Fixture.read(input));
        assertTrue(methods.length > 0);
    }

    private static void assertStatus(final int status, final String response) {
        assertTrue(response.startsWith("HTTP/1.1 " + status + " "), () -> "Expected HTTP " + status + ": " + response);
    }

    private record Configuration(Duration connect, Duration idle, int maximum, BiPredicate<String, Integer> policy) {
    }
}
