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

import io.yupiik.fusion.json.JsonException;
import io.yupiik.fusion.json.internal.JsonStrings;
import io.yupiik.fusion.json.serialization.ExtendedWriter;
import io.yupiik.fusion.json.serialization.JsonCodec;
import io.yupiik.fusion.json.spi.JsonNullHandler;
import io.yupiik.fusion.json.spi.Parser;

import java.io.IOException;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Function;
import java.util.function.IntUnaryOperator;

// hosts the utilities shared by the generated codecs to keep the generated sources small,
// the helper behaviors (attribute ordering, null handling) are part of the generation contract
// so they must stay stable
public abstract class BaseJsonCodec<A> implements JsonCodec<A> {
    protected static final char[] NULL = "null".toCharArray();
    protected static final char[] TRUE = "true".toCharArray();
    protected static final char[] FALSE = "false".toCharArray();
    private static final char[] LONG_MIN_VALUE = String.valueOf(Long.MIN_VALUE).toCharArray();
    private static final Object UNRESOLVED_NULL = new Object();

    protected final Type type;

    protected BaseJsonCodec(final Type type) {
        this.type = type;
    }

    @Override
    public Type type() {
        return type;
    }

    protected void writeJsonOthers(final Map<String, Object> others, final SerializationContext context) throws IOException {
        final var delegate = context.codec(Object.class);
        final var writer = context.writer();
        boolean first = true;
        for (final var entry : others.entrySet()) {
            if (!first) {
                writer.write(',');
            }
            JsonStrings.escapeCharsTo(entry.getKey(), writer);
            writer.write(':');
            delegate.write(entry.getValue(), context);
            first = false;
        }
    }

    // all the writeXxx(boolean, char[], ...) helpers take the "is it the first attribute" flag and
    // return its new value: false when something was written, unchanged when the attribute was skipped
    protected boolean writeJsonOthers(final boolean firstAttribute, final char[] name, final Map<String, Object> value,
                                      final SerializationContext context) throws IOException {
        if (value == null || value.isEmpty()) {
            return firstAttribute;
        }
        // note: the name is not written, the attributes of the map are flattened in the enclosing object
        final var delegate = context.codec(Object.class);
        final var writer = context.writer();
        var first = firstAttribute;
        for (final var entry : value.entrySet()) {
            first = separator(first, context);
            JsonStrings.escapeCharsTo(entry.getKey(), writer);
            writer.write(':');
            delegate.write(entry.getValue(), context);
        }
        return first;
    }

    protected boolean separator(final boolean firstAttribute, final SerializationContext context) throws IOException {
        if (!firstAttribute) {
            context.writer().write(',');
        }
        return false;
    }

    protected boolean writeNullAttribute(final boolean firstAttribute, final char[] name,
                                         final SerializationContext context) throws IOException {
        if (!context.needsNull()) {
            return firstAttribute;
        }
        final var first = separator(firstAttribute, context);
        final var writer = context.writer();
        writer.write(name);
        writer.write(NULL);
        return first;
    }

    protected boolean writeValue(final boolean firstAttribute, final char[] name, final String rawJson,
                                 final SerializationContext context) throws IOException {
        final var first = separator(firstAttribute, context);
        final var writer = context.writer();
        writer.write(name);
        writer.write(rawJson);
        return first;
    }

    protected boolean writeValue(final boolean firstAttribute, final char[] name, final int value,
                                 final SerializationContext context) throws IOException {
        return writeValue(firstAttribute, name, (long) value, context);
    }

    protected boolean writeValue(final boolean firstAttribute, final char[] name, final long value,
                                 final SerializationContext context) throws IOException {
        final var first = separator(firstAttribute, context);
        final var writer = context.writer();
        writer.write(name);
        writeLong(writer, value, context);
        return first;
    }

    protected boolean writeValue(final boolean firstAttribute, final char[] name, final boolean value,
                                 final SerializationContext context) throws IOException {
        final var first = separator(firstAttribute, context);
        final var writer = context.writer();
        writer.write(name);
        writer.write(value ? TRUE : FALSE);
        return first;
    }

    protected boolean writeValue(final boolean firstAttribute, final char[] name, final double value,
                                 final SerializationContext context) throws IOException {
        return writeValue(firstAttribute, name, String.valueOf(value), context);
    }

