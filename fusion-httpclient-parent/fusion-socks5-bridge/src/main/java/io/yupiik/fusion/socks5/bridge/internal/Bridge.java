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
package io.yupiik.fusion.socks5.bridge.internal;

import java.io.BufferedInputStream;
import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiPredicate;

public final class Bridge implements AutoCloseable {
    private final ReentrantLock lifecycle = new ReentrantLock();
    private final Set<Socket> sockets = new HashSet<>();
    private final Set<Session> sessions = ConcurrentHashMap.newKeySet();
    private final SocksEndpoint endpoint;
    private final int connectTimeout;
    private final int idleTimeout;
    private final int maxConnections;
    private final Semaphore admission;
    private final BiPredicate<String, Integer> policy;
    private final ProxySelector selector = new ProxySelector() {
        @Override
        public List<Proxy> select(final URI uri) {
            Objects.requireNonNull(uri, "uri");
            final var scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            return switch (scheme) {
                case "http", "https", "ws", "wss" -> List.of(proxy());
                default -> List.of(Proxy.NO_PROXY);
            };
        }

        @Override
        public void connectFailed(final URI uri, final SocketAddress address, final IOException failure) {
            // No direct fallback and no logging of potentially credential-bearing URIs.
        }
    };
    private boolean closed;
    private ServerSocket listener;
    private ExecutorService workers;
    private ScheduledExecutorService watchdog;
    private Proxy localProxy;

    public Bridge(final URI uri, final Duration connectTimeout, final Duration idleTimeout, final int maxConnections,
                  final BiPredicate<String, Integer> policy) {
        endpoint = new SocksEndpoint(uri);
        this.connectTimeout = timeout(connectTimeout);
        this.idleTimeout = timeout(idleTimeout);
        if (maxConnections < 1 || maxConnections > 1024 || policy == null) {
            throw new IllegalArgumentException("Invalid bridge concurrency or destination policy");
        }
        this.maxConnections = maxConnections;
        admission = new Semaphore(maxConnections);
        this.policy = policy;
    }

    public ProxySelector selector() {
        return selector;
    }

