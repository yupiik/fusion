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
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OptionalJsonCodecTest {
    @Test
    void rootOptionalUsesTheDeclaredPayloadOrObjectForRawOptional() {
        final var strings = new ParameterizedTypeImpl(Optional.class, String.class);
        final var integers = new ParameterizedTypeImpl(Optional.class, Integer.class);
        try (final var mapper = mapper()) {
            assertEquals(Optional.empty(), mapper.fromString(strings, "null"));
            assertEquals(Optional.of("text"), mapper.fromString(strings, "\"text\""));
            assertEquals(Optional.empty(), mapper.read(Optional.class, new StringReader("null")));
            assertEquals(Optional.of(BigDecimal.ONE), mapper.read(Optional.class, new StringReader("1")));
            assertEquals(Optional.of(1), mapper.fromString(integers, "1"));
            assertEquals(Optional.of(Map.of("key", true)), mapper.fromString(Optional.class, "{\"key\":true}"));
            assertEquals("null", mapper.toString(Optional.empty()));
            assertEquals("\"text\"", mapper.toString(Optional.of("text")));
            assertEquals("1", mapper.toString(Optional.of(1)));
            assertEquals("{\"key\":true}", mapper.toString(Optional.of(Map.of("key", true))));
        }
    }

    @Test
    void primitiveOptionalsUseTheNumericCodecs() {
        try (final var mapper = mapper()) {
            assertEquals(OptionalInt.empty(), mapper.fromString(OptionalInt.class, "null"));
            assertEquals(OptionalLong.empty(), mapper.fromString(OptionalLong.class, "null"));
            assertEquals(OptionalDouble.empty(), mapper.fromString(OptionalDouble.class, "null"));
            assertEquals(OptionalInt.of(-7), mapper.fromString(OptionalInt.class, "-7"));
            assertEquals(OptionalLong.of(4_000_000_000L), mapper.fromString(OptionalLong.class, "4000000000"));
            assertEquals(OptionalDouble.of(1.25), mapper.fromString(OptionalDouble.class, "1.25"));
            assertEquals("null", mapper.toString(OptionalInt.empty()));
            assertEquals("null", mapper.toString(OptionalLong.empty()));
            assertEquals("null", mapper.toString(OptionalDouble.empty()));
            assertEquals("-7", mapper.toString(OptionalInt.of(-7)));
            assertEquals("4000000000", mapper.toString(OptionalLong.of(4_000_000_000L)));
            assertEquals("1.25", mapper.toString(OptionalDouble.of(1.25)));
            assertThrows(JsonException.class, () -> mapper.fromString(OptionalInt.class, "\"7\""));
            try (final var lenient = mapper.as(JsonMapper.Configuring.class).orElseThrow().rejectIncompatibleValues(false).build()) {
                assertEquals(OptionalInt.of(7), lenient.fromString(OptionalInt.class, "\"7\""));
            }
        }
    }

    @Test
    void validatesOptionalPayloadsAndWholeDocuments() {
        final var strings = new ParameterizedTypeImpl(Optional.class, String.class);
        final var unsupported = new ParameterizedTypeImpl(Optional.class, StringBuilder.class);
        try (final var mapper = mapper()) {
            assertThrows(IllegalStateException.class, () -> mapper.fromString(unsupported, "null"));
            assertThrows(IllegalStateException.class, () -> mapper.fromString(unsupported, "\"text\""));
            assertThrows(JsonException.class, () -> mapper.fromString(strings, "true"));
            assertThrows(JsonException.class, () -> mapper.fromString(strings, ""));
            assertThrows(JsonException.class, () -> mapper.fromString(strings, "null true"));
            assertThrows(JsonException.class, () -> mapper.fromString(strings, "\"text\" false"));
            assertThrows(JsonException.class, () -> mapper.fromString(Optional.class, "{\"key\":[1"));
            try (final var validating = mapper.as(JsonMapper.Configuring.class).orElseThrow().rejectDuplicateKeys(true).build()) {
                assertEquals(Optional.of(Map.of("key", true)), validating.fromString(Optional.class, "{\"key\":true}"));
                assertThrows(JsonException.class, () -> validating.fromString(Optional.class, "{\"key\":true,\"key\":false}"));
                assertThrows(JsonException.class, () -> validating.fromString(Optional.class, "null true"));
            }
        }
    }

    @Test
    void erasedWritesHandleOptionalsAtEveryDepthWithoutInferringNestedElementTypes() {
        try (final var mapper = mapper()) {
            // Same runtime collection class, but a different payload shape on the next write.
            assertEquals("{\"items\":[\"warm-up\"]}",
                    mapper.toString(Map.of("items", new ArrayList<>(List.of("warm-up")))));
            final var items = new ArrayList<>(List.of(Optional.of("text"), OptionalInt.of(2),
                    Map.of("deep", List.of(OptionalDouble.of(1.5), OptionalLong.empty())), true));
            final var value = Map.of("items", items);
            final var json = "{\"items\":[\"text\",2,{\"deep\":[1.5,null]},true]}";
            final var decoded = Map.of("items", List.of("text", new BigDecimal("2"),
                    Map.of("deep", Arrays.asList(new BigDecimal("1.5"), null)), true));
            assertEquals(json, mapper.toString(value));
            assertEquals(json, mapper.toString(Optional.of(value)));
            assertEquals("[" + json + ",null]", mapper.toString(List.of(value, Optional.empty())));
            assertEquals(decoded, mapper.fromString(Object.class, json));
            assertEquals(Optional.of(decoded), mapper.fromString(Optional.class, json));
        }
    }

    @Test
    void customOptionalCodecsTakePrecedenceAtRootAndDuringErasedWrites() {
        final var exactType = new ParameterizedTypeImpl(Optional.class, StringBuilder.class);
        final JsonCodec<Optional<StringBuilder>> exact = new JsonCodec<>() {
            @Override
            public Type type() {
                return exactType;
            }

            @Override
            public Optional<StringBuilder> read(final DeserializationContext context) {
                context.parser().next();
                return Optional.of(new StringBuilder(context.parser().getString()));
            }

            @Override
            public void write(final Optional<StringBuilder> value, final SerializationContext context) {
                throw new UnsupportedOperationException();
            }
        };
        final JsonCodec<OptionalInt> primitive = new JsonCodec<>() {
            @Override
            public Type type() {
                return OptionalInt.class;
            }

            @Override
            public OptionalInt read(final DeserializationContext context) {
                context.parser().next();
                return OptionalInt.of(Integer.parseInt(context.parser().getString()));
            }

            @Override
            public void write(final OptionalInt value, final SerializationContext context) throws IOException {
                context.writer().write("\"" + value.getAsInt() + "\"");
            }
        };
        try (final var mapper = mapper(exact, primitive)) {
            final Optional<StringBuilder> read = mapper.fromString(exactType, "\"custom\"");
            assertEquals("custom", read.orElseThrow().toString());
            assertEquals(OptionalInt.of(3), mapper.fromString(OptionalInt.class, "\"3\""));
            assertEquals("\"3\"", mapper.toString(OptionalInt.of(3)));
            assertEquals("[true,{\"optional\":\"3\"}]", mapper.toString(List.of(true, Map.of("optional", OptionalInt.of(3)))));
        }
    }

    private JsonMapperImpl mapper(final JsonCodec<?>... codecs) {
        return new JsonMapperImpl(List.of(codecs), key -> Optional.empty());
    }
}
