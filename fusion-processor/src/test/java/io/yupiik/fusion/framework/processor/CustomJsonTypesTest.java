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

import io.yupiik.fusion.framework.build.api.json.spi.JsonTypeContributor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.File;
import java.io.StringWriter;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CustomJsonTypesTest {
    @Test
    void thirdPartyJar(@TempDir final Path work) throws Exception {
        final var provider = Files.writeString(work.resolve("Provider.java"), """
                package ext;
                import io.yupiik.fusion.framework.build.api.json.spi.JsonTypeContributor;
                import io.yupiik.fusion.json.serialization.JsonCodec;
                import io.yupiik.fusion.json.spi.JsonCodecMatcher;
                public class Provider implements JsonTypeContributor {
                    public java.util.Map<String,String> types() {
                        return java.util.Map.of("ext.Provider.Value", "{\\"type\\":\\"string\\"}");
                    }
                    public sealed interface Value permits Text { String text(); }
                    private record Text(String text) implements Value {}
                    public static class Codec implements JsonCodec<Value>, JsonCodecMatcher {
                        public Class<?> type() { return Value.class; }
                        public boolean supports(Class<?> type) { return Value.class.isAssignableFrom(type); }
                        public Value read(DeserializationContext c) throws java.io.IOException {
                            return new Text(c.codec(String.class).read(c));
                        }
                        public void write(Value v, SerializationContext c) throws java.io.IOException {
                            c.codec(String.class).write(v.text(), c);
                        }
                    }
                }
                """);
        final var classes = work.resolve("adapter");
        compile(classes, provider, List.of("-proc:none"), true);
        final var jar = work.resolve("adapter.jar");
        try (final var archive = new JarOutputStream(Files.newOutputStream(jar)); final var files = Files.walk(classes)) {
            for (final var file : files.filter(Files::isRegularFile).toList()) {
                archive.putNextEntry(new JarEntry(classes.relativize(file).toString().replace(File.separatorChar, '/')));
                Files.copy(file, archive);
                archive.closeEntry();
            }
            archive.putNextEntry(new JarEntry("META-INF/services/" + JsonTypeContributor.class.getName()));
            archive.write("ext.Provider\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            archive.closeEntry();
        }
        final var source = Files.writeString(work.resolve("Envelope.java"), """
                package demo;
                import ext.Provider.Value;
                import java.util.*;
                @io.yupiik.fusion.framework.build.api.json.JsonModel
                public record Envelope(Value a, List<Value> b, Map<String,Value> c, Optional<Value> d) {
                    public static String roundTrip(String json) {
                        try (var mapper = new io.yupiik.fusion.json.internal.JsonMapperImpl(
                                List.of(new ext.Provider.Codec(), Module.Envelope$FusionJsonCodec()), k -> Optional.empty())) {
                            var data = mapper.fromString(Envelope.class, json);
                            return mapper.toString(data) + mapper.toString(data.a());
                        }
                    }
                }
                """);
        final var cp = System.getProperty("java.class.path");
        final var withJar = cp + File.pathSeparator + jar;
        final var mapping = "{\"ext.Provider.Value\":{\"type\":\"string\"}}";
        final var file = Files.writeString(work.resolve("types.json"), mapping);
        for (final var mode : List.of("spi", "inline", "file")) {
            final var output = work.resolve(mode);
            final var options = new ArrayList<>(List.of("-classpath", withJar, "-processorpath", mode.equals("spi") ? withJar : cp,
                    "-processor", FusionProcessor.class.getName(), "-Afusion.moduleFqn=demo.Module", "-Afusion.workdir=false"));
            if (!mode.equals("spi")) {
                options.add("-Afusion.json.customTypes=" + (mode.equals("inline") ? mapping : file));
            }
            compile(output, source, options, true);
            assertTrue(Files.readString(output.resolve("META-INF/fusion/json/schemas.json")).contains("\"string\""));
            try (final var loader = new URLClassLoader(new URL[]{output.toUri().toURL(), jar.toUri().toURL()}, getClass().getClassLoader())) {
                final var json = "{\"a\":\"a\",\"b\":[\"b\"],\"c\":{\"k\":\"c\"},\"d\":\"d\"}";
                assertEquals(json + "\"a\"", loader.loadClass("demo.Envelope").getMethod("roundTrip", String.class).invoke(null, json));
            }
        }
    }

    @Test
    void lazyOption(@TempDir final Path work) throws Exception {
        final var options = List.of("-processor", FusionProcessor.class.getName(), "-Afusion.workdir=false",
                "-Afusion.json.customTypes={\"bad.Type\":1}");
        final var source = work.resolve("Bean.java");
        compile(work.resolve("ordinary"), Files.writeString(source,
                "package demo; @io.yupiik.fusion.framework.api.scope.ApplicationScoped public class Bean {}"), options, true);
        compile(work.resolve("json"), Files.writeString(source,
                "@io.yupiik.fusion.framework.build.api.json.JsonModel public record Bean(int n) {}"), options, false);
    }

    private void compile(final Path output, final Path source, final List<String> options, final boolean expected) throws Exception {
        final var compiler = ToolProvider.getSystemJavaCompiler();
        final var messages = new StringWriter();
        final var args = new ArrayList<>(List.of("--release", "17", "-d", Files.createDirectories(output).toString()));
        args.addAll(options);
        if (options.contains("-processorpath")) {
            // Run with an isolated processor path instead of inheriting Surefire's already-loaded FusionProcessor.
            args.add(0, Path.of(System.getProperty("java.home"), "bin", "javac").toString());
            args.add(source.toString());
            final var process = new ProcessBuilder(args).redirectErrorStream(true).start();
            try (final var reader = process.inputReader()) {
                reader.transferTo(messages);
            }
            assertEquals(0, process.waitFor(), () -> output + ": " + messages);
            return;
        }
        try (final var manager = compiler.getStandardFileManager(null, null, null)) {
            assertEquals(expected, compiler.getTask(messages, manager, null, args, null,
                    manager.getJavaFileObjectsFromPaths(List.of(source))).call(), () -> output + ": " + messages);
            if (!expected) {
                assertTrue(messages.toString().contains("bad.Type"), messages::toString);
            }
        }
    }
}
