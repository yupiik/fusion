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
package io.yupiik.fusion.json.internal;

import io.yupiik.fusion.framework.api.configuration.Configuration;
import io.yupiik.fusion.framework.api.container.Types;
import io.yupiik.fusion.json.JsonException;
import io.yupiik.fusion.json.JsonMapper;
import io.yupiik.fusion.json.deserialization.AvailableCharArrayReader;
import io.yupiik.fusion.json.internal.codec.BigDecimalJsonCodec;
import io.yupiik.fusion.json.internal.codec.BooleanJsonCodec;
import io.yupiik.fusion.json.internal.codec.CollectionJsonCodec;
import io.yupiik.fusion.json.internal.codec.DoubleJsonCodec;
import io.yupiik.fusion.json.internal.codec.EnumJsonCodec;
import io.yupiik.fusion.json.internal.codec.FloatJsonCodec;
import io.yupiik.fusion.json.internal.codec.GenericNumberJsonCodec;
import io.yupiik.fusion.json.internal.codec.IntegerJsonCodec;
import io.yupiik.fusion.json.internal.codec.LocalDateJsonCodec;
import io.yupiik.fusion.json.internal.codec.LocalDateTimeJsonCodec;
import io.yupiik.fusion.json.internal.codec.LongJsonCodec;
import io.yupiik.fusion.json.internal.codec.MapJsonCodec;
import io.yupiik.fusion.json.internal.codec.ObjectJsonCodec;
import io.yupiik.fusion.json.internal.codec.OffsetDateTimeJsonCodec;
import io.yupiik.fusion.json.internal.codec.OptionalJsonCodec;
import io.yupiik.fusion.json.internal.codec.RawMapJsonCodec;
import io.yupiik.fusion.json.internal.codec.StringJsonCodec;
import io.yupiik.fusion.json.internal.codec.ZonedDateTimeJsonCodec;
import io.yupiik.fusion.json.internal.io.BufferedExtendedWriter;
import io.yupiik.fusion.json.internal.io.ByteBufferProvider;
import io.yupiik.fusion.json.internal.io.FastStringWriter;
import io.yupiik.fusion.json.internal.io.FastUtf8Reader;
import io.yupiik.fusion.json.internal.parser.BufferProvider;
import io.yupiik.fusion.json.internal.parser.DocumentParser;
import io.yupiik.fusion.json.internal.parser.JsonParser;
import io.yupiik.fusion.json.internal.parser.ValidatingParser;
import io.yupiik.fusion.json.patch.JsonPatchOperation;
import io.yupiik.fusion.json.serialization.ExtendedWriter;
import io.yupiik.fusion.json.serialization.JsonCodec;
import io.yupiik.fusion.json.serialization.JsonCodecFactory;
import io.yupiik.fusion.json.serialization.MetadataJsonCodec;
import io.yupiik.fusion.json.spi.JsonCodecMatcher;
import io.yupiik.fusion.json.spi.JsonNullHandler;
import io.yupiik.fusion.json.spi.Parser;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.function.Function.identity;
import static java.util.stream.Collectors.toMap;

public class JsonMapperImpl implements JsonMapper {
    private static final CollectionJsonCodec<Object, Collection<Object>> DYNAMIC_COLLECTION_CODEC =
            new CollectionJsonCodec<>(null, Collection.class, ArrayList::new);
    private static final MapJsonCodec<Collection<Object>> DYNAMIC_COLLECTION_MAP_CODEC =
            new MapJsonCodec<>(DYNAMIC_COLLECTION_CODEC);
    private final Map<Type, JsonCodec<?>> codecs;
    private final PendingCodecs pendingCodecs;
    // Eager overrides store the codec; pending overrides store only its registry key.
    private final Map<Class<?>, Object> collectionOverrides;
    private final WriterCache writers;
    private final JsonCodec.TypeCodecLookup writeLookup;
    private final Function<Reader, Parser> parserFactory;
    private final boolean serializeNulls;
    private final boolean ignoreCodecClose;
    private final boolean rejectIncompatibleValues;
    private final boolean rejectDuplicateKeys;
    private final boolean rejectTrailingTokens;
    private final int maxDepth;
    private final boolean rejectUnknownFields;
    private final CodecLookup codecLookup = new CodecLookup(); // shared by all (de)serialization contexts
    private final JsonNullHandler nullHandler;
    private final BufferProvider writeBuffers;
    private final ByteBufferProvider byteBuffers;