    protected boolean writeNullable(final boolean firstAttribute, final char[] name, final Object value,
                                    final SerializationContext context) throws IOException {
        if (value == null) {
            return writeNullAttribute(firstAttribute, name, context);
        }
        if (value instanceof Integer i) {
            return writeValue(firstAttribute, name, i.longValue(), context);
        }
        if (value instanceof Long l) {
            return writeValue(firstAttribute, name, l.longValue(), context);
        }
        if (value instanceof Boolean b) {
            return writeValue(firstAttribute, name, b.booleanValue(), context);
        }
        return writeValue(firstAttribute, name, String.valueOf(value), context);
    }

    protected boolean writeString(final boolean firstAttribute, final char[] name, final CharSequence value,
                                  final SerializationContext context) throws IOException {
        if (value == null) {
            return writeNullAttribute(firstAttribute, name, context);
        }
        final var first = separator(firstAttribute, context);
        final var writer = context.writer();
        writer.write(name);
        JsonStrings.escapeCharsTo(value, writer);
        return first;
    }

    // digits are written from the context scratch buffer to avoid an allocation per numeric attribute
    private static void writeLong(final ExtendedWriter writer, final long value, final SerializationContext context) throws IOException {
        if (value == Long.MIN_VALUE) { // can't be negated
            writer.write(LONG_MIN_VALUE);
            return;
        }
        final var buffer = context.numberBuffer();
        int idx = 20;
        final boolean negative = value < 0;
        long remaining = negative ? -value : value;
        do {
            buffer[--idx] = (char) ('0' + (remaining % 10));
            remaining /= 10;
        } while (remaining != 0);
        if (negative) {
            buffer[--idx] = '-';
        }
        writer.write(buffer, idx, 20 - idx);
    }

    protected <T> boolean writeWithCodec(final boolean firstAttribute, final char[] name, final T value,
                                         final Class<T> type, final SerializationContext context) throws IOException {
        if (value == null) {
            return writeNullAttribute(firstAttribute, name, context);
        }
        final var codec = context.codec(type);
        final var first = separator(firstAttribute, context);
        context.writer().write(name);
        codec.write(value, context);
        return first;
    }

    protected boolean writeRawCollection(final boolean firstAttribute, final char[] name, final Collection<?> value,
                                         final SerializationContext context) throws IOException {
        if (value == null) {
            return writeNullAttribute(firstAttribute, name, context);
        }
        final var first = separator(firstAttribute, context);
        final var writer = context.writer();
        writer.write(name);
        writer.write('[');
        final var it = value.iterator();
        while (it.hasNext()) {
            writer.write(String.valueOf(it.next()));
            if (it.hasNext()) {
                writer.write(',');
            }
        }
        writer.write(']');
        return first;
    }

    protected boolean writeStringCollection(final boolean firstAttribute, final char[] name,
                                            final Collection<? extends CharSequence> value,
                                            final SerializationContext context) throws IOException {
        if (value == null) {
            return writeNullAttribute(firstAttribute, name, context);
        }
        final var first = separator(firstAttribute, context);
        final var writer = context.writer();
        writer.write(name);
        writer.write('[');
        final var it = value.iterator();
        while (it.hasNext()) {
            final var next = it.next();
            if (next == null) {
                writer.write(NULL);
            } else {
                JsonStrings.escapeCharsTo(next, writer);
            }
            if (it.hasNext()) {
                writer.write(',');
            }
        }
        writer.write(']');
        return first;
    }

    protected <T> boolean writeCollection(final boolean firstAttribute, final char[] name,
                                          final Collection<? extends T> value, final Class<T> itemType,
                                          final SerializationContext context) throws IOException {
        if (value == null) {
            return writeNullAttribute(firstAttribute, name, context);
        }
        final var codec = context.codec(itemType);
        final var first = separator(firstAttribute, context);
        final var writer = context.writer();
        writer.write(name);
        writer.write('[');
        final var it = value.iterator();
        while (it.hasNext()) {
            final var next = it.next();
            if (next == null) {
                writer.write(NULL);
            } else {
                codec.write(next, context);
            }
            if (it.hasNext()) {
                writer.write(',');
            }
        }
        writer.write(']');
        return first;
    }

    protected boolean writeRawMap(final boolean firstAttribute, final char[] name, final Map<String, ?> value,
                                  final SerializationContext context) throws IOException {
        if (value == null) {
            return writeNullAttribute(firstAttribute, name, context);
        }
        final var first = separator(firstAttribute, context);
        final var writer = context.writer();
        writer.write(name);
        writer.write('{');
        final var it = value.entrySet().iterator();
        while (it.hasNext()) {
            final var next = it.next();
            JsonStrings.escapeCharsTo(next.getKey(), writer);
            writer.write(':');
            writer.write(String.valueOf(next.getValue()));
            if (it.hasNext()) {
                writer.write(',');
            }
        }
        writer.write('}');
        return first;
    }

