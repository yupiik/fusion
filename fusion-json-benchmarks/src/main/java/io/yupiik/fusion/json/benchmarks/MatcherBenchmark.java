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

import io.yupiik.fusion.json.internal.JsonMapperImpl;
import io.yupiik.fusion.json.serialization.JsonCodec;
import io.yupiik.fusion.json.spi.JsonCodecMatcher;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;

@State(Scope.Thread)
public class MatcherBenchmark {
    @Param({"0", "1", "2", "3"})
    public int count;
    private final Value root = new First();
    private final List<Value> list = new ArrayList<>();
    private final LinkedHashMap<String, Value> map = new LinkedHashMap<>();
    private JsonMapperImpl mapper;
    private List<JsonCodec<?>> codecs;

    @Setup
    public void setup() {
        final var registered = new ArrayList<JsonCodec<?>>();
        if (count == 0) {
            registered.add(new Writer(First.class));
            registered.add(new Writer(Second.class));
        } else {
            registered.add(new MatchingWriter(Value.class));
            if (count >= 2) {
                registered.add(new MatchingWriter(Other.class));
            }
            if (count >= 3) {
                registered.add(new MatchingWriter(Third.class));
            }
        }
        codecs = List.copyOf(registered);
        mapper = new JsonMapperImpl(codecs, key -> Optional.empty());
        for (int i = 0; i < 64; i++) {
            list.add(i % 2 == 0 ? root : new Second());
            map.put("k" + i, root);
        }
        if (!"1".equals(root()) || !list().equals("[" + "1,".repeat(63) + "1]") ||
                !map().equals(map.keySet().stream().map(k -> "\"" + k + "\":1").collect(java.util.stream.Collectors.joining(",", "{", "}")))) {
            throw new IllegalStateException("Incorrect writer");
        }
    }

    @TearDown
    public void close() {
        mapper.close();
    }

    @Benchmark
    public String exact() {
        return mapper.toString(1);
    }

    @Benchmark
    public String root() {
        return mapper.toString(root);
    }

    @Benchmark
    public String list() {
        return mapper.toString(list);
    }

    @Benchmark
    public String map() {
        return mapper.toString(map);
    }

    @Benchmark
    public String constructAndWrite() {
        try (final var fresh = new JsonMapperImpl(codecs, key -> Optional.empty())) {
            return fresh.toString(root);
        }
    }

    private interface Value {}
    private interface Other extends Value {}
    private interface Third extends Value {}
    private record First() implements Value {}
    private record Second() implements Value {}

    private static class Writer implements JsonCodec<Value> {
        private final Class<?> type;

        private Writer(final Class<?> type) {
            this.type = type;
        }

        @Override
        public Class<?> type() {
            return type;
        }

        @Override
        public Value read(final DeserializationContext context) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void write(final Value value, final SerializationContext context) throws IOException {
            context.writer().write('1');
        }
    }

    private static final class MatchingWriter extends Writer implements JsonCodecMatcher {
        private MatchingWriter(final Class<?> type) {
            super(type);
        }

        @Override
        public boolean supports(final Class<?> type) {
            return type().isAssignableFrom(type);
        }
    }
}
