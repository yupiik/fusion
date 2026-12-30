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

import io.yupiik.fusion.framework.api.container.Types.ParameterizedTypeImpl;
import io.yupiik.fusion.json.internal.JsonMapperImpl;
import io.yupiik.fusion.json.schema.JsonSchemaService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonUntypedOptionalSchemaTest {
    @Test
    void untypedPositionsStayUnconstrained(@TempDir final Path work) throws IOException {
        final var classes = compileModel(work);
        try (final var mapper = new JsonMapperImpl(List.of(), key -> Optional.empty())) {
            final Map<String, Object> bundle = mapper.fromString(new ParameterizedTypeImpl(Map.class, String.class, Object.class),
                    Files.readString(classes.resolve("META-INF/fusion/json/schemas.json")));
            final var raw = node(bundle, "schemas", "demo.UntypedOptionals", "properties");
            final var converted = node(new JsonSchemaService().to2020Bundle(bundle), "$defs", "demo.UntypedOptionals", "properties");
            for (final var properties : List.of(raw, converted)) {
                assertEquals(Map.of(), node(properties, "raw"));
                assertEquals(Map.of("description", "Any JSON value."), node(properties, "documented"));
                assertEquals(Map.of(), node(properties, "wrappedList", "items"));
                assertEquals(Map.of(), node(properties, "optionalEntries", "items"));
                assertEquals(Map.of(), node(properties, "optionalValues", "additionalProperties"));
            }
            assertEquals(node(raw, "ordinaryList").get("nullable"), node(raw, "optionalEntries").get("nullable"));
            assertEquals(node(converted, "ordinaryList").get("type"), node(converted, "optionalEntries").get("type"));
            assertEquals(Boolean.TRUE, node(raw, "optionalValues").get("nullable"));
            assertEquals(node(converted, "ordinaryMap").get("type"), node(converted, "optionalValues").get("type"));
            assertEquals(List.of("array", "null"), node(converted, "wrappedList").get("type"));
        }
    }

    private Path compileModel(final Path work) throws IOException {
        final var source = work.resolve("UntypedOptionals.java");
        Files.writeString(source, """
                package demo;

                import io.yupiik.fusion.framework.build.api.configuration.Property;
                import io.yupiik.fusion.framework.build.api.json.JsonModel;
                import java.util.List;
                import java.util.Map;
                import java.util.Optional;

                @JsonModel
                public record UntypedOptionals(
                        Optional raw,
                        @Property(documentation = "Any JSON value.") Optional<Object> documented,
                        Optional<List<Object>> wrappedList,
                        List<Optional<Object>> optionalEntries,
                        Map<String, Optional> optionalValues,
                        List<String> ordinaryList,
                        Map<String, String> ordinaryMap) {}
                """);
        final var classes = Files.createDirectory(work.resolve("classes"));
        final var compiler = ToolProvider.getSystemJavaCompiler();
        final var diagnostics = new StringWriter();
        try (final var manager = compiler.getStandardFileManager(null, null, null)) {
            final var task = compiler.getTask(diagnostics, manager, null,
                    List.of("-d", classes.toString(), "-Afusion.workdir=false"), null,
                    manager.getJavaFileObjectsFromPaths(List.of(source)));
            task.setProcessors(List.of(new FusionProcessor()));
            assertTrue(task.call(), diagnostics::toString);
        }
        return classes;
    }

    private Map<?, ?> node(final Map<?, ?> root, final String... path) {
        var current = root;
        for (final var key : path) {
            current = assertInstanceOf(Map.class, current.get(key), String.join("/", path));
        }
        return current;
    }
}