    protected boolean writeStringMap(final boolean firstAttribute, final char[] name,
                                     final Map<String, ? extends CharSequence> value,
                                     final SerializationContext context) throws IOException {
        if (value == null) {
            return writeNullAttribute(firstAttribute, name, context);
        }
        final var first = separator(firstAttribute, context);
        final var writer = context.writer();
        writer.write(name);
        writer.write('{');
        final var it = value.entrySet().iterator();
        while (it.hasNext()) {
            final var next = it.next();
            JsonStrings.escapeCharsTo(next.getKey(), writer);
            writer.write(':');
            if (next.getValue() == null) {
                writer.write(NULL);
            } else {
                JsonStrings.escapeCharsTo(next.getValue(), writer);
            }
            if (it.hasNext()) {
                writer.write(',');
            }
        }
        writer.write('}');
        return first;
    }

    protected <T> boolean writeMapWithCodec(final boolean firstAttribute, final char[] name,
                                            final Map<String, ? extends T> value, final Class<T> valueType,
                                            final SerializationContext context) throws IOException {
        if (value == null) {
            return writeNullAttribute(firstAttribute, name, context);
        }
        final var codec = context.codec(valueType);
        final var first = separator(firstAttribute, context);
        final var writer = context.writer();
        writer.write(name);
        writer.write('{');
        final var it = value.entrySet().iterator();
        while (it.hasNext()) {
            final var next = it.next();
            JsonStrings.escapeCharsTo(next.getKey(), writer);
            writer.write(':');
            if (next.getValue() == null) {
                writer.write(NULL);
            } else {
                codec.write(next.getValue(), context);
            }
            if (it.hasNext()) {
                writer.write(',');
            }
        }
        writer.write('}');
        return first;
    }
    protected boolean writeRawMapList(final boolean firstAttribute, final char[] name,
                                      final Map<String, ? extends Collection<?>> value,
                                      final SerializationContext context) throws IOException {
        if (value == null) {
            return writeNullAttribute(firstAttribute, name, context);
        }
        final var first = separator(firstAttribute, context);
        final var writer = context.writer();
        writer.write(name);
        writer.write('{');
        boolean firstEntry = true;
        for (final var entry : value.entrySet()) {
            final var rawNextValue = entry.getValue();
            if (rawNextValue == null) { // unlikely but possible
                continue;
            }
            if (!firstEntry) {
                writer.write(',');
            }
            firstEntry = false;
            JsonStrings.escapeCharsTo(entry.getKey(), writer);
            writer.write(":[");
            final var nextValue = rawNextValue.iterator();
            while (nextValue.hasNext()) {
                writer.write(String.valueOf(nextValue.next()));
                if (nextValue.hasNext()) {
                    writer.write(',');
                }
            }
            writer.write(']');
        }
        writer.write('}');
        return first;
    }

    protected boolean writeStringMapList(final boolean firstAttribute, final char[] name,
                                         final Map<String, ? extends Collection<? extends CharSequence>> value,
                                         final SerializationContext context) throws IOException {
        if (value == null) {
            return writeNullAttribute(firstAttribute, name, context);
        }
        final var first = separator(firstAttribute, context);
        final var writer = context.writer();
        writer.write(name);
        writer.write('{');
        boolean firstEntry = true;
        for (final var entry : value.entrySet()) {
            final var rawNextValue = entry.getValue();
            if (rawNextValue == null) { // unlikely but possible
                continue;
            }
            if (!firstEntry) {
                writer.write(',');
            }
            firstEntry = false;
            JsonStrings.escapeCharsTo(entry.getKey(), writer);
            writer.write(":[");
            final var nextValue = rawNextValue.iterator();
            while (nextValue.hasNext()) {
                final var item = nextValue.next();
                if (item == null) {
                    writer.write(NULL);
                } else {
                    JsonStrings.escapeCharsTo(item, writer);
                }
                if (nextValue.hasNext()) {
                    writer.write(',');
                }
            }
            writer.write(']');
        }
        writer.write('}');
        return first;
    }

