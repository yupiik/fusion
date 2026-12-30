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

import java.io.IOException;
import java.lang.reflect.Type;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.function.Function;

import static io.yupiik.fusion.json.spi.Parser.Event.VALUE_NULL;

/** An optional has the JSON shape of its payload, or a literal null when empty. */
public final class OptionalJsonCodec<A, P> implements JsonCodec<A> {
    private final Type type;
    private final JsonCodec<P> delegate;
    private final Function<P, A> wrap;
    private final Function<A, P> unwrap;

    private OptionalJsonCodec(final Type type, final JsonCodec<P> delegate, final Function<P, A> wrap,
                              final Function<A, P> unwrap) {
        this.type = type;
        this.delegate = delegate;
        this.wrap = wrap;
        this.unwrap = unwrap;
    }

    public static <P> JsonCodec<Optional<P>> optional(final Type type, final JsonCodec<P> delegate) {
        return new OptionalJsonCodec<>(type, delegate, Optional::ofNullable, value -> value.orElse(null));
    }

    @SuppressWarnings("unchecked")
    public static JsonCodec<OptionalInt> optionalInt(final JsonCodec<?> delegate) {
        return new OptionalJsonCodec<>(OptionalInt.class, (JsonCodec<Integer>) delegate,
                value -> value == null ? OptionalInt.empty() : OptionalInt.of(value),
                value -> value.isPresent() ? value.getAsInt() : null);
    }

    @SuppressWarnings("unchecked")
    public static JsonCodec<OptionalLong> optionalLong(final JsonCodec<?> delegate) {
        return new OptionalJsonCodec<>(OptionalLong.class, (JsonCodec<Long>) delegate,
                value -> value == null ? OptionalLong.empty() : OptionalLong.of(value),
                value -> value.isPresent() ? value.getAsLong() : null);
    }

    @SuppressWarnings("unchecked")
    public static JsonCodec<OptionalDouble> optionalDouble(final JsonCodec<?> delegate) {
        return new OptionalJsonCodec<>(OptionalDouble.class, (JsonCodec<Double>) delegate,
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
        return wrap.apply(delegate.read(context));
    }

    @Override
    public void write(final A value, final SerializationContext context) throws IOException {
        final var payload = value == null ? null : unwrap.apply(value);
        if (payload == null) {
            context.writer().write("null");
        } else {
            delegate.write(payload, context);
        }
    }
}
