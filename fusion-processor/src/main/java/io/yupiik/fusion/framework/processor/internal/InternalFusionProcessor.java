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
package io.yupiik.fusion.framework.processor.internal;

import io.yupiik.fusion.framework.api.container.FusionBean;
import io.yupiik.fusion.framework.api.container.FusionListener;
import io.yupiik.fusion.framework.api.container.FusionModule;
import io.yupiik.fusion.framework.api.scope.ApplicationScoped;
import io.yupiik.fusion.framework.api.scope.DefaultScoped;
import io.yupiik.fusion.framework.build.api.cli.Command;
import io.yupiik.fusion.framework.build.api.configuration.ConfigurationModel;
import io.yupiik.fusion.framework.build.api.configuration.Property;
import io.yupiik.fusion.framework.build.api.configuration.RootConfiguration;
import io.yupiik.fusion.framework.build.api.container.LazyContext;
import io.yupiik.fusion.framework.build.api.event.OnEvent;
import io.yupiik.fusion.framework.build.api.http.HttpJavaMatcher;
import io.yupiik.fusion.framework.build.api.http.HttpMatcher;
import io.yupiik.fusion.framework.build.api.json.JsonModel;
import io.yupiik.fusion.framework.build.api.json.JsonOthers;
import io.yupiik.fusion.framework.build.api.json.JsonProperty;
import io.yupiik.fusion.framework.build.api.jsonrpc.JsonRpc;
import io.yupiik.fusion.framework.build.api.kubernetes.crd.CustomResourceDefinition;
import io.yupiik.fusion.framework.build.api.lifecycle.Destroy;
import io.yupiik.fusion.framework.build.api.lifecycle.Init;
import io.yupiik.fusion.framework.build.api.metadata.BeanMetadataAlias;
import io.yupiik.fusion.framework.build.api.order.Order;
import io.yupiik.fusion.framework.build.api.persistence.OnDelete;
import io.yupiik.fusion.framework.build.api.persistence.OnInsert;
import io.yupiik.fusion.framework.build.api.persistence.OnLoad;
import io.yupiik.fusion.framework.build.api.persistence.OnUpdate;
import io.yupiik.fusion.framework.build.api.persistence.Table;
import io.yupiik.fusion.framework.build.api.scanning.Injection;
import io.yupiik.fusion.framework.processor.internal.Bean.FieldInjection;
import io.yupiik.fusion.framework.processor.internal.generator.BaseGenerator;
import io.yupiik.fusion.framework.processor.internal.generator.BeanConfigurationGenerator;
import io.yupiik.fusion.framework.processor.internal.generator.BeanGenerator;
import io.yupiik.fusion.framework.processor.internal.generator.BindingEmitter;
import io.yupiik.fusion.framework.processor.internal.generator.CliCommandGenerator;
import io.yupiik.fusion.framework.processor.internal.generator.ConfigurationFactoryGenerator;
import io.yupiik.fusion.framework.processor.internal.generator.CrdDescriptorGenerator;
import io.yupiik.fusion.framework.processor.internal.generator.HttpEndpointGenerator;
import io.yupiik.fusion.framework.processor.internal.generator.HttpJavaEndpointGenerator;
import io.yupiik.fusion.framework.processor.internal.generator.JsonCodecEnumBeanGenerator;
import io.yupiik.fusion.framework.processor.internal.generator.JsonCodecGenerator;
import io.yupiik.fusion.framework.processor.internal.generator.JsonRpcEndpointGenerator;
import io.yupiik.fusion.framework.processor.internal.generator.ListenerGenerator;
import io.yupiik.fusion.framework.processor.internal.generator.MetadataContributorGenerator;
import io.yupiik.fusion.framework.processor.internal.generator.MethodBeanGenerator;
import io.yupiik.fusion.framework.processor.internal.generator.ModuleGenerator;
import io.yupiik.fusion.framework.processor.internal.generator.PersistenceEntityGenerator;
import io.yupiik.fusion.framework.processor.internal.generator.SubclassGenerator;
import io.yupiik.fusion.framework.processor.internal.json.CustomJsonTypes;
import io.yupiik.fusion.framework.processor.internal.json.JsonMapperFacade;
import io.yupiik.fusion.framework.processor.internal.json.JsonStrings;
import io.yupiik.fusion.framework.processor.internal.meta.Docs;
import io.yupiik.fusion.framework.processor.internal.meta.JsonSchema;
import io.yupiik.fusion.framework.processor.internal.meta.PartialOpenRPC;
import io.yupiik.fusion.framework.processor.internal.meta.ReusableDoc;
import io.yupiik.fusion.framework.processor.internal.meta.renderer.doc.DocJsonRenderer;
import io.yupiik.fusion.framework.processor.internal.metadata.MetadataContributorRegistry;
import io.yupiik.fusion.framework.processor.internal.persistence.SimpleEntity;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.annotation.processing.SupportedOptions;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;
import javax.tools.JavaFileObject;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.time.Clock.systemUTC;
import static java.util.Comparator.comparing;
import static java.util.Optional.of;
import static java.util.Optional.ofNullable;
import static java.util.function.Function.identity;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.joining;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toList;
import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;
import static javax.lang.model.element.ElementKind.ANNOTATION_TYPE;
import static javax.lang.model.element.ElementKind.CLASS;
import static javax.lang.model.element.ElementKind.ENUM;
import static javax.lang.model.element.ElementKind.ENUM_CONSTANT;
import static javax.lang.model.element.ElementKind.METHOD;
import static javax.lang.model.element.ElementKind.PACKAGE;
import static javax.lang.model.element.ElementKind.RECORD;
import static javax.lang.model.element.Modifier.PRIVATE;
import static javax.tools.Diagnostic.Kind.ERROR;
import static javax.tools.Diagnostic.Kind.NOTE;
import static javax.tools.Diagnostic.Kind.WARNING;
import static javax.tools.StandardLocation.CLASS_OUTPUT;

// NOTE: we can support private/package fields for injections/proxying but it requires to modify the
//       CLASS_OUTPUT with asm to add accessors/open visibility (protected pby).
//       -> for now we stick to plain default java but it can be revised later.
@SupportedOptions({
        "fusion.skipNotes", // if false, note messages will be emitted, else they are skipped (default)
        "fusion.workdir", // directory (e.g. <target>/<build>/fusion) holding persistent state to make the generated module/SPI stable across incremental compilations; set to `false` to disable
        "fusion.generateModule", // toggle to enable/disable the automatic module generation (see moduleFqn)
        // kept for backward compatibility: the SPI file is now always rewritten from a persistent union, so this flag is a no-op
        "fusion.moduleAppend", // ignored - kept for backward compatibility
        "fusion.moduleFqn", // fully qualified name of the generated module if generateModule=true
        "fusion.generateBeanForCliCommands", // if not false all CLI command (@Command) will get a bean
        "fusion.generateBeanForHttpEndpoints", // if not false all endpoints (@HttpMatcher) will get a bean
        "fusion.generateBeanForJsonRpcEndpoints", // if not false all JSON-RPC methods (@JsonRpc) will get a bean
        "fusion.generateBeanForPersistenceEntities", // if not false all persistence entities (@Table) will get a bean
        "fusion.generatePartialOpenRPC", // if not false {schemas:[...],methods:[]} is generated in the location set there or META-INF/fusion/jsonrpc/openrpc.json
        "fusion.json.customTypes",
        "fusion.generateJsonSchemas", // if not false {schemas:[...]} is generated in the location set there or META-INF/fusion/json/schemas.json
        "fusion.generateBeanForJsonCodec", // if not false a bean will be generated for the JSON codecs and make them available to JsonMapper
        "fusion.generateConfigurationDocMetadata", // if not false it will generate a JSON metadata for configuration, by default in META-INF/fusion/configuration/documentation.json else in the value set to the option
        "fusion.generateBeanForRootConfiguration", // if false @RootConfiguration will not get an automatic bean
        "fusion.generateNativeImage", // if false reachability-metadata.json is not generated and fusion json files are ignored (making OpenRPCEndpoint not working in native mode)
        "fusion.skipLoadingModules", // if false, modules will not be loaded to find available json codecs
        "fusion.debug.timeTracking" // debug generation time reporting
})
@SupportedAnnotationTypes({
        "*",
        // CLI
        "io.yupiik.fusion.framework.build.api.cli.Command",
        // JSON
        "io.yupiik.fusion.framework.build.api.json.JsonModel",
        "io.yupiik.fusion.framework.build.api.json.JsonOthers",
        "io.yupiik.fusion.framework.build.api.json.JsonProperty",
        // HTTP
        "io.yupiik.fusion.framework.build.api.http.HttpJavaMatcher",
        "io.yupiik.fusion.framework.build.api.http.HttpMatcher",
        // JSON-RPC
        "io.yupiik.fusion.framework.build.api.jsonrpc.JsonRpc",
        "io.yupiik.fusion.framework.build.api.jsonrpc.JsonRpcParam",
        // PERSISTENCE
        "io.yupiik.fusion.framework.build.api.persistence.Column",
        "io.yupiik.fusion.framework.build.api.persistence.Id",
        "io.yupiik.fusion.framework.build.api.persistence.OnDelete",
        "io.yupiik.fusion.framework.build.api.persistence.OnInsert",
        "io.yupiik.fusion.framework.build.api.persistence.OnLoad",
        "io.yupiik.fusion.framework.build.api.persistence.OnUpdate",
        "io.yupiik.fusion.framework.build.api.persistence.Statement",
        "io.yupiik.fusion.framework.build.api.persistence.Table",
        // CONFIGURATION
        "io.yupiik.fusion.framework.build.api.configuration.RootConfiguration",
        "io.yupiik.fusion.framework.build.api.configuration.ConfigurationModel",
        "io.yupiik.fusion.framework.build.api.configuration.Property",
        // framework
        "io.yupiik.fusion.framework.build.api.scanning.Bean",
        "io.yupiik.fusion.framework.build.api.scanning.Injection",
        "io.yupiik.fusion.framework.build.api.order.Order",
        "io.yupiik.fusion.framework.build.api.event.OnEvent",
        // these ones are build API but they are used as Class<?> marker at runtime so in main api module
        "io.yupiik.fusion.framework.api.scope.ApplicationScoped",
        "io.yupiik.fusion.framework.api.scope.DefaultScoped",
        // CRD
        "io.yupiik.fusion.framework.build.api.kubernetes.crd.CustomResourceDefinition",
        // metadata
        "io.yupiik.fusion.framework.build.api.metadata.BeanMetadataAlias"
})
public class InternalFusionProcessor extends AbstractProcessor {
    private TypeMirror init;
    private TypeMirror destroy;
    private TypeMirror onInsert;
    private TypeMirror onLoad;
    private TypeMirror onUpdate;
    private TypeMirror onDelete;
    private Set<String> knownJsonModels;
    private Map<String, Map<String, ReusableDoc>> knownDocs = Map.of();
    private MetadataContributorRegistry metadataContributorRegistry;