    protected <T> boolean writeMapListWithCodec(final boolean firstAttribute, final char[] name,
                                                final Map<String, ? extends Collection<? extends T>> value,
                                                final Class<T> itemType,
                                                final SerializationContext context) throws IOException {
        if (value == null) {
            return writeNullAttribute(firstAttribute, name, context);
        }
        final var itemCodec = context.codec(itemType);
        final var first = separator(firstAttribute, context);
        final var writer = context.writer();
        writer.write(name);
        writer.write('{');
        boolean firstEntry = true;
        for (final var entry : value.entrySet()) {
            final var rawNextValue = entry.getValue();
            if (rawNextValue == null) { // unlikely but possible
                continue;
            }
            if (!firstEntry) {
                writer.write(',');
            }
            firstEntry = false;
            JsonStrings.escapeCharsTo(entry.getKey(), writer);
            writer.write(":[");
            final var nextValue = rawNextValue.iterator();
            while (nextValue.hasNext()) {
                final var item = nextValue.next();
                if (item == null) {
                    writer.write(NULL);
                } else {
                    itemCodec.write(item, context);
                }
                if (nextValue.hasNext()) {
                    writer.write(',');
                }
            }
            writer.write(']');
        }
        writer.write('}');
        return first;
    }

    protected <T> List<T> readList(final DeserializationContext context, final Class<T> itemType) throws IOException {
        return readCollection(context, new ArrayList<>(), itemType, context.codec(itemType));
    }

    protected <T> Set<T> readSet(final DeserializationContext context, final Class<T> itemType) throws IOException {
        return readCollection(context, new HashSet<>(), itemType, context.codec(itemType));
    }

    @SuppressWarnings("unchecked")
    protected <T> Map<String, T> readMap(final DeserializationContext context, final Class<T> valueType) throws IOException {
        final var delegate = context.codec(valueType);
        final var reader = context.parser();
        if (readNullOrStart(reader, Parser.Event.START_OBJECT)) {
            return null;
        }

        final var instance = new LinkedHashMap<String, T>();
        Object nullValue = UNRESOLVED_NULL;
        Parser.Event event;
        while (reader.hasNext() && (event = reader.next()) != Parser.Event.END_OBJECT) {
            if (event != Parser.Event.KEY_NAME) {
                throw new IllegalStateException("Expected=KEY_NAME, but got " + event);
            }
            final var key = reader.getString();
            event = nextValue(reader);
            if (event == Parser.Event.VALUE_NULL) {
                if (nullValue == UNRESOLVED_NULL) {
                    nullValue = context.nullValue(valueType);
                }
                instance.put(key, (T) nullValue);
            } else {
                reader.rewind(event);
                instance.put(key, delegate.read(context));
            }
        }
        return instance;
    }

    protected <T> Map<String, List<T>> readMapList(final DeserializationContext context, final Class<T> itemType) throws IOException {
        final var delegate = context.codec(itemType);
        final var reader = context.parser();
        if (readNullOrStart(reader, Parser.Event.START_OBJECT)) {
            return null;
        }

        final var instance = new LinkedHashMap<String, List<T>>();
        Parser.Event event;
        while (reader.hasNext() && (event = reader.next()) != Parser.Event.END_OBJECT) {
            reader.rewind(event);

            final var keyEvent = reader.next();
            if (keyEvent != Parser.Event.KEY_NAME) {
                throw new IllegalStateException("Expected=KEY_NAME, but got " + keyEvent);
            }
            instance.put(reader.getString(), readCollection(context, new ArrayList<>(), itemType, delegate));
        }
        return instance;
    }

    @SuppressWarnings("unchecked")
    private <T, C extends Collection<T>> C readCollection(final DeserializationContext context, final C instance,
                                                           final Class<T> itemType, final JsonCodec<T> delegate) throws IOException {
        final var reader = context.parser();
        if (readNullOrStart(reader, Parser.Event.START_ARRAY)) {
            return null;
        }

        Object nullValue = UNRESOLVED_NULL;
        Parser.Event event;
        while (reader.hasNext() && (event = reader.next()) != Parser.Event.END_ARRAY) {
            if (event == Parser.Event.VALUE_NULL) {
                if (nullValue == UNRESOLVED_NULL) {
                    nullValue = context.nullValue(itemType);
                }
                instance.add((T) nullValue);
            } else {
                reader.rewind(event);
                instance.add(delegate.read(context));
            }
        }
        return instance;
    }

    private boolean readNullOrStart(final Parser parser, final Parser.Event start) {
        if (!parser.hasNext()) {
            throw new JsonException("No value");
        }
        final var event = parser.next();
        if (event == Parser.Event.VALUE_NULL) {
            return true;
        }
        if (event != start) {
            throw new JsonException("Expected=" + start + ", but got " + event);
        }
        return false;
    }

