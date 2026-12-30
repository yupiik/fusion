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
package io.yupiik.fusion.json;

import io.yupiik.fusion.framework.api.container.Types.ParameterizedTypeImpl;
import io.yupiik.fusion.json.internal.JsonMapperImpl;
import io.yupiik.fusion.json.serialization.JsonCodec;
import io.yupiik.fusion.json.serialization.JsonCodecFactory;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JsonCodecFactoryTest {
    @Test
    void specializesOnlyMissingTypesAndSharesTheCacheWithChildren() {
        final var factory = new RawBoxCodec();
        final var strings = new ParameterizedTypeImpl(Box.class, String.class);
        final var integers = new ParameterizedTypeImpl(Box.class, Integer.class);
        final var nested = new ParameterizedTypeImpl(Box.class, new ParameterizedTypeImpl(List.class, Integer.class));
        try (final var mapper = new JsonMapperImpl(List.of(factory, new BoxCodec(strings, null)), key -> Optional.empty());
             final var child = mapper.as(JsonMapper.Configuring.class).orElseThrow().build()) {
            assertEquals(new Box<>("raw"), mapper.fromString(Box.class, "\"raw\""));
            assertEquals(new Box<>("exact"), mapper.fromString(strings, "\"exact\""));
            assertEquals(new Box<>(1), mapper.fromString(integers, "1"));
            assertEquals(new Box<>(List.of(2)), child.fromString(nested, "[2]"));
            assertEquals(new Box<>(3), child.fromString(new ParameterizedTypeImpl(Box.class, Integer.class), "3"));
            assertEquals(List.of(integers, nested), factory.requests);
            assertThrows(IllegalStateException.class, () -> mapper.fromString(
                    new ParameterizedTypeImpl(Box.class, StringBuilder.class), "null"));
        }
    }

    private record Box<T>(T value) {
    }

    private static class BoxCodec implements JsonCodec<Box<?>> {
        private final Type type;
        private final JsonCodec<?> delegate;

        private BoxCodec(final Type type, final JsonCodec<?> delegate) {
            this.type = type;
            this.delegate = delegate;
        }

        @Override
        public Type type() {
            return type;
        }

        @Override
        public Box<?> read(final DeserializationContext context) throws IOException {
            final var payload = delegate == null ? context.codec(String.class) : delegate;
            return new Box<>(payload.read(context));
        }

        @Override
        public void write(final Box<?> value, final SerializationContext context) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class RawBoxCodec extends BoxCodec implements JsonCodecFactory {
        private final List<Type> requests = new ArrayList<>();

        private RawBoxCodec() {
            super(Box.class, null);
        }

        @Override
        public JsonCodec<?> create(final ParameterizedType type, final TypeCodecLookup lookup) {
            requests.add(type);
            final var delegate = lookup.lookup(type.getActualTypeArguments()[0]);
            return delegate == null ? null : new BoxCodec(type, delegate);
        }
    }
}
