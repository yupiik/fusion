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
package io.yupiik.fusion.framework.processor.internal.json;

import io.yupiik.fusion.framework.build.api.json.spi.JsonTypeContributor;
import io.yupiik.fusion.framework.processor.internal.meta.JsonSchema;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.ServiceLoader;

public final class CustomJsonTypes {
    private CustomJsonTypes() {
        // no-op
    }

    public static Map<String, JsonSchema> load(final String option) {
        final var types = new HashMap<String, JsonSchema>();
        final var json = new JsonMapperFacade();
        try {
            final var context = Thread.currentThread().getContextClassLoader();
            final var loader = context == null ? CustomJsonTypes.class.getClassLoader() : context;
            for (final var contributor : ServiceLoader.load(JsonTypeContributor.class, loader)) {
                contributor.types().forEach((name, schema) -> add(types, name, json.read(schema)));
            }
            if (option != null) {
                final var source = option.stripLeading().startsWith("{") ? option : Files.readString(Path.of(option));
                json.read(source).forEach((name, schema) -> add(types, name, schema));
            }
            return Map.copyOf(types);
        } catch (final IOException | RuntimeException e) {
            throw new IllegalArgumentException("Invalid fusion.json.customTypes or JsonTypeContributor: " + e.getMessage(), e);
        } finally {
            if (json.getMapper() != null) {
                json.getMapper().close();
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void add(final Map<String, JsonSchema> types, final String name, final Object value) {
        if (name.isBlank() || !(value instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("Expected a JSON schema object for '" + name + "'");
        }
        final var schema = new JsonSchema((Map<String, Object>) value);
        final var previous = types.putIfAbsent(name, schema);
        if (previous != null && !previous.equals(schema)) {
            throw new IllegalArgumentException("Conflicting JSON schemas for '" + name + "'");
        }
    }
}