    private static Parser.Event nextValue(final Parser parser) {
        if (!parser.hasNext()) {
            throw new JsonException("No value");
        }
        return parser.next();
    }

    public enum ContainerKind {
        VALUE(null), LIST(Parser.Event.START_ARRAY), SET(Parser.Event.START_ARRAY),
        MAP(Parser.Event.START_OBJECT), MAP_LIST(Parser.Event.START_OBJECT);

        private final int acceptedEvents;

        ContainerKind(final Parser.Event start) {
            acceptedEvents = start == null ? 0 : (1 << start.ordinal()) | (1 << Parser.Event.VALUE_NULL.ordinal());
        }
    }

    public enum ValueKind {
        BOOLEAN(Parser.Event.VALUE_TRUE, Parser.Event.VALUE_FALSE),
        BIG_DECIMAL(Parser.Event.VALUE_NUMBER, Parser.Event.VALUE_STRING),
        NUMBER(Parser.Event.VALUE_NUMBER), INTEGER(Parser.Event.VALUE_NUMBER),
        LONG(Parser.Event.VALUE_NUMBER), DOUBLE(Parser.Event.VALUE_NUMBER),
        STRING(Parser.Event.VALUE_STRING), ENUM(Parser.Event.VALUE_STRING),
        LOCAL_DATE(Parser.Event.VALUE_STRING), LOCAL_DATE_TIME(Parser.Event.VALUE_STRING),
        OFFSET_DATE_TIME(Parser.Event.VALUE_STRING), ZONED_DATE_TIME(Parser.Event.VALUE_STRING),
        GENERIC_OBJECT(Parser.Event.values()), MODEL(Parser.Event.START_OBJECT);

        private final int acceptedEvents;

        ValueKind(final Parser.Event... events) {
            int mask = 1 << Parser.Event.VALUE_NULL.ordinal();
            for (final var event : events) {
                mask |= 1 << event.ordinal();
            }
            acceptedEvents = mask;
        }
    }

    public record FieldMeta<A>(
            char[] jsonName,
            int slotIndex,
            ContainerKind container,
            ValueKind valueKind,
            boolean isWrapper,
            boolean isOthers,
            Class<?> delegateType,
            Function<A, Object> accessor,
            int order,
            char[] keyPrefix,
            Type declaredType
    ) {
        public FieldMeta(final char[] jsonName, final int slotIndex, final ContainerKind container, final ValueKind valueKind,
                         final boolean isWrapper, final boolean isOthers, final Class<?> delegateType,
                         final Function<A, Object> accessor, final int order, final char[] keyPrefix) {
            this(jsonName, slotIndex, container, valueKind, isWrapper, isOthers, delegateType, accessor, order, keyPrefix, null);
        }
    }

    // keys are sorted by length at generation time and the codec passes a generated length -> first index
    // switch (KEYS_OFFSETS__), so matchString only scans the candidates sharing the incoming key length:
    // no String allocation, no map usage, no runtime search, no sparse table
    protected <A> A readObject(final DeserializationContext context, final char[][] keys, final IntUnaryOperator keyLengths,
                               final FieldMeta<A>[] fields, final Function<Object[], A> factory) throws IOException {
        return readObject(context, keys, keyLengths, fields, factory, Set.of());
    }

    protected <A> A readObject(final DeserializationContext context, final char[][] keys, final IntUnaryOperator keyLengths,
                               final FieldMeta<A>[] fields, final Function<Object[], A> factory,
                               final Set<String> ignoredNames) throws IOException {
        return readObject(context, keys, keyLengths, fields, factory, ignoredNames, null, -1);
    }

