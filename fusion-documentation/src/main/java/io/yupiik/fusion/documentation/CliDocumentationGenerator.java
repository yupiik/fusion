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
package io.yupiik.fusion.documentation;

import io.yupiik.fusion.cli.internal.CliCommand;
import io.yupiik.fusion.framework.api.ConfiguringContainer;
import io.yupiik.fusion.framework.api.Instance;
import io.yupiik.fusion.framework.api.RuntimeContainer;
import io.yupiik.fusion.framework.api.configuration.ConfigurationSource;
import io.yupiik.fusion.framework.api.container.FusionListener;
import io.yupiik.fusion.framework.api.container.FusionModule;
import io.yupiik.fusion.framework.api.container.bean.ProvidedInstanceBean;
import io.yupiik.fusion.framework.api.lifecycle.Start;
import io.yupiik.fusion.framework.api.lifecycle.Stop;
import io.yupiik.fusion.framework.api.scope.ApplicationScoped;

import java.io.IOException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.logging.Logger;
import java.util.stream.Stream;

import static java.util.Comparator.comparing;
import static java.util.Optional.ofNullable;
import static java.util.stream.Collectors.joining;

public class CliDocumentationGenerator implements Runnable {
    private final Path source;
    private final Map<String, String> configuration;

    public CliDocumentationGenerator(final Path sourceBase, final Map<String, String> configuration) {
        this.source = sourceBase;
        this.configuration = configuration == null ? Map.of() : configuration;
    }

