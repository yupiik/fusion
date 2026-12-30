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
import io.yupiik.fusion.json.internal.codec.StringJsonCodec;
import io.yupiik.fusion.json.serialization.JsonCodec;
import io.yupiik.fusion.json.spi.JsonNullHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.StringReader;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static io.yupiik.fusion.json.spi.Parser.Event.VALUE_STRING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class JsonNullHandlerTest {
    @ParameterizedTest
    @MethodSource("optionalTypes")
    void typedOptionalEntries(final Type elementType, final Object empty) {
        final var listType = containerType(List.class, elementType);
        final var setType = containerType(Set.class, elementType);
        final var mapType = containerType(Map.class, elementType);
        final var nulls = "[" + String.join(",", Collections.nCopies(32, "null")) + "]";
        try (final var mapper = new JsonMapperImpl(List.of(), key -> Optional.empty(), null, JsonNullHandler.DEFAULT)) {
            assertEquals(Collections.nCopies(32, empty), mapper.fromString(listType, nulls));
            assertEquals(Set.of(empty), mapper.fromString(setType, nulls));
            assertEquals(Map.of("a", empty, "b", empty, "c", empty),
                    mapper.fromString(mapType, "{\"a\":null,\"b\":null,\"c\":null}"));

            final Map<String, ?> nested = mapper.fromString(containerType(Map.class, containerType(List.class, setType)),
                    "{\"items\":[null,[null,null],[]],\"nil\":null}");
            assertEquals(Arrays.asList(null, Set.of(empty), Set.of()), nested.get("items"));
            assertTrue(nested.containsKey("nil"));
            assertNull(nested.get("nil"));

            for (final var type : List.of(listType, setType, mapType)) {
                assertNull(mapper.fromString(type, "null"));
            }
        }
    }

    @Test
    void nestedTypedEntryPassesTheFullOptionalTypeToTheHandler() {
        final var optionalString = new ParameterizedTypeImpl(Optional.class, String.class);
        final var optionalInteger = new ParameterizedTypeImpl(Optional.class, Integer.class);
        final var replacement = Optional.of("replacement");
        try (final var mapper = new JsonMapperImpl(List.of(), key -> Optional.empty(), null,
                type -> optionalString.equals(type) ? replacement : JsonNullHandler.DEFAULT.nullValue(type))) {
            final var json = "{\"items\":[null,null]}";
            assertEquals(Map.of("items", List.of(replacement, replacement)),
                    mapper.fromString(containerType(Map.class, containerType(List.class, optionalString)), json));
            assertEquals(Map.of("items", List.of(Optional.empty(), Optional.empty())),
                    mapper.fromString(containerType(Map.class, containerType(List.class, optionalInteger)), json));
        }
    }

    @Test
    void defaultRulesPreservePrimitiveAndObjectBehavior() {
        try (final var mapper = new JsonMapperImpl(List.of(), key -> Optional.empty(), null, JsonNullHandler.DEFAULT)) {
            Map.<Class<?>, Object>of(boolean.class, false, int.class, 0, long.class, 0L, float.class, 0f, double.class, 0d)
                    .forEach((type, expected) -> {
                        assertEquals(expected, JsonNullHandler.DEFAULT.nullValue(type));
                        assertEquals(expected, mapper.read(type, new StringReader("null")));
                    });
            assertNull(mapper.fromString(Integer.class, "null"));
            assertNull(JsonNullHandler.DEFAULT.nullValue(Object.class));
            assertNull(JsonNullHandler.DEFAULT.nullValue(containerType(List.class, OptionalInt.class)));
            assertEquals(Arrays.asList(null, "value", null),
                    mapper.fromString(containerType(List.class, Object.class), "[null,\"value\",null]"));
            final Map<String, ?> map = mapper.fromString(containerType(Map.class, Object.class), "{\"nil\":null}");
            assertEquals(Collections.singletonMap("nil", null), map);
        }
    }

    @Test
    void onlyDeclaredObjectPositionsUseTheHandler() {
        try (final var mapper = new JsonMapperImpl(List.of(), key -> Optional.empty(), null,
                type -> type == Object.class ? "replacement" : JsonNullHandler.DEFAULT.nullValue(type))) {
            assertEquals("replacement", mapper.fromString(Object.class, "null"));
            assertEquals(List.of("replacement"), mapper.fromString(containerType(List.class, Object.class), "[null]"));
            assertEquals(Map.of("key", "replacement"), mapper.fromString(containerType(Map.class, Object.class), "{\"key\":null}"));
            assertEquals(Map.of("items", Arrays.asList(null, Collections.singletonMap("key", null))),
                    mapper.fromString(Object.class, "{\"items\":[null,{\"key\":null}]}"));
        }
    }

    @Test
    void customRootsAndCodecContextUseTheHandler() {
        final var type = new ParameterizedTypeImpl(Token.class, String.class);
        final var codec = new TokenCodec(type);
        final var replacement = new Token<>("replacement");
        try (final var mapper = new JsonMapperImpl(List.of(codec), key -> Optional.empty(), null,
                requested -> type.equals(requested) ? replacement : JsonNullHandler.DEFAULT.nullValue(requested))) {
            assertEquals(replacement, mapper.fromString(type, "null"));
            assertEquals(0, codec.reads);
            assertEquals(replacement, mapper.fromString(type, "\"context\""));
            assertEquals(new Token<>("value"), mapper.fromString(type, "\"value\""));
        }
    }

    @Test
    void cachedMapCodecDoesNotHideOrLeakTheHandler() {
        final var type = containerType(Map.class, String.class);
        final var json = "{\"value\":\"text\",\"nil\":null}";
        final var values = new LinkedHashMap<String, String>();
        values.put("value", "text");
        values.put("nil", null);
        try (final var first = stringMapper("first");
             final var second = stringMapper("second");
             final var defaults = new JsonMapperImpl(List.of(), key -> Optional.empty())) {
            assertEquals(json, first.toString(values)); // Write builds a wrapper before the first typed read.
            assertEquals(Map.of("value", "text", "nil", "first"), first.fromString(type, json));
            assertEquals(Map.of("value", "text", "nil", "second"), second.fromString(type, json));
            assertEquals(json, second.toString(values)); // Read-side refinement must not change serialization.
            assertEquals(values, defaults.fromString(type, json));
            assertEquals(Map.of("value", "text", "nil", "first"), first.fromString(type, json));
        }
    }

    @Test
    void typedContainersDoNotCallTheHandlerWithoutNulls() {
        final var map = Map.of("key", "value");
        final var list = List.of("value");
        try (final var mapper = new JsonMapperImpl(List.of(), key -> Optional.empty(), null, type -> {
            throw new AssertionError("Unexpected null handler call for " + type);
        })) {
            final var mapJson = mapper.toString(map); // Cache the map codec before the first typed read.
            assertEquals("{\"key\":\"value\"}", mapJson);
            assertEquals(map, mapper.fromString(containerType(Map.class, String.class), mapJson));
            final var listJson = mapper.toString(list);
            assertEquals("[\"value\"]", listJson);
            assertEquals(list, mapper.fromString(containerType(List.class, String.class), listJson));
        }
    }

    @Test
    void typedStringListWithDefaultHandler() {
        final var type = containerType(List.class, String.class);
        try (final var mapper = new JsonMapperImpl(List.of(), key -> Optional.empty(), null, JsonNullHandler.DEFAULT)) {
            assertEquals(Arrays.asList(null, "line\nbreak", "a\"b", null),
                    mapper.fromString(type, "[null,\"line\\nbreak\",\"a\\\"b\",null]"));
            assertEquals("Expected VALUE_STRING",
                    assertThrows(JsonException.class, () -> mapper.fromString(type, "[\"value\",42]")).getMessage());
            assertThrows(JsonException.class, () -> mapper.fromString(type, "[\"value\",1e+]"));
        }
    }

    @Test
    void typedStringListUsesOverriddenCodecRead() {
        final var codec = new StringJsonCodec() {
            @Override
            public String read(final DeserializationContext context) {
                return "custom:" + super.read(context);
            }
        };
        try (final var mapper = new JsonMapperImpl(List.of(codec), key -> Optional.empty(), null, JsonNullHandler.DEFAULT)) {
            assertEquals(Arrays.asList("custom:first", null, "custom:second"),
                    mapper.fromString(containerType(List.class, String.class), "[\"first\",null,\"second\"]"));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void typedContainersDoNotResolveNullPerEntry(final boolean returnJavaNull) {
        for (final var raw : List.of(List.class, Set.class, Map.class)) {
            final var elementType = new CountingType();
            final var type = containerType(raw, elementType);
            final var codec = new TokenCodec(elementType);
            final var calls = new AtomicInteger();
            final var replacement = returnJavaNull ? null : new Token<>("replacement");
            final var entries = new StringJoiner(",", raw == Map.class ? "{" : "[", raw == Map.class ? "}" : "]");
            final var list = new ArrayList<Token<String>>();
            final var map = new LinkedHashMap<String, Token<String>>();
            for (int i = 0; i < 128; i++) {
                final var key = "k" + i;
                final boolean isNull = i % 4 != 3;
                final var value = isNull ? replacement : new Token<>("value");
                entries.add((raw == Map.class ? "\"" + key + "\":" : "") + (isNull ? "null" : "\"value\""));
                list.add(value);
                map.put(key, value);
            }
            final Object expected = raw == Map.class ? map : raw == Set.class ? new HashSet<>(list) : list;
            try (final var mapper = new JsonMapperImpl(List.of(codec), key -> Optional.empty(), null, requested -> {
                if (elementType.equals(requested)) {
                    calls.incrementAndGet();
                    return replacement;
                }
                return JsonNullHandler.DEFAULT.nullValue(requested);
            })) {
                for (int pass = 0; pass < 2; pass++) { // Both cold and cached container codecs.
                    final int previousCalls = calls.get();
                    codec.typeCalls = 0;
                    elementType.hashCalls = 0;
                    codec.reads = 0;
                    assertEquals(expected, mapper.fromString(type, entries.toString()), raw.getSimpleName());
                    assertEquals(32, codec.reads, "only the non-null entries go to the codec");
                    assertTrue(calls.get() - previousCalls <= 1, "SPI lookup count for " + raw);
                    assertTrue(codec.typeCalls <= 2, "codec type() lookup count for " + raw);
                    assertTrue(elementType.hashCalls <= 6, "type-key lookup count for " + raw);
                }
                assertTrue(calls.get() > 0, "even a Java-null result must be resolved through the SPI for " + raw);
            }
        }
    }

    private static Stream<Arguments> optionalTypes() {
        return Stream.of(
                arguments(new ParameterizedTypeImpl(Optional.class, String.class), Optional.empty()),
                arguments(OptionalInt.class, OptionalInt.empty()),
                arguments(OptionalLong.class, OptionalLong.empty()),
                arguments(OptionalDouble.class, OptionalDouble.empty()));
    }

    private static JsonMapper stringMapper(final String replacement) {
        return new JsonMapperImpl(List.of(), key -> Optional.empty(), null,
                type -> type == String.class ? replacement : JsonNullHandler.DEFAULT.nullValue(type));
    }

    private static Type containerType(final Class<?> raw, final Type element) {
        return raw == Map.class ? new ParameterizedTypeImpl(raw, String.class, element) : new ParameterizedTypeImpl(raw, element);
    }

    private record Token<T>(T value) {
    }

    private static final class CountingType extends ParameterizedTypeImpl {
        private int hashCalls;

        private CountingType() {
            super(Token.class, String.class);
        }

        @Override
        public int hashCode() {
            hashCalls++;
            return super.hashCode();
        }
    }

    private static final class TokenCodec implements JsonCodec<Token<String>> {
        private final Type type;
        private int typeCalls;
        private int reads;

        private TokenCodec(final Type type) {
            this.type = type;
        }

        @Override
        public Type type() {
            typeCalls++;
            return type;
        }

        @Override
        @SuppressWarnings("unchecked")
        public Token<String> read(final DeserializationContext context) {
            reads++;
            assertEquals(VALUE_STRING, context.parser().next());
            final var value = context.parser().getString();
            return "context".equals(value) ? (Token<String>) context.nullValue(type) : new Token<>(value);
        }

        @Override
        public void write(final Token<String> token, final SerializationContext context) throws IOException {
            context.codec(String.class).write(token.value(), context);
        }
    }
}
