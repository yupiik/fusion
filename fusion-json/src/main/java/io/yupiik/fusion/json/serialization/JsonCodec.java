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
package io.yupiik.fusion.json.serialization;

import io.yupiik.fusion.json.spi.JsonNullHandler;
import io.yupiik.fusion.json.spi.Parser;

import java.io.IOException;
import java.lang.reflect.Type;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

public interface JsonCodec<A> {
    Type type();

    A read(DeserializationContext context) throws IOException;

    void write(A value, SerializationContext writer) throws IOException;

    /** A class lookup that can also resolve declared generic types. */
    interface TypeCodecLookup extends Function<Class<?>, JsonCodec<?>> {
        JsonCodec<?> lookup(Type type);
    }

    class SerializationContext {
        private final ExtendedWriter writer;
        private final Function<Class<?>, JsonCodec<?>> codecLookup;
        private final boolean needsNull;
        private char[] numberBuffer;

        public SerializationContext(final ExtendedWriter writer,
                                    final Function<Class<?>, JsonCodec<?>> codecLookup,
                                    final boolean needsNull) {
            this.writer = writer;
            this.codecLookup = codecLookup;
            this.needsNull = needsNull;
        }

        public SerializationContext(final ExtendedWriter writer, final Function<Class<?>, JsonCodec<?>> codecLookup) {
            this(writer, codecLookup, false);
        }

        public boolean needsNull() {
            return needsNull;
        }

        public ExtendedWriter writer() {
            return writer;
        }

        // reusable scratch buffer to format numbers without allocating per attribute:
        // it is fully consumed before any nested write so the same context is safe across the whole write tree
        public char[] numberBuffer() {
            if (numberBuffer == null) {
                numberBuffer = new char[20];
            }
            return numberBuffer;
        }

        @SuppressWarnings("unchecked")
        public <A> JsonCodec<A> codec(final Class<A> clazz) {
            final JsonCodec<?> codec = codecLookup.apply(clazz);
            if (codec == null && (Map.class == clazz || List.class == clazz)) {
                return (JsonCodec<A>) codecLookup.apply(Object.class);
            }
            return (JsonCodec<A>) codec;
        }

        @SuppressWarnings("unchecked")
        public <A> JsonCodec<A> codec(final Type type) {
            return type instanceof Class<?> clazz ? (JsonCodec<A>) codec(clazz) :
                    codecLookup instanceof TypeCodecLookup lookup ? (JsonCodec<A>) lookup.lookup(type) : null;
        }
    }

    class DeserializationContext {
        private final Parser parser;
        private final Function<Class<?>, JsonCodec<?>> codecLookup;

        private final boolean rejectIncompatibleValues;
        private final boolean rejectUnknownFields;

        public DeserializationContext(final Parser parser, final Function<Class<?>, JsonCodec<?>> codecLookup) {
            this(parser, codecLookup, true);
        }

        public DeserializationContext(final Parser parser, final Function<Class<?>, JsonCodec<?>> codecLookup,
                                      final boolean rejectIncompatibleValues) {
            this(parser, codecLookup, rejectIncompatibleValues, false);
        }

        public DeserializationContext(final Parser parser, final Function<Class<?>, JsonCodec<?>> codecLookup,
                                      final boolean rejectIncompatibleValues, final boolean rejectUnknownFields) {
            this.parser = parser;
            this.codecLookup = codecLookup;
            this.rejectIncompatibleValues = rejectIncompatibleValues;
            this.rejectUnknownFields = rejectUnknownFields;
        }

        public boolean rejectUnknownFields() {
            return rejectUnknownFields;
        }

        public boolean rejectIncompatibleValues() {
            return rejectIncompatibleValues;
        }

        public Parser parser() {
            return parser;
        }

        /** Returns the Java value for an already-consumed explicit JSON null. */
        public Object nullValue(final Type type) {
            // The mapper supplies both operations in the same callback so the context does not grow.
            return (codecLookup instanceof JsonNullHandler handler ? handler : JsonNullHandler.DEFAULT).nullValue(type);
        }

        @SuppressWarnings("unchecked")
        public <A> JsonCodec<A> codec(final Class<A> clazz) {
            return (JsonCodec<A>) codecLookup.apply(clazz);
        }

        @SuppressWarnings("unchecked")
        public <A> JsonCodec<A> codec(final Type type) {
            return type instanceof Class<?> clazz ? (JsonCodec<A>) codec(clazz) :
                    codecLookup instanceof TypeCodecLookup lookup ? (JsonCodec<A>) lookup.lookup(type) : null;
        }
    }
}
