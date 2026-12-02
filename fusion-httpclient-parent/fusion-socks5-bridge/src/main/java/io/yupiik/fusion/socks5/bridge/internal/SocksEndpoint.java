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

import java.io.ByteArrayOutputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.IDN;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

public final class SocksEndpoint implements AutoCloseable {
    private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F:.]+");
    private final String host;
    private final int port;
    private final byte[] user;
    private final byte[] password;
    private final ReentrantLock resolutionLock = new ReentrantLock();
    private final ThreadPoolExecutor resolver = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), task -> {
                final var thread = new Thread(task, "fusion-socks5-resolver");
                thread.setDaemon(true);
                return thread;
            });
    private Future<InetSocketAddress> resolution;
    private long resolutionDeadline;

    public SocksEndpoint(final URI uri) {
        try {
            if (uri == null || !"socks5".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null ||
                    uri.getRawQuery() != null || uri.getRawFragment() != null ||
                    (uri.getRawPath() != null && !uri.getRawPath().isEmpty() && !"/".equals(uri.getRawPath())) ||
                    uri.getPort() == 0 || uri.getPort() > 65535) {
                throw new IllegalArgumentException();
            }
            host = unbracket(uri.getHost());
            port = uri.getPort() < 0 ? 1080 : uri.getPort();
            final var raw = uri.getRawUserInfo();
            if (raw == null) {
                user = null;
                password = null;
            } else {
                final int colon = raw.indexOf(':');
                if (colon < 0) {
                    throw new IllegalArgumentException();
                }
                user = decode(raw.substring(0, colon));
                password = decode(raw.substring(colon + 1));
                if (user.length == 0 || user.length > 255 || password.length == 0 || password.length > 255) {
                    throw new IllegalArgumentException();
                }
            }
        } catch (final RuntimeException failure) {
            throw new IllegalArgumentException("Invalid SOCKS5 proxy configuration");
        }
    }

    public void connect(final Socket socket, final Http.Target target, final int timeout) throws IOException {
        // Only the proxy endpoint is resolved locally, never a destination hostname.
        socket.connect(resolve(timeout), timeout);
        socket.setSoTimeout(timeout);
        // Emit each handshake message together, including for proxies which parse a single read per phase.
        final var out = new BufferedOutputStream(socket.getOutputStream());
        final var in = socket.getInputStream();
        out.write(new byte[]{5, 1, (byte) (user == null ? 0 : 2)});
        out.flush();
        if (read(in) != 5 || read(in) != (user == null ? 0 : 2)) {
            throw new IOException("SOCKS5 authentication method rejected");
        }

        if (user != null) {
            out.write(1);
            out.write(user.length);
            out.write(user);
            out.write(password.length);
            out.write(password);
            out.flush();
            if (read(in) != 1 || read(in) != 0) {
                throw new IOException("SOCKS5 authentication rejected");
            }
        }
        out.write(new byte[]{5, 1, 0});
        final var name = target.host();
        if (name.contains(":")) {
            // Restricted numeric syntax prevents InetAddress from ever doing DNS here.
            if (!IPV6.matcher(name).matches()) {
                throw new IOException("Invalid IPv6 destination");
            }
            final var address = InetAddress.getByName(name).getAddress();
            if (address.length == 16) {
                out.write(4);
            } else {
                out.write(1); // IPv4-mapped IPv6 literals can be returned as IPv4 by the JDK.
            }
            out.write(address);
        } else {
            final var bytes = name.getBytes(StandardCharsets.US_ASCII);
            out.write(3); // Includes IPv4 literals; DNS belongs to the SOCKS server.
            out.write(bytes.length);
            out.write(bytes);
        }
        out.write(target.port() >>> 8);
        out.write(target.port() & 255);
        out.flush();
        if (read(in) != 5 || read(in) != 0 || read(in) != 0) {
            throw new IOException("SOCKS5 connection rejected");
        }
        final int length = switch (read(in)) {
            case 1 -> 4;
            case 4 -> 16;
            case 3 -> read(in);
            default -> throw new IOException("Invalid SOCKS5 response");
        };
        if (length == 0 || in.readNBytes(length + 2).length != length + 2) {
            throw new EOFException("Truncated SOCKS5 response");
        }
    }

    private InetSocketAddress resolve(final int timeout) throws IOException {
        final Future<InetSocketAddress> pending;
        resolutionLock.lock();
        try {
            if (resolver.isShutdown()) {
                throw new IOException("SOCKS5 bridge is closed");
            }
            // Share an outstanding lookup across sessions: closing a socket cannot interrupt native DNS.
            // A stalled lookup must not permanently consume every session worker or spawn more resolvers.
            if (resolution == null || (resolution.isDone() && System.nanoTime() - resolutionDeadline >= 0)) {
                resolution = resolver.submit(() -> {
                    final var address = new InetSocketAddress(host, port);
                    if (address.isUnresolved()) {
                        throw new IOException("Unable to resolve SOCKS5 proxy");
                    }
                    return address;
                });
                resolutionDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            }
            pending = resolution;
        } finally {
            resolutionLock.unlock();
        }
        try {
            return pending.get(timeout, TimeUnit.MILLISECONDS);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("SOCKS5 proxy resolution interrupted");
        } catch (final TimeoutException expired) {
            throw new SocketTimeoutException("SOCKS5 proxy resolution timed out");
        } catch (final ExecutionException | CancellationException failed) {
            throw new IOException("Unable to resolve SOCKS5 proxy");
        }
    }

    @Override
    public void close() {
        resolutionLock.lock();
        try {
            resolver.shutdownNow();
            if (resolution != null) {
                resolution.cancel(true);
            }
        } finally {
            resolutionLock.unlock();
        }
    }

    public static String normalizeHost(final String input) {
        final var value = unbracket(input);
        if (value.isEmpty() || value.contains("%")) {
            throw new IllegalArgumentException("Invalid destination host");
        }
        if (value.contains(":")) {
            if (!IPV6.matcher(value).matches()) {
                throw new IllegalArgumentException("Invalid destination host");
            }
            return value;
        }
        final var ascii = IDN.toASCII(value, IDN.USE_STD3_ASCII_RULES);
        if (ascii.isEmpty() || ascii.length() > 255) {
            throw new IllegalArgumentException("Invalid destination host");
        }
        return ascii;
    }

    private static String unbracket(final String value) {
        return value.startsWith("[") && value.endsWith("]") ? value.substring(1, value.length() - 1) : value;
    }

    private static int read(final InputStream input) throws IOException {
        final int value = input.read();
        if (value < 0) {
            throw new EOFException("Truncated SOCKS5 response");
        }
        return value;
    }

    private static byte[] decode(final String value) {
        final var bytes = new ByteArrayOutputStream();
        for (int i = 0; i < value.length();) {
            final char c = value.charAt(i);
            if (c == '%') {
                if (i + 2 >= value.length()) {
                    throw new IllegalArgumentException();
                }
                final int high = Character.digit(value.charAt(i + 1), 16);
                final int low = Character.digit(value.charAt(i + 2), 16);
                if (high < 0 || low < 0) {
                    throw new IllegalArgumentException();
                }
                bytes.write((high << 4) | low);
                i += 3;
            } else {
                final int cp = value.codePointAt(i);
                bytes.writeBytes(new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8));
                i += Character.charCount(cp);
            }
        }
        final var result = bytes.toByteArray();
        try {
            StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(result));
        } catch (final CharacterCodingException invalid) {
            throw new IllegalArgumentException();
        }
        return result;
    }
}
