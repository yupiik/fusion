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
package io.yupiik.fusion.json.benchmarks;

import io.yupiik.fusion.framework.api.container.Types;
import io.yupiik.fusion.json.JsonMapper;
import io.yupiik.fusion.json.benchmarks.model.Flat;
import io.yupiik.fusion.json.benchmarks.model.FusionModule;
import io.yupiik.fusion.json.benchmarks.model.WithList;
import io.yupiik.fusion.json.internal.JsonMapperImpl;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.concurrent.TimeUnit;

@Fork(1)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class NullReadBenchmark {
    private static final int SIZE = 64;
    private static final Types.ParameterizedTypeImpl LIST_TYPE = new Types.ParameterizedTypeImpl(List.class, String.class);
    private static final Types.ParameterizedTypeImpl MAP_TYPE = new Types.ParameterizedTypeImpl(Map.class, String.class, String.class);

    @Benchmark
    public List<String> typedList(final Containers state) {
        return state.mapper.fromString(LIST_TYPE, state.listJson);
    }

    @Benchmark
    public Map<String, String> typedMap(final Containers state) {
        return state.mapper.fromString(MAP_TYPE, state.mapJson);
    }

    @Benchmark
    public Flat generatedFlat(final Records state) {
        return state.mapper.fromString(Flat.class, Records.FLAT_JSON);
    }

    @Benchmark
    public WithList generatedWithList(final Records state) {
        return state.mapper.fromString(WithList.class, Records.WITH_LIST_JSON);
    }

    public enum Nulls {
        NONE, HALF, ALL
    }

    @State(Scope.Thread)
    public static class Containers {
        @Param({"NONE", "HALF", "ALL"})
        public Nulls nulls;

        private JsonMapper mapper;
        private String listJson;
        private String mapJson;

        @Setup(Level.Trial)
        public void setup() {
            final var list = new StringJoiner(",", "[", "]");
            final var map = new StringJoiner(",", "{", "}");
            final var expectedList = new ArrayList<String>(SIZE);
            final var expectedMap = new LinkedHashMap<String, String>();
            for (int i = 0; i < SIZE; i++) {
                final var value = switch (nulls) {
                    case NONE -> "value-" + i;
                    case HALF -> i % 2 == 0 ? null : "value-" + i;
                    case ALL -> null;
                };
                final var key = "key-" + i;
                final var token = value == null ? "null" : '"' + value + '"';
                expectedList.add(value);
                expectedMap.put(key, value);
                list.add(token);
                map.add('"' + key + "\":" + token);
            }
            listJson = list.toString();
            mapJson = map.toString();
            mapper = new JsonMapperImpl(List.of(), key -> Optional.empty());
            ensure("typed list " + nulls, expectedList, mapper.fromString(LIST_TYPE, listJson));
            ensure("typed map " + nulls, expectedMap, mapper.fromString(MAP_TYPE, mapJson));
        }

        @TearDown(Level.Trial)
        public void tearDown() throws Exception {
            mapper.close();
        }
    }

    @State(Scope.Thread)
    public static class Records {
        private static final String FLAT_JSON = """
                {"name":"service-a","city":null,"country":"France","age":42,"id":123456789,"active":true}
                """.strip();
        private static final String WITH_LIST_JSON = "{\"id\":\"id-1\",\"items\":[null," + FLAT_JSON + ",null," + FLAT_JSON + "]}";

        private JsonMapper mapper;

        @Setup(Level.Trial)
        public void setup() {
            mapper = new JsonMapperImpl(
                    List.of(FusionModule.Flat$FusionJsonCodec(), FusionModule.WithList$FusionJsonCodec()),
                    key -> Optional.empty());
            final var flat = new Flat("service-a", null, "France", 42, 123456789L, true);
            ensure("generated Flat", flat, mapper.fromString(Flat.class, FLAT_JSON));
            ensure("generated WithList", new WithList("id-1", Arrays.asList(null, flat, null, flat)),
                    mapper.fromString(WithList.class, WITH_LIST_JSON));
        }

        @TearDown(Level.Trial)
        public void tearDown() throws Exception {
            mapper.close();
        }
    }

    private static void ensure(final String workload, final Object expected, final Object actual) {
        if (!expected.equals(actual)) {
            throw new IllegalStateException(workload + ": expected " + expected + ", got " + actual);
        }
    }
}