    protected JsonMapperImpl(final Map<Type, JsonCodec<?>> codecs, final Function<Reader, Parser> parserFactory, final boolean serializeNulls, final boolean ignoreCodecClose) {
        this(codecs, parserFactory, serializeNulls, ignoreCodecClose, true);
    }

    protected JsonMapperImpl(final Map<Type, JsonCodec<?>> codecs, final Function<Reader, Parser> parserFactory,
                             final boolean serializeNulls, final boolean ignoreCodecClose, final boolean rejectIncompatibleValues) {
        this(codecs, parserFactory, serializeNulls, ignoreCodecClose, rejectIncompatibleValues, false);
    }

    protected JsonMapperImpl(final Map<Type, JsonCodec<?>> codecs, final Function<Reader, Parser> parserFactory,
                             final boolean serializeNulls, final boolean ignoreCodecClose, final boolean rejectIncompatibleValues,
                             final boolean rejectDuplicateKeys) {
        this(codecs, parserFactory, serializeNulls, ignoreCodecClose, rejectIncompatibleValues, rejectDuplicateKeys, true);
    }

    protected JsonMapperImpl(final Map<Type, JsonCodec<?>> codecs, final Function<Reader, Parser> parserFactory,
                             final boolean serializeNulls, final boolean ignoreCodecClose, final boolean rejectIncompatibleValues,
                             final boolean rejectDuplicateKeys, final boolean rejectTrailingTokens) {
        this(codecs, parserFactory, serializeNulls, ignoreCodecClose, rejectIncompatibleValues,
                rejectDuplicateKeys, rejectTrailingTokens, 0);
    }

    protected JsonMapperImpl(final Map<Type, JsonCodec<?>> codecs, final Function<Reader, Parser> parserFactory,
                             final boolean serializeNulls, final boolean ignoreCodecClose, final boolean rejectIncompatibleValues,
                             final boolean rejectDuplicateKeys, final boolean rejectTrailingTokens, final int maxDepth) {
        this(codecs, parserFactory, serializeNulls, ignoreCodecClose, rejectIncompatibleValues,
                rejectDuplicateKeys, rejectTrailingTokens, maxDepth, false);
    }

    protected JsonMapperImpl(final Map<Type, JsonCodec<?>> codecs, final Function<Reader, Parser> parserFactory,
                             final boolean serializeNulls, final boolean ignoreCodecClose, final boolean rejectIncompatibleValues,
                             final boolean rejectDuplicateKeys, final boolean rejectTrailingTokens, final int maxDepth,
                             final boolean rejectUnknownFields) {
        this(splitCodecs(codecs, false), parserFactory, serializeNulls, ignoreCodecClose, rejectIncompatibleValues,
                rejectDuplicateKeys, rejectTrailingTokens, maxDepth, rejectUnknownFields, JsonNullHandler.DEFAULT);
    }

    private JsonMapperImpl(final CodecRegistry registry, final Function<Reader, Parser> parserFactory,
                           final boolean serializeNulls, final boolean ignoreCodecClose, final boolean rejectIncompatibleValues,
                           final boolean rejectDuplicateKeys, final boolean rejectTrailingTokens, final int maxDepth,
                           final boolean rejectUnknownFields, final JsonNullHandler nullHandler) {
        if (maxDepth < 0) {
            throw new IllegalArgumentException("maxDepth must be non-negative");
        }
        this.codecs = registry.ready();
        this.pendingCodecs = registry.pending();
        this.collectionOverrides = registry.collectionOverrides();
        this.writers = registry.writers();
        this.writeLookup = writers == null ? codecLookup : new WriteLookup();
        this.parserFactory = parserFactory;
        this.nullHandler = nullHandler;
        this.serializeNulls = serializeNulls;
        this.ignoreCodecClose = ignoreCodecClose;
        this.rejectIncompatibleValues = rejectIncompatibleValues;
        this.rejectDuplicateKeys = rejectDuplicateKeys;
        this.rejectTrailingTokens = rejectTrailingTokens;
        this.maxDepth = maxDepth;
        this.rejectUnknownFields = rejectUnknownFields;
        this.writeBuffers = new BufferProvider(8 * 1024, -1);
        this.byteBuffers = new ByteBufferProvider(8 * 1024, -1);
    }

    public JsonMapperImpl(final Collection<JsonCodec<?>> jsonCodecs, final Configuration configuration) {
        this(jsonCodecs, configuration, null);
    }

