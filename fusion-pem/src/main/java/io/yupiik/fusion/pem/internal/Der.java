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
package io.yupiik.fusion.pem.internal;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/**
 * Minimal DER reader/writer, limited to what the key formats need.
 */
final class Der {
    static final int INTEGER = 0x02;
    static final int BIT_STRING = 0x03;
    static final int OCTET_STRING = 0x04;
    static final int OBJECT_IDENTIFIER = 0x06;
    static final int SEQUENCE = 0x30;
    static final int CONTEXT_0 = 0xA0;

    private final byte[] bytes;
    private int position;

    Der(final byte[] bytes) {
        this.bytes = bytes;
    }

    boolean hasNext() {
        return position < bytes.length;
    }

    Element read(final int expectedTag) {
        final var element = read();
        if (element.tag() != expectedTag) {
            throw new IllegalArgumentException("Invalid DER: expected tag " + expectedTag + " but got " + element.tag());
        }
        return element;
    }

    Element read() {
        final int tag = next();
        final int length = length();
        if (length < 0 || length > bytes.length - position) {
            throw new IllegalArgumentException("Invalid DER: invalid length");
        }
        final var value = Arrays.copyOfRange(bytes, position, position + length);
        position += length;
        return new Element(tag, value);
    }

    private int length() {
        final int first = next();
        if (first < 0x80) {
            return first;
        }
        final int size = first & 0x7F;
        if (size == 0 || size > 4) {
            throw new IllegalArgumentException("Invalid DER: invalid length");
        }
        int length = 0;
        for (int i = 0; i < size; i++) {
            length = (length << 8) | next();
        }
        return length;
    }

    private int next() {
        if (!hasNext()) {
            throw new IllegalArgumentException("Invalid DER: unexpected end");
        }
        return bytes[position++] & 0xFF;
    }

    static byte[] write(final int tag, final byte[]... contents) {
        final var value = new ByteArrayOutputStream();
        for (final var content : contents) {
            value.writeBytes(content);
        }

        final int length = value.size();
        final var out = new ByteArrayOutputStream();
        out.write(tag);
        if (length < 0x80) {
            out.write(length);
        } else {
            final int size = (Integer.SIZE - Integer.numberOfLeadingZeros(length) + 7) / 8;
            out.write(0x80 | size);
            for (int i = size - 1; i >= 0; i--) {
                out.write(length >> (8 * i));
            }
        }
        out.writeBytes(value.toByteArray());
        return out.toByteArray();
    }

    record Element(int tag, byte[] value) {
        Der content() {
            return new Der(value);
        }
    }
}
