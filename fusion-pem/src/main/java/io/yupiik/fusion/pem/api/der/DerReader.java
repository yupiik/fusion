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
package io.yupiik.fusion.pem.api.der;

import java.util.Arrays;

/**
 * Reads the DER elements of a buffer, in order. Invalid contents fail with an {@link IllegalArgumentException}.
 * An instance is stateful and not thread safe.
 */
public class DerReader {
    private final byte[] bytes;
    private int position;

    public DerReader(final byte[] bytes) {
        this.bytes = bytes;
    }

    public boolean hasNext() {
        return position < bytes.length;
    }

    /**
     * @param expectedTag the tag the next element must have.
     * @return the next element.
     */
    public DerElement read(final int expectedTag) {
        final var element = read();
        if (element.tag() != expectedTag) {
            throw new IllegalArgumentException("Invalid DER: expected tag " + expectedTag + " but got " + element.tag());
        }
        return element;
    }

    /**
     * @return the next element.
     */
    public DerElement read() {
        final int tag = next();
        final int length = length();
        if (length < 0 || length > bytes.length - position) {
            throw new IllegalArgumentException("Invalid DER: invalid length");
        }
        final var value = Arrays.copyOfRange(bytes, position, position + length);
        position += length;
        return new DerElement(tag, value);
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
}