    protected <A> A readObject(final DeserializationContext context, final char[][] keys, final IntUnaryOperator keyLengths,
                               final FieldMeta<A>[] fields, final Function<Object[], A> factory,
                               final Set<String> ignoredNames, final Object[] defaults, int othersSlot) throws IOException {
        final var parser = context.parser();
        if (readNullOrStart(parser, Parser.Event.START_OBJECT)) {
            return null;
        }

        final Object[] slots;
        if (defaults != null) {
            slots = defaults.clone();
        } else {
            slots = new Object[fields.length];
            othersSlot = initializeDefaults(fields, slots);
        }
        final var others = othersSlot >= 0 ? new LinkedHashMap<String, Object>() : null;

        int key = -1;
        String fallbackKey = null;

        Parser.Event event;
        while (parser.hasNext()) {
            event = parser.next();
            if (key >= 0 && event != Parser.Event.KEY_NAME) {
                final var field = fields[key];
                final var declared = field.declaredType();
                if (declared != null) {
                    if (event == Parser.Event.VALUE_NULL) {
                        slots[field.slotIndex()] = context.nullValue(declared);
                    } else {
                        final var codec = context.codec(declared);
                        if (codec == null) {
                            throw missingFieldCodec(field);
                        }
                        parser.rewind(event);
                        slots[field.slotIndex()] = codec.read(context);
                    }
                    key = -1;
                    continue;
                }
                if (context.rejectIncompatibleValues() || field.valueKind() == ValueKind.NUMBER) {
                    validateValue(field, event);
                }
            }
            switch (event) {
                case KEY_NAME -> {
                    key = parser.matchString(keys, keyLengths);
                    if (key < 0 && (!ignoredNames.isEmpty() || othersSlot >= 0 || context.rejectUnknownFields())) {
                        final var name = parser.getString();
                        if (ignoredNames.contains(name)) {
                            skipIgnoredValue(parser);
                        } else if (othersSlot >= 0) {
                            fallbackKey = name;
                        } else if (context.rejectUnknownFields()) {
                            throw new JsonException("Unknown JSON member '" + name + "'");
                        }
                    }
                }
                case VALUE_STRING -> {
                    if (key >= 0) {
                        final var value = readStringValue(context, parser, event, fields[key]);
                        if (value != null) {
                            slots[fields[key].slotIndex()] = value;
                        }
                    } else if (others != null) {
                        others.put(fallbackKey, parser.getString());
                    }
                    key = -1;
                }
                case VALUE_NUMBER -> {
                    if (key >= 0) {
                        final var value = readNumberValue(context, parser, event, fields[key]);
                        if (value != null) {
                            slots[fields[key].slotIndex()] = value;
                        }
                    } else if (others != null) {
                        others.put(fallbackKey, parser.getBigDecimal());
                    }
                    key = -1;
                }
                case VALUE_TRUE, VALUE_FALSE -> {
                    if (key >= 0) {
                        final var field = fields[key];
                        if (field.valueKind() == ValueKind.BOOLEAN || field.valueKind() == ValueKind.GENERIC_OBJECT) {
                            slots[field.slotIndex()] = event == Parser.Event.VALUE_TRUE;
                        }
                    } else if (others != null) {
                        others.put(fallbackKey, event == Parser.Event.VALUE_TRUE);
                    }
                    key = -1;
                }
                case START_OBJECT -> {
                    if (key >= 0) {
                        final var field = fields[key];
                        switch (field.container()) {
                            case VALUE -> {
                                parser.rewind(event);
                                if (field.valueKind() == ValueKind.GENERIC_OBJECT) {
                                    slots[field.slotIndex()] = context.codec(Object.class).read(context);
                                } else {
                                    slots[field.slotIndex()] = context.codec(field.delegateType()).read(context);
                                }
                            }
                            case MAP -> {
                                parser.rewind(event);
                                if (field.valueKind() == ValueKind.GENERIC_OBJECT) {
                                    slots[field.slotIndex()] = context.codec(Object.class).read(context);
                                } else {
                                    slots[field.slotIndex()] = readMap(context, field.delegateType());
                                }
                            }
                            case MAP_LIST -> {
                                parser.rewind(event);
                                slots[field.slotIndex()] = readMapList(context, field.delegateType());
                            }
                            default -> parser.skipObject();
                        }
                    } else if (others != null) {
                        parser.rewind(event);
                        others.put(fallbackKey, context.codec(Object.class).read(context));
                    } else {
                        parser.skipObject();
                    }
                    key = -1;
                }
                case START_ARRAY -> {
                    if (key >= 0) {
                        final var field = fields[key];
                        switch (field.container()) {
                            case LIST -> {
                                parser.rewind(event);
                                slots[field.slotIndex()] = readList(context, field.delegateType());
                            }
                            case SET -> {
                                parser.rewind(event);
                                slots[field.slotIndex()] = readSet(context, field.delegateType());
                            }
                            case VALUE -> {
                                if (field.valueKind() == ValueKind.GENERIC_OBJECT) {
                                    parser.rewind(event);
                                    slots[field.slotIndex()] = readList(context, Object.class);
                                } else {
                                    parser.skipArray();
                                }
                            }
                            default -> parser.skipArray();
                        }
                    } else if (others != null) {
                        parser.rewind(event);
                        others.put(fallbackKey, context.codec(Object.class).read(context));
                    } else {
                        parser.skipArray();
                    }
                    key = -1;
                }
                case VALUE_NULL -> {
                    if (key >= 0) {
                        slots[fields[key].slotIndex()] = defaultValue(fields[key]);
                    } else if (others != null) {
                        others.put(fallbackKey, null);
                    }
                    key = -1;
                }
                case END_OBJECT -> {
                    if (othersSlot >= 0) {
                        slots[fields[othersSlot].slotIndex()] = others;
                    }
                    return factory.apply(slots);
                }
                default -> key = -1;
            }
        }
        throw new IllegalArgumentException("Object didn't end (missing END_OBJECT)");
    }

