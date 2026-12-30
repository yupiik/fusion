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
import io.yupiik.fusion.json.serialization.JsonCodec;
import io.yupiik.fusion.json.serialization.JsonCodecFactory;

import java.io.IOException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.function.Function;

import static io.yupiik.fusion.json.spi.Parser.Event.VALUE_NULL;

/** An optional has the JSON shape of its payload, or a literal null when empty. */
public class OptionalJsonCodec<A, P> implements JsonCodec<A> {
    private final Type type;
    private final Class<P> payloadType;
    private volatile JsonCodec<P> delegate;
    private final Function<P, A> wrap;
    private final Function<A, P> unwrap;

    private OptionalJsonCodec(final Type type, final Class<P> payloadType, final JsonCodec<P> delegate,
                              final Function<P, A> wrap, final Function<A, P> unwrap) {
        this.type = type;
        this.payloadType = payloadType;
        this.delegate = delegate;
        this.wrap = wrap;
        this.unwrap = unwrap;
    }

    public static final class Raw extends OptionalJsonCodec<Optional<Object>, Object> implements JsonCodecFactory {
        public Raw() {
            super(Optional.class, Object.class, null, Optional::ofNullable, value -> value.orElse(null));
        }

        @Override
        public JsonCodec<?> create(final ParameterizedType type, final TypeCodecLookup lookup) {
            final var arguments = type.getActualTypeArguments();
            return arguments.length == 1 ? optional(type, lookup.lookup(arguments[0])) : null;
        }
    }

    private static <P> JsonCodec<Optional<P>> optional(final Type type, final JsonCodec<P> delegate) {
        if (delegate == null) {
            return null;
        }
        return new OptionalJsonCodec<>(type, null, delegate, Optional::ofNullable, value -> value.orElse(null));
    }

    public static JsonCodec<OptionalInt> optionalInt() {
        return new OptionalJsonCodec<>(OptionalInt.class, Integer.class, null,
                value -> value == null ? OptionalInt.empty() : OptionalInt.of(value),
                value -> value.isPresent() ? value.getAsInt() : null);
    }

    public static JsonCodec<OptionalLong> optionalLong() {
        return new OptionalJsonCodec<>(OptionalLong.class, Long.class, null,
                value -> value == null ? OptionalLong.empty() : OptionalLong.of(value),
                value -> value.isPresent() ? value.getAsLong() : null);
    }

    public static JsonCodec<OptionalDouble> optionalDouble() {
        return new OptionalJsonCodec<>(OptionalDouble.class, Double.class, null,
                value -> value == null ? OptionalDouble.empty() : OptionalDouble.of(value),
                value -> value.isPresent() ? value.getAsDouble() : null);
    }

    @Override
    public Type type() {
        return type;
    }

    @Override
    @SuppressWarnings("unchecked")
    public A read(final DeserializationContext context) throws IOException {
        final var parser = context.parser();
        if (!parser.hasNext()) {
            throw new JsonException("No value");
        }
        final var event = parser.next();
        if (event == VALUE_NULL) {
            return (A) context.nullValue(type);
        }
        parser.rewind(event);
        var codec = delegate;
        if (codec == null) {
            codec = context.codec(payloadType);
            delegate = codec;
        }
        return wrap.apply(codec.read(context));
    }

    @Override
    public void write(final A value, final SerializationContext context) throws IOException {
        final var payload = value == null ? null : unwrap.apply(value);
        if (payload == null) {
            context.writer().write("null");
        } else {
            var codec = delegate;
            if (codec == null) {
                codec = context.codec(payloadType);
                delegate = codec;
            }
            codec.write(payload, context);
        }
    }
}