    @Override
    @SuppressWarnings("rawtypes")
    public void run() {
        final var packageFilter = configuration.getOrDefault("package", "");

        final List<Command> commands;
        try (final var container = ConfiguringContainer.of()
                .register(new ProvidedInstanceBean<>(ApplicationScoped.class, ConfigurationSource.class, () -> new ConfigurationSource() {
                    @Override
                    public String get(final String key) {
                        return CliDocumentationGenerator.class.getName().equals(key) ? "true" : null;
                    }
                }))
                .register(new FusionModule() { // disable start/stop events to not have code launched if used
                    @Override
                    public BiPredicate<RuntimeContainer, FusionListener<?>> listenerFilter() {
                        return (r, l) -> !(l.eventType() == Start.class || l.eventType() == Stop.class);
                    }
                })
                .start();
             final var instances = container.lookups(CliCommand.class, it -> it.stream()
                     .filter(c -> packageFilter.isBlank() || matches(c.bean().type(), packageFilter))
                     .map(Instance::instance)
                     .map(c -> new Command(c.name(), ((CliCommand<?>) c).path(), c.description(), ((CliCommand<?>) c).parameters()))
                     .sorted(comparing(Command::name))
                     .toList())) {
            commands = instances.instance();
        }
        if (commands.isEmpty()) {
            Logger.getLogger(CliDocumentationGenerator.class.getName()).warning(() -> packageFilter.isBlank() ?
                    "No CLI command found, no documentation generated" :
                    "No CLI command matches package '" + packageFilter + "', no documentation generated");
            return;
        }
        try {
            final var base = outputBase();
            Files.createDirectories(base);

            final var index = base.resolve(configuration.getOrDefault("indexName", "index.adoc")).normalize();
            if (index.getParent() != null) {
                Files.createDirectories(index.getParent());
            }
            Files.writeString(index, configuration.getOrDefault("indexHeader", "") + "\n\n" + generateIndex(commands));

            var relativePathToIndex = base.relativize(index).toString();
            if (relativePathToIndex.endsWith(".adoc")) {
                relativePathToIndex = relativePathToIndex.substring(0, relativePathToIndex.length() - ".adoc".length()) + ".html";
            }
            final var app = configuration.getOrDefault("application", "java ... io.yupiik.fusion.framework.api.main.CliLauncher");
            for (final var command : commands) {
                Files.writeString(base.resolve(fileName(command.name())), generateDetail(app, command, relativePathToIndex));
            }

        } catch (final IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // command beans are typed CliCommand<CommandClass> since the compact bindings so the package is the one of the
    // type argument, the full type name is still tested to keep filters written against it working
    private static boolean matches(final Type type, final String packageFilter) {
        if (type.getTypeName().startsWith(packageFilter)) {
            return true;
        }
        return type instanceof ParameterizedType pt && pt.getRawType() == CliCommand.class &&
                pt.getActualTypeArguments().length == 1 &&
                pt.getActualTypeArguments()[0].getTypeName().startsWith(packageFilter);
    }

    // Where to write the generated CLI documentation.
    // A relative outputBase (or the default) is resolved against the minisite source root (`source`),
    // an absolute one is used as-is.
    Path outputBase() {
        return ofNullable(configuration.get("outputBase"))
                .map(p -> {
                    final var path = Path.of(p);
                    return path.isAbsolute() ? path : source.resolve(p);
                })
                .orElseGet(() -> source.resolve("content/cli"));
    }

    CharSequence generateDetail(final String app, final Command command, final String relativePathToIndex) {
        final var cmdPrefix = "--" + String.join("-", command.path()) + "-";
        return "= " + command.name() + "\n" +
                ":minisite-nav-prev-link: " + relativePathToIndex + "\n" +
                ":minisite-nav-prev-label: CLI\n" +
                "\n" +
                "== Description\n" +
                "\n" +
                command.description() + "\n" +
                "\n" +
                "== Synopsis\n" +
                "\n" +
                """
                        [source,bash]
                        .${name}-sample
                        ----
                        """.replace("${name}", command.name()) +
                app + " \\\n" +
                "    " + command.name + (command.parameters().isEmpty() ? "" : " \\") + '\n' +
                command.parameters().stream().map(it -> "    " + displayName(cmdPrefix, it.cliName()) + " " + argPlaceholder(it)).collect(joining("\\\n", "", "\n")) +
                "----\n" +
                "\n" +
                "== Parameters\n" +
                "\n" +
                (command.parameters().isEmpty() ? "No parameter." : command.parameters().stream()
                                                                     .map(p -> displayName(cmdPrefix, p.cliName()) + "::\n" + parameterBody(p) + "\n")
                                                                     .collect(joining("\n")));
    }

    // definition-list body for one option: description, then optional Type/Default lines.
    // lines are joined with a single '\n' (never a blank line) so the AsciiDoc item body stays grouped,
    // even when the description is empty (the first detail line becomes the body right after '::').
    private String parameterBody(final CliCommand.Parameter parameter) {
        final var description = parameter.description();
        final var type = parameter.type();
        final var defaultValue = parameter.defaultValue();
        return Stream.concat(
                        description == null || description.isBlank() ? Stream.empty() : Stream.of(description),
                        Stream.of(
                                type == null || type.isBlank() ? null : ("Type: `" + displayType(type) + "`."),
                                defaultValue == null || defaultValue.isBlank() || "null".equals(defaultValue) ?
                                        null : "Default: `" + defaultValue + "`."))
                .filter(java.util.Objects::nonNull)
                .collect(joining("\n"));
    }

    private String argPlaceholder(final CliCommand.Parameter parameter) {
        final var type = parameter.type();
        if (type == null || type.isBlank()) {
            return "...";
        }
        if (isBoolean(type)) {
            return "[true|false]";
        }
        final var constants = enumConstants(type);
        if (constants != null) {
            return "[".concat(String.join("|", constants)).concat("]");
        }
        return "...";
    }

    private boolean isBoolean(final String type) {
        return boolean.class.getTypeName().equals(type) || Boolean.class.getName().equals(type);
    }

    // best effort: resolves enum constants at doc generation time (the command/config types are on the classpath);
    // returns null when the type is not a loadable enum
    private List<String> enumConstants(final String type) {
        try {
            final var clazz = Class.forName(type, false, Thread.currentThread().getContextClassLoader());
            if (clazz.isEnum() && clazz.getEnumConstants() != null) {
                return Arrays.stream(clazz.getEnumConstants()).map(it -> ((Enum<?>) it).name()).toList();
            }
            return null;
        } catch (final ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

private String displayType(final String type) {
        final var printable = type.replace('$', '.');
        // collapse the package for well-known JDK types (java.lang, java.util, ...) to keep the doc readable,
        // including generic arguments (e.g. java.util.List<java.lang.String> -> List<String>)
        if (!printable.startsWith("java.") && !printable.startsWith("javax.")) {
            return printable;
        }
        final var out = new StringBuilder();
        var from = 0;
        for (var i = 0; i < printable.length(); i++) {
            final var c = printable.charAt(i);
            if (c == '<' || c == '>' || c == ',') {
                out.append(simpleTypeName(printable.substring(from, i))).append(c);
                from = i + 1;
            }
        }
        return out.append(simpleTypeName(printable.substring(from))).toString();
    }

    private static String simpleTypeName(final String part) {
        final var value = part.strip();
        if (!value.startsWith("java.") && !value.startsWith("javax.")) {
            return part;
        }
        // keep the leading whitespace (e.g. right after a comma in a generic signature) and collapse the package
        return part.substring(0, part.length() - value.length()) + value.substring(value.lastIndexOf('.') + 1);
    }

    private static String displayName(final String cmdPrefix, final String cliName) {
        return cliName.startsWith(cmdPrefix) ? "--" + cliName.substring(cmdPrefix.length()) : cliName;
    }

    private static String fileName(final String name) {
        return name.replace('/', '-').replace('\\', '-') + ".adoc";
    }

    private CharSequence generateIndex(final List<Command> commands) {
        final var relativePath = configuration.getOrDefault("indexRelativePath", "");
        return commands.stream()
                .map(it -> "== " + it.name() + "\n\n" + it.description() + "\n\nSee xref:" + relativePath + fileName(it.name()) + "[" + it.name() + "] detail page.\n")
                .collect(joining("\n"));
    }

    record Command(String name, String[] path, String description, List<CliCommand.Parameter> parameters) {
    }
}