    private boolean emitNotes;
    private boolean generateBeansForConfiguration;
    private boolean beanForJsonCodecs;
    private Map<String, JsonSchema> customJsonTypes;
    private boolean beanForHttpEndpoints;
    private boolean beanForCliCommands;
    private boolean beanForJsonRpcEndpoints;
    private boolean beanForPersistenceEntities;
    private String docsMetadataLocation;
    private String jsonSchemaLocation;
    private String openrpcLocation;
    private String crdLocation;
    private boolean generateNativeImage;
    private boolean debugTime;
    private Clock clock;

    private Elements elements;

    private final Map<String, Element> jsonModels = new HashMap<>() {
        @Override
        public boolean containsKey(final Object key) {
            return containsInnerClass(super::containsKey, key);
        }
    };

    // for now we don't use it but if we need entities for a downstream impl (proxies) can help
    // see uship @Operation for ex
    private final Map<String, SimpleEntity> entities = new HashMap<>();

    // todo: simplify state management for incremental compilation
    // all* naming is used for state related tracked instances
    private final Collection<String> allBeans = new HashSet<>();
    private final Collection<String> allListeners = new HashSet<>();
    private final Collection<Docs.ClassDoc> allConfigurationsDocs = new HashSet<>();
    private Map<String, GeneratedJsonSchema> allJsonSchemas; // if null don't store them
    private Set<String> localJsonSchemas; // subset of allJsonSchemas keys owned by the compiled module (not loaded from dependencies)
    private PartialOpenRPC partialOpenRPC; // if null don't store them

