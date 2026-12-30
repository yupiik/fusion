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
import io.yupiik.fusion.json.spi.JsonCodecMatcher;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JsonCodecMatcherTest {
    @Test
    void sharesHitsAndMissesButNeverInfersReaders() {
        final var codec = new Writer(Value.class);
        try (final var mapper = new JsonMapperImpl(List.of(codec), key -> Optional.empty());
             final var child = mapper.as(JsonMapper.Configuring.class).orElseThrow().build()) {
            final var item = new Item();
            IntStream.range(0, 100).parallel().forEach(i -> {
                assertEquals("[1,2,1]", mapper.toString(List.of(item, 2, item)));
                assertEquals("{\"a\":1}", child.toString(Map.of("a", item)));
                assertEquals("1", child.toString(item));
                assertThrows(IllegalStateException.class, () -> mapper.toString(new Unknown()));
            });
            assertEquals(2, codec.calls.get());
            assertThrows(IllegalStateException.class, () -> mapper.fromString(Item.class, "1"));
            assertThrows(IllegalStateException.class, () -> child.fromString(
                    new ParameterizedTypeImpl(Map.class, String.class, Item.class), "{}"));
        }
    }

    @Test
    void cachesAmbiguityAndPrefersExactCodecs() {
        final var first = new Writer(Value.class);
        final var second = new Writer(Other.class);
        try (final var mapper = new JsonMapperImpl(List.of(first, second), key -> Optional.empty())) {
            assertThrows(IllegalStateException.class, () -> mapper.toString(new Item()));
            assertThrows(IllegalStateException.class, () -> mapper.toString(List.of(new Item())));
        }
        try (final var mapper = new JsonMapperImpl(List.of(first, second, new Writer(Item.class)), key -> Optional.empty())) {
            assertEquals("1", mapper.toString(new Item()));
        }
        assertEquals(1, first.calls.get());
        assertEquals(1, second.calls.get());
    }

    private sealed interface Value permits Item {}
    private interface Other {}
    private record Item() implements Value, Other {}
    private record Unknown() {}

    private record Writer(Class<?> type, AtomicInteger calls) implements JsonCodec<Object>, JsonCodecMatcher {
        private Writer(final Class<?> type) {
            this(type, new AtomicInteger());
        }

        @Override
        public boolean supports(final Class<?> candidate) {
            calls.incrementAndGet();
            return type.isAssignableFrom(candidate);
        }

        @Override
        public Object read(final DeserializationContext context) {
            throw new AssertionError();
        }

        @Override
        public void write(final Object value, final SerializationContext context) throws IOException {
            context.writer().write('1');
        }
    }
}
