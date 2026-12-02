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

import io.yupiik.fusion.socks5.bridge.internal.Bridge;

import java.net.ProxySelector;
import java.net.URI;
import java.time.Duration;
import java.util.function.BiPredicate;

/**
 * Adapts an HTTP-aware client (including the JDK HTTP client) to a SOCKS5 proxy.
 * No JVM-wide proxy or authentication state is modified. The listener is started
 * on the first supported selection, not at construction or at {@link #proxySelector()}.
 * The owning application must close this bridge after closing its clients.
 *
 * <p>The SOCKS URI is {@code socks5://host:port} (default port 1080), optionally
 * with {@code user:password@}. Credentials are UTF-8 percent-decoded, with literal
 * plus signs preserved, and scoped to this instance. Credentials are sent in clear
 * text by SOCKS5 username/password authentication; use a trusted network.</p>
 *
 * <p><strong>Trust boundary:</strong> any local process able to reach the ephemeral
 * loopback listener can use the configured proxy and its credentials. There
 * is no local proxy authentication. Do not expose/forward the listener to untrusted
 * users. The default destination policy allows all hosts and ports, including
 * internal services as seen by the SOCKS server. A custom policy operates on the
 * textual destination before SOCKS-side resolution; it cannot prevent DNS rebinding
 * or enforce destination IP ranges. Enforce those at the SOCKS server.</p>
 *
 * <p>CONNECT carries opaque TLS or other bidirectional traffic. Plain HTTP uses
 * one upstream connection per request and closes the client connection after the
 * final response (clients can reconnect). Streaming/chunked bodies, informational
 * responses and HTTP/1.1 upgrades are supported. HTTP/2 prior knowledge to the local
 * listener is not supported. Headers/trailers are bounded to 64 KiB and chunk size
 * lines to 8 KiB. Connections with no I/O progress time out; active watches can
 * live indefinitely, including through CONNECT.</p>
 */
public final class Socks5Bridge implements AutoCloseable {
    private final Bridge delegate;

    /**
     * Uses 10 second connect/handshake and 5 minute connection idle timeouts, with at
     * most 64 simultaneous client connections and unrestricted destinations.
     * @param socksProxy SOCKS5 endpoint, never included in diagnostic messages
     */
    public Socks5Bridge(final URI socksProxy) {
        this(socksProxy, Duration.ofSeconds(10), Duration.ofMinutes(5), 64, (host, port) -> true);
    }

    /**
     * @param socksProxy SOCKS5 endpoint
     * @param connectTimeout positive socket connect timeout and deadline for initial HTTP headers,
     *                       the SOCKS handshake, and each response header block once its first byte arrives;
     *                       watchdog deadlines have up to one second of scheduling tolerance
     * @param idleTimeout positive connection inactivity timeout (reads and writes in either direction reset it)
     * @param maxConnections maximum simultaneous clients (1 to 1024); each can use two workers
     * @param destinationPolicy textual host/port allow-list, invoked concurrently; must be fast and thread-safe
     * @throws IllegalArgumentException for invalid configuration (without echoing credentials)
     */
    public Socks5Bridge(final URI socksProxy, final Duration connectTimeout, final Duration idleTimeout,
                        final int maxConnections, final BiPredicate<String, Integer> destinationPolicy) {
        delegate = new Bridge(socksProxy, connectTimeout, idleTimeout, maxConnections, destinationPolicy);
    }

    /**
     * Selects the bridge for HTTP, HTTPS, WS and WSS; all other schemes are direct.
     * A supported selection after close throws IllegalStateException, never silently
     * falls back to a direct connection. Failure to bind is reported as IllegalStateException.
     * @return the per-instance selector (not installed as the JVM default)
     */
    public ProxySelector proxySelector() {
        return delegate.selector();
    }

    /** Closes the listener, all accepted/upstream sockets and owned workers, idempotently. */
    @Override
    public void close() {
        delegate.close();
    }
}