    private void skipIgnoredValue(final Parser parser) {
        switch (parser.next()) {
            case START_OBJECT -> parser.skipObject();
            case START_ARRAY -> parser.skipArray();
            default -> {
                // scalar values are fully consumed by next()
            }
        }
    }

    // Only immutable missing-field defaults belong in the template.
    protected static int initializeDefaults(final FieldMeta<?>[] fields, final Object[] slots) {
        int othersIndex = -1;
        for (int i = 0; i < fields.length; i++) {
            final var field = fields[i];
            if (field.isOthers()) {
                othersIndex = i;
            } else if (field.container() == ContainerKind.VALUE) {
                slots[field.slotIndex()] = defaultValue(field);
            }
        }
        return othersIndex;
    }

    private static Object defaultValue(final FieldMeta<?> field) {
        if (field.declaredType() != null) {
            return JsonNullHandler.DEFAULT.nullValue(field.declaredType());
        }
        if (field.container() != ContainerKind.VALUE || field.isWrapper()) {
            return null;
        }
        return switch (field.valueKind()) {
            case INTEGER -> 0;
            case LONG -> 0L;
            case BOOLEAN -> false;
            case DOUBLE -> 0d;
            default -> null;
        };
    }

    private void validateValue(final FieldMeta<?> field, final Parser.Event event) {
        final var container = field.container();
        final var valueKind = field.valueKind();
        final int expected = container == ContainerKind.VALUE ? valueKind.acceptedEvents : container.acceptedEvents;
        if ((expected & (1 << event.ordinal())) == 0) {
            throw new JsonException("Incompatible " + event + " for member '" + new String(field.jsonName()) +
                    "' (" + container + "/" + valueKind + ")");
        }
    }

    private static Object readStringValue(final DeserializationContext context, final Parser parser,
                                          final Parser.Event event, final FieldMeta<?> field) throws IOException {
        return switch (field.valueKind()) {
            case STRING, GENERIC_OBJECT -> parser.getString();
            case ENUM, BIG_DECIMAL, LOCAL_DATE, LOCAL_DATE_TIME, OFFSET_DATE_TIME, ZONED_DATE_TIME -> {
                parser.rewind(event);
                yield context.codec(field.delegateType()).read(context);
            }
            default -> null;
        };
    }

    private static Object readNumberValue(final DeserializationContext context, final Parser parser,
                                          final Parser.Event event, final FieldMeta<?> field) throws IOException {
        return switch (field.valueKind()) {
            case INTEGER -> parser.getInt();
            case LONG -> parser.getLong();
            case DOUBLE -> parser.getDouble();
            case BIG_DECIMAL -> {
                parser.rewind(event);
                yield context.codec(BigDecimal.class).read(context);
            }
            case NUMBER, GENERIC_OBJECT -> parser.getBigDecimal();
            default -> null;
        };
    }

    protected <A> void writeObject(final A instance, final SerializationContext context,
                                   final FieldMeta<A>[] fields) throws IOException {
        final var writer = context.writer();
        if (instance == null) {
            writer.write("null");
            return;
        }
        writer.write('{');
        boolean first = true;
        for (final var field : fields) {
            first = writeField(first, instance, field, context);
        }
        writer.write('}');
    }