    public JsonMapperImpl(final Collection<JsonCodec<?>> jsonCodecs,
                          final Configuration configuration,
                          final Function<Reader, Parser> readerParserFunction) {
        this(jsonCodecs, configuration, readerParserFunction, JsonNullHandler.DEFAULT);
    }

    /** A null parser factory or null handler selects the corresponding default. */
    public JsonMapperImpl(final Collection<JsonCodec<?>> jsonCodecs,
                          final Configuration configuration,
                          final Function<Reader, Parser> readerParserFunction,
                          final JsonNullHandler nullHandler) {
        this.parserFactory = readerParserFunction == null ? createReaderParserFunction(configuration) : readerParserFunction;
        this.nullHandler = nullHandler == null ? JsonNullHandler.DEFAULT : nullHandler;
        this.serializeNulls = false;
        this.ignoreCodecClose = false;
        this.rejectIncompatibleValues = configuration.get("fusion.json.rejectIncompatibleValues")
                .map(Boolean::parseBoolean).orElse(true);
        this.rejectDuplicateKeys = configuration.get("fusion.json.rejectDuplicateKeys")
                .map(Boolean::parseBoolean).orElse(false);
        this.rejectTrailingTokens = configuration.get("fusion.json.rejectTrailingTokens")
                .map(Boolean::parseBoolean).orElse(true);
        this.maxDepth = configuration.get("fusion.json.maxDepth").map(Integer::parseInt).orElse(0);
        this.rejectUnknownFields = configuration.get("fusion.json.rejectUnknownFields")
                .map(Boolean::parseBoolean).orElse(false);
        if (maxDepth < 0) {
            throw new IllegalArgumentException("fusion.json.maxDepth must be non-negative");
        }
        this.writeBuffers = createBufferProvider(configuration);
        this.byteBuffers = new ByteBufferProvider(maxStringLength(configuration), maxBuffers(configuration));

        final var registered = toCodecMap(jsonCodecs.stream());
        registered.putAll(toCodecMap(builtInCodecs().filter(it -> !registered.containsKey(it.type()))));
        aliasCodec(registered, double.class, Double.class);
        aliasCodec(registered, float.class, Float.class);
        aliasCodec(registered, int.class, Integer.class);
        aliasCodec(registered, long.class, Long.class);
        aliasCodec(registered, boolean.class, Boolean.class);
        final var registry = splitCodecs(registered, true);
        this.codecs = registry.ready();
        this.pendingCodecs = registry.pending();
        this.collectionOverrides = registry.collectionOverrides();
        this.writers = registry.writers();
        this.writeLookup = writers == null ? codecLookup : new WriteLookup();
        if (!registered.containsKey(Map.class)) {
            final var object = codecLookup(Object.class);
            if (object != null) {
                this.codecs.put(Map.class, new RawMapJsonCodec(object));
            }
        }
    }

    private static void aliasCodec(final Map<Type, JsonCodec<?>> codecs, final Class<?> primitive, final Class<?> boxed) {
        final var codec = codecs.get(boxed);
        if (codec != null) {
            codecs.putIfAbsent(primitive, codec);
        }
    }

    protected Stream<JsonCodec<?>> builtInCodecs() {
        return Stream.of( // do not forget to update io.yupiik.fusion.framework.processor.internal.generator.JsonCodecGenerator if changing this
                new StringJsonCodec(),
                new StringJsonCodec.CharSequenceCodec(),
                new IntegerJsonCodec(),
                new LongJsonCodec(),
                new DoubleJsonCodec(),
                new FloatJsonCodec(),
                new GenericNumberJsonCodec(),
                new BigDecimalJsonCodec(),
                new BooleanJsonCodec(),
                new LocalDateJsonCodec(),
                new LocalDateTimeJsonCodec(),
                new ZonedDateTimeJsonCodec(),
                new OffsetDateTimeJsonCodec(),
                new ObjectJsonCodec(),
                new OptionalJsonCodec.Raw(),
                OptionalJsonCodec.optionalInt(),
                OptionalJsonCodec.optionalLong(),
                OptionalJsonCodec.optionalDouble(),
                new EnumJsonCodec<>(JsonPatchOperation.Operation.class, List.of(JsonPatchOperation.Operation.add, JsonPatchOperation.Operation.copy, JsonPatchOperation.Operation.move, JsonPatchOperation.Operation.remove, JsonPatchOperation.Operation.replace, JsonPatchOperation.Operation.test), Enum::name),
                new JsonPatchOperation.Codec());
    }

