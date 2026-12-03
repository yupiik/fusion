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
import io.yupiik.fusion.documentation.clisample.included.IncludedCommand;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CliDocumentationGeneratorTest {
    @Test
    void normalPrefix() {
        final var gen = new CliDocumentationGenerator(Path.of("."), Map.of());
        final var result = gen.generateDetail("my-app",
                new CliDocumentationGenerator.Command("my-command", new String[]{"my-command"}, "A test command.",
                        List.of(new CliCommand.Parameter("my-command.name", "--my-command-name", "The name option."))),
                "index.html").toString();

        assertTrue(result.contains("--name"), "Should show stripped --name, got:\n" + result);
        assertTrue(result.contains("The name option."), "Should include description");
    }

    @Test
    void dashPrefix() { // @RootConfiguration("-") commands have plain config names and "--" cli names
        final var gen = new CliDocumentationGenerator(Path.of("."), Map.of());
        final var result = gen.generateDetail("my-app",
                new CliDocumentationGenerator.Command("other", new String[]{"other"}, "Another test command.",
                        List.of(new CliCommand.Parameter("name", "--name", "The name option."))),
                "index.html").toString();

        assertTrue(result.contains("    --name ..."), "Synopsis should show --name, got:\n" + result);
        assertTrue(result.contains("--name::\nThe name option."), "Parameters should show --name, got:\n" + result);
        assertFalse(result.contains("--other-name"), "Should not show a command prefixed form, got:\n" + result);
        assertFalse(result.contains("-."), "Should not leak the old '-.' key form, got:\n" + result);
    }

    @Test
    void booleanShowsChoicesAndDefault() {
        final var gen = new CliDocumentationGenerator(Path.of("."), Map.of());
        final var result = gen.generateDetail("my-app",
                new CliDocumentationGenerator.Command("my-command", new String[]{"my-command"}, "A test command.",
                        List.of(new CliCommand.Parameter("my-command.flag", "--my-command-flag", "A flag.", "boolean", "false"))),
                "index.html").toString();

        assertTrue(result.contains("--flag [true|false]"), "Boolean should render [true|false], got:\n" + result);
        assertTrue(result.contains("Type: `boolean`."), "Should document the type, got:\n" + result);
        assertTrue(result.contains("Default: `false`."), "Should document the default, got:\n" + result);
    }

    @Test
    void enumShowsConstants() {
        final var gen = new CliDocumentationGenerator(Path.of("."), Map.of());
        final var result = gen.generateDetail("my-app",
                new CliDocumentationGenerator.Command("my-command", new String[]{"my-command"}, "A test command.",
                        List.of(new CliCommand.Parameter("my-command.mode", "--my-command-mode", "A mode.", "java.nio.file.AccessMode", null))),
                "index.html").toString();

        assertTrue(result.contains("--mode [READ|WRITE|EXECUTE]"),
                "Enum should render its constants, got:\n" + result);
        assertTrue(result.contains("Type: `AccessMode`."), "Should document the type, got:\n" + result);
    }

    @Test
    void unknownTypeKeepsEllipsisAndOmitsNullDefault() {
        final var gen = new CliDocumentationGenerator(Path.of("."), Map.of());
        final var result = gen.generateDetail("my-app",
                new CliDocumentationGenerator.Command("my-command", new String[]{"my-command"}, "A test command.",
                        List.of(new CliCommand.Parameter("my-command.name", "--my-command-name", "The name option.", "java.lang.String", null))),
                "index.html").toString();

        assertTrue(result.contains("--name ..."), "Non boolean/enum keeps ellipsis, got:\n" + result);
        assertFalse(result.contains("Default:"), "Null default must not be rendered, got:\n" + result);
        assertTrue(result.contains("Type: `String`."), "Should document the type, got:\n" + result);
    }

    @Test
    void genericJdkTypeCollapsesEveryPackage() {
        final var gen = new CliDocumentationGenerator(Path.of("."), Map.of());
        final var result = gen.generateDetail("my-app",
                new CliDocumentationGenerator.Command("my-command", new String[]{"my-command"}, "A test command.",
                        List.of(new CliCommand.Parameter("my-command.names", "--my-command-names", "The names option.",
                                        "java.util.List<java.lang.String>", "java.util.List.of()"),
                                new CliCommand.Parameter("my-command.props", "--my-command-props", "The props option.",
                                        "java.util.Map<java.lang.String, java.util.List<java.lang.Integer>>", null))),
                "index.html").toString();

        assertTrue(result.contains("--names ..."), "Generic list keeps the ellipsis placeholder, got:\n" + result);
        assertTrue(result.contains("Type: `List<String>`."), "Should collapse each generic package, got:\n" + result);
        assertTrue(result.contains("Type: `Map<String, List<Integer>>`."), "Should collapse nested generic packages, got:\n" + result);
        assertTrue(result.contains("Default: `java.util.List.of()`."), "Should document the default, got:\n" + result);
        assertFalse(result.contains("Type: `String>`."), "Should not leak the mangled generic type, got:\n" + result);
    }

    @Test
    void relativeOutputBaseIsResolvedAgainstSourceRoot() {
        final var source = Path.of("/some/minisite-source");
        final var gen = new CliDocumentationGenerator(source, Map.of("outputBase", "content/cli-ai-skills"));

        assertEquals(source.resolve("content/cli-ai-skills"), gen.outputBase(),
                "A relative outputBase must be resolved against the minisite source root, not the working dir");
    }

    @Test
    void absoluteOutputBaseIsUsedAsIs() {
        final var source = Path.of("/some/minisite-source");
        final var absolute = Path.of("/absolute/out").toAbsolutePath();
        final var gen = new CliDocumentationGenerator(source, Map.of("outputBase", absolute.toString()));

        assertEquals(absolute, gen.outputBase(), "An absolute outputBase must be used as-is");
    }

    @Test
    void defaultOutputBaseIsSourceRelative() {
        final var source = Path.of("/some/minisite-source");
        final var gen = new CliDocumentationGenerator(source, Map.of());

        assertEquals(source.resolve("content/cli"), gen.outputBase(),
                "The default outputBase must stay relative to the minisite source root");
    }

    @Test
    void packageFilterMatchesTheCommandClass(@TempDir final Path out) throws IOException {
        new CliDocumentationGenerator(out, Map.of(
                "package", IncludedCommand.class.getPackageName(),
                "outputBase", out.toString())).run();

        assertTrue(Files.exists(out.resolve("included.adoc")), "The command of the filtered package must be documented");
        assertFalse(Files.exists(out.resolve("excluded.adoc")), "A command outside of the filtered package must be skipped");
        final var index = Files.readString(out.resolve("index.adoc"));
        assertTrue(index.contains("== included"), index);
        assertFalse(index.contains("== excluded"), index);
    }

    @Test
    void packageFilterStillMatchesTheBeanTypeName(@TempDir final Path out) {
        // filters written against the bean type name (CliCommand<...>) keep working
        new CliDocumentationGenerator(out, Map.of(
                "package", CliCommand.class.getName() + "<" + IncludedCommand.class.getPackageName() + ".",
                "outputBase", out.toString())).run();

        assertTrue(Files.exists(out.resolve("included.adoc")));
        assertFalse(Files.exists(out.resolve("excluded.adoc")));
    }

    @Test
    void warnsWhenNoCommandMatches(@TempDir final Path out) {
        final var records = new ArrayList<LogRecord>();
        final var handler = new Handler() {
            @Override
            public void publish(final LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {
                // no-op
            }

            @Override
            public void close() {
                // no-op
            }
        };
        final var logger = Logger.getLogger(CliDocumentationGenerator.class.getName());
        logger.addHandler(handler);
        try {
            new CliDocumentationGenerator(out, Map.of("package", "com.missing", "outputBase", out.toString())).run();
        } finally {
            logger.removeHandler(handler);
        }

        assertFalse(Files.exists(out.resolve("index.adoc")), "Nothing must be generated");
        assertTrue(records.stream().anyMatch(r -> r.getLevel() == Level.WARNING && r.getMessage().contains("com.missing")),
                "An unmatched filter must be reported, got: " + records.stream().map(LogRecord::getMessage).toList());
    }
}