    @SuppressWarnings("unchecked")
    private <A> boolean writeField(boolean first, final A instance, final FieldMeta<A> field,
                                   final SerializationContext context) throws IOException {
        if (field.isOthers()) {
            final var val = field.accessor().apply(instance);
            return writeJsonOthers(first, field.keyPrefix(), (Map<String, Object>) val, context);
        }
        final var value = field.accessor().apply(instance);
        if (value == null) {
            return writeNullAttribute(first, field.keyPrefix(), context);
        }
        return switch (field.container()) {
            case VALUE -> switch (field.valueKind()) {
                case INTEGER -> writeValue(first, field.keyPrefix(), ((Number) value).intValue(), context);
                case LONG -> writeValue(first, field.keyPrefix(), ((Number) value).longValue(), context);
                case DOUBLE -> writeValue(first, field.keyPrefix(), ((Number) value).doubleValue(), context);
                case BOOLEAN -> writeValue(first, field.keyPrefix(), (Boolean) value, context);
                case STRING -> writeString(first, field.keyPrefix(), (CharSequence) value, context);
                case GENERIC_OBJECT -> field.declaredType() == null ?
                        writeWithCodec(first, field.keyPrefix(), value, (Class<Object>) field.delegateType(), context) :
                        writeDeclared(first, field, value, context);
                case ENUM, BIG_DECIMAL, NUMBER, LOCAL_DATE, LOCAL_DATE_TIME, OFFSET_DATE_TIME, ZONED_DATE_TIME, MODEL ->
                        writeWithCodec(first, field.keyPrefix(), value, (Class<Object>) field.delegateType(), context);
            };
            case LIST, SET -> {
                if (field.valueKind() == ValueKind.STRING) {
                    yield writeStringCollection(first, field.keyPrefix(), (Collection<? extends CharSequence>) value, context);
                }
                if (field.valueKind() == ValueKind.INTEGER || field.valueKind() == ValueKind.LONG ||
                        field.valueKind() == ValueKind.DOUBLE || field.valueKind() == ValueKind.BOOLEAN) {
                    yield writeRawCollection(first, field.keyPrefix(), (Collection<?>) value, context);
                }
                yield writeCollection(first, field.keyPrefix(), (Collection<?>) value,
                        (Class<Object>) field.delegateType(), context);
            }
            case MAP -> {
                if (field.valueKind() == ValueKind.STRING) {
                    yield writeStringMap(first, field.keyPrefix(), (Map<String, ? extends CharSequence>) value, context);
                }
                if (field.valueKind() == ValueKind.INTEGER || field.valueKind() == ValueKind.LONG ||
                        field.valueKind() == ValueKind.DOUBLE || field.valueKind() == ValueKind.BOOLEAN) {
                    yield writeRawMap(first, field.keyPrefix(), (Map<String, ?>) value, context);
                }
                yield writeMapWithCodec(first, field.keyPrefix(), (Map<String, ?>) value,
                        (Class<Object>) field.delegateType(), context);
            }
            case MAP_LIST -> {
                if (field.valueKind() == ValueKind.STRING) {
                    yield writeStringMapList(first, field.keyPrefix(),
                            (Map<String, ? extends Collection<? extends CharSequence>>) value, context);
                }
                if (field.valueKind() == ValueKind.INTEGER || field.valueKind() == ValueKind.LONG ||
                        field.valueKind() == ValueKind.DOUBLE || field.valueKind() == ValueKind.BOOLEAN) {
                    yield writeRawMapList(first, field.keyPrefix(), (Map<String, ? extends Collection<?>>) value, context);
                }
                yield writeMapListWithCodec(first, field.keyPrefix(),
                        (Map<String, ? extends Collection<?>>) value, (Class<Object>) field.delegateType(), context);
            }
        };
    }

    private boolean writeDeclared(final boolean first, final FieldMeta<?> field, final Object value,
                                  final SerializationContext context) throws IOException {
        if (isEmptyOptional(value)) {
            return writeNullAttribute(first, field.keyPrefix(), context);
        }
        final var codec = context.codec(field.declaredType());
        if (codec == null) {
            throw missingFieldCodec(field);
        }
        final var next = separator(first, context);
        context.writer().write(field.keyPrefix());
        codec.write(value, context);
        return next;
    }

    private static boolean isEmptyOptional(final Object value) {
        return (value instanceof Optional<?> optional && optional.isEmpty()) ||
                (value instanceof OptionalInt integer && integer.isEmpty()) ||
                (value instanceof OptionalLong longValue && longValue.isEmpty()) ||
                (value instanceof OptionalDouble doubleValue && doubleValue.isEmpty());
    }

    private IllegalStateException missingFieldCodec(final FieldMeta<?> field) {
        return new IllegalStateException("No codec for '" + field.declaredType().getTypeName() +
                "' for JSON member '" + new String(field.jsonName()) + "' of '" + type.getTypeName() + "'");
    }
}
