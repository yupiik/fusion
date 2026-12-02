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

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Independent wire-level peer: never uses the bridge's implementation or a JVM-wide proxy setting.
final class Socks5Fixture implements AutoCloseable {
    enum Reply {
        SUCCESS, IPV6_SUCCESS, DOMAIN_SUCCESS, REJECT_METHOD, REJECT_PASSWORD,
        CONNECT_REFUSED, BAD_VERSION, BAD_RESERVED, BAD_ADDRESS_TYPE, TRUNCATED, HOLD_GREETING
    }

    record Credentials(String username, String password) {
    }

    record Connect(int addressType, String hostname, int port) {
    }

    private final ServerSocket listener = new ServerSocket();
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private final BlockingQueue<Connect> connections = new LinkedBlockingQueue<>();
    private final BlockingQueue<Credentials> authentications = new LinkedBlockingQueue<>();
    private final BlockingQueue<byte[]> greetings = new LinkedBlockingQueue<>();
    private final BlockingQueue<Throwable> failures = new LinkedBlockingQueue<>();
    private final AtomicInteger active = new AtomicInteger();
    private final AtomicInteger accepted = new AtomicInteger();
    private final Credentials expectedCredentials;
    private final Reply reply;
    private volatile boolean closed;

    Socks5Fixture(final Credentials expectedCredentials, final Reply reply) throws IOException {
        this.expectedCredentials = expectedCredentials;
        this.reply = reply;
        listener.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
        executor.submit(this::accept);
    }

    URI uri(final String userInfo) {
        return URI.create("socks5://" + (userInfo == null ? "" : userInfo + '@') +
                "127.0.0.1:" + listener.getLocalPort());
    }

    Connect connection() throws InterruptedException {
        final var value = connections.poll(10, TimeUnit.SECONDS);
        assertTrue(value != null, "No SOCKS CONNECT received; fixture failures: " + failures);
        return value;
    }

    Credentials authentication() throws InterruptedException {
        final var value = authentications.poll(10, TimeUnit.SECONDS);
        assertTrue(value != null, "No SOCKS authentication received");
        return value;
    }

    byte[] greeting() throws InterruptedException {
        final var value = greetings.poll(10, TimeUnit.SECONDS);
        assertTrue(value != null, "No SOCKS greeting received");
        return value;
    }

    int accepted() {
        return accepted.get();
    }