    private Proxy proxy() {
        lifecycle.lock();
        try {
            if (closed) {
                throw new IllegalStateException("SOCKS5 bridge is closed");
            }
            if (localProxy != null) {
                return localProxy;
            }
            try {
                listener = new ServerSocket();
                listener.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), maxConnections);
                final var sequence = new AtomicInteger();
                workers = new ThreadPoolExecutor(2 * maxConnections, 2 * maxConnections, 30, TimeUnit.SECONDS,
                        new ArrayBlockingQueue<>(2 * maxConnections), task -> {
                            final var thread = new Thread(task, "fusion-socks5-worker-" + sequence.incrementAndGet());
                            thread.setDaemon(true);
                            return thread;
                        });
                ((ThreadPoolExecutor) workers).allowCoreThreadTimeOut(true);
                watchdog = Executors.newSingleThreadScheduledExecutor(task -> {
                    final var thread = new Thread(task, "fusion-socks5-idle");
                    thread.setDaemon(true);
                    return thread;
                });
                final long tick = Math.max(1, Math.min(1000, Math.min(idleTimeout, connectTimeout) / 2));
                watchdog.scheduleWithFixedDelay(() -> sessions.forEach(Session::expire), tick, tick, TimeUnit.MILLISECONDS);
                localProxy = new Proxy(Proxy.Type.HTTP, listener.getLocalSocketAddress());
                final var acceptor = new Thread(this::accept, "fusion-socks5-accept");
                acceptor.setDaemon(true);
                acceptor.start();
                return localProxy;
            } catch (final IOException | RuntimeException failure) {
                close();
                throw new IllegalStateException("Unable to start SOCKS5 bridge");
            }
        } finally {
            lifecycle.unlock();
        }
    }

    private void accept() {
        try {
            while (true) {
                final var client = listener.accept();
                if (!admission.tryAcquire()) {
                    closeQuietly(client);
                    continue;
                }
                final var session = new Session(client);
                try {
                    lifecycle.lock();
                    try {
                        own(client);
                        sessions.add(session);
                    } finally {
                        lifecycle.unlock();
                    }
                    client.setTcpNoDelay(true);
                    workers.execute(() -> {
                        try {
                            serve(session);
                        } finally {
                            sessions.remove(session);
                            release(client);
                            admission.release();
                        }
                    });
                } catch (final IOException | RejectedExecutionException failure) {
                    sessions.remove(session);
                    release(client);
                    admission.release();
                }
            }
        } catch (final IOException failure) {
            // Listener closure is the normal stop signal; unexpected failures also fail closed.
        } finally {
            close();
        }
    }

    private void serve(final Session session) {
        final var client = session.client;
        Socket upstream = null;
        boolean started = false;
        int error = 400;
        try {
            final var input = new BufferedInputStream(session.input(client));
            final var output = session.output(client);
            final var request = Http.request(input);
            error = 403;
            if (!policy.test(request.target().host(), request.target().port())) {
                Http.error(output, 403);
                return;
            }
            error = 502;
            upstream = new Socket(Proxy.NO_PROXY);
            own(upstream);
            session.remote = upstream;
            session.phaseDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(connectTimeout);
            if (request.connect()) {
                connectTunnel(session, input, upstream, request.target());
            } else {
                endpoint.connect(upstream, request.target(), connectTimeout);
            }
            session.progress();
            session.phaseDeadline = 0;
            upstream.setSoTimeout(0); // Shared watchdog bounds reads AND writes, including half-closed streams.
            upstream.setTcpNoDelay(true);
            final var remoteInput = new BufferedInputStream(session.input(upstream));
            final var remoteOutput = session.output(upstream);
            if (request.connect()) {
                started = true;
                Http.write(output, "HTTP/1.1 200 Connection Established\r\n\r\n");
                output.flush();
                tunnel(client, input, output, upstream, remoteInput, remoteOutput);
                return;
            }
            Http.writeRequest(remoteOutput, request);
            final var remote = upstream;
            final Future<?> upload;
            if (request.body().present()) {
                upload = workers.submit(() -> {
                    try {
                        Http.transfer(input, remoteOutput, request.body());
                    } catch (final IOException failure) {
                        closeQuietly(remote); // Unblock the response reader on a malformed/stalled upload.
                    }
                });
            } else {
                upload = null;
            }
            try {
                int informational = 0;
                while (true) {
                    final var response = responseHead(remoteInput, session);
                    final int status = Http.status(response);
                    final var body = Http.framing(response, true);
                    response.connectionTokens();
                    if (status == 101) {
                        if (!request.upgrade() || !response.connectionTokens().contains("upgrade") || response.value("upgrade").isEmpty()) {
                            throw new IOException("Unexpected protocol upgrade");
                        }
                        // Any HTTP request body must be completely forwarded before opaque forwarding.
                        await(upload);
                        started = true;
                        Http.writeResponse(output, response, true);
                        tunnel(client, input, output, upstream, remoteInput, remoteOutput);
                        return;
                    }
                    if (status < 200) {
                        if (++informational > 32) {
                            throw new IOException("Too many informational responses");
                        }
                        Http.writeResponse(output, response, false);
                        continue;
                    }
                    started = true;
                    Http.writeResponse(output, response, false);
                    if (!request.method().equals("HEAD") && status != 204 && status != 304) {
                        Http.transfer(remoteInput, output, body);
                    }
                    return;
                }
            } finally {
                if (upload != null) {
                    upload.cancel(true);
                }
            }
        } catch (final IOException | RuntimeException failure) {
            if (!started) {
                try {
                    Http.error(client.getOutputStream(), error);
                } catch (final IOException ignored) {
                    // Peer already disconnected; never echo an exception or request URI.
                }
            }
        } finally {
            if (upstream != null) {
                release(upstream);
            }
        }
    }

    private void connectTunnel(final Session session, final BufferedInputStream input, final Socket remote,
                               final Http.Target target) throws IOException {
        // CONNECT clients wait for our response before sending TLS bytes. Observe their EOF
        // while the other worker negotiates SOCKS, rather than retaining a cancelled tunnel
        // until its handshake deadline. Preserve any optimistic tunnel data for the pump.
        final var negotiation = workers.submit(() -> {
            endpoint.connect(remote, target, connectTimeout);
            return null;
        });
        try {
            session.client.setSoTimeout(25);
            while (!negotiation.isDone()) {
                input.mark(1);
                try {
                    if (input.read() < 0) {
                        throw new EOFException("CONNECT client disconnected during SOCKS negotiation");
                    }
                    input.reset();
                    break;
                } catch (final SocketTimeoutException waiting) {
                    // Recheck negotiation completion without consuming tunnel bytes.
                }
            }
            await(negotiation);
        } finally {
            if (!negotiation.isDone()) {
                closeQuietly(remote);
                negotiation.cancel(true);
            }
            session.client.setSoTimeout(0);
        }
    }

    private void tunnel(final Socket client, final InputStream input, final OutputStream output, final Socket remote,
                        final InputStream remoteInput, final OutputStream remoteOutput) throws IOException {
        final var outbound = workers.submit(() -> pump(client, input, remote, remoteOutput));
        try {
            pump(remote, remoteInput, client, output);
            await(outbound);
        } finally {
            outbound.cancel(true);
        }
    }

    private Http.Head responseHead(final BufferedInputStream input, final Session session) throws IOException {
        // Waiting for a response can legitimately take a long time during a streamed upload.
        // Once metadata starts arriving, however, do not allow an upstream slowloris.
        input.mark(1);
        if (input.read() < 0) {
            throw new EOFException("No HTTP response");
        }
        input.reset();
        session.phaseDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(connectTimeout);
        try {
            return Http.head(input);
        } finally {
            session.phaseDeadline = 0;
        }
    }

    private void pump(final Socket source, final InputStream input, final Socket target, final OutputStream output) {
        try {
            Http.copyUntilEof(input, output);
            target.shutdownOutput();
        } catch (final IOException failure) {
            closeQuietly(source);
            closeQuietly(target);
        }
    }

    private void own(final Socket socket) throws IOException {
        lifecycle.lock();
        try {
            if (closed) {
                closeQuietly(socket);
                throw new IOException("SOCKS5 bridge is closed");
            }
            sockets.add(socket);
        } finally {
            lifecycle.unlock();
        }
    }

    private void release(final Socket socket) {
        closeQuietly(socket);
        lifecycle.lock();
        try {
            sockets.remove(socket);
        } finally {
            lifecycle.unlock();
        }
    }

    @Override
    public void close() {
        lifecycle.lock();
        try {
            if (closed) {
                return;
            }
            closed = true;
            endpoint.close();
            closeQuietly(listener);
            sockets.forEach(Bridge::closeQuietly);
            sockets.clear();
            if (workers != null) {
                workers.shutdownNow();
            }
            if (watchdog != null) {
                watchdog.shutdownNow();
            }
            sessions.clear();
        } finally {
            lifecycle.unlock();
        }
    }

    private final class Session {
        private final Socket client;
        private volatile Socket remote;
        private volatile long lastProgress = System.nanoTime();
        private volatile long phaseDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(connectTimeout);

        private Session(final Socket client) {
            this.client = client;
        }

        private void progress() {
            lastProgress = System.nanoTime();
        }

        private void expire() {
            final long now = System.nanoTime();
            final long deadline = phaseDeadline;
            if ((deadline != 0 && now - deadline >= 0) || now - lastProgress >= TimeUnit.MILLISECONDS.toNanos(idleTimeout)) {
                closeQuietly(client);
                closeQuietly(remote);
            }
        }

        private InputStream input(final Socket socket) throws IOException {
            return new FilterInputStream(socket.getInputStream()) {
                @Override
                public int read() throws IOException {
                    final int value = in.read();
                    if (value >= 0) {
                        progress();
                    }
                    return value;
                }

                @Override
                public int read(final byte[] bytes, final int offset, final int length) throws IOException {
                    final int count = in.read(bytes, offset, length);
                    if (count > 0) {
                        progress();
                    }
                    return count;
                }
            };
        }

        private OutputStream output(final Socket socket) throws IOException {
            return new FilterOutputStream(socket.getOutputStream()) {
                @Override
                public void write(final int value) throws IOException {
                    out.write(value);
                    progress();
                }

                @Override
                public void write(final byte[] bytes, final int offset, final int length) throws IOException {
                    out.write(bytes, offset, length);
                    if (length > 0) {
                        progress();
                    }
                }
            };
        }
    }

    private static void await(final Future<?> task) throws IOException {
        if (task == null) {
            return;
        }
        try {
            task.get();
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Bridge task interrupted");
        } catch (final ExecutionException failure) {
            throw new IOException("Bridge task failed");
        }
    }

    private static int timeout(final Duration duration) {
        try {
            final long millis = duration == null ? 0 : duration.toMillis();
            if (millis < 1 || millis > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Bridge timeouts must be positive milliseconds fitting an int");
            }
            return (int) millis;
        } catch (final ArithmeticException overflow) {
            throw new IllegalArgumentException("Bridge timeout too large");
        }
    }

    private static void closeQuietly(final AutoCloseable resource) {
        if (resource != null) {
            try {
                resource.close();
            } catch (final Exception ignored) {
                // Best effort, including when another owner task closed the same socket.
            }
        }
    }
}
