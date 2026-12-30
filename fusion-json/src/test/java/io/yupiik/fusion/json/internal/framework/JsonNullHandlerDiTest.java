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
package io.yupiik.fusion.json.internal.framework;

import io.yupiik.fusion.framework.api.ConfiguringContainer;
import io.yupiik.fusion.framework.api.Instance;
import io.yupiik.fusion.framework.api.container.Types.ParameterizedTypeImpl;
import io.yupiik.fusion.framework.api.container.bean.FunctionalBean;
import io.yupiik.fusion.framework.api.scope.DefaultScoped;
import io.yupiik.fusion.json.JsonMapper;
import io.yupiik.fusion.json.spi.JsonNullHandler;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.assertEquals;

class JsonNullHandlerDiTest {
    @Test
    void exactSpiBeanIsOwnedByTheMapperAndInheritedByConfiguredChildren() {
        final var events = new ArrayList<String>();
        final var type = new ParameterizedTypeImpl(List.class, String.class);
        final var exact = handlerBean(JsonNullHandler.class, 1, "exact", events);
        final var assignable = handlerBean(Handler.class, 2, "assignable", events);

        try (final var container = configuration().register(exact, assignable).start()) {
            try (final var handle = container.lookup(JsonMapper.class)) {
                final var mapper = handle.instance();
                assertEquals(List.of("exact"), mapper.fromString(type, "[null]"));
                try (final var child = mapper.as(JsonMapper.Configuring.class).orElseThrow().rejectDuplicateKeys(true).build();
                     final var grandchild = child.as(JsonMapper.Configuring.class).orElseThrow().build()) {
                    assertEquals(List.of("exact", "value"), child.fromString(type, "[null,\"value\"]"));
                    assertEquals(List.of("exact"), grandchild.fromString(type, "[null]"));
                }
                assertEquals(List.of("exact"), mapper.fromString(type, "[null]"));
            }
            assertEquals(List.of("create:exact"), events, "neither the child nor a lookup handle owns destruction");
        }
        assertEquals(List.of("create:exact", "destroy:exact"), events);
    }

    @Test
    void absentHandlerIsNotRetainedAsADependent() {
        try (final var container = configuration().start()) {
            final var dependents = new ArrayList<Instance<?>>();
            try (final var mapper = new JsonMapperBean().create(container, dependents)) {
                assertEquals(2, dependents.size(), "only codecs and configuration should be retained");
                assertEquals(OptionalInt.empty(), mapper.fromString(OptionalInt.class, "null"));
            } finally {
                dependents.forEach(Instance::close);
            }
        }
    }

    @Test
    void absentSpiBeanUsesDefaultsInParentAndChild() {
        final var strings = new ParameterizedTypeImpl(List.class, String.class);
        final var ints = new ParameterizedTypeImpl(List.class, OptionalInt.class);
        try (final var container = configuration().start();
             final var handle = container.lookup(JsonMapper.class)) {
            final var parent = handle.instance();
            try (final var child = parent.as(JsonMapper.Configuring.class).orElseThrow().serializeNulls().build()) {
                for (final var mapper : List.of(parent, child)) {
                    assertEquals(Collections.singletonList(null), mapper.fromString(strings, "[null]"));
                    assertEquals(List.of(OptionalInt.empty()), mapper.fromString(ints, "[null]"));
                }
            }
        }
    }

    private static ConfiguringContainer configuration() {
        return ConfiguringContainer.of().disableAutoDiscovery(true).register(new JsonModule());
    }

    private static FunctionalBean<Handler> handlerBean(final Type type, final int priority, final String label, final List<String> events) {
        return new FunctionalBean<>(type, DefaultScoped.class, priority, 0, Map.of(), (container, dependents) -> {
            events.add("create:" + label);
            return new Handler(label);
        }, null, null, (container, value) -> events.add("destroy:" + value.label()), false);
    }

    private record Handler(String label) implements JsonNullHandler {
        @Override
        public Object nullValue(final Type type) {
            return type == String.class ? label : DEFAULT.nullValue(type);
        }
    }
}