    void awaitDisconnected() throws InterruptedException {
        final var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (active.get() != 0 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(0, active.get(), "Bridge did not close its SOCKS sockets");
    }

    private void accept() {
        try {
            while (!closed) {
                final var socket = listener.accept();
                sockets.add(socket);
                active.incrementAndGet();
                accepted.incrementAndGet();
                executor.submit(() -> serve(socket));
            }
        } catch (final IOException error) {
            if (!closed) {
                failures.add(error);
            }
        }
    }

    private void serve(final Socket socket) {
        final var peerOpen = new AtomicBoolean(true);
        try (socket) {
            socket.setSoTimeout(15_000);
            final var in = socket.getInputStream();
            final var out = socket.getOutputStream();
            require(read(in) == 5, "Invalid greeting version");
            final var methods = bytes(in, read(in));
            greetings.add(methods);
            if (reply == Reply.HOLD_GREETING) {
                // The test cancels/closes while the bridge is waiting for method selection.
                while (in.read() != -1) {
                    // Drain until peer closes.
                }
                return;
            }
            final int method = expectedCredentials == null ? 0 : 2;
            require(contains(methods, method), "Required authentication method not offered");
            out.write(new byte[]{5, (byte) (reply == Reply.REJECT_METHOD ? 255 : method)});
            out.flush();
            if (reply == Reply.REJECT_METHOD) {
                return;
            }
            if (method == 2) {
                require(read(in) == 1, "Invalid password authentication version");
                final var username = new String(bytes(in, read(in)), StandardCharsets.UTF_8);
                final var password = new String(bytes(in, read(in)), StandardCharsets.UTF_8);
                final var credentials = new Credentials(username, password);
                authentications.add(credentials);
                final var authorized = expectedCredentials.equals(credentials) && reply != Reply.REJECT_PASSWORD;
                out.write(new byte[]{1, (byte) (authorized ? 0 : 1)});
                out.flush();
                if (!authorized) {
                    return;
                }
            }
            require(read(in) == 5, "Invalid CONNECT version");
            require(read(in) == 1, "Expected CONNECT command");
            require(read(in) == 0, "Invalid reserved byte");
            final var type = read(in);
            final var hostname = switch (type) {
                case 1 -> InetAddress.getByAddress(bytes(in, 4)).getHostAddress();
                case 3 -> new String(bytes(in, read(in)), StandardCharsets.US_ASCII);
                case 4 -> InetAddress.getByAddress(bytes(in, 16)).getHostAddress();
                default -> throw new AssertionError("Invalid address type: " + type);
            };
            final var port = (read(in) << 8) | read(in);
            connections.add(new Connect(type, hostname, port));
            if (reply == Reply.TRUNCATED) {
                out.write(new byte[]{5, 0, 0, 1, 127});
                out.flush();
                return;
            }
            if (reply == Reply.CONNECT_REFUSED || reply == Reply.BAD_VERSION ||
                    reply == Reply.BAD_RESERVED || reply == Reply.BAD_ADDRESS_TYPE) {
                out.write(new byte[]{(byte) (reply == Reply.BAD_VERSION ? 4 : 5),
                        (byte) (reply == Reply.CONNECT_REFUSED ? 5 : 0),
                        (byte) (reply == Reply.BAD_RESERVED ? 1 : 0),
                        (byte) (reply == Reply.BAD_ADDRESS_TYPE ? 99 : 1), 0, 0, 0, 0, 0, 0});
                out.flush();
                return;
            }
            // Deliberately resolve *only* at the SOCKS peer. .invalid domains must reach us unchanged.
            try (final var upstream = new Socket()) {
                sockets.add(upstream);
                try {
                    upstream.connect(new InetSocketAddress("127.0.0.1", port), 5_000);
                    upstream.setSoTimeout(15_000);
                    if (reply == Reply.IPV6_SUCCESS) {
                        out.write(new byte[]{5, 0, 0, 4});
                        out.write(new byte[16]);
                    } else if (reply == Reply.DOMAIN_SUCCESS) {
                        out.write(new byte[]{5, 0, 0, 3, 3, 'b', 'n', 'd'});
                    } else {
                        out.write(new byte[]{5, 0, 0, 1, 127, 0, 0, 1});
                    }
                    out.write(new byte[]{0, 0});
                    out.flush();
                    final var reverse = executor.submit(() -> relay(upstream, socket));
                    relay(socket, upstream);
                    // Track the bridge-facing peer, not the origin-facing half of a TCP relay.
                    // The origin can deliberately hold its response open after the bridge has closed.
                    if (peerOpen.compareAndSet(true, false)) {
                        active.decrementAndGet();
                    }
                    reverse.get(15, TimeUnit.SECONDS);
                } finally {
                    sockets.remove(upstream);
                }
            }
        } catch (final IOException expectedOnCancellation) {
            // A client may close at any point in negotiation or while relaying.
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (final Throwable error) {
            failures.add(error);
        } finally {
            sockets.remove(socket);
            if (peerOpen.compareAndSet(true, false)) {
                active.decrementAndGet();
            }
        }
    }

    private void relay(final Socket from, final Socket to) {
        try {
            from.getInputStream().transferTo(to.getOutputStream());
            to.shutdownOutput();
        } catch (final IOException expectedOnCancellation) {
            // Closing either endpoint terminates the relay.
        }
    }

    private static boolean contains(final byte[] values, final int value) {
        for (final var candidate : values) {
            if ((candidate & 0xff) == value) {
                return true;
            }
        }
        return false;
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    static int read(final InputStream in) throws IOException {
        final var value = in.read();
        if (value == -1) {
            throw new EOFException();
        }
        return value;
    }

    static byte[] bytes(final InputStream in, final int count) throws IOException {
        final var value = in.readNBytes(count);
        if (value.length != count) {
            throw new EOFException("Expected " + count + " bytes, got " + value.length);
        }
        return value;
    }

    @Override
    public void close() throws Exception {
        closed = true;
        listener.close();
        for (final var socket : sockets) {
            socket.close();
        }
        executor.shutdownNow();
        assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS), "SOCKS fixture workers leaked");
        assertTrue(failures.isEmpty(), "SOCKS fixture failed: " + Arrays.toString(failures.toArray()));
    }
}
