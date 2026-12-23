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

import java.io.ByteArrayOutputStream;

/**
 * Writes DER elements.
 */
public class DerWriter {
    /**
     * @param tag      the raw tag, see {@link DerTag}.
     * @param contents the value, contents are concatenated so they can be nested elements.
     * @return the encoded element.
     */
    public byte[] write(final int tag, final byte[]... contents) {
        int length = 0;
        for (final var content : contents) {
            length += content.length;
        }

        final var out = new ByteArrayOutputStream(length + 6);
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
        for (final var content : contents) {
            out.writeBytes(content);
        }
        return out.toByteArray();
    }
}