    // just for perf
    private final Map<String, String> configurationEnumValueOfCache = new HashMap<>();
    private String module;
    private Path outputRoot;
    private Path workdir;
    private WorkdirState workdirState;
    private BindingEmitter bindings;
    private JsonModelIndex modelIndex;
    private boolean moduleGenerated;
    private int quietRounds;
    private final Map<String, InternalFusionProcessor> moduleProcessors = new TreeMap<>();
    private TypeMirror objectType;

    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latestSupported();
    }

    @Override
    public synchronized void init(final ProcessingEnvironment processingEnv) {
        super.init(processingEnv);
        try {
            initialize(processingEnv);
        } catch (final RuntimeException | Error failure) {
            closeWorkdir();
            throw failure;
        }
    }

    private void initialize(final ProcessingEnvironment processingEnv) {
        debugTime = Boolean.parseBoolean(processingEnv.getOptions().getOrDefault("fusion.debug.timeTracking", "false"));
        clock = debugTime ? systemUTC() : null;
        outputRoot = findOutput().orElse(null);
        workdir = findWorkdir(outputRoot);
        bindings = new BindingEmitter(processingEnv, workdir, outputRoot);
        modelIndex = new JsonModelIndex(processingEnv, workdir, outputRoot);

        final var start = debugStart();

        elements = new Elements(processingEnv);
        // the annotation types live in fusion-build-api: when the processor is discovered on a compilation that does
        // not put the whole Fusion build API on the classpath (e.g. plain javac reprocessing a project's SPI file) the
        // elements are absent and must not crash the processor - a missing annotation simply means nothing to process.
        init = safeType(Init.class);
        destroy = safeType(Destroy.class);
        onInsert = safeType(OnInsert.class);
        onLoad = safeType(OnLoad.class);
        onUpdate = safeType(OnUpdate.class);
        onDelete = safeType(OnDelete.class);
        objectType = processingEnv.getElementUtils()
                .getTypeElement(Object.class.getCanonicalName())
                .asType();

        emitNotes = !Boolean.parseBoolean(processingEnv.getOptions().getOrDefault("fusion.skipNotes", "true"));
        generateNativeImage = Boolean.parseBoolean(processingEnv.getOptions().getOrDefault("fusion.generateNativeImage", "true"));
        beanForHttpEndpoints = Boolean.parseBoolean(processingEnv.getOptions().getOrDefault("fusion.generateBeanForHttpEndpoints", "true"));
        beanForCliCommands = Boolean.parseBoolean(processingEnv.getOptions().getOrDefault("fusion.generateBeanForCliCommands", "true"));
        beanForJsonRpcEndpoints = Boolean.parseBoolean(processingEnv.getOptions().getOrDefault("fusion.generateBeanForJsonRpcEndpoints", "true"));
        beanForPersistenceEntities = Boolean.parseBoolean(processingEnv.getOptions().getOrDefault("fusion.generateBeanForPersistenceEntities", "true"));
        beanForJsonCodecs = Boolean.parseBoolean(processingEnv.getOptions().getOrDefault("fusion.generateBeanForJsonCodec", "true"));
        generateBeansForConfiguration = Boolean.parseBoolean(processingEnv.getOptions().getOrDefault("fusion.generateBeanForRootConfiguration", "true"));
        if (processingEnv.getOptions().containsKey("fusion.moduleAppend")) {
            processingEnv.getMessager().printMessage(WARNING,
                    "Fusion: the 'fusion.moduleAppend' option is no longer supported (the FusionModule SPI file is now "
                            + "always rebuilt from a persistent union) - remove it from your configuration to silence this warning");
        }
        docsMetadataLocation = ofNullable(processingEnv.getOptions().getOrDefault("fusion.generateConfigurationDocMetadata", "true"))
                .filter(it -> !"false".equals(it))
                .map(it -> "true".equals(it) ? "META-INF/fusion/configuration/documentation.json" : it)
                .orElse(null);
        jsonSchemaLocation = ofNullable(processingEnv.getOptions().getOrDefault("fusion.generateJsonSchemas", "true"))
                .filter(it -> !"false".equals(it))
                .map(it -> "true".equals(it) ? "META-INF/fusion/json/schemas.json" : it)
                .orElse(null);
        openrpcLocation = ofNullable(processingEnv.getOptions().getOrDefault("fusion.generatePartialOpenRPC", "true"))
                .filter(it -> !"false".equals(it))
                .map(it -> "true".equals(it) ? "META-INF/fusion/jsonrpc/openrpc.json" : it)
                .orElse(null);
        crdLocation = ofNullable(processingEnv.getOptions().getOrDefault("fusion.generateCRD", "true"))
                .filter(it -> !"false".equals(it))
                .map(it -> "true".equals(it) ? "META-INF/fusion/kubernetes/crd/" : it)
                .orElse(null);

        knownJsonModels = new HashSet<>(modelIndex.discover()) {
            @Override
            public boolean contains(final Object key) {
                return containsInnerClass(super::contains, key) ||
                        (key instanceof String name && modelIndex.isDependencyModel(name));
            }
        };

        if (docsMetadataLocation != null) {
            loadKnownDocs(processingEnv);
        }

        if (jsonSchemaLocation != null) {
            allJsonSchemas = new TreeMap<>(String.CASE_INSENSITIVE_ORDER) {
                @Override
                public boolean containsKey(final Object key) {
                    return containsInnerClass(super::containsKey, key);
                }
            };
            localJsonSchemas = new HashSet<>();

            if (workdir != null) {
                final var base = workdir.resolve("json_schema");
                if (Files.exists(base)) {
                    try (final var list = Files.list(base)) {
                        final var cached = list.filter(it -> it.getFileName().toString().endsWith(".json"))
                                .collect(toMap(
                                        it -> {
                                            final var name = it.getFileName().toString();
                                            return name.substring(0, name.length() - ".json".length());
                                        },
                                        it -> {
                                            try {
                                                return new GeneratedJsonSchema(null, Files.readString(it));
                                            } catch (final IOException e) {
                                                throw new IllegalStateException(e);
                                            }
                                        }
                                ));
                        allJsonSchemas.putAll(cached);
                        // the workdir cache is only ever written from localJsonSchemas so it is an own-only set
                        localJsonSchemas.addAll(cached.keySet());
                    } catch (final IOException e) {
                        processingEnv.getMessager().printMessage(WARNING, e.getMessage());
                    }
                }
            }

            try {
                final var loader = Thread.currentThread().getContextClassLoader();
                final var resource = loader.getResources(jsonSchemaLocation);
                final JsonMapperFacade lightMapper = new JsonMapperFacade();
                while (resource.hasMoreElements()) {
                    final var url = resource.nextElement();
                    try (final var in = url.openStream()) {
                        final var schemas = lightMapper.read(new String(in.readAllBytes(), UTF_8)).get("schemas");
                        if (schemas instanceof Map<?, ?> map) {
                            map.forEach((k, v) -> allJsonSchemas.put(k.toString(), new GeneratedJsonSchema(null, lightMapper.write(v))));
                        }
                    } catch (final IOException | RuntimeException e) {
                        processingEnv.getMessager().printMessage(
                                NOTE,
                                "Ignoring json schema loading from '" + url + "' (" + e.getClass().getSimpleName() + "): " + e.getMessage());
                    }
                }
            } catch (final IOException e) {
                processingEnv.getMessager().printMessage(
                        NOTE, "Ignoring json schema loading (" + e.getClass().getSimpleName() + "): " + e.getMessage());
            } catch (final NoClassDefFoundError cnfe) {
                // no-op, no json so no need to load json schemas
            }
        }
        if (openrpcLocation != null) {
            partialOpenRPC = new PartialOpenRPC(new TreeMap<>(String.CASE_INSENSITIVE_ORDER), new TreeMap<>(String.CASE_INSENSITIVE_ORDER));
        }

        metadataContributorRegistry = new MetadataContributorRegistry(processingEnv);

        debugEnd("init", processingEnv, start);
    }

    private void loadKnownDocs(ProcessingEnvironment processingEnv) {
        knownDocs = new HashMap<>();

        // for now we bypass the workaround of json schema since it is less impacting - breaks defaults and doc,
        // not generation
        // also IDEA is supposed to have fixed its bug about annotation processor and incremental compilation

        try {
            final var loader = Thread.currentThread().getContextClassLoader();
            final var resource = loader.getResources(docsMetadataLocation);
            final var lightMapper = new JsonMapperFacade();
            while (resource.hasMoreElements()) {
                final var url = resource.nextElement();
                try (final var in = url.openStream()) {
                    final var classes = lightMapper.read(new String(in.readAllBytes(), UTF_8)).get("classes");
                    if (classes instanceof Map<?, ?> map) {
                        map.entrySet().stream()
                                .filter(it -> it.getValue() instanceof List<?>)
                                .forEach(e -> {
                                    @SuppressWarnings("unchecked") final var items = (List<Map<String, Object>>) e.getValue();
                                    final var container = knownDocs.computeIfAbsent(e.getKey().toString(), k -> new HashMap<>());
                                    items.stream()
                                            .filter(it -> it.containsKey("javaName"))
                                            .forEach(it -> container.putIfAbsent(
                                                    it.get("javaName").toString(), new ReusableDoc(
                                                            it.get("required") instanceof Boolean b && b,
                                                            it.get("name").toString(),
                                                            it.get("defaultValue") instanceof String s ? s : null,
                                                            it.get("documentation") instanceof String s ? s : null,
                                                            it.get("ref") instanceof String s ? s : null
                                                    )));
                                });
                    }
                } catch (final IOException | RuntimeException e) {
                    processingEnv.getMessager().printMessage(
                            NOTE,
                            "Ignoring json schema loading from '" + url + "' (" + e.getClass().getSimpleName() + "): " + e.getMessage());
                }
            }
        } catch (final IOException | Error e) {
            processingEnv.getMessager().printMessage(
                    NOTE, "Ignoring json schema loading (" + e.getClass().getSimpleName() + "): " + e.getMessage());
        }
    }

    private Path findWorkdir(final Path outputRoot) {
        // An explicit root is shared by build-tool compile/test tasks, never a shared inventory.
        final var option = processingEnv.getOptions().get("fusion.workdir");
        if ("false".equals(option)) {
            return null;
        }
        if (option != null && !option.isBlank()) {
            if (outputRoot == null) {
                if (processingEnv instanceof ModuleProcessingEnvironment) {
                    throw new IllegalStateException("Explicit fusion.workdir requires a verifiable file class output; disable it with false or perform a full clean rebuild with a supported output");
                }
                // A multi-module javac invocation has no unqualified output. Its scoped
                // processors acquire state once actual module outputs can be verified.
                return null;
            }
            try {
                workdirState = WorkdirState.open(Path.of(option), outputRoot,
                        processingEnv instanceof ModuleProcessingEnvironment scoped ? scoped.moduleName() : "");
                return workdirState.directory();
            } catch (final IOException e) {
                throw new IllegalStateException("Cannot own fusion.workdir; perform a full clean rebuild", e);
            }
        }
        if (outputRoot == null) {
            return null;
        }
        if (processingEnv instanceof ModuleProcessingEnvironment scoped) {
            return defaultWorkdir(outputRoot.getParent()).resolve(scoped.moduleName());
        }
        return defaultWorkdir(outputRoot);
    }

    private Path defaultWorkdir(final Path outputRoot) {
        final var outputName = outputRoot.getFileName();
        final var parentName = outputRoot.getParent() == null ? null : outputRoot.getParent().getFileName();
        // maven: <project>/target/classes -> <project>/target/fusion (volatile, aligned with the maven lifecycle)
        if (outputName != null && ("classes".equals(outputName.toString()) || "test-classes".equals(outputName.toString())) &&
                parentName != null && "target".equals(parentName.toString())) {
            return outputRoot.getParent().resolve("test-classes".equals(outputName.toString()) ? "fusion-test" : "fusion");
        }
        // gradle: <project>/build/classes/java/Main -> <project>/build/fusion (volatile, aligned with the gradle lifecycle)
        if (outputRoot.getParent() != null) {
            var p = outputRoot.getParent();
            while (p != null) {
                final var segment = p.getFileName();
                if (segment != null && "build".equals(segment.toString())) {
                    return p.resolve("fusion").resolve(p.relativize(outputRoot));
                }
                p = p.getParent();
            }
        }
        return outputRoot.resolveSibling(".fusion-" + outputRoot.getFileName()).resolve("cache");
    }

    @Override
    public boolean process(final Set<? extends TypeElement> annotations, final RoundEnvironment roundEnv) {
        try {
            if (!(processingEnv instanceof ModuleProcessingEnvironment) && processNamedModules(annotations, roundEnv)) {
                return false;
            }
            final var explicitWorkdir = processingEnv.getOptions().get("fusion.workdir");
            if (outputRoot == null && explicitWorkdir != null && !explicitWorkdir.isBlank() && !"false".equals(explicitWorkdir)) {
                throw new IllegalStateException("Explicit fusion.workdir requires a verifiable file class output; disable it with false or perform a full clean rebuild with a supported output");
            }
            return processRound(roundEnv, roundEnv.getRootElements().stream().anyMatch(it -> !isCoordinationSource(it)));
        } catch (final RuntimeException | Error failure) {
            closeWorkdirs();
            throw failure;
        } finally {
            if (roundEnv.processingOver()) {
                closeWorkdirs();
            }
        }
    }

    private void closeWorkdirs() {
        moduleProcessors.values().forEach(InternalFusionProcessor::closeWorkdir);
        closeWorkdir();
    }

    private void closeWorkdir() {
        if (workdirState != null) {
            try {
                workdirState.close();
            } catch (final IOException e) {
                throw new IllegalStateException("Cannot release fusion.workdir ownership", e);
            } finally {
                workdirState = null;
            }
        }
    }

    private boolean processRound(final RoundEnvironment roundEnv, final boolean sourceActivity) {
        if (roundEnv.processingOver()) {
            bindings.deleteRoundSources();
            final var start = debugStart();
            generateMetadata();
            debugEnd("generateMeta", processingEnv, start);
            if (!roundEnv.errorRaised() && moduleGenerated) {
                try {
                    bindings.complete();
                } catch (final IOException e) {
                    throw new IllegalStateException("Cannot complete compact output update; perform a full clean rebuild", e);
                }
            }
        } else {
            final var start = debugStart();
            roundEnv.getRootElements().forEach(bindings::touch);
            roundEnv.getRootElements().forEach(modelIndex::touch);
            knownJsonModels.clear();
            knownJsonModels.addAll(modelIndex.discover());
            doProcess(roundEnv);
            debugEnd("doProcess", processingEnv, start);
            // Wait for source-producing rounds to settle. Package-only coordination
            // sources request rounds without producing runtime classes or processor warnings.
            if (sourceActivity) {
                quietRounds = 0;
                bindings.defer();
            } else if (++quietRounds < 2) {
                // A peer processor can produce a source while consuming our first quiet round.
                bindings.defer();
            } else {
                generateImplicitModuleIfNeeded();
            }
        }
        return false;
    }

    private boolean isCoordinationSource(final Element element) {
        return bindings.isRoundSource(element);
    }

    private boolean processNamedModules(final Set<? extends TypeElement> annotations, final RoundEnvironment round) {
        for (final var root : round.getRootElements()) {
            final var owner = processingEnv.getElementUtils().getModuleOf(root);
            if (owner != null && !owner.isUnnamed()) {
                moduleProcessors.computeIfAbsent(owner.getQualifiedName().toString(), ignored -> {
                    final var processor = new InternalFusionProcessor();
                    processor.init(new ModuleProcessingEnvironment(processingEnv, owner));
                    return processor;
                });
            }
        }
        if (moduleProcessors.isEmpty()) {
            return false;
        }
        // Settling is invocation-wide: a peer's work in another module can still produce local artifacts.
        final boolean sourceActivity = round.getRootElements().stream().anyMatch(root ->
                moduleProcessors.values().stream().noneMatch(processor -> processor.isCoordinationSource(root)));
        moduleProcessors.forEach((name, processor) -> processor.processRound(new RoundEnvironment() {
            @Override
            public boolean processingOver() {
                return round.processingOver();
            }

            @Override
            public boolean errorRaised() {
                return round.errorRaised();
            }

            private Set<? extends Element> owned(final Set<? extends Element> elements) {
                return elements.stream().filter(it -> {
                    final var owner = processingEnv.getElementUtils().getModuleOf(it);
                    return owner != null && owner.getQualifiedName().contentEquals(name);
                }).collect(toSet());
            }

            @Override
            public Set<? extends Element> getRootElements() {
                return owned(round.getRootElements());
            }

            @Override
            public Set<? extends Element> getElementsAnnotatedWith(final TypeElement annotation) {
                return owned(round.getElementsAnnotatedWith(annotation));
            }

            @Override
            public Set<? extends Element> getElementsAnnotatedWith(final Class<? extends java.lang.annotation.Annotation> annotation) {
                return owned(round.getElementsAnnotatedWith(annotation));
            }
        }, sourceActivity));
        return true;
    }

    private void doProcess(final RoundEnvironment roundEnv) {
        final var start = debugStart();

        // find metadata aliases
        final var metadataAliases = roundEnv.getElementsAnnotatedWith(BeanMetadataAlias.class);

        // find CRD - here we do not care of the underlying type (enhancement: extract the spec type from the generic?)
        final var crds = roundEnv.getElementsAnnotatedWith(CustomResourceDefinition.class);

        // find CLI commands
        final var cliCommands = roundEnv.getElementsAnnotatedWith(Command.class).stream()
                .filter(it -> (it.getKind() == CLASS || it.getKind() == RECORD) && it instanceof TypeElement)
                .map(TypeElement.class::cast)
                .toList();

        // find http endpoints
        final var httpEndpoints = roundEnv.getElementsAnnotatedWith(HttpMatcher.class).stream()
                .filter(it -> it.getKind() == METHOD && it instanceof ExecutableElement)
                .map(ExecutableElement.class::cast)
                .toList();
        final var httpJavaEndpoints = roundEnv.getElementsAnnotatedWith(HttpJavaMatcher.class).stream()
                .filter(it -> it.getKind() == METHOD && it instanceof ExecutableElement)
                .map(ExecutableElement.class::cast)
                .toList();

        // find JSON-RPC endpoints
        final var jsonRpcEndpoints = roundEnv.getElementsAnnotatedWith(JsonRpc.class).stream()
                .filter(it -> it.getKind() == METHOD && it instanceof ExecutableElement)
                .map(ExecutableElement.class::cast)
                .toList();

        // find persistence entities
        final var persistenceEntities = roundEnv.getElementsAnnotatedWith(Table.class).stream()
                .filter(it -> (it.getKind() == RECORD) &&
                        it instanceof TypeElement te &&
                        !Objects.equals(Table.EMBEDDABLE, te.getAnnotation(Table.class).value()))
                .map(TypeElement.class::cast)
                .toList();

        // find jsonModels
        final var jsonModels = Stream.concat(
                        roundEnv.getElementsAnnotatedWith(JsonModel.class).stream(),
                        Stream.concat(
                                        roundEnv.getElementsAnnotatedWith(JsonProperty.class).stream(),
                                        roundEnv.getElementsAnnotatedWith(JsonOthers.class).stream())
                                .map(Element::getEnclosingElement) /* constructor */
                                .map(Element::getEnclosingElement) /* record */)
                .distinct()
                .toList();

        // add jsonModels to known ones to ensure we can use incremental compilation (resolution/validation as json model works)
        knownJsonModels.addAll(jsonModels.stream()
                .filter(it -> it.getKind() == RECORD || it.getKind() == ENUM)
                .map(it -> ((TypeElement) it).getQualifiedName().toString())
                .toList());
        jsonModels.forEach(modelIndex::add);

        // find configurations
        final var configurations = roundEnv.getElementsAnnotatedWith(RootConfiguration.class);
        final var reusableConfigurations = roundEnv.getElementsAnnotatedWith(ConfigurationModel.class);
        // find beans created because they have at least an injection
        final var beans = findInjections(roundEnv);

        // add beans without any injection and with @Bean OR a built-in scope OR with an event listener
        final var listeners = roundEnv.getElementsAnnotatedWith(OnEvent.class);
        final var explicitBeans = roundEnv.getElementsAnnotatedWith(io.yupiik.fusion.framework.build.api.scanning.Bean.class);
        beans.putAll(findAllBeans(
                roundEnv, listeners, explicitBeans,
                Stream.of(httpEndpoints, httpJavaEndpoints, jsonRpcEndpoints).flatMap(Collection::stream).toList())
                .filter(it -> !beans.containsKey(it))
                .collect(toMap(identity(), i -> new ArrayList<>( /* see handleSuperClassesInjections() */))));

        debugEnd("gatherClasses", processingEnv, start);

        // handle inheritance - parent injections
        // NOTE: requires for now that parent is built in the same cycle, if not we should resolve it at runtime using FusionBean#inject
        beans.forEach((bean, injections) -> handleSuperClassesInjections(beans, bean, injections));

        final var startGenerate = debugStart();

        final var startMetadataAliases = debugStart();
        metadataAliases.forEach(this::generateMetadataContributor);
        debugEnd("  generateMetadataContributor (#" + metadataAliases.size() + ")", processingEnv, startMetadataAliases);

        final var startConf = debugStart();
        configurations.forEach(this::generateConfigurationFactory);
        reusableConfigurations.forEach(this::generateReusableConfigurationDoc);
        debugEnd("  generateConf (#" + configurations.size() + ")", processingEnv, startConf);

        final var startJsonModel = debugStart();
        jsonModels.forEach(this::generateJsonCodec);
        debugEnd("  generateJsonCodec (#" + jsonModels.size() + ")", processingEnv, startJsonModel);

        final var startCli = debugStart();
        cliCommands.forEach(this::generateCliCommand);
        debugEnd("  generateCli (#" + cliCommands.size() + ")", processingEnv, startCli);

        final var startHttp = debugStart();
        httpEndpoints.forEach(this::generateHttpEndpoint);
        httpJavaEndpoints.forEach(this::generateHttpJavaEndpoint);
        debugEnd("  generateHttp (#" + httpEndpoints.size() + " and #"+httpJavaEndpoints.size() + " java matchers)", processingEnv, startHttp);

        final var startJsonRpc = debugStart();
        if (!jsonRpcEndpoints.isEmpty()) { // after json models to get schemas - the projection is shared by all endpoints of the round
            final var identifiedJsonSchemas = allJsonSchemas == null ? Map.<String, GeneratedJsonSchema>of() : allJsonSchemas.entrySet().stream()
                    .filter(it -> it.getValue().raw() != null || it.getValue().content().id() != null)
                    .collect(toMap(
                            it -> it.getValue().raw() != null ? it.getKey() : it.getValue().content().id(),
                            Map.Entry::getValue));
            jsonRpcEndpoints.forEach(it -> generateJsonRpcEndpoint(it, identifiedJsonSchemas));
        }
        debugEnd("  generateJsonRpc (#" + jsonRpcEndpoints.size() + ")", processingEnv, startJsonRpc);

        final var startEntity = debugStart();
        persistenceEntities.forEach(this::generatePersistenceEntity);
        debugEnd("  generateEntity (#" + persistenceEntities.size() + ")", processingEnv, startEntity);

        final var startBean = debugStart();
        beans.forEach(this::generateBean);
        debugEnd("  generateBean (#" + beans.size() + ")", processingEnv, startBean);

        final var startCrd = debugStart();
        final var crdAnnotationType = processingEnv
                .getElementUtils()
                .getTypeElement(CustomResourceDefinition.class.getCanonicalName());
        crds.stream()
                .flatMap(it -> it.getAnnotationMirrors().stream()
                        .filter(m -> m.getAnnotationType().asElement().equals(crdAnnotationType)))
                .forEach(this::generateCrdDescriptor);
        debugEnd("  generateCrds (#" + crds.size() + ")", processingEnv, startCrd);

        final var startProducer = debugStart();
        explicitBeans.stream()
                .filter(it -> it.getKind() == METHOD)
                .map(ExecutableElement.class::cast)
                .peek(m -> {
                    if (m.getModifiers().contains(PRIVATE)) {
                        processingEnv.getMessager().printMessage(ERROR, "Unsupported bean method, should not be private: '" + m.getEnclosingElement() + "." + m + "'");
                    }
                })
                .forEach(this::generateProducerBean);
        debugEnd("  generateProducerBean (#" + explicitBeans.size() + ")", processingEnv, startProducer);

        final var startListener = debugStart();
        listeners.stream()
                .map(it -> (ExecutableElement) it.getEnclosingElement())
                .forEach(this::generateListener);
        debugEnd("  generateListener (#" + listeners.size() + ")", processingEnv, startListener);

        debugEnd("generate", processingEnv, startGenerate);
    }

    private void generateMetadata() {
        try {
            generateConfMetadata();
            generateOpenRPCMetadata(); // before json metadata since we do use them
            generateJsonMetadata();
            generateNativeImageProperties();
        } catch (final IOException | RuntimeException e) {
            processingEnv.getMessager().printMessage(ERROR, e.getMessage());
        }
    }

    private void generateJsonMetadata() throws IOException {
        if (jsonSchemaLocation == null || allJsonSchemas == null || allJsonSchemas.isEmpty()) {
            return;
        }
        // only write the schemas owned by the compiled module: transitive ones (loaded from
        // dependency bundles) stay in their own bundle and are merged back by the readers
        final var local = allJsonSchemas.entrySet().stream()
                .filter(it -> localJsonSchemas != null && localJsonSchemas.contains(it.getKey()))
                .toList();
        if (local.isEmpty()) {
            allJsonSchemas.clear();
            return;
        }

        final var json = processingEnv.getFiler().createResource(CLASS_OUTPUT, "", jsonSchemaLocation);
        final var cache = new HashMap<String, String>();
        try (final var out = json.openWriter()) {
            out.write(local.stream()
                    .sorted(Map.Entry.comparingByKey()) // the map is case insensitive so enforce the previous natural ordering
                    .map(e -> {
                        final var value = e.getValue().raw() != null ? e.getValue().raw() : e.getValue().content().toJson();
                        cache.put(e.getKey(), value);
                        return JsonStrings.escape(e.getKey()) + ":" + value;
                    })
                    .collect(joining(",", "{\"schemas\":{", "}}")));
        }

        if (workdir != null) {
            final var base = workdir.resolve("json_schema");
            Files.createDirectories(base);
            for (final var schema : cache.entrySet()) {
                final var out = base.resolve(schema.getKey() + ".json");
                Files.writeString(out, schema.getValue());
            }
        }

        allJsonSchemas.clear();
        if (emitNotes) {
            processingEnv.getMessager().printMessage(NOTE, "Generated '" + jsonSchemaLocation + "'");
        }
    }

    private void generateOpenRPCMetadata() throws IOException {
        if (openrpcLocation == null || partialOpenRPC == null || (partialOpenRPC.schemas().isEmpty() && partialOpenRPC.methods().isEmpty())) {
            return;
        }

        final var filer = processingEnv.getFiler();
        final var json = filer.createResource(CLASS_OUTPUT, "", openrpcLocation);
        resolveOpenRpcRefSchemas();
        try (final var out = json.openWriter()) {
            out.write(partialOpenRPC.toJson());
        }

        partialOpenRPC = null;
        if (emitNotes) {
            processingEnv.getMessager().printMessage(NOTE, "Generated '" + openrpcLocation + "'.");
        }
    }

    private void generateNativeImageProperties() throws IOException {
        if (!generateNativeImage) {
            return;
        }

        final var identifier = findOrCreateModuleName();

        final var filer = processingEnv.getFiler();
        final var lastDot = identifier.lastIndexOf('.');
        final var base = "META-INF/native-image/" + (lastDot < 0 ? "" : identifier.substring(0, lastDot) + '/') +
                identifier.substring(lastDot + 1) + "__fusion/";

        // Only runtime data and provider descriptors belong here. Configuration documentation,
        // metadata contributors and incremental processor state are compile-time inputs.
        final var resources = new TreeSet<String>();
        resources.add("META-INF/services/io.yupiik.fusion.framework.api.container.FusionModule");
        if (jsonSchemaLocation != null) {
            resources.add(jsonSchemaLocation);
        }
        if (openrpcLocation != null) {
            resources.add(openrpcLocation);
        }
        final var reachabilityMetadata = filer.createResource(CLASS_OUTPUT, "", base + "reachability-metadata.json");
        try (final var out = reachabilityMetadata.openWriter()) {
            out.write(resources.stream()
                    .map(this::nativeResourceGlob)
                    .map(JsonStrings::escape)
                    .map(it -> "{\"glob\":" + it + "}")
                    .collect(joining(",", "{\"resources\":[", "]}")));
        }

        if (emitNotes) {
            processingEnv.getMessager().printMessage(NOTE, "Generated 'reachability-metadata.json'.");
        }
    }

    private String nativeResourceGlob(final String resource) {
        final var glob = new StringBuilder(resource.length());
        for (int i = 0; i < resource.length(); i++) {
            final var character = resource.charAt(i);
            if ("\\*?[]{}".indexOf(character) != -1) {
                glob.append('\\');
            }
            glob.append(character);
        }
        return glob.toString();
    }

    private void generateConfMetadata() throws IOException {
        if (allConfigurationsDocs.isEmpty() || docsMetadataLocation == null) {
            return;
        }

        final var allDocs = allConfigurationsDocs.stream()
                .distinct() // used in multiple files a conf can be duplicated since key is the source path
                .sorted(comparing(Docs.ClassDoc::name))
                .toList();

        final var metadata = Path.of(docsMetadataLocation);
        if (metadata.isAbsolute()) {
            if (metadata.getParent() != null) {
                Files.createDirectories(metadata.getParent());
            }
            try (final var writer = Files.newBufferedWriter(metadata)) {
                writer.write(new DocJsonRenderer(allDocs).get());
            }
        } else {
            final var target = processingEnv.getFiler().createResource(CLASS_OUTPUT, "", docsMetadataLocation);
            try (final var out = target.openWriter()) {
                out.write(new DocJsonRenderer(allDocs).get());
            }
            if (emitNotes) {
                processingEnv.getMessager().printMessage(NOTE, "Generated '" + docsMetadataLocation + "'");
            }
        }

        allConfigurationsDocs.clear();
    }

    private void resolveOpenRpcRefSchemas() {
        if (!(partialOpenRPC != null && !partialOpenRPC.schemas().isEmpty() && allJsonSchemas != null && !allJsonSchemas.isEmpty())) {
            return;
        }
        final var lightMapper = new JsonMapperFacade();
        final var root = partialOpenRPC.schemas();
        final var toVisit = new HashSet<>(root.values());
        while (!toVisit.isEmpty()) {
            final var copy = new ArrayList<>(toVisit);
            toVisit.clear();
            for (final var schema : copy) {
                if (schema.ref() != null) {
                    final var key = schema.ref().substring(schema.ref().lastIndexOf('/') + 1);
                    if (root.containsKey(key)) {
                        continue;
                    }

                    final var jsonSchema = allJsonSchemas.get(key);
                    if (jsonSchema == null) {
                        if (key.contains(".") /* avoid a warning for primitives */) {
                            processingEnv.getMessager().printMessage(WARNING, "Can't resolve '" + key + "' JSON-Schema");
                        }
                    } else {
                        var resolved = jsonSchema.content();
                        if (resolved == null && jsonSchema.raw() != null) {
                            try {
                                resolved = generic2JsonSchema(lightMapper.read(jsonSchema.raw()));
                            } catch (final RuntimeException e) {
                                processingEnv.getMessager().printMessage(ERROR, e.getMessage());
                            }
                        }
                        if (resolved != null) {
                            root.putIfAbsent(key, resolved);
                            toVisit.add(resolved);
                        }
                    }
                    continue;
                }
                if (schema.type() == null) {
                    continue;
                }
                switch (schema.type()) {
                    case "object":
                        if (schema.properties() != null) {
                            toVisit.addAll(schema.properties().values());
                        }
                        if (schema.additionalProperties() instanceof JsonSchema js) {
                            toVisit.add(js);
                        }
                        break;
                    case "array":
                        if (schema.items() != null) {
                            toVisit.add(schema.items());
                        }
                        break;
                    default:
                        // no-op
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private JsonSchema generic2JsonSchema(final Map<String, Object> raw) {
        final var properties = (Map<String, Object>) raw.get("properties");
        final var items = (Map<String, Object>) raw.get("items");
        final Map<String, JsonSchema> mappedProperties = properties == null ?
                null :
                properties.entrySet().stream()
                        .collect(toMap(Map.Entry::getKey, e -> generic2JsonSchema((Map<String, Object>) e.getValue())));
        return new JsonSchema(
                (String) raw.get("$ref"),
                (String) raw.get("$id"),
                (String) raw.get("type"),
                (Boolean) raw.get("nullable"),
                (String) raw.get("format"),
                (String) raw.get("pattern"),
                raw.get("additionalProperties"),
                mappedProperties,
                items == null ? null : generic2JsonSchema(items),
                (String) raw.get("title"),
                (String) raw.get("description"),
                (List<String>) raw.get("enumeration"));
    }

    private void handleSuperClassesInjections(final Map<Bean, List<FieldInjection>> beans, final Bean bean, final List<FieldInjection> injections) {
        if (!(bean.enclosing() instanceof TypeElement te)) {
            return;
        }
        final var visited = new HashSet<String>();
        var current = te;
        do {
            final var superclass = current.getSuperclass();
            if (superclass == null) {
                break;
            }
            final var elt = processingEnv.getTypeUtils().asElement(superclass);
            if (!(elt instanceof TypeElement parent)) {
                break;
            }
            current = parent;
            final var name = current.getQualifiedName().toString();
            if (!visited.add(name) || Object.class.getName().equals(name)) {
                break;
            }

            final var found = beans.get(new Bean(null, name)); // Bean equality is name based
            if (found == null) {
                // means it has no field with @Injection so no need to check it further
                // important: limitation there would be A < B < C with B not having anything injection
                //            and not propagating super() to A injections, then A injections would be null,
                //            but better to have a clean build than warn about this corner case (we prefer construction injections anyway)
                continue;
            }

            injections.addAll(found);
        } while (true);
    }

    private Stream<Bean> findAllBeans(final RoundEnvironment roundEnv, final Set<? extends Element> listeners,
                                      final Set<? extends Element> explicitBeans, final List<ExecutableElement> methodHolders) {
        return Stream.of(
                        explicitBeans.stream(),
                        methodHolders.stream().map(ExecutableElement::getEnclosingElement),
                        roundEnv.getElementsAnnotatedWith(Order.class).stream(),
                        Stream.of(ApplicationScoped.class, DefaultScoped.class)
                                .flatMap(it -> roundEnv.getElementsAnnotatedWith(it).stream())
                                .filter(it -> it.getAnnotation(RootConfiguration.class) == null),
                        listeners.stream()
                                .map(Element::getEnclosingElement)
                                .peek(it -> {
                                    if (it.getModifiers().contains(PRIVATE)) {
                                        processingEnv.getMessager().printMessage(ERROR, "Unsupported private listener: '" + it.getEnclosingElement() + "." + it + "'");
                                    }

                                    if (it instanceof ExecutableElement ee) {
                                        if (ee.getParameters().isEmpty()) {
                                            processingEnv.getMessager().printMessage(ERROR, "Unsupported listener, should get exactly at least one parameter: '" + it.getEnclosingElement() + "." + it + "'");
                                        }
                                    } else {
                                        processingEnv.getMessager().printMessage(ERROR, "Unsupported listener, should be a method: '" + it.getEnclosingElement() + "." + it + "'");
                                    }
                                }))
                .flatMap(identity())
                .distinct()
                .filter(it -> it instanceof TypeElement)
                .map(it -> (TypeElement) it)
                .map(it -> new Bean(it, it.getQualifiedName().toString()));
    }

    private Map<Bean, List<FieldInjection>> findInjections(final RoundEnvironment roundEnv) {
        return roundEnv.getElementsAnnotatedWith(Injection.class).stream()
                .filter(it -> it.getEnclosingElement() != null && it.getEnclosingElement() instanceof TypeElement)
                .peek(it -> {
                    if (it.getModifiers().contains(PRIVATE)) {
                        processingEnv.getMessager().printMessage(ERROR, "Private fields are not supported yet: " + it);
                    }
                })
                .collect(groupingBy(
                        it -> new Bean(it.getEnclosingElement(), ((TypeElement) it.getEnclosingElement()).getQualifiedName().toString()),
                        mapping(it -> {
                            final var field = it.getSimpleName().toString();
                            final var modifiers = it.getModifiers();
                            if (it instanceof VariableElement ve &&
                                    ve.asType() instanceof DeclaredType dt &&
                                    dt.getTypeArguments().size() == 1) {
                                final var arg = dt.getTypeArguments().get(0);
                                if (dt.toString().startsWith(List.class.getName() + "<")) {
                                    return new FieldInjection(field, arg, true, false, false, modifiers);
                                }
                                if (dt.toString().startsWith(Set.class.getName() + "<")) {
                                    return new FieldInjection(field, arg, false, true, false, modifiers);
                                }
                                if (dt.toString().startsWith(Optional.class.getName() + "<")) {
                                    return new FieldInjection(field, arg, false, false, true, modifiers);
                                }
                            }
                            return new FieldInjection(field, it.asType(), false, false, false, modifiers);
                        }, toList())));
    }

    private void generateJsonCodec(final Element model) {
        if (!(model instanceof TypeElement element) || (element.getKind() != RECORD && element.getKind() != ENUM)) {
            processingEnv.getMessager().printMessage(ERROR, "'" + model + "' not a record.");
            return;
        }

        final var names = ParsedName.of(element);
        try {
            if (element.getKind() == ENUM) {
                final var generation = new JsonCodecEnumBeanGenerator(
                        processingEnv, elements, metadataContributorRegistry, names.packageName(), names.className(), element.asType()).get();
                writeGeneratedClass(element, generation);
                if (beanForJsonCodecs) {
                    allBeans.add(generation.name());
                }
                if (allJsonSchemas == null) {
                    return;
                }

                final var descriptions = element.getEnclosedElements().stream()
                        .filter(e -> e.getKind() == ENUM_CONSTANT)
                        .map(it -> ofNullable(it.getAnnotation(Property.class))
                                .map(Property::documentation)
                                .filter(Predicate.not(String::isBlank))
                                .map(d -> "`" + it.getSimpleName().toString() + "`: " + d)
                                .orElse(null))
                        .filter(Objects::nonNull)
                        .collect(joining(", "));
                final var schemaKey = element.getQualifiedName().toString();
                allJsonSchemas.put(schemaKey,
                        new GeneratedJsonSchema(
                                new JsonSchema(
                                        null, null,
                                        "string", true,
                                        null, null, null, null, null, null,
                                        descriptions.isBlank() ? null : descriptions,
                                        ParsedType.of(element.asType()).enumValues()),
                                null));
                localJsonSchemas.add(schemaKey);
                return;
            }

            final var schemas = allJsonSchemas == null ? null : new HashMap<String, JsonSchema>();
            final var generator = new JsonCodecGenerator(
                    processingEnv, elements, metadataContributorRegistry, names.packageName(), names.className(), element, knownJsonModels, schemas,
                    beanForJsonCodecs, customJsonTypes());
            final var generation = generator.get();
            if (schemas != null && !schemas.isEmpty()) {
                allJsonSchemas.putAll(schemas.entrySet().stream()
                        .collect(toMap(Map.Entry::getKey, e -> new GeneratedJsonSchema(e.getValue(), null))));
                // JsonCodecGenerator only puts the "self" schema (dotted FQN) into schemas so they are all local
                localJsonSchemas.addAll(schemas.keySet());
            }
            writeGeneratedClass(model, generation);
            jsonModels.put(generation.name(), element);
            if (beanForJsonCodecs) { // Keep the former nested bean name as its stable artifact identity.
                allBeans.add(generation.name() + '.' + FusionBean.class.getSimpleName());
            }
        } catch (final IOException | RuntimeException e) {
            processingEnv.getMessager().printMessage(ERROR, '(' + e.getClass().getSimpleName() + ") " + e.getMessage());
        }
    }

    private void generateReusableConfigurationDoc(final Element confElt) {
        if (docsMetadataLocation == null) {
            processingEnv.getMessager().printMessage(ERROR, "'" + confElt + "' but metadata generation not enabled for the doc models.");
            return;
        }
        if (!(confElt instanceof TypeElement element) || element.getKind() != RECORD) {
            processingEnv.getMessager().printMessage(ERROR, "'" + confElt + "' not a record.");
            return;
        }

        final var names = ParsedName.of(element);
        try {
            // Reuse root configuration parsing, discarding the binding fragments.
            final var generation = new ConfigurationFactoryGenerator(
                    processingEnv, elements, metadataContributorRegistry, names.packageName(), names.className(), element,
                    configurationEnumValueOfCache, false, knownDocs).get();
            if (generation.docs() != null && docsMetadataLocation != null) {
                allConfigurationsDocs.addAll(generation.docs());
            }
        } catch (final RuntimeException e) {
            processingEnv.getMessager().printMessage(ERROR, e.getMessage());
        }
    }

    private void generateMetadataContributor(final Element elt) {
        if (!(elt instanceof TypeElement element) || element.getKind() != ANNOTATION_TYPE) {
            processingEnv.getMessager().printMessage(ERROR, "'" + elt + "' not an annotation.");
            return;
        }

        try {
            final var generation = new MetadataContributorGenerator(
                    processingEnv.getElementUtils(), element).get();
            metadataContributorRegistry.register(generation);
        } catch (final RuntimeException e) {
            processingEnv.getMessager().printMessage(ERROR, e.getMessage());
        }
    }

    private void generateConfigurationFactory(final Element confElt) {
        if (!(confElt instanceof TypeElement element) || element.getKind() != RECORD) {
            processingEnv.getMessager().printMessage(ERROR, "'" + confElt + "' not a record.");
            return;
        }

        final var names = ParsedName.of(element);
        try {
            final var generation = new ConfigurationFactoryGenerator(
                    processingEnv, elements, metadataContributorRegistry, names.packageName(), names.className(), element,
                    configurationEnumValueOfCache, true, knownDocs).get();
            writeGeneratedClass(confElt, generation.generatedClass());
            if (generation.docs() != null && docsMetadataLocation != null) {
                allConfigurationsDocs.addAll(generation.docs());
            }

            if (generateBeansForConfiguration) {
                final var bean = new BeanConfigurationGenerator(processingEnv, elements, metadataContributorRegistry, names.packageName(), names.className(), element).get();
                writeGeneratedClass(confElt, bean);
                allBeans.add(bean.name());
            }
        } catch (final IOException | RuntimeException e) {
            processingEnv.getMessager().printMessage(ERROR, e.getMessage());
        }
    }

    private void generateJsonRpcEndpoint(final ExecutableElement method, final Map<String, GeneratedJsonSchema> identifiedJsonSchemas) {
        if (method.getEnclosingElement() == null || method.getEnclosingElement().getKind() != CLASS) {
            processingEnv.getMessager().printMessage(ERROR, "'" + method + "' is not enclosed by a class: '" + method.getEnclosingElement() + "'");
            return;
        }

        final var names = ParsedName.of(method.getEnclosingElement());
        try {
            final var generation = new JsonRpcEndpointGenerator(
                    processingEnv, elements, metadataContributorRegistry, beanForJsonRpcEndpoints,
                    names.packageName(), names.className() + "$" + method.getSimpleName(), method,
                    this::isJsonModelKnown, partialOpenRPC, identifiedJsonSchemas, customJsonTypes())
                    .get();
            writeGeneratedClass(method, generation.endpoint());

            if (generation.beanClassName() != null) { // Stable identity of the optional bean companion.
                allBeans.add(generation.beanClassName());
            }
        } catch (final IOException | RuntimeException e) {
            processingEnv.getMessager().printMessage(ERROR, e.getMessage());
        }
    }

    private void generatePersistenceEntity(final TypeElement entity) {
        if (entity.getKind() != RECORD) {
            processingEnv.getMessager().printMessage(ERROR, "'" + entity + "' not a record.");
            return;
        }

        final var names = ParsedName.of(entity);
        try {
            final var generation = new PersistenceEntityGenerator(
                    processingEnv, elements, metadataContributorRegistry, beanForPersistenceEntities,
                    names.packageName(), names.className(),
                    entity.getAnnotation(Table.class), entity,
                    onDelete, onInsert, onLoad, onUpdate,
                    entities)
                    .get();
            writeGeneratedClass(entity, generation.entity());

            if (generation.beanClassName() != null) { // Stable identity of the optional bean companion.
                allBeans.add(generation.beanClassName());
            }
        } catch (final IOException | RuntimeException e) {
            processingEnv.getMessager().printMessage(ERROR, e.getMessage());
        }
    }

    private void generateHttpJavaEndpoint(final ExecutableElement method) {
        if (method.getEnclosingElement().getKind() != CLASS) {
            processingEnv.getMessager().printMessage(ERROR, "'" + method + "' is not enclosed by a class: '" + method.getEnclosingElement() + "'");
            return;
        }

        final var names = ParsedName.of(method.getEnclosingElement());
        try {
            final var generation = new HttpJavaEndpointGenerator(
                    processingEnv, elements, metadataContributorRegistry, beanForHttpEndpoints,
                    names.packageName(), names.className() + "$" + method.getSimpleName(), method,
                    this::isJsonModelKnown).get();
            writeGeneratedClass(method, generation.endpoint());
            // todo: openapi?

            if (generation.beanClassName() != null) { // Stable identity of the optional bean companion.
                allBeans.add(generation.beanClassName());
            }
        } catch (final IOException | RuntimeException e) {
            processingEnv.getMessager().printMessage(ERROR, e.getMessage());
        }
    }

    private void generateHttpEndpoint(final ExecutableElement method) {
        if (method.getEnclosingElement().getKind() != CLASS) {
            processingEnv.getMessager().printMessage(ERROR, "'" + method + "' is not enclosed by a class: '" + method.getEnclosingElement() + "'");
            return;
        }

        final var names = ParsedName.of(method.getEnclosingElement());
        try {
            final var generation = new HttpEndpointGenerator(
                    processingEnv, elements, metadataContributorRegistry, beanForHttpEndpoints,
                    names.packageName(), names.className() + "$" + method.getSimpleName(), method,
                    this::isJsonModelKnown).get();
            writeGeneratedClass(method, generation.endpoint());
            // todo: openapi?

            if (generation.beanClassName() != null) { // Stable identity of the optional bean companion.
                allBeans.add(generation.beanClassName());
            }
        } catch (final IOException | RuntimeException e) {
            processingEnv.getMessager().printMessage(ERROR, e.getMessage());
        }
    }

    private void generateCliCommand(final TypeElement runnable) {
        if (!processingEnv.getTypeUtils().isAssignable(
                runnable.asType(),
                processingEnv.getElementUtils().getTypeElement(Runnable.class.getName()).asType())) {
            processingEnv.getMessager().printMessage(ERROR, "'" + runnable + "' is not a Runnable");
            return;
        }

        final var names = ParsedName.of(runnable);
        try {
            final var generation = new CliCommandGenerator(
                    processingEnv, elements, metadataContributorRegistry, beanForCliCommands,
                    names.packageName(), names.className(),
                    runnable.getAnnotation(Command.class), runnable,
                    allConfigurationsDocs)
                    .get();
            writeGeneratedClass(runnable, generation.command());

            if (generation.beanClassName() != null) { // Stable identity of the optional bean companion.
                allBeans.add(generation.beanClassName());
            }
        } catch (final IOException | RuntimeException e) {
            processingEnv.getMessager().printMessage(ERROR, e.getMessage());
        }
    }

    private void generateListener(final ExecutableElement listener) {
        final var names = ParsedName.of(listener.getEnclosingElement());
        try {
            final var generation = new ListenerGenerator(
                    processingEnv, elements, metadataContributorRegistry,
                    names.packageName(), names.className(), "$" + FusionListener.class.getSimpleName() + "$" + listener.getSimpleName(),
                    listener)
                    .get();
            writeGeneratedClass(listener, generation);
            allListeners.add(generation.name());
        } catch (final IOException | RuntimeException e) {
            processingEnv.getMessager().printMessage(ERROR, e.getMessage());
        }
    }

    private void generateImplicitModuleIfNeeded() {
        if (moduleGenerated) {
            return;
        }
        try {
            if (outputRoot == null && workdir != null && Files.exists(workdir.resolve("generated-module")) &&
                    !Files.readString(workdir.resolve("generated-module"), UTF_8).isBlank()) {
                throw new IllegalStateException("Cannot verify previous generated module output with this compiler; perform a full clean rebuild (including class output and work state)");
            }
            if (outputRoot != null && bindings.hadArtifacts() &&
                    !Files.exists(outputRoot.resolveSibling(".fusion-" + outputRoot.getFileName()).resolve("generated-module"))) {
                final var index = outputRoot.resolve("META-INF/services/" + FusionModule.class.getName());
                if (Files.exists(index) && !Files.readString(index, UTF_8).isBlank()) {
                    throw new IllegalStateException("Missing generated module build state beside existing output; perform a full clean rebuild");
                }
            }
            modelIndex.emit();
            final boolean generateModule = Boolean.parseBoolean(processingEnv.getOptions().getOrDefault("fusion.generateModule", "true"));
            final var moduleName = generateModule ? findOrCreateModuleName() : null;
            bindings.prepare();
            allBeans.addAll(bindings.registrations("bean"));
            allListeners.addAll(bindings.registrations("listener"));
            final var spiLocation = "META-INF/services/" + FusionModule.class.getName();
            // A processor runs per compilation unit/round: on incremental builds (IDE, Gradle, maven useIncrementalCompilation)
            // only a subset of the sources is ever seen by one invocation, so the current round state is NOT the whole
            // application. To avoid the generated module/SPI entries to be clobbered with the partial subset we compose the
            // module from a durable union persisted in workdir (META-INF-services-kind file) plus the current round, then
            // prune entries whose generated class no longer exists on the classpath (deletions).
            final var beans = generateModule ? loadModuleBeans(moduleName) : new HashSet<String>();
            final var listeners = generateModule ? loadModuleListeners(moduleName) : new HashSet<String>();
            beans.removeIf(it -> bindings.wasBinding(it) && !bindings.contains(it));
            listeners.removeIf(it -> bindings.wasBinding(it) && !bindings.contains(it));
            prune(beans, listeners);
            beans.addAll(allBeans);
            listeners.addAll(allListeners);
            final var sortedBeans = beans.stream()
                    .sorted()
                    .toList();
            final var sortedListeners = listeners.stream()
                    .sorted()
                    .toList();
            // A retained standalone registration can interrupt a compact holder run.
            bindings.emit(generated -> {
                try {
                    doWriteGeneratedClass(generated, processingEnv.getFiler().createSourceFile(generated.name()));
                } catch (final IOException e) {
                    throw new IllegalStateException(e);
                }
            }, moduleName, sortedBeans, sortedListeners);
            if ((allBeans.isEmpty() && allListeners.isEmpty() && !bindings.hadArtifacts() && !bindings.hasModuleConstruction()) ||
                    !generateModule) {
                retireGeneratedModule(null);
                moduleGenerated = true;
                return;
            }
            persistModule(moduleName, beans, listeners);

            writeSpi(spiLocation, moduleName, beans, listeners);

            final var names = ParsedName.of(moduleName);
            final var module = new ModuleGenerator(processingEnv, elements, metadataContributorRegistry, names.packageName(), names.className(),
                    bindings.registrationCalls(sortedBeans), bindings.registrationCalls(sortedListeners), bindings.moduleHelpers())
                    .get();
            doWriteGeneratedClass(module, processingEnv.getFiler().createSourceFile(module.name()));
            retireGeneratedModule(moduleName);

            // clean internal state
            allBeans.clear();
            allListeners.clear();
            moduleGenerated = true;
        } catch (final IOException | RuntimeException e) {
            processingEnv.getMessager().printMessage(ERROR, e.getMessage());
        }
    }

    // the SPI file may also list hand-written custom modules: keep them, replace only the generated module entry
    // (dropping it when the module ends up with no member so the entry does not point to an empty/absent class).
    private void writeSpi(final String spiLocation, final String moduleName,
                          final Collection<String> beans, final Collection<String> listeners) throws IOException {
        final var spiPath = outputRoot == null ? null : outputRoot.resolve(spiLocation);
        final var otherModules = new TreeSet<String>();
        if (spiPath != null && Files.exists(spiPath)) {
            try (final var reader = Files.newBufferedReader(spiPath)) {
                reader.lines().forEach(line -> {
                    final var candidate = line.strip();
                    if (!candidate.isEmpty() && !candidate.startsWith("#") && !candidate.equals(moduleName)) {
                        otherModules.add(candidate);
                    }
                });
            }
        }
        if (!beans.isEmpty() || !listeners.isEmpty()) {
            otherModules.add(moduleName);
        }
        try (final var out = processingEnv.getFiler().createResource(CLASS_OUTPUT, "", spiLocation).openWriter()) {
            out.write(String.join("\n", otherModules));
        }
        if (emitNotes) {
            processingEnv.getMessager().printMessage(NOTE, "Generated '" + spiLocation + "'");
        }
    }

    private void retireGeneratedModule(final String current) throws IOException {
        if (outputRoot == null) {
            if (workdir != null) {
                Files.createDirectories(workdir);
                Files.writeString(workdir.resolve("generated-module"), current == null ? "" : current, UTF_8);
            }
            return;
        }
        final var state = outputRoot.resolveSibling(".fusion-" + outputRoot.getFileName()).resolve("generated-module");
        final var previous = Files.exists(state) ? Files.readString(state, UTF_8).strip() : "";
        if (!previous.isEmpty() && !previous.equals(current)) {
            final var index = outputRoot.resolve("META-INF/services/" + FusionModule.class.getName());
            if (Files.exists(index)) {
                final var retained = Files.readAllLines(index, UTF_8).stream().filter(it -> !it.strip().equals(previous)).toList();
                Files.write(index, retained, UTF_8);
            }
            BindingEmitter.deleteGeneratedClass(processingEnv, outputRoot, previous);
        }
        Files.createDirectories(state.getParent());
        Files.writeString(state, current == null ? "" : current, UTF_8);
    }

    private Path moduleStateFile(final String moduleName) {
        if (workdir == null) {
            return null;
        }
        return workdir.resolve("modules").resolve(moduleName.replace('.', '/') + ".members");
    }

    private Set<String> loadModuleBeans(final String moduleName) {
        return loadModuleLine(moduleName, "bean:");
    }

    private Set<String> loadModuleListeners(final String moduleName) {
        return loadModuleLine(moduleName, "listener:");
    }

    private Set<String> loadModuleLine(final String moduleName, final String prefix) {
        final var file = moduleStateFile(moduleName);
        final var out = new HashSet<String>();
        if (file == null || !Files.exists(file)) {
            return out;
        }
        try {
            for (final var line : Files.readAllLines(file, UTF_8)) {
                if (line.startsWith(prefix)) {
                    final var value = line.substring(prefix.length()).strip();
                    if (!value.isEmpty()) {
                        out.add(value);
                    }
                }
            }
        } catch (final IOException e) {
            processingEnv.getMessager().printMessage(WARNING, "Cannot read " + file + ": " + e.getMessage());
        }
        return out;
    }

    private void persistModule(final String moduleName, final Collection<String> beans, final Collection<String> listeners) {
        final var file = moduleStateFile(moduleName);
        if (file == null) {
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            final var content = Stream.concat(
                            beans.stream().sorted().map(it -> "bean:" + it),
                            listeners.stream().sorted().map(it -> "listener:" + it))
                    .collect(joining("\n", "", "\n"));
            Files.writeString(file, content, UTF_8);
        } catch (final IOException e) {
            processingEnv.getMessager().printMessage(WARNING, "Cannot persist module state in " + file + ": " + e.getMessage());
        }
    }

    // a bean/listener whose generated class is not on the output is gone (removed source, or the compiler dropped it):
    // drop it so the module never references a class that does not exist.
    private void prune(final Collection<String> beans, final Collection<String> listeners) {
        final var toRemove = Stream.concat(beans.stream(), listeners.stream())
                .filter(this::isGeneratedClassGone)
                .collect(toSet());
        beans.removeAll(toRemove);
        listeners.removeAll(toRemove);
    }

    private boolean isGeneratedClassGone(final String name) {
        if (bindings.contains(name)) {
            return false;
        }
        // a FusionBean/FusionListener generated class lives next to the owner type in the classes dir;
        // if it is gone the source was deleted (or never generated) so we must not reference it anymore.
        // we can only state that reliably when the class output is reachable: otherwise (embedded javac, forked
        // tooling, unknown build) we conservatively keep the member - the previous implementation never pruned.
        if (outputRoot == null || !Files.exists(outputRoot)) {
            return false;
        }
        final var relative = name.replace('.', '/') + ".class";
        return !Files.exists(outputRoot.resolve(relative));
    }

    private boolean containsInnerClass(final Predicate<Object> test, final Object key) {
        return test.test(key) ||
                ((key instanceof String s) && s.contains("$") && test.test(s.replace('$', '.')));
    }

    private Map<String, JsonSchema> customJsonTypes() {
        if (customJsonTypes == null) {
            customJsonTypes = processingEnv.getElementUtils().getTypeElement("io.yupiik.fusion.json.JsonMapper") == null ?
                    Map.of() : CustomJsonTypes.load(processingEnv.getOptions().get("fusion.json.customTypes"));
        }
        return customJsonTypes;
    }

    private boolean isJsonModelKnown(final String name) { // works thanks containsInnerClass() wiring
        // Optional schema caches may outlive a model's annotation; they are not discovery metadata.
        return knownJsonModels.contains(name) || jsonModels.containsKey(name) || customJsonTypes().containsKey(name);
    }

    private String findOrCreateModuleName() {
        if (module == null) {
            module = processingEnv.getOptions().get("fusion.moduleFqn");
            if (module == null && outputRoot != null) {
                final var spi = outputRoot.resolve("META-INF/services/" + FusionModule.class.getName());
                if (Files.exists(spi)) {
                    try (final var lines = Files.lines(spi)) {
                        module = lines.filter(it -> it.endsWith("FusionGeneratedModule")).findFirst().orElse(null);
                    } catch (final IOException e) {
                        throw new IllegalStateException(e);
                    }
                }
            }
            if (module == null) {
                module = findModuleName();
            }
        }
        return module;
    }

    private void generateProducerBean(final ExecutableElement method) {
        final var enclosingElement = (TypeElement) method.getEnclosingElement();
        final var names = ParsedName.of(enclosingElement);
        final var suffix = "$" + FusionBean.class.getSimpleName() + "$" + method.getSimpleName().toString();

        try {
            final var bean = new MethodBeanGenerator(processingEnv, elements, metadataContributorRegistry, names.packageName(), names.className() + suffix, method).get();
            writeGeneratedClass(method, bean);
            allBeans.add(bean.name());
        } catch (final IOException | RuntimeException e) {
            processingEnv.getMessager().printMessage(ERROR, e.getMessage());
        }
    }

    private void generateBean(final Bean src, final List<FieldInjection> injections) {
        final var names = ParsedName.of(src.enclosing());
        try {
            final Map<String, String> data;
            if (isLazy(src.enclosing()) && src.enclosing() instanceof TypeElement te && src.enclosing().getKind() != RECORD) {
                final var subclass = new SubclassGenerator(processingEnv, elements, metadataContributorRegistry, names.packageName(), names.className(), te).get();
                writeGeneratedClass(src.enclosing(), subclass);
                data = Map.of("fusion.framework.subclasses.delegate",
                        "(java.util.function.Function<io.yupiik.fusion.framework.api.container.context.subclass.DelegatingContext" +
                                (te.getTypeParameters().isEmpty() ? "<" + te.getQualifiedName() + ">" : "") +
                                ", " + te.getQualifiedName() + ">) " +
                                (names.packageName().isBlank() ? "" : names.packageName() + '.') +
                                names.className() + "$FusionSubclass::new");
            } else {
                data = Map.of();
            }

            final var bean = new BeanGenerator(processingEnv, elements, metadataContributorRegistry, injections, names.packageName(), names.className(), src.enclosing(), data, init, destroy).get();
            writeGeneratedClass(src.enclosing(), bean);
            allBeans.add(bean.name());
        } catch (final IOException | RuntimeException e) {
            processingEnv.getMessager().printMessage(ERROR, e.getMessage());
        }
    }

    private void generateCrdDescriptor(final AnnotationMirror src) {
        final var indexed = processingEnv.getElementUtils().getElementValuesWithDefaults(src).entrySet().stream()
                .collect(toMap(
                        it -> it.getKey().getSimpleName().toString(),
                        it -> it.getValue().getValue()));
        final var output = crdLocation +
                indexed.get("group") + '/' +
                indexed.get("version") + '/' +
                indexed.get("name") + ".json";
        try {
            final var json = new CrdDescriptorGenerator(
                    processingEnv.getElementUtils(),
                    processingEnv.getTypeUtils(),
                    indexed, allJsonSchemas, objectType).get();
            final var filer = processingEnv.getFiler();
            try (final var out = filer.createResource(CLASS_OUTPUT, "", output).openWriter()) {
                out.write(json);
            }

            if (emitNotes) {
                processingEnv.getMessager().printMessage(NOTE, "Generated '" + output + "'.");
            }
        } catch (final IOException | RuntimeException e) {
            processingEnv.getMessager().printMessage(ERROR, e.getMessage());
        }
    }

    private boolean isLazy(final Element element) {
        return elements.findScopeAnnotation(element)
                .map(ann -> ann.getAnnotationType().asElement().getAnnotation(LazyContext.class) != null)
                .orElse(false);
    }

    private TypeElement asTypeElement(final Class<?> type) {
        return processingEnv.getElementUtils().getTypeElement(type.getName());
    }

    private TypeMirror safeType(final Class<?> type) {
        final var element = asTypeElement(type);
        return element == null ? null : element.asType();
    }

    private void writeGeneratedClass(final Element relatedTo, final BaseGenerator.GeneratedClass generated) throws IOException {
        if (!generated.artifacts().isEmpty()) {
            bindings.add(relatedTo, generated);
            if (generated.content() == null) {
                return;
            }
        }
        doWriteGeneratedClass(generated, processingEnv.getFiler().createSourceFile(generated.name(), relatedTo));
    }

    private void doWriteGeneratedClass(final BaseGenerator.GeneratedClass generated, final JavaFileObject out) throws IOException {
        try (final var writer = out.openWriter()) {
            writer.write(generated.content());
        }

        if (emitNotes) {
            processingEnv.getMessager().printMessage(NOTE, "Generated '" + generated.name() + "'");
        }
    }

    private String findModuleName() {
        String current = null;
        // use the shorter package name from all the beans
        for (final var bean : allBeans) {
            var beanPackage = bean;
            // generated bean names always contain a '$' in their class part (X$FusionBean, X$FusionJsonCodec.FusionBean, ...)
            // so cut the package before it, it also protects nested bean class references using a '.' separator
            final int generatedMarker = beanPackage.indexOf('$');
            final int sep = generatedMarker > 0 ? beanPackage.lastIndexOf('.', generatedMarker) : beanPackage.lastIndexOf('.');
            beanPackage = sep > 0 ? beanPackage.substring(0, sep) : "";
            if (current == null) {
                current = beanPackage;
            }
            if (beanPackage.isBlank()) {
                return "FusionGeneratedModule";
            } else if (current.startsWith(beanPackage + '.')) {
                current = beanPackage;
            } else if (beanPackage.startsWith(current + '.') || beanPackage.equals(current)) {
                continue;
            }

            final var segments1 = current.split("\\.");
            final var segments2 = beanPackage.split("\\.");
            final var newCurrent = new StringBuilder();
            for (int i = 0; i < segments1.length; i++) {
                if (segments2.length <= i) {
                    break;
                }
                if (!Objects.equals(segments2[i], segments1[i])) {
                    break;
                }
                newCurrent.append(segments1[i]).append('.');
            }
            if (newCurrent.length() > 0) {
                newCurrent.setLength(newCurrent.length() - 1);
            }
            current = newCurrent.toString();
        }
        return (current != null && !current.isBlank() ? current : "fusion") + '.' + "FusionGeneratedModule";
    }

    private Optional<Path> findOutput() {
        try {
            URI uri;
            try {
                uri = processingEnv.getFiler().getResource(CLASS_OUTPUT, "", "fusion_marker_not_used_anywhere").toUri();
            } catch (final IOException missingResource) {
                // ECJ requires getResource's target to exist. Reserve an unopened probe instead;
                // no content is written and no build-only resource is retained in class output.
                uri = processingEnv.getFiler().createResource(CLASS_OUTPUT, "", "fusion_marker_not_used_anywhere").toUri();
                if ("file".equals(uri.getScheme())) {
                    Files.deleteIfExists(Path.of(uri));
                }
            }
            if (!"file".equals(uri.getScheme())) {
                return Optional.empty();
            }
            final var outputRoot = Path.of(uri).getParent();
            return of(outputRoot);
        } catch (final RuntimeException | IOException re) {
            return Optional.empty();
        }
    }

    private Instant debugStart() {
        return debugTime ? clock.instant() : null;
    }

    private void debugEnd(final String type, final ProcessingEnvironment processingEnv, final Instant start) {
        if (debugTime) {
            final var end = clock.instant();
            processingEnv.getMessager().printMessage(NOTE, type + ": " + Duration.between(start, end).toMillis() + "ms");
        }
    }

    private record ParsedName(String packageName, String className) {
        public static ParsedName of(final Element element) {
            if (!(element instanceof TypeElement)) {
                throw new IllegalStateException("Only type elements can be parsed: " + element);
            }

            final var nameList = new ArrayList<Element>();
            var packageElement = element;
            while (packageElement != null && packageElement.getKind() != PACKAGE) {
                nameList.add(packageElement);
                packageElement = packageElement.getEnclosingElement();
            }
            Collections.reverse(nameList);
            if (packageElement != null && packageElement.getKind() == PACKAGE) {
                return new ParsedName(
                        (packageElement instanceof PackageElement pe ? pe.getQualifiedName() : packageElement).toString(),
                        nameList.stream().map(Element::getSimpleName).map(Object::toString).collect(joining("$")));
            }
            return of(element.toString());
        }

        public static ParsedName of(final String fqn) {
            final var lastDot = fqn.lastIndexOf('.');
            final var packageName = lastDot > 0 ? fqn.substring(0, lastDot) : "";
            final var className = packageName.isBlank() ? fqn : fqn.substring(lastDot + 1);
            return new ParsedName(packageName, className);
        }
    }
}
