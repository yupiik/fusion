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
package io.yupiik.fusion.json.internal.codec;

import io.yupiik.fusion.json.JsonException;
import io.yupiik.fusion.json.internal.JsonStrings;
import io.yupiik.fusion.json.serialization.JsonCodec;

import java.io.IOException;
import java.lang.reflect.Type;

import static io.yupiik.fusion.json.spi.Parser.Event.VALUE_NULL;
import static io.yupiik.fusion.json.spi.Parser.Event.VALUE_STRING;

public class StringJsonCodec implements JsonCodec<String> {
    @Override
    public Type type() {
        return String.class;
    }

    @Override
    public String read(final DeserializationContext context) {
        final var parser = context.parser();
        if (!parser.hasNext()) {
            throw new JsonException("Expected VALUE_STRING");
        }
        final var event = parser.next();
        if (event == VALUE_NULL) {
            return null;
        }
        if (event != VALUE_STRING) {
            throw new JsonException("Expected VALUE_STRING");
        }
        return parser.getString();
    }

    @Override
    public void write(final String value, final SerializationContext context) throws IOException {
        JsonStrings.escapeCharsTo(value, context.writer());
    }

    public static final class CharSequenceCodec implements JsonCodec<CharSequence> {
        private static final StringJsonCodec STRING = new StringJsonCodec();

        @Override
        public Type type() {
            return CharSequence.class;
        }

        @Override
        public CharSequence read(final DeserializationContext context) {
            return STRING.read(context);
        }

        @Override
        public void write(final CharSequence value, final SerializationContext context) throws IOException {
            JsonStrings.escapeCharsTo(value, context.writer());
        }
    }
}
