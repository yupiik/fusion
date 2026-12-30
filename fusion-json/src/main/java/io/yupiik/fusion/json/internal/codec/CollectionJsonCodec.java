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
import io.yupiik.fusion.json.serialization.JsonCodec;
import io.yupiik.fusion.json.spi.JsonNullHandler;
import io.yupiik.fusion.json.spi.Parser;

import java.io.IOException;
import java.lang.reflect.Type;
import java.util.Collection;
import java.util.function.Supplier;

import static io.yupiik.fusion.json.spi.Parser.Event.END_ARRAY;
import static io.yupiik.fusion.json.spi.Parser.Event.START_ARRAY;
import static io.yupiik.fusion.json.spi.Parser.Event.VALUE_NULL;
import static io.yupiik.fusion.json.spi.Parser.Event.VALUE_STRING;

public class CollectionJsonCodec<A, L extends Collection<A>> implements JsonCodec<L> {
    private static final Object UNRESOLVED_NULL = new Object();

    private final JsonCodec<A> delegate;
    private final Supplier<L> collectionFactory;
    private final Type type;
    private final Type elementType;
    private final Object elementNull;

    public CollectionJsonCodec(final JsonCodec<A> delegate, final Class<?> rawType, final Supplier<L> collectionFactory) {
        this(rawType, delegate == null ? Object.class : delegate.type(), delegate, collectionFactory);
    }

    private CollectionJsonCodec(final Class<?> rawType, final Type elementType, final JsonCodec<A> delegate,
                                final Supplier<L> collectionFactory) {
        this(new Types.ParameterizedTypeImpl(rawType, elementType), elementType, delegate, collectionFactory);
    }

    public CollectionJsonCodec(final Type type, final Type elementType, final JsonCodec<A> delegate,
                               final Supplier<L> collectionFactory) {
        this(type, elementType, delegate, collectionFactory, null);
    }

    public CollectionJsonCodec(final Type type, final Type elementType, final JsonCodec<A> delegate,
                               final Supplier<L> collectionFactory, final JsonNullHandler nullHandler) {
        this.delegate = delegate;
        this.collectionFactory = collectionFactory;
        this.type = type;
        this.elementType = elementType;
        this.elementNull = elementType == null ? null :
                nullHandler == JsonNullHandler.DEFAULT ? nullHandler.nullValue(elementType) : UNRESOLVED_NULL;
    }

    @Override
    public Type type() {
        return type;
    }

    @Override
    @SuppressWarnings("unchecked")
    public L read(final DeserializationContext context) throws IOException {
        final var reader = context.parser();
        if (!reader.hasNext()) {
            throw new JsonException("No value");
        }

        final var next = reader.next();
        if (next == VALUE_NULL) {
            return (L) context.nullValue(type);
        }
        if (next != START_ARRAY) {
            throw new JsonException("Expected=START_ARRAY, but got " + next);
        }

        final JsonCodec<A> itemCodec = delegate == null ? (JsonCodec<A>) context.codec(Object.class) : delegate;
        final var instance = collectionFactory.get();
        // Use the exact built-in codec class to avoid bypassing overrides.
        if (elementNull != null || delegate == null || delegate.getClass() != StringJsonCodec.class) {
            return readElements(reader, context, instance, itemCodec);
        }

        Parser.Event event;
        while (reader.hasNext() && (event = reader.next()) != END_ARRAY) {
            if (event == VALUE_NULL) {
                instance.add(null);
            } else if (event == VALUE_STRING) {
                instance.add((A) reader.getString());
            } else {
                throw new JsonException("Expected VALUE_STRING");
            }
        }

        return instance;
    }

    @SuppressWarnings("unchecked")
    private L readElements(final Parser reader, final DeserializationContext context, final L instance,
                           final JsonCodec<A> itemCodec) throws IOException {
        Object nullValue = elementNull;
        Parser.Event event;
        while (reader.hasNext() && (event = reader.next()) != END_ARRAY) {
            if (event == VALUE_NULL) {
                if (nullValue == UNRESOLVED_NULL) {
                    nullValue = context.nullValue(elementType);
                }
                instance.add((A) nullValue);
            } else {
                reader.rewind(event);
                instance.add(itemCodec.read(context));
            }
        }

        return instance;
    }

    @Override
    public void write(final L value, final SerializationContext context) throws IOException {
        if (delegate == null) {
            writeDynamic(value, context);
            return;
        }
        final var writer = context.writer();
        final var it = value.iterator();
        writer.write('[');
        while (it.hasNext()) {
            final var next = it.next();
            if (next == null) {
                writer.write("null");
            } else {
                delegate.write(next, context);
            }
            if (it.hasNext()) {
                writer.write(',');
            }
        }
        writer.write(']');
    }

    @SuppressWarnings("unchecked")
    private void writeDynamic(final L value, final SerializationContext context) throws IOException {
        final var writer = context.writer();
        writer.write('[');
        boolean first = true;
        Class<?> lastCodecType = null;
        JsonCodec<Object> lastCodec = null;
        for (final var item : value) {
            if (first) {
                first = false;
            } else {
                writer.write(',');
            }
            if (item == null) {
                writer.write("null");
                continue;
            }
            final var itemClass = item.getClass();
            if (itemClass != lastCodecType) {
                final Class<?> codecType = item instanceof java.util.Map<?, ?> || item instanceof Collection<?> ? Object.class : itemClass;
                lastCodec = (JsonCodec<Object>) context.codec(codecType);
                if (lastCodec == null && item instanceof Number) {
                    lastCodec = context.codec(Object.class);
                }
                if (lastCodec == null) {
                    throw new IllegalStateException("No codec for '" + itemClass.getTypeName() + "'");
                }
                lastCodecType = itemClass;
            }
            lastCodec.write(item, context);
        }
        writer.write(']');
    }
}
