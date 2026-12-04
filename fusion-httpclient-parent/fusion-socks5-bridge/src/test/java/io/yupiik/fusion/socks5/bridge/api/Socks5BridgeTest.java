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
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(40)
class Socks5BridgeTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void httpAndHttpsKeepBearerAndProxyCredentialsSeparate(final boolean tls) throws Exception {
        final var credentials = new Socks5Fixture.Credentials("proxy-user", "proxy-secret");
        try (final var origin = new BridgeOrigin(tls);
             final var socks = new Socks5Fixture(credentials, Socks5Fixture.Reply.SUCCESS);
             final var bridge = new Socks5Bridge(socks.uri("proxy-user:proxy-secret"))) {
            final var client = client(bridge);
            final var response = client.send(HttpRequest.newBuilder(origin.uri("localhost", "/resource"))
                    .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer origin-token").build(),
                    HttpResponse.BodyHandlers.ofString());

            assertEquals(200, response.statusCode());
            assertEquals("through-socks", response.body());
            assertEquals(credentials, socks.authentication());
            final var connect = socks.connection();
            assertEquals("localhost", connect.hostname());
            assertEquals(origin.port(), connect.port());
            final var received = origin.request();
            assertEquals("Bearer origin-token", received.header("Authorization"));
            assertNull(received.header("Proxy-Authorization"));
            assertFalse(received.headers().toString().contains("proxy-secret"));
        }
    }

    @Test
    void unresolvedDestinationIsResolvedOnlyBySocksPeer() throws Exception {
        try (final var origin = new BridgeOrigin(false);
             final var socks = new Socks5Fixture(null, Socks5Fixture.Reply.SUCCESS);
             final var bridge = new Socks5Bridge(socks.uri(null))) {
            final var response = client(bridge).send(request(origin.uri("origin-not-in-dns.invalid", "/")),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            assertEquals("through-socks", response.body());
            assertEquals(new Socks5Fixture.Connect(3, "origin-not-in-dns.invalid", origin.port()), socks.connection());
            final var methods = socks.greeting();
            assertTrue(IntStream.range(0, methods.length).anyMatch(index -> methods[index] == 0));
            assertEquals("origin-not-in-dns.invalid:" + origin.port(), origin.request().header("Host"));
        }
    }

    @ParameterizedTest
    @EnumSource(value = Socks5Fixture.Reply.class, names = {"SUCCESS", "IPV6_SUCCESS", "DOMAIN_SUCCESS"})
    void consumesEntireBoundAddressBeforeRelaying(final Socks5Fixture.Reply reply) throws Exception {
        try (final var origin = new BridgeOrigin(false);
             final var socks = new Socks5Fixture(null, reply);
             final var bridge = new Socks5Bridge(socks.uri(null))) {
            assertEquals("through-socks", client(bridge).send(request(origin.uri("localhost", "/")),
                    HttpResponse.BodyHandlers.ofString()).body());
            socks.connection();
        }
    }

    @Test
    void percentDecodesUtf8CredentialsWithoutFormUrlDecodingPlus() throws Exception {
        final var credentials = new Socks5Fixture.Credentials("us+er@\u00e9", "p:a/ss+\u00a3%");
        try (final var origin = new BridgeOrigin(false);
             final var socks = new Socks5Fixture(credentials, Socks5Fixture.Reply.SUCCESS);
             final var bridge = new Socks5Bridge(socks.uri("us+er%40%C3%A9:p%3Aa%2Fss+%C2%A3%25"))) {
            assertEquals(200, client(bridge).send(request(origin.uri("localhost", "/")),
                    HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(credentials, socks.authentication());
        }
    }

    @Test
    void acceptsMaximumRfc1929CredentialByteLengths() throws Exception {
        final var user = "u".repeat(255);
        final var password = "p".repeat(255);
        try (final var origin = new BridgeOrigin(false);
             final var socks = new Socks5Fixture(new Socks5Fixture.Credentials(user, password), Socks5Fixture.Reply.SUCCESS);
             final var bridge = new Socks5Bridge(socks.uri(user + ':' + password))) {
            assertEquals(200, client(bridge).send(request(origin.uri("localhost", "/")),
                    HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(new Socks5Fixture.Credentials(user, password), socks.authentication());
        }
    }

    @Test
    void rejectsCredentialsExceedingEncodedByteLimit() {
        // 128 characters, but 256 UTF-8 bytes: check the wire length, not String.length().
        final var tooLong = "%C3%A9".repeat(128);
        assertSanitizedRejection("socks5://" + tooLong + ":do-not-log-this@localhost:1080", "do-not-log-this");
        assertSanitizedRejection("socks5://user:" + tooLong + "@localhost:1080", tooLong);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://user:do-not-log-this@localhost:1080",
            "socks4://user:do-not-log-this@localhost:1080",
            "socks5://user:do-not-log-this@localhost:0",
            "socks5://user:do-not-log-this@localhost:65536",
            "socks5://user:do-not-log-this@localhost:1080/not-a-proxy-path",
            "socks5://user:do-not-log-this@localhost:1080?query=value",
            "socks5://user:do-not-log-this@localhost:1080#fragment",
            "socks5:///missing-host"
    })
    void validatesProxyUrlWithoutLeakingSecrets(final String uri) {
        assertSanitizedRejection(uri, "do-not-log-this");
    }

    @Test
    void acceptsDefaultPortAndDoesNotConnectEagerly() throws Exception {
        // Do not bind a fixed port (1080); acceptance and laziness are observable without doing so.
        try (final var bridge = new Socks5Bridge(URI.create("socks5://localhost"))) {
            assertNotNull(bridge.proxySelector());
        }
        try (final var socks = new Socks5Fixture(null, Socks5Fixture.Reply.SUCCESS)) {
            final var bridge = new Socks5Bridge(socks.uri(null));
            final var selector = bridge.proxySelector();
            assertNotNull(selector);
            assertEquals(0, socks.accepted(), "Constructing/accessing selector must not connect to SOCKS");
            bridge.close();
            bridge.close();
            assertThrows(Exception.class, () -> {
                // A previously obtained selector must not resurrect a closed bridge.
                final var client = HttpClient.newBuilder().proxy(selector).connectTimeout(Duration.ofSeconds(2)).build();
                client.send(request(URI.create("http://unused.invalid/")), HttpResponse.BodyHandlers.discarding());
            });
            assertEquals(0, socks.accepted(), "Closed bridge started a new SOCKS connection");
        }
    }

    @Test
    void selectorIsLoopbackOnlyAndCloseClosesIdleAcceptedSockets() throws Exception {
        try (final var socks = new Socks5Fixture(null, Socks5Fixture.Reply.SUCCESS);
             final var bridge = new Socks5Bridge(socks.uri(null))) {
            final var selector = bridge.proxySelector();
            final var target = URI.create("http://unused.invalid/");
            final var proxies = selector.select(target);
            assertEquals(1, proxies.size());
            assertEquals(Proxy.Type.HTTP, proxies.get(0).type());
            final var address = (InetSocketAddress) proxies.get(0).address();
            assertTrue(address.getAddress().isLoopbackAddress());
            assertEquals(InetAddress.getLoopbackAddress(), address.getAddress());
            assertTrue(address.getPort() > 0);
            try (final var idle = new Socket()) {
                idle.connect(address, 2_000);
                idle.setSoTimeout(5_000);
                bridge.close();
                try {
                    assertEquals(-1, idle.getInputStream().read(), "Idle accepted socket survived close");
                } catch (final SocketException reset) {
                    // Closing a socket without consuming any bytes can also send a TCP reset.
                }
            }
            assertThrows(IllegalStateException.class, () -> selector.select(target));
            assertEquals(0, socks.accepted(), "Selecting/accepting an idle client must not open SOCKS connections");
        }
    }

    @Test
    void separateBridgesCannotMixCredentials() throws Exception {
        final var first = new Socks5Fixture.Credentials("first", "first-password");
        final var second = new Socks5Fixture.Credentials("second", "second-password");
        try (final var origin = new BridgeOrigin(false);
             final var firstSocks = new Socks5Fixture(first, Socks5Fixture.Reply.SUCCESS);
             final var secondSocks = new Socks5Fixture(second, Socks5Fixture.Reply.SUCCESS);
             final var firstBridge = new Socks5Bridge(firstSocks.uri("first:first-password"));
             final var secondBridge = new Socks5Bridge(secondSocks.uri("second:second-password"))) {
            final var firstResponse = client(firstBridge).sendAsync(request(origin.uri("localhost", "/first")),
                    HttpResponse.BodyHandlers.ofString());
            final var secondResponse = client(secondBridge).sendAsync(request(origin.uri("localhost", "/second")),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, firstResponse.get(10, TimeUnit.SECONDS).statusCode());
            assertEquals(200, secondResponse.get(10, TimeUnit.SECONDS).statusCode());
            assertEquals(first, firstSocks.authentication());
            assertEquals(second, secondSocks.authentication());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void chunkedUploadAndResponsePreserveLargePayload(final boolean tls) throws Exception {
        final var payload = new byte[512 * 1024 + 19];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i * 31 + 17);
        }
        try (final var origin = new BridgeOrigin(tls);
             final var socks = new Socks5Fixture(null, Socks5Fixture.Reply.SUCCESS);
             final var bridge = new Socks5Bridge(socks.uri(null))) {
            final var response = client(bridge).send(HttpRequest.newBuilder(origin.uri("localhost", "/echo"))
                    .timeout(Duration.ofSeconds(15))
                    .POST(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(payload))).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, response.statusCode());
            assertArrayEquals(payload, response.body());
            assertEquals("chunked", response.headers().firstValue("Transfer-Encoding").orElseThrow());
            final var received = origin.request();
            assertEquals("chunked", received.header("Transfer-Encoding"));
            assertArrayEquals(payload, received.body());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void responseBytesArriveBeforeOriginCompletes(final boolean tls) throws Exception {
        try (final var origin = new BridgeOrigin(tls);
             final var socks = new Socks5Fixture(null, Socks5Fixture.Reply.SUCCESS);
             final var bridge = new Socks5Bridge(socks.uri(null))) {
            final var response = client(bridge).sendAsync(request(origin.uri("localhost", "/stream")),
                    HttpResponse.BodyHandlers.ofInputStream()).get(10, TimeUnit.SECONDS);
            try (final var input = response.body()) {
                origin.awaitStreaming();
                // This read must complete while the origin is deliberately blocked, proving no whole-body buffering.
                final var first = CompletableFuture.supplyAsync(() -> {
                    try {
                        return input.readNBytes(6);
                    } catch (final IOException error) {
                        throw new IllegalStateException(error);
                    }
                });
                assertArrayEquals("first-".getBytes(StandardCharsets.US_ASCII), first.get(5, TimeUnit.SECONDS));
                origin.release();
                assertEquals("last", new String(input.readAllBytes(), StandardCharsets.US_ASCII));
            } finally {
                origin.release();
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = Socks5Fixture.Reply.class, names = {
            "REJECT_METHOD", "REJECT_PASSWORD", "CONNECT_REFUSED", "BAD_VERSION",
            "BAD_RESERVED", "BAD_ADDRESS_TYPE", "TRUNCATED"
    })
    void negotiationFailuresNeverReachTheHttpOrigin(final Socks5Fixture.Reply reply) throws Exception {
        final var credentials = new Socks5Fixture.Credentials("user", "secret-that-must-not-escape");
        for (final var tls : new boolean[]{false, true}) {
            try (final var origin = new BridgeOrigin(tls);
                 final var socks = new Socks5Fixture(credentials, reply);
                 final var bridge = new Socks5Bridge(socks.uri("user:secret-that-must-not-escape"))) {
                try {
                    final var response = client(bridge).sendAsync(request(origin.uri("localhost", "/")),
                            HttpResponse.BodyHandlers.ofString()).get(10, TimeUnit.SECONDS);
                    // An HTTP proxy can report a failed upstream as an HTTP gateway error.
                    assertTrue(response.statusCode() >= 500 && response.statusCode() < 600);
                    assertFalse(response.body().contains("secret-that-must-not-escape"));
                } catch (final ExecutionException error) {
                    // A rejected CONNECT or closed connection is surfaced as an IOException by HttpClient.
                    assertTrue(error.getCause() instanceof IOException, () -> "Unexpected failure: " + error);
                    assertFalse(causalMessages(error).contains("secret-that-must-not-escape"));
                }
                socks.awaitDisconnected();
                assertEquals(0, origin.requestCount(), "Failed negotiation reached the origin");
            }
        }
    }

    @Test
    void simultaneousRequestsHaveIndependentTunnelsAndBodies() throws Exception {
        try (final var origin = new BridgeOrigin(false);
             final var socks = new Socks5Fixture(null, Socks5Fixture.Reply.SUCCESS);
             final var bridge = new Socks5Bridge(socks.uri(null))) {
            final var client = client(bridge);
            final var futures = IntStream.range(0, 16).mapToObj(index -> {
                final var body = "request-" + index + '-' + "x".repeat(8192 + index);
                return client.sendAsync(HttpRequest.newBuilder(origin.uri("origin.invalid", "/echo/" + index))
                                .timeout(Duration.ofSeconds(15)).POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                        HttpResponse.BodyHandlers.ofString()).thenAccept(response -> {
                    assertEquals(200, response.statusCode());
                    assertEquals(body, response.body());
                });
            }).toArray(CompletableFuture[]::new);
            CompletableFuture.allOf(futures).get(20, TimeUnit.SECONDS);
            final var paths = new ArrayList<String>();
            for (int i = 0; i < 16; i++) {
                paths.add(origin.request().path());
            }
            assertEquals(16, paths.stream().distinct().count());
        }
    }

    @Test
    void cancellationDuringHandshakeClosesSocksSocket() throws Exception {
        try (final var socks = new Socks5Fixture(null, Socks5Fixture.Reply.HOLD_GREETING);
             final var bridge = new Socks5Bridge(socks.uri(null), Duration.ofSeconds(30), Duration.ofMinutes(1),
                     1, (host, port) -> true)) {
            final var response = client(bridge).sendAsync(request(URI.create("https://localhost:443/")),
                    HttpResponse.BodyHandlers.ofString());
            socks.greeting();
            assertFalse(response.isDone(), "Request completed while SOCKS peer withheld its greeting reply");
            response.cancel(true);
            // JDK cancellation can race its transport completing the future exceptionally;
            // observe request failure and socket closure, not CompletableFuture's winning state.
            response.handle((value, error) -> {
                assertNotNull(error, "Cancelled request completed successfully");
                return null;
            }).get(5, TimeUnit.SECONDS);
            socks.awaitDisconnected();
        }
    }

    @Test
    void closeTerminatesInFlightResponseAndRejectsNewRequests() throws Exception {
        try (final var origin = new BridgeOrigin(false);
             final var socks = new Socks5Fixture(null, Socks5Fixture.Reply.SUCCESS);
             final var bridge = new Socks5Bridge(socks.uri(null))) {
            final var client = client(bridge);
            final var response = client.sendAsync(request(origin.uri("localhost", "/stream")),
                    HttpResponse.BodyHandlers.ofString());
            origin.awaitStreaming();
            bridge.close();
            assertThrows(ExecutionException.class, () -> response.get(10, TimeUnit.SECONDS));
            socks.awaitDisconnected();
            final var accepted = socks.accepted();
            assertThrows(Exception.class, () -> client.send(request(origin.uri("localhost", "/")),
                    HttpResponse.BodyHandlers.discarding()));
            assertEquals(accepted, socks.accepted(), "Closed selector reopened SOCKS resources");
        }
    }

    private HttpClient client(final Socks5Bridge bridge) throws Exception {
        return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5)).sslContext(BridgeOrigin.clientContext())
                .proxy(bridge.proxySelector()).build();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void websocketAndSecureWebsocketAreBidirectional(final boolean tls) throws Exception {
        final var credentials = new Socks5Fixture.Credentials("ws-user", "ws-password");
        try (final var origin = new WebSocketOrigin(tls);
             final var socks = new Socks5Fixture(credentials, Socks5Fixture.Reply.SUCCESS);
             final var bridge = new Socks5Bridge(socks.uri("ws-user:ws-password"))) {
            final var echoed = new CompletableFuture<String>();
            final var received = new StringBuilder();
            final var socket = client(bridge).newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10))
                    .header("Authorization", "Bearer websocket-token")
                    .buildAsync(origin.uri(), new WebSocket.Listener() {
                        @Override
                        public void onOpen(final WebSocket webSocket) {
                            webSocket.request(1);
                        }

                        @Override
                        public CompletionStage<?> onText(final WebSocket webSocket, final CharSequence data, final boolean last) {
                            received.append(data);
                            if (last) {
                                echoed.complete(received.toString());
                            }
                            webSocket.request(1);
                            return null;
                        }

                        @Override
                        public void onError(final WebSocket webSocket, final Throwable error) {
                            echoed.completeExceptionally(error);
                        }
                    }).get(10, TimeUnit.SECONDS);
            try {
                socket.sendText("websocket-through-socks", true).get(10, TimeUnit.SECONDS);
                assertEquals("websocket-through-socks", echoed.get(10, TimeUnit.SECONDS));
                assertEquals("websocket-through-socks", origin.message());
                assertEquals("Bearer websocket-token", origin.headers().get("authorization"));
                assertNull(origin.headers().get("proxy-authorization"));
                assertEquals(credentials, socks.authentication());
                assertEquals("localhost", socks.connection().hostname());
            } finally {
                socket.abort();
            }
        }
    }

    private HttpRequest request(final URI uri) {
        return HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10)).build();
    }

    private void assertSanitizedRejection(final String uri, final String secret) {
        final var error = assertThrows(IllegalArgumentException.class, () -> {
            try (final var ignored = new Socks5Bridge(URI.create(uri))) {
                // Validation must reject before any network access.
            }
        });
        assertFalse(causalMessages(error).contains(secret), "Validation error leaked proxy credentials");
    }

    private String causalMessages(final Throwable error) {
        final var messages = new StringBuilder();
        for (var cause = error; cause != null; cause = cause.getCause()) {
            messages.append(cause.getClass().getName()).append(':').append(cause.getMessage()).append('\n');
        }
        return messages.toString();
    }
}