    @Override
    public <T> Optional<T> as(final Class<T> type) {
        if (type == Configuring.class) {
            return Optional.of(type.cast(new ConfiguringImpl(this)));
        }
        return JsonMapper.super.as(type);
    }

    @Override
    public <A> byte[] toBytes(final A instance) {
        // the JDK UTF-8 String encoder is way faster than a char-by-char UTF-8 encoder
        return toString(instance).getBytes(UTF_8);
    }

    @Override
    public <A> A fromBytes(final Class<A> type, final byte[] bytes) {
        return fromBytes((Type) type, bytes);
    }

    @Override
    public <A> A fromBytes(final Type type, final byte[] bytes) {
        try (final var reader = new AvailableCharArrayReader(utf8ToChars(bytes))) {
            return read(type, reader);
        }
    }

    @Override
    public <A> A read(final Type type, final InputStream stream) {
        // FastUtf8Reader skips the InputStreamReader/StreamDecoder machinery (ASCII inflate fast path)
        return read(type, new FastUtf8Reader(stream, byteBuffers));
    }

    @Override
    public <A> A read(final Class<A> type, final InputStream stream) {
        return read(type, new FastUtf8Reader(stream, byteBuffers));
    }

    @Override
    public <A> A fromString(final Class<A> type, final String string) {
        return fromString((Type) type, string);
    }

    @Override
    public <A> A fromString(final Type type, final String string) {
        // AvailableCharArrayReader lets the parser adopt the array as its buffer (no chunked copies through StringReader)
        try (final var reader = new AvailableCharArrayReader(string.toCharArray())) {
            return read(type, reader);
        }
    }

    @Override
    public <A> String toString(final A instance) {
        final var writer = new FastStringWriter(new StringBuilder(256)); // presized, the default 16 causes several grow copies
        try (writer) {
            write(instance, writer);
        } catch (final IOException e) {
            throw new IllegalStateException(e);
        }
        return writer.toString();
    }

