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
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

public final class Http {
    private static final int HEADER_LIMIT = 65536;
    private static final Pattern TOKEN = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+");
    private static final Pattern DECIMAL = Pattern.compile("[0-9]+");
    private static final Pattern HEX = Pattern.compile("[0-9a-fA-F]+");
    private static final Set<String> HOP = Set.of("connection", "proxy-connection", "proxy-authorization",
            "proxy-authenticate", "keep-alive", "te", "upgrade");

    private Http() {
        // No instances.
    }

    public record Target(String host, int port) {
        public Target {
            host = SocksEndpoint.normalizeHost(host);
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("Invalid destination port");
            }
        }

        public String authority() {
            return (host.contains(":") ? "[" + host + "]" : host) + ":" + port;
        }
    }

    public record Field(String name, String value) {
    }

    public record Head(String line, List<Field> fields) {
        public String value(final String name) {
            return fields.stream().filter(it -> it.name().equals(name)).map(Field::value).findFirst().orElse("");
        }

        public Set<String> connectionTokens() throws IOException {
            final var tokens = new HashSet<String>();
            for (final var field : fields) {
                if (field.name().equals("connection")) {
                    for (final var raw : field.value().split(",", -1)) {
                        final var token = raw.trim().toLowerCase(Locale.ROOT);
                        if (!TOKEN.matcher(token).matches()) {
                            throw new IOException("Invalid connection options");
                        }
                        tokens.add(token);
                    }
                }
            }
            if (tokens.contains("content-length") || tokens.contains("transfer-encoding") || tokens.contains("host")) {
                throw new IOException("Invalid framing connection option");
            }
            return tokens;
        }
    }

    public record Body(boolean chunked, long length) {
        public boolean present() {
            return chunked || length > 0;
        }
    }

    public record Request(Head head, String method, String path, Target target, Body body, boolean upgrade) {
        public boolean connect() {
            return "CONNECT".equals(method);
        }
    }

    public static Request request(final InputStream input) throws IOException {
        final var head = head(input);
        final var words = head.line().split(" ", -1);
        if (words.length != 3 || !TOKEN.matcher(words[0]).matches() ||
                !(words[2].equals("HTTP/1.1") || words[2].equals("HTTP/1.0"))) {
            throw new IOException("Invalid request line");
        }
        final long hosts = head.fields().stream().filter(field -> field.name().equals("host")).count();
        if (hosts > 1 || (words[2].equals("HTTP/1.1") && (hosts == 0 || head.value("host").isBlank()))) {
            throw new IOException("Missing or duplicate Host header");
        }
        final var body = framing(head, false);
        final var connection = head.connectionTokens();
        final boolean upgrade = connection.contains("upgrade") && !head.value("upgrade").isEmpty();
        try {
            if (words[0].equals("CONNECT")) {
                final var uri = URI.create("http://" + words[1]);
                if (uri.getHost() == null || uri.getPort() < 1 || uri.getRawUserInfo() != null ||
                        !uri.getRawPath().isEmpty() || uri.getRawQuery() != null || uri.getRawFragment() != null || body.present()) {
                    throw new IllegalArgumentException();
                }
                return new Request(head, words[0], "", new Target(uri.getHost(), uri.getPort()), body, false);
            }
            final var uri = URI.create(words[1]);
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "ws".equalsIgnoreCase(uri.getScheme())) ||
                    uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
                throw new IllegalArgumentException();
            }
            final var path = (uri.getRawPath().isEmpty() ? "/" : uri.getRawPath()) +
                    (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
            return new Request(head, words[0], path, new Target(uri.getHost(), uri.getPort() < 0 ? 80 : uri.getPort()), body, upgrade);
        } catch (final IllegalArgumentException invalid) {
            throw new IOException("Invalid request destination");
        }
    }

    public static Head head(final InputStream input) throws IOException {
        final int[] budget = {HEADER_LIMIT};
        final var first = line(input, budget);
        if (first.isEmpty()) {
            throw new IOException("Empty HTTP start line");
        }
        final var fields = new ArrayList<Field>();
        String line;
        while (!(line = line(input, budget)).isEmpty()) {
            fields.add(field(line));
            if (fields.size() > 200) {
                throw new IOException("Too many HTTP headers");
            }
        }
        return new Head(first, List.copyOf(fields));
    }

    public static int status(final Head head) throws IOException {
        final var line = head.line();
        if (!(line.startsWith("HTTP/1.1 ") || line.startsWith("HTTP/1.0 ")) || line.length() < 12 ||
                (line.length() > 12 && line.charAt(12) != ' ') || !DECIMAL.matcher(line.substring(9, 12)).matches()) {
            throw new IOException("Invalid HTTP response");
        }
        final int status = Integer.parseInt(line.substring(9, 12));
        if (status < 100 || status > 599) {
            throw new IOException("Invalid HTTP status");
        }
        return status;
    }

    public static Body framing(final Head head, final boolean response) throws IOException {
        String length = null;
        String encoding = null;
        for (final var field : head.fields()) {
            if (field.name().equals("content-length")) {
                if (length != null || !DECIMAL.matcher(field.value()).matches()) {
                    throw new IOException("Ambiguous HTTP content length");
                }
                length = field.value();
            } else if (field.name().equals("transfer-encoding")) {
                if (encoding != null || !"chunked".equalsIgnoreCase(field.value())) {
                    throw new IOException("Unsupported HTTP transfer encoding");
                }
                encoding = field.value();
            }
        }
        if (encoding != null && length != null) {
            throw new IOException("Ambiguous HTTP message framing");
        }
        try {
            return new Body(encoding != null, length == null ? (response ? -1 : 0) : Long.parseLong(length));
        } catch (final NumberFormatException invalid) {
            throw new IOException("Invalid HTTP content length");
        }
    }

    public static void writeRequest(final OutputStream output, final Request request) throws IOException {
        write(output, request.method() + " " + request.path() + " HTTP/1.1\r\n");
        writeFields(output, request.head(), request.upgrade(), true, true);
        write(output, "host: " + request.target().authority() + "\r\n\r\n");
        output.flush();
    }

    public static void writeResponse(final OutputStream output, final Head head, final boolean upgrade) throws IOException {
        write(output, head.line() + "\r\n");
        writeFields(output, head, upgrade, false, status(head) >= 200);
        write(output, "\r\n");
        output.flush();
    }

    private static void writeFields(final OutputStream output, final Head head, final boolean upgrade,
                                    final boolean request, final boolean closeConnection) throws IOException {
        final var connection = head.connectionTokens();
        for (final var field : head.fields()) {
            if ((request && field.name().equals("host")) || HOP.contains(field.name()) || connection.contains(field.name())) {
                continue;
            }
            write(output, field.name() + ": " + field.value() + "\r\n");
        }
        if (upgrade) {
            write(output, "connection: Upgrade\r\nupgrade: " + head.value("upgrade") + "\r\n");
        } else if (closeConnection) {
            write(output, "connection: close\r\n");
        }
    }

    public static void transfer(final InputStream input, final OutputStream output, final Body body) throws IOException {
        if (!body.chunked()) {
            if (body.length() < 0) {
                copyUntilEof(input, output);
            } else {
                copy(input, output, body.length());
            }
            output.flush();
            return;
        }
        while (true) {
            final var sizeLine = line(input, new int[]{8192});
            final int semicolon = sizeLine.indexOf(';');
            final var digits = semicolon < 0 ? sizeLine : sizeLine.substring(0, semicolon);
            if (digits.isEmpty() || digits.length() > 16 || !HEX.matcher(digits).matches()) {
                throw new IOException("Invalid chunk size");
            }
            final long size;
            try {
                size = Long.parseLong(digits, 16);
            } catch (final NumberFormatException invalid) {
                throw new IOException("Chunk size too large");
            }
            write(output, sizeLine + "\r\n");
            if (size == 0) {
                final int[] budget = {HEADER_LIMIT};
                String trailer;
                while (!(trailer = line(input, budget)).isEmpty()) {
                    final var field = field(trailer);
                    if (HOP.contains(field.name()) || Set.of("host", "content-length", "transfer-encoding", "trailer").contains(field.name())) {
                        throw new IOException("Invalid framing trailer");
                    }
                    write(output, trailer + "\r\n");
                }
                write(output, "\r\n");
                output.flush();
                return;
            }
            copy(input, output, size);
            if (input.read() != '\r' || input.read() != '\n') {
                throw new IOException("Invalid chunk delimiter");
            }
            write(output, "\r\n");
            output.flush();
        }
    }

    public static void copyUntilEof(final InputStream input, final OutputStream output) throws IOException {
        final var buffer = new byte[16384];
        int count;
        while ((count = input.read(buffer)) != -1) {
            output.write(buffer, 0, count);
            output.flush();
        }
    }

    public static void error(final OutputStream output, final int code) throws IOException {
        write(output, "HTTP/1.1 " + code + " Bridge Error\r\nconnection: close\r\ncontent-length: 0\r\n\r\n");
        output.flush();
    }

    public static void write(final OutputStream output, final String value) throws IOException {
        output.write(value.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static void copy(final InputStream input, final OutputStream output, final long length) throws IOException {
        final var buffer = new byte[16384];
        long remaining = length;
        while (remaining > 0) {
            final int count = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (count < 0) {
                throw new EOFException("Truncated HTTP body");
            }
            output.write(buffer, 0, count);
            output.flush(); // Do not buffer watch events until the body ends.
            remaining -= count;
        }
    }

    private static Field field(final String line) throws IOException {
        final int colon = line.indexOf(':');
        if (colon < 1 || !TOKEN.matcher(line.substring(0, colon)).matches()) {
            throw new IOException("Invalid HTTP header");
        }
        return new Field(line.substring(0, colon).toLowerCase(Locale.ROOT), line.substring(colon + 1).trim());
    }

    private static String line(final InputStream input, final int[] budget) throws IOException {
        final var bytes = new ByteArrayOutputStream();
        while (true) {
            if (--budget[0] < 0) {
                throw new IOException("HTTP metadata limit exceeded");
            }
            final int c = input.read();
            if (c < 0) {
                throw new EOFException("Truncated HTTP metadata");
            }
            if (c == '\r') {
                if (--budget[0] < 0 || input.read() != '\n') {
                    throw new IOException("Invalid HTTP line ending");
                }
                return bytes.toString(StandardCharsets.ISO_8859_1);
            }
            if (c == '\n' || c == 127 || (c < 32 && c != '\t')) {
                throw new IOException("Invalid HTTP metadata character");
            }
            bytes.write(c);
        }
    }
}
