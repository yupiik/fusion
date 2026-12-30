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
package io.yupiik.fusion.framework.processor;

import io.yupiik.fusion.framework.api.container.Types;
import io.yupiik.fusion.framework.processor.test.Compiler;
import io.yupiik.fusion.json.JsonException;
import io.yupiik.fusion.json.JsonMapper;
import io.yupiik.fusion.json.schema.JsonSchemaService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonOptionalValuesGeneratorTest {
    private static final String FIXTURE = "JsonOptionalValues";
    private static final String MODEL = "test.p." + FIXTURE;
    private static final String NULL_OPTIONALS = "\"text\":null,\"count\":null,\"total\":null,\"ratio\":null," +
            "\"nested\":null,\"choice\":null,\"models\":null";

    @Test
    void missingAndDuplicateNullResetToEmpty(@TempDir final Path work) throws IOException {
        new Compiler(work, FIXTURE).compileAndJsonAsserts((loader, mapper) -> {
            final var type = loader.apply(MODEL);
            final var missing = mapper.fromString(type, "{}");
            assertEquals(Optional.empty(), field(missing, "text"));
            assertEquals(OptionalInt.empty(), field(missing, "count"));
            assertEquals(OptionalLong.empty(), field(missing, "total"));
            assertEquals(OptionalDouble.empty(), field(missing, "ratio"));
            assertEquals(Optional.empty(), field(missing, "nested"));
            assertEquals(Optional.empty(), field(missing, "choice"));
            assertEquals(Optional.empty(), field(missing, "models"));
            assertEquals(missing, mapper.fromString(type, "{" + NULL_OPTIONALS + "}"));
            assertEquals(missing, mapper.fromString(type,
                    "{\"text\":\"before\",\"count\":0,\"total\":0,\"ratio\":0.0,\"nested\":{},\"choice\":\"FIRST\",\"models\":[]," + NULL_OPTIONALS + "}"));

            final var zero = mapper.fromString(type, "{\"text\":\"\",\"count\":0,\"total\":0,\"ratio\":0.0,\"models\":[]}");
            assertEquals(Optional.of(""), field(zero, "text"));
            assertEquals(OptionalInt.of(0), field(zero, "count"));
            assertEquals(OptionalLong.of(0), field(zero, "total"));
            assertEquals(OptionalDouble.of(0), field(zero, "ratio"));
            assertEquals(Optional.of(List.of()), field(zero, "models"));
            assertJson(mapper, "{\"text\":\"\",\"count\":0,\"total\":0,\"ratio\":0.0,\"models\":[]}", zero);
            assertJson(mapper, "{}", missing);
        });
    }

    @Test
    void presentPayloadsAndNullElementsKeepTheirJsonShapes(@TempDir final Path work) throws IOException {
        new Compiler(work, FIXTURE).compileAndJsonAsserts((loader, mapper) -> {
            final var type = loader.apply(MODEL);
            final var json = """
                    {"text":"text","count":-9,"total":4294967296,"ratio":1.25,
                     "nested":{"id":"a"},"choice":"SECOND","models":[{"id":"b"}],
                     "labels":[null,"tag",null],"counts":{"unset":null,"zero":0,"positive":7}}
                    """;
            final var result = mapper.fromString(type, json);
            final var nestedType = loader.apply(MODEL + "$Nested");
            final var choice = loader.apply(MODEL + "$Choice").getEnumConstants()[1];
            assertEquals(Optional.of("text"), field(result, "text"));
            assertEquals(OptionalInt.of(-9), field(result, "count"));
            assertEquals(OptionalLong.of(4294967296L), field(result, "total"));
            assertEquals(OptionalDouble.of(1.25), field(result, "ratio"));
            assertEquals(Optional.of(mapper.fromString(nestedType, "{\"id\":\"a\"}")), field(result, "nested"));
            assertEquals(Optional.of(choice), field(result, "choice"));
            assertEquals(Optional.of(List.of(mapper.fromString(nestedType, "{\"id\":\"b\"}"))), field(result, "models"));
            assertEquals(List.of(Optional.empty(), Optional.of("tag"), Optional.empty()), field(result, "labels"));
            assertEquals(Map.of("unset", OptionalInt.empty(), "zero", OptionalInt.of(0), "positive", OptionalInt.of(7)),
                    field(result, "counts"));

            final var elements = "\"labels\":[null,\"tag\",null],\"counts\":{\"unset\":null,\"zero\":0}";
            final var emptyOptionals = mapper.fromString(type, "{" + elements + "}");
            try (final var withNulls = mapper.as(JsonMapper.Configuring.class).orElseThrow().serializeNulls().build()) {
                assertJson(mapper, "{" + elements + "}", emptyOptionals);
                assertJson(withNulls, "{" + NULL_OPTIONALS + "," + elements + "}", emptyOptionals);
                for (final var mode : List.of(mapper, withNulls)) {
                    assertJson(mode, json, result);
                    assertEquals(result, mode.fromString(type, mode.toString(result)));
                }
            }
        });
    }

    @Test
    void malformedOptionalPayloads(@TempDir final Path work) throws IOException {
        new Compiler(work, FIXTURE).compileAndJsonAsserts((loader, mapper) -> {
            final var type = loader.apply(MODEL);
            for (final var member : List.of("\"text\":[]", "\"count\":\"0\"", "\"total\":false", "\"ratio\":{}",
                    "\"nested\":[]", "\"choice\":3", "\"models\":{}", "\"labels\":[null,{}]", "\"counts\":{\"bad\":[]}")) {
                final var json = "{" + member + "}";
                assertThrows(JsonException.class, () -> mapper.fromString(type, json), json);
            }
            try (final var legacy = mapper.as(JsonMapper.Configuring.class).orElseThrow().rejectIncompatibleValues(false).build()) {
                assertEquals(OptionalInt.of(7), field(legacy.fromString(type, "{\"count\":\"7\"}"), "count"));
                final var valid = "{\"nested\":null,\"labels\":[null,\"after\"],\"counts\":{\"n\":0}}";
                assertEquals(mapper.fromString(type, valid), legacy.fromString(type, valid));
                for (final var mode : List.of(mapper, legacy)) {
                    for (final var json : List.of("{\"text\":nul}", "{\"models\":[{\"id\":\"a\"},]}", "{\"counts\":{\"bad\":}}")) {
                        assertThrows(JsonException.class, () -> mode.fromString(type, json), json);
                    }
                }
            }
        });
    }

    @Test
    void schemasDescribeNullablePayloads(@TempDir final Path work) throws IOException {
        final var compiler = new Compiler(work, FIXTURE);
        compiler.compileAndJsonAsserts((loader, mapper) -> {
            final Map<String, Object> bundle;
            try {
                bundle = mapper.fromString(new Types.ParameterizedTypeImpl(Map.class, String.class, Object.class),
                        Files.readString(compiler.getClasses().resolve("META-INF/fusion/json/schemas.json")));
            } catch (final IOException e) {
                throw new IllegalStateException(e);
            }
            final var raw = node(bundle, "schemas", MODEL, "properties");
            final var draft = new JsonSchemaService().to2020Bundle(bundle);
            assertEquals(JsonSchemaService.SCHEMA_2020_12, draft.get("$schema"));
            final var projected = node(draft, "$defs", MODEL, "properties");

            Map.of("text", "string", "count", "integer", "total", "integer", "ratio", "number", "models", "array")
                    .forEach((name, type) -> assertNullableType(type, node(raw, name), node(projected, name)));
            assertNullableType("string", node(raw, "labels", "items"), node(projected, "labels", "items"));
            assertNullableType("integer", node(raw, "counts", "additionalProperties"), node(projected, "counts", "additionalProperties"));

            final var rawRef = "#/schemas/" + MODEL + ".Nested";
            final var draftRef = "#/$defs/" + MODEL + ".Nested";
            assertEquals(rawRef, node(raw, "models", "items").get("$ref"));
            assertEquals(Boolean.TRUE, node(raw, "nested").get("nullable"));
            assertEquals(rawRef, node(raw, "nested").get("$ref"));
            node(draft, "$defs", MODEL + ".Nested");
            assertNullableAlternative(node(projected, "nested"), "$ref", draftRef);

            final var choices = List.of("FIRST", "SECOND");
            assertEquals(Boolean.TRUE, node(raw, "choice").get("nullable"));
            assertEquals(choices, node(raw, "choice").get("enum"));
            assertNullableAlternative(node(projected, "choice"), "enum", choices);
        });
    }

    private void assertNullableType(final String type, final Map<?, ?> raw, final Map<?, ?> projected) {
        assertEquals(type, raw.get("type"), raw::toString);
        assertEquals(Boolean.TRUE, raw.get("nullable"), raw::toString);
        assertFalse(projected.containsKey("nullable"), projected::toString);
        final List<?> types = assertInstanceOf(List.class, projected.get("type"), projected::toString);
        assertTrue(types.size() == 2 && types.contains(type) && types.contains("null"), projected::toString);
    }

    private void assertNullableAlternative(final Map<?, ?> schema, final String keyword, final Object payload) {
        assertFalse(schema.containsKey("nullable"), schema::toString);
        final var type = schema.get("type");
        assertTrue(type == null || type instanceof List<?> types && types.contains("null"), schema::toString);
        if ("enum".equals(keyword) && schema.get("enum") instanceof List<?> values) {
            final var choices = (List<?>) payload;
            assertTrue(values.size() == choices.size() + 1 && values.stream().anyMatch(it -> it == null) && values.containsAll(choices),
                    schema::toString);
            return;
        }
        assertFalse(schema.containsKey(keyword), schema::toString);
        final List<?> alternatives = assertInstanceOf(List.class,
                schema.containsKey("anyOf") ? schema.get("anyOf") : schema.get("oneOf"), schema::toString);
        assertTrue(alternatives.contains(Map.of("type", "null")), schema::toString);
        assertTrue(alternatives.stream().anyMatch(it -> it instanceof Map<?, ?> branch && payload.equals(branch.get(keyword))), schema::toString);
    }

    private Map<?, ?> node(final Map<?, ?> root, final String... path) {
        var current = root;
        for (final var key : path) {
            current = assertInstanceOf(Map.class, current.get(key), String.join("/", path));
        }
        return current;
    }

    private void assertJson(final JsonMapper mapper, final String expected, final Object value) {
        assertEquals(mapper.fromString(Object.class, expected), mapper.fromString(Object.class, mapper.toString(value)));
    }

    private Object field(final Object model, final String name) {
        try {
            return model.getClass().getMethod(name).invoke(model);
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
