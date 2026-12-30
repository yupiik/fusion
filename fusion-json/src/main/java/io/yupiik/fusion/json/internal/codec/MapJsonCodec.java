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
package io.yupiik.fusion.json.internal.codec;

import io.yupiik.fusion.framework.api.container.Types;
import io.yupiik.fusion.json.JsonException;
import io.yupiik.fusion.json.internal.JsonStrings;
import io.yupiik.fusion.json.serialization.JsonCodec;
import io.yupiik.fusion.json.spi.JsonNullHandler;
import io.yupiik.fusion.json.spi.Parser;

import java.io.IOException;
import java.lang.reflect.Type;
import java.util.LinkedHashMap;
import java.util.Map;

import static io.yupiik.fusion.json.spi.Parser.Event.END_OBJECT;
import static io.yupiik.fusion.json.spi.Parser.Event.KEY_NAME;
import static io.yupiik.fusion.json.spi.Parser.Event.START_OBJECT;
import static io.yupiik.fusion.json.spi.Parser.Event.VALUE_NULL;

public class MapJsonCodec<A> implements JsonCodec<Map<String, A>> {
    private static final Object UNRESOLVED_NULL = new Object();

    private final JsonCodec<A> delegate;
    private final Type type;
    private final Type valueType;
    private final Object entryNull;

    public MapJsonCodec(final JsonCodec<A> delegate) {
        this(delegate.type(), delegate);
    }

    private MapJsonCodec(final Type valueType, final JsonCodec<A> delegate) {
        this(new Types.ParameterizedTypeImpl(Map.class, String.class, valueType), valueType, delegate);
    }

    public MapJsonCodec(final Type type, final Type valueType, final JsonCodec<A> delegate) {
        this(type, valueType, delegate, null);
    }

    public MapJsonCodec(final Type type, final Type valueType, final JsonCodec<A> delegate,
                        final JsonNullHandler nullHandler) {
        this.delegate = delegate;
        this.type = type;
        this.valueType = valueType;
        this.entryNull = valueType == null ? null :
                nullHandler == JsonNullHandler.DEFAULT ? nullHandler.nullValue(valueType) : UNRESOLVED_NULL;
    }

    @Override
    public Type type() {
        return type;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, A> read(final DeserializationContext context) throws IOException {
        final var reader = context.parser();
        if (!reader.hasNext()) {
            throw new JsonException("No value");
        }
        final var start = reader.next();
        if (start == VALUE_NULL) {
            return (Map<String, A>) context.nullValue(type);
        }
        if (start != START_OBJECT) {
            throw new JsonException("Expected=START_OBJECT, but got " + start);
        }

        final var instance = new LinkedHashMap<String, A>();
        if (entryNull != UNRESOLVED_NULL) {
            return readEntries(reader, context, instance, (A) entryNull);
        }

        // Context-dependent handlers are only consulted at the first explicit null.
        Parser.Event keyEvent;
        while (reader.hasNext() && (keyEvent = reader.next()) != END_OBJECT) {
            if (keyEvent != KEY_NAME) {
                throw new IllegalStateException("Expected=KEY_NAME, but got " + keyEvent);
            }
            final var key = reader.getString();
            if (!reader.hasNext()) {
                throw new JsonException("No value");
            }
            final var valueEvent = reader.next();
            if (valueEvent == VALUE_NULL) {
                final var nullValue = (A) context.nullValue(valueType);
                instance.put(key, nullValue);
                return readEntries(reader, context, instance, nullValue);
            }
            reader.rewind(valueEvent);
            instance.put(key, delegate.read(context));
        }
        return instance;
    }

    private Map<String, A> readEntries(final Parser reader, final DeserializationContext context,
                                       final Map<String, A> instance, final A nullValue) throws IOException {
        Parser.Event keyEvent;
        while (reader.hasNext() && (keyEvent = reader.next()) != END_OBJECT) {
            if (keyEvent != KEY_NAME) {
                throw new IllegalStateException("Expected=KEY_NAME, but got " + keyEvent);
            }
            final var key = reader.getString();
            if (!reader.hasNext()) {
                throw new JsonException("No value");
            }
            final var valueEvent = reader.next();
            if (valueEvent == VALUE_NULL) {
                instance.put(key, nullValue);
            } else {
                reader.rewind(valueEvent);
                instance.put(key, delegate.read(context));
            }
        }
        return instance;
    }

    @Override
    public void write(final Map<String, A> value, final SerializationContext context) throws IOException {
        final var writer = context.writer();
        final var it = value.entrySet().iterator();
        writer.write('{');
        while (it.hasNext()) {
            final var entry = it.next();
            if (entry == null) {
                continue;
            }

            JsonStrings.escapeCharsTo(entry.getKey(), writer);
            writer.write(':');
            if (entry.getValue() == null) {
                writer.write("null");
            } else {
                delegate.write(entry.getValue(), context);
            }
            if (it.hasNext()) {
                writer.write(',');
            }
        }
        writer.write('}');
    }
}