    @Override
    public <A> void write(final A instance, final Writer writer) {
        if (writer instanceof ExtendedWriter) { // already efficient (FastStringWriter, buffered, ...), no extra buffering
            doWrite(instance, writer);
            return;
        }
        // coalesce the many small token writes into bulk writes on the target writer
        final var buffered = new BufferedExtendedWriter(writer, writeBuffers);
        try {
            doWrite(instance, buffered);
            buffered.end();
        } catch (final IOException e) {
            throw new IllegalStateException(e);
        } finally {
            buffered.release(); // no-op when end() succeeded, on error the pooled buffer is returned without draining
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private <A> void doWrite(final A instance, final Writer writer) {
        try {
            if (instance == null) {
                writer.write("null");
                return;
            }

            if (instance instanceof Collection<?> collection) {
                doWriteCollection(writer, collection);
                return;
            }

            if (instance instanceof Map<?, ?> map) {
                if (map.isEmpty()) {
                    writer.write("{}");
                    return;
                }

                Map.Entry<?, ?> entry = null;
                for (final var e : map.entrySet()) {
                    if (e.getValue() != null) {
                        entry = e;
                        break;
                    }
                }
                if (entry != null && entry.getKey() instanceof String) {
                    if (entry.getValue() instanceof Map<?, ?>) { // consider it is just an object
                        final JsonCodec jsonCodec = codecLookup(Object.class);
                        jsonCodec.write(map, newSerializationContext(writer));
                        return;
                    }

                    final var itemClass = entry.getValue().getClass();
                    // if at least one element does not match the type of the first item don't optimise it and go through object codec
                    if (anyValueNotInstanceOf(map.values(), itemClass)) {
                        final JsonCodec jsonCodec = codecLookup(Object.class);
                        jsonCodec.write(map, newSerializationContext(writer));
                        return;
                    }

                    final var key = new Types.ParameterizedTypeImpl(Map.class, String.class, itemClass);
                    final JsonCodec existing = writers == null ? codecLookup(key) : writers.mapCodec(key, this);
                    if (existing != null) {
                        existing.write(map, newSerializationContext(writer));
                        return;
                    }

                    final var itemCodec = writeLookup.apply(itemClass);
                    if (itemCodec == null) {
                        if (entry.getValue() instanceof Collection<?>) {
                            // The implementation class says nothing about the items of this or future collections.
                            DYNAMIC_COLLECTION_MAP_CODEC.write((Map) map, newSerializationContext(writer));
                            return;
                        }
                        throw missingCodecException(itemClass);
                    }
                    final var wrapper = new MapJsonCodec<>(key, itemClass, itemCodec, nullHandler);
                    final JsonCodec selected = writers == null ? cacheCodec(key, wrapper) : writers.cacheMap(key, wrapper);
                    selected.write(map, newSerializationContext(writer));
                    return;
                }

                final var wrapped = wrap(writer);
                final var keys = map.keySet().iterator();
                wrapped.write('{');
                while (keys.hasNext()) {
                    wrapped.write(JsonStrings.escapeChars(String.valueOf(keys.next()))); // already quoted
                    wrapped.write(':');
                    wrapped.write('n');
                    wrapped.write('u');
                    wrapped.write('l');
                    wrapped.write('l');
                    if (keys.hasNext()) {
                        wrapped.write(',');
                    }
                }
                wrapped.write('}');
                return;
            }

            final var clazz = instance.getClass();
            final var codec = (JsonCodec<A>) writeLookup.apply(clazz);
            if (codec == null) {
                throw missingCodecException(clazz);
            }

            codec.write(instance, newSerializationContext(writer));
        } catch (final IOException ioe) {
            throw new IllegalStateException(ioe);
        }
    }

    private JsonCodec.SerializationContext newSerializationContext(final Writer writer) {
        return new JsonCodec.SerializationContext(wrap(writer), writeLookup, serializeNulls);
    }

    @SuppressWarnings("unchecked")
    private void doWriteCollection(final Writer writer, final Collection<?> collection) throws IOException {
        if (!collectionOverrides.isEmpty()) {
            for (final var item : collection) {
                if (item != null) {
                    final var override = collectionOverrides.get(item.getClass());
                    final var existing = (JsonCodec<Collection<?>>) (override instanceof Type type ? codecLookup(type) : override);
                    if (existing != null && !anyValueNotInstanceOf(collection, item.getClass())) {
                        existing.write(collection, newSerializationContext(writer));
                        return;
                    }
                    break;
                }
            }
        }
        DYNAMIC_COLLECTION_CODEC.write((Collection<Object>) collection, newSerializationContext(writer));
    }

    private static Map<Class<?>, Object> indexCollectionOverrides(final Map<Type, JsonCodec<?>> codecs) {
        final var overrides = new HashMap<Class<?>, Object>();
        codecs.forEach((type, codec) -> {
            if (type instanceof ParameterizedType parameterized && parameterized.getRawType() == Collection.class) {
                final var arguments = parameterized.getActualTypeArguments();
                if (arguments.length == 1 && arguments[0] instanceof Class<?> elementType) {
                    overrides.put(elementType, codec instanceof MetadataJsonCodec.Lazy<?> ? type : codec);
                }
            }
        });
        return Map.copyOf(overrides);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <A> A read(final Type type, final Reader rawReader) {
        try (final var reader = newParser(rawReader)) {
            final var codec = (JsonCodec<A>) readCodec(type);
            if (codec == null) {
                throw missingCodecException(type);
            }

            return readValue(type, codec, reader);
        } catch (final IOException ioe) {
            throw new IllegalStateException(ioe);
        }
    }

    @SuppressWarnings("unchecked")
    private <A> A readValue(final Type type, final JsonCodec<A> codec, final DocumentParser parser) throws IOException {
        if (!parser.hasNext()) {
            throw new JsonException("No value");
        }
        final var event = parser.next();
        if (event == Parser.Event.VALUE_NULL) {
            parser.ensureDocument(rejectTrailingTokens);
            return (A) nullHandler.nullValue(type);
        }
        parser.rewind(event);
        final var value = codec.read(new JsonCodec.DeserializationContext(
                parser, codecLookup, rejectIncompatibleValues, rejectUnknownFields));
        parser.ensureDocument(rejectTrailingTokens);
        return value;
    }

    private JsonCodec<?> readCodec(final Type type) {
        final var existing = codecLookup(type);
        if (existing != null) {
            return existing;
        }
        if (type instanceof ParameterizedType pt) {
            final var raw = pt.getRawType();
            final var arguments = pt.getActualTypeArguments();
            final JsonCodec<?> wrapper;
            if (raw == Map.class && arguments.length == 2 && arguments[0] == String.class) {
                final var delegate = readCodec(arguments[1]);
                if (delegate == null) {
                    return null;
                }
                wrapper = new MapJsonCodec<>(type, arguments[1], delegate, nullHandler);
            } else if ((raw == List.class || raw == Collection.class || raw == Set.class) && arguments.length == 1) {
                final var delegate = readCodec(arguments[0]);
                if (delegate == null) {
                    return null;
                }
                wrapper = raw == Set.class ? new CollectionJsonCodec<>(type, arguments[0], delegate, HashSet::new, nullHandler) :
                        new CollectionJsonCodec<>(type, arguments[0], delegate, ArrayList::new, nullHandler);
            } else {
                return null;
            }
            return cacheCodec(type, wrapper);
        }
        return null;
    }

    // just a convenient method for typing
    @Override
    @SuppressWarnings("unchecked")
    public <A> A read(final Class<A> type, final Reader reader) {
        try (final var jsonReader = newParser(reader)) { // close even on missing codec
            final var codec = (JsonCodec<A>) codecLookup(type);
            if (codec == null) {
                throw missingCodecException(type);
            }
            return readValue(type, codec, jsonReader);
        } catch (final IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private DocumentParser newParser(final Reader reader) {
        final var parser = parserFactory.apply(reader);
        if (!rejectDuplicateKeys && maxDepth == 0 && parser.getClass() == JsonParser.class) {
            // Reuse the core parser's structure stack; external parsers need event tracking.
            return ((JsonParser) parser).forDocument();
        }
        return new ValidatingParser(parser, rejectDuplicateKeys, maxDepth);
    }

    @Override
    public void close() {
        if (ignoreCodecClose) {
            return;
        }

        final var error = new IllegalStateException("Can't close some codec");
        Stream.concat(codecs.values().stream(), pendingCodecs == null ? Stream.empty() : pendingCodecs.closeable.stream())
                .filter(AutoCloseable.class::isInstance)
                .map(AutoCloseable.class::cast)
                .forEach(close -> {
                    try {
                        close.close();
                    } catch (final Exception e) {
                        error.addSuppressed(e);
                    }
                });
        if (error.getSuppressed().length > 0) {
            throw error;
        }
    }

    private Map<Type, JsonCodec<?>> toCodecMap(final Stream<JsonCodec<?>> codecStream) {
        return codecStream.collect(toMap(JsonCodec::type, identity()));
    }

    private JsonCodec<?> codecLookup(final Type type) {
        final var codec = codecs.get(type);
        if (codec != null) {
            return codec;
        }
        final var pending = resolvePendingCodec(type);
        if (pending != null || !(type instanceof ParameterizedType pt)) {
            return pending;
        }
        if (!(codecLookup(pt.getRawType()) instanceof JsonCodecFactory factory)) {
            return null;
        }
        final var wrapper = factory.create(pt, codecLookup);
        return wrapper == null ? null : cacheCodec(type, wrapper);
    }

    private JsonCodec<?> cacheCodec(final Type type, final JsonCodec<?> wrapper) {
        final var previous = codecs.putIfAbsent(type, wrapper);
        return previous == null ? wrapper : previous;
    }

    private final class WriteLookup implements JsonCodec.TypeCodecLookup {
        @Override
        public JsonCodec<?> apply(final Class<?> type) {
            final var cached = writers.cache.get(type);
            return cached instanceof JsonCodec<?> codec ? codec : resolve(type, cached);
        }

        private JsonCodec<?> resolve(final Class<?> type, final Object cached) {
            if (cached != null) {
                return writers.unwrap(type, cached);
            }
            final var exact = codecLookup(type);
            if (exact != null) {
                writers.cache.putIfAbsent(type, exact);
                return exact;
            }
            return writers.unwrap(type, writers.cache.computeIfAbsent(type, writers));
        }

        @Override
        public JsonCodec<?> lookup(final Type type) {
            return readCodec(type);
        }
    }

    // Keep inferred writers (including Map<String, Implementation>) out of the read registry.
    private static final class WriterCache implements Function<Class<?>, Object> {
        private static final Object MISSING = new Object();
        private static final Object AMBIGUOUS = new Object();
        private final ConcurrentHashMap<Class<?>, Object> cache = new ConcurrentHashMap<>();
        private final ConcurrentHashMap<Type, JsonCodec<?>> maps = new ConcurrentHashMap<>();
        private final JsonCodecMatcher[] matchers;

        private WriterCache(final JsonCodecMatcher[] matchers) {
            this.matchers = matchers;
        }

        @Override
        public Object apply(final Class<?> type) {
            Object result = MISSING;
            for (final var matcher : matchers) {
                if (matcher.supports(type)) {
                    if (result != MISSING) {
                        return AMBIGUOUS;
                    }
                    result = matcher;
                }
            }
            return result;
        }

        private JsonCodec<?> unwrap(final Class<?> type, final Object result) {
            if (result == AMBIGUOUS) {
                throw new IllegalStateException("Ambiguous JSON writers for " + type.getName());
            }
            return result == MISSING ? null : (JsonCodec<?>) result;
        }

        private JsonCodec<?> mapCodec(final Type key, final JsonMapperImpl mapper) {
            final var cached = maps.get(key);
            return cached == null ? mapper.codecLookup(key) : cached;
        }

        private JsonCodec<?> cacheMap(final Type key, final JsonCodec<?> codec) {
            final var previous = maps.putIfAbsent(key, codec);
            return previous == null ? codec : previous;
        }
    }

    private final class CodecLookup implements JsonCodec.TypeCodecLookup, JsonNullHandler {
        @Override
        public JsonCodec<?> apply(final Class<?> type) {
            return codecLookup(type);
        }

        @Override
        public JsonCodec<?> lookup(final Type type) {
            return readCodec(type);
        }

        @Override
        public Object nullValue(final Type type) {
            return nullHandler.nullValue(type);
        }
    }

    private JsonCodec<?> resolvePendingCodec(final Type type) {
        if (pendingCodecs == null) {
            return null;
        }
        final var pending = pendingCodecs.entries;
        final var lazy = pending == null ? null : pending.get(type);
        if (lazy != null) {
            final var resolved = lazy.delegate();
            final var previous = codecs.putIfAbsent(type, resolved);
            // Publish first: a racing miss must see the ready entry if it no longer sees the facade.
            pending.remove(type);
            if (pending.isEmpty()) {
                pendingCodecs.entries = null;
            }
            return previous == null ? resolved : previous;
        }
        return codecs.get(type);
    }

    private static CodecRegistry splitCodecs(final Map<Type, JsonCodec<?>> registered, final boolean copyReady) {
        final var overrides = indexCollectionOverrides(registered);
        final var matchers = registered.values().stream().filter(JsonCodecMatcher.class::isInstance)
                .map(JsonCodecMatcher.class::cast).toArray(JsonCodecMatcher[]::new);
        final var writers = matchers.length == 0 ? null : new WriterCache(matchers);
        if (!copyReady && registered.values().stream().noneMatch(MetadataJsonCodec.Lazy.class::isInstance)) {
            return new CodecRegistry(registered, null, overrides, writers);
        }
        final var ready = new ConcurrentHashMap<Type, JsonCodec<?>>();
        final var pending = new ConcurrentHashMap<Type, MetadataJsonCodec.Lazy<?>>();
        final var closeable = new ArrayList<JsonCodec<?>>();
        registered.forEach((type, codec) -> {
            if (codec instanceof MetadataJsonCodec.Lazy<?> lazy) {
                pending.put(type, lazy);
                if (lazy instanceof AutoCloseable) {
                    closeable.add(lazy); // Only custom facades can own closeable resources.
                }
            } else {
                ready.put(type, codec);
            }
        });
        return new CodecRegistry(ready, pending.isEmpty() ? null : new PendingCodecs(pending, closeable), overrides, writers);
    }

    private record CodecRegistry(Map<Type, JsonCodec<?>> ready, PendingCodecs pending, Map<Class<?>, Object> collectionOverrides,
                                 WriterCache writers) {
    }

    private static final class PendingCodecs {
        private volatile Map<Type, MetadataJsonCodec.Lazy<?>> entries;
        private final List<JsonCodec<?>> closeable;

        private PendingCodecs(final Map<Type, MetadataJsonCodec.Lazy<?>> entries, final List<JsonCodec<?>> closeable) {
            this.entries = entries;
            this.closeable = List.copyOf(closeable);
        }
    }

    private IllegalStateException missingCodecException(final Type type) {
        return new IllegalStateException("No codec for '" + type.getTypeName() + "', did you forget to mark it @JsonModel");
    }

    private boolean anyValueNotInstanceOf(final Iterable<?> values, final Class<?> itemClass) {
        for (final var v : values) {
            if (v != null && !itemClass.isInstance(v)) {
                return true;
            }
        }
        return false;
    }

    private ExtendedWriter wrap(final Writer writer) {
        return writer instanceof ExtendedWriter ew ? ew : new ExtendedWriter(writer);
    }

    // JSON payloads are mostly ASCII so inflate bytes directly, only the (rare) non ASCII tail
    // goes through the JDK UTF-8 decoder - way cheaper than an InputStreamReader/StreamDecoder chain
    private static char[] utf8ToChars(final byte[] bytes) {
        final int length = bytes.length;
        final var chars = new char[length];
        for (int i = 0; i < length; i++) {
            final byte b = bytes[i];
            if (b < 0) {
                final var suffix = new String(bytes, i, length - i, UTF_8);
                final int suffixLength = suffix.length();
                if (i + suffixLength == length) {
                    suffix.getChars(0, suffixLength, chars, i);
                    return chars;
                }
                final var exact = new char[i + suffixLength];
                System.arraycopy(chars, 0, exact, 0, i);
                suffix.getChars(0, suffixLength, exact, i);
                return exact;
            }
            chars[i] = (char) b;
        }
        return chars;
    }

    private static int maxStringLength(final Configuration configuration) {
        return configuration.get("fusion.json.maxStringLength")
                .map(Integer::parseInt)
                .orElse(8 * 1024);
    }

    private static int maxBuffers(final Configuration configuration) {
        return configuration.get("fusion.json.maxBuffers")
                .map(Integer::parseInt)
                .orElse(-1);
    }

    private static int maxBigDecimalScale(final Configuration configuration) {
        return configuration.get("fusion.json.maxBigDecimalScale")
                .map(Integer::parseInt)
                .orElse(JsonParser.DEFAULT_MAX_BIG_DECIMAL_SCALE);
    }

    private static BufferProvider createBufferProvider(final Configuration configuration) {
        return new BufferProvider(maxStringLength(configuration), maxBuffers(configuration));
    }

    private static Function<Reader, Parser> createReaderParserFunction(final Configuration configuration) {
        final int maxStringLength = maxStringLength(configuration);
        final boolean autoAdjust = configuration.get("fusion.json.bufferAutoAdjust")
                .map(Boolean::parseBoolean)
                .orElse(true);
        final var bufferFactory = createBufferProvider(configuration);
        final int maxBigDecimalScale = maxBigDecimalScale(configuration);
        return reader -> new JsonParser(reader, maxStringLength, bufferFactory, autoAdjust, maxBigDecimalScale);
    }

    private static class ConfiguringImpl implements Configuring {
        private final JsonMapperImpl parent;
        private boolean serializeNulls;
        private boolean rejectIncompatibleValues;
        private boolean rejectDuplicateKeys;
        private boolean rejectTrailingTokens;
        private int maxDepth;
        private boolean rejectUnknownFields;

        private ConfiguringImpl(final JsonMapperImpl jsonMapper) {
            this.parent = jsonMapper;
            this.serializeNulls = parent.serializeNulls;
            this.rejectIncompatibleValues = parent.rejectIncompatibleValues;
            this.rejectDuplicateKeys = parent.rejectDuplicateKeys;
            this.rejectTrailingTokens = parent.rejectTrailingTokens;
            this.maxDepth = parent.maxDepth;
            this.rejectUnknownFields = parent.rejectUnknownFields;
        }

        @Override
        public Configuring rejectIncompatibleValues(final boolean reject) {
            this.rejectIncompatibleValues = reject;
            return this;
        }

        @Override
        public Configuring rejectDuplicateKeys(final boolean reject) {
            this.rejectDuplicateKeys = reject;
            return this;
        }

        @Override
        public Configuring rejectTrailingTokens(final boolean reject) {
            this.rejectTrailingTokens = reject;
            return this;
        }

        @Override
        public Configuring rejectUnknownFields(final boolean reject) {
            this.rejectUnknownFields = reject;
            return this;
        }

        @Override
        public Configuring maxDepth(final int maxDepth) {
            if (maxDepth < 0) {
                throw new IllegalArgumentException("maxDepth must be non-negative");
            }
            this.maxDepth = maxDepth;
            return this;
        }

        @Override
        public Configuring serializeNulls() {
            this.serializeNulls = true;
            return this;
        }

        @Override
        public JsonMapper build() {
            return new JsonMapperImpl(new CodecRegistry(parent.codecs, parent.pendingCodecs, parent.collectionOverrides, parent.writers),
                    parent.parserFactory, serializeNulls, true,
                    rejectIncompatibleValues, rejectDuplicateKeys, rejectTrailingTokens, maxDepth, rejectUnknownFields,
                    parent.nullHandler);
        }
    }
}
