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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// A deliberately small RFC 6455 peer, independent of production's HTTP parsing/relay.
final class WebSocketOrigin implements AutoCloseable {
    private final ServerSocket listener;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final CompletableFuture<Map<String, String>> headers = new CompletableFuture<>();
    private final CompletableFuture<String> message = new CompletableFuture<>();
    private final boolean tls;
    private volatile Socket accepted;

    WebSocketOrigin(final boolean tls) throws Exception {
        this.tls = tls;
        listener = tls ? BridgeOrigin.serverContext().getServerSocketFactory().createServerSocket() : new ServerSocket();
        listener.bind(new InetSocketAddress("127.0.0.1", 0));
        executor.submit(this::serve);
    }

    URI uri() {
        return URI.create((tls ? "wss" : "ws") + "://localhost:" + listener.getLocalPort() + "/socket");
    }

    Map<String, String> headers() throws Exception {
        return headers.get(10, TimeUnit.SECONDS);
    }

    String message() throws Exception {
        return message.get(10, TimeUnit.SECONDS);
    }

    private void serve() {
        try (final var socket = listener.accept()) {
            accepted = socket;
            socket.setSoTimeout(15_000);
            final var in = socket.getInputStream();
            final var out = socket.getOutputStream();
            assertEquals("GET /socket HTTP/1.1", line(in));
            final var values = new LinkedHashMap<String, String>();
            String line;
            while (!(line = line(in)).isEmpty()) {
                final var colon = line.indexOf(':');
                assertTrue(colon > 0);
                values.put(line.substring(0, colon).toLowerCase(java.util.Locale.ROOT), line.substring(colon + 1).trim());
            }
            headers.complete(Map.copyOf(values));
            final var accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest(
                    (values.get("sec-websocket-key") + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
            out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                    "Sec-WebSocket-Accept: " + accept + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
            assertEquals(0x81, Socks5Fixture.read(in), "Expected final text frame");
            final var size = Socks5Fixture.read(in);
            assertTrue((size & 0x80) != 0, "Client frames must be masked");
            assertTrue((size & 0x7f) < 126, "Test message must use short framing");
            final var mask = Socks5Fixture.bytes(in, 4);
            final var payload = Socks5Fixture.bytes(in, size & 0x7f);
            for (int i = 0; i < payload.length; i++) {
                payload[i] ^= mask[i % 4];
            }
            message.complete(new String(payload, StandardCharsets.UTF_8));
            out.write(0x81);
            out.write(payload.length);
            out.write(payload);
            out.flush();
            // Wait for test shutdown so a TCP close cannot race the message delivery.
            while (in.read() != -1) {
                // The client uses abort() after verifying its echo.
            }
        } catch (final Throwable error) {
            headers.completeExceptionally(error);
            message.completeExceptionally(error);
        }
    }

    private String line(final InputStream input) throws IOException {
        final var value = new ByteArrayOutputStream();
        while (value.size() < 16_384) {
            final var next = Socks5Fixture.read(input);
            if (next == '\n') {
                final var bytes = value.toByteArray();
                assertTrue(bytes.length > 0 && bytes[bytes.length - 1] == '\r');
                return new String(bytes, 0, bytes.length - 1, StandardCharsets.US_ASCII);
            }
            value.write(next);
        }
        throw new IOException("Oversized WebSocket handshake line");
    }

    @Override
    public void close() throws Exception {
        listener.close();
        final var socket = accepted;
        if (socket != null) {
            socket.close();
        }
        executor.shutdownNow();
        assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS), "WebSocket origin worker leaked");
    }
}
