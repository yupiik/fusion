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
package io.yupiik.fusion.kubernetes.client;

import io.yupiik.fusion.json.JsonMapper;
import io.yupiik.fusion.json.internal.JsonMapperImpl;
import io.yupiik.fusion.kubernetes.client.internal.LightYamlParser;
import io.yupiik.fusion.kubernetes.client.internal.PrivateKeyReader;
import io.yupiik.fusion.socks5.bridge.api.Socks5Bridge;

import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyManagementException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.UnrecoverableKeyException;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Logger;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Optional.empty;
import static java.util.Optional.of;
import static java.util.Optional.ofNullable;
import static java.util.stream.Collectors.toMap;

public class KubernetesClient extends HttpClient implements AutoCloseable {
    private final HttpClient delegate;
    private final Path token;
    private final Supplier<String> tokenEvaluator;
    private final URI base;
    private final Clock clock = Clock.systemUTC(); // todo: enable to replace it through the config?
    private final Optional<String> namespace;
    private final Lock lock = new ReentrantLock();
    private volatile Instant lastRefresh;
    private volatile String authorization;
    private JsonMapper jsonMapper;
    private AutoCloseable socks5Bridge;

    public KubernetesClient(final KubernetesClientConfiguration originalConfiguration) {
        final var configuration = new KubernetesClientConfiguration()
                .setClient(originalConfiguration.getClient())
                .setClientWrapper(originalConfiguration.getClientWrapper())
                .setClientCustomizer(originalConfiguration.getClientCustomizer())
                .setMaster(originalConfiguration.getMaster())
                .setToken(originalConfiguration.getToken())
                .setTokenEvaluator(originalConfiguration.getTokenEvaluator())
                .setCertificates(originalConfiguration.getCertificates())
                .setPrivateKey(originalConfiguration.getPrivateKey())
                .setPrivateKeyCertificate(originalConfiguration.getPrivateKeyCertificate())
                .setSkipTls(originalConfiguration.isSkipTls())
                .setKubeconfig(originalConfiguration.getKubeconfig());
        try {
            final var ns = fillFromKubeConfig(configuration);
            this.base = normalizeEndpoint(configuration.getMaster());
            this.delegate = ofNullable(configuration.getClient())
                    .orElseGet(() -> ofNullable(configuration.getClientWrapper()).orElseGet(Function::identity).apply(createClient(configuration)));

            this.tokenEvaluator = configuration.getTokenEvaluator();
            this.token = this.tokenEvaluator != null || configuration.getToken() == null || "none".equals(configuration.getToken()) ? null : Paths.get(configuration.getToken());

            if (ns != null) {
                this.namespace = of(ns);
            } else {
                final var namespaceFile = Paths.get("/var/run/secrets/kubernetes.io/serviceaccount/namespace");
                if (Files.exists(namespaceFile)) {
                    try {
                        this.namespace = of(Files.readString(namespaceFile, StandardCharsets.UTF_8).strip());
                    } catch (final IOException e) {
                        throw new IllegalStateException(e);
                    }
                } else {
                    this.namespace = empty();
                }
            }
        } catch (final RuntimeException | Error failure) {
            // A customizer can use the lazy selector before failing, so construction must release it too.
            try {
                closeResources();
            } catch (final RuntimeException | Error cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    /**
     * @return the namespace configured in this POD - if {@code /var/run/secrets/kubernetes.io/serviceaccount/namespace exists}, empty otherwise.
     */
    public Optional<String> namespace() {
        return namespace;
    }


    /**
     * @return the base API url (https in general).
     */
    public URI base() {
        return base;
    }

    protected HttpClient createClient(final KubernetesClientConfiguration configuration) {
        final var builder = HttpClient.newBuilder();
        if (!"http".equals(base.getScheme())) {
            builder.sslContext(createSSLContext(
                    configuration.isSkipTls(), configuration.getCertificates(),
                    configuration.getPrivateKey(), configuration.getPrivateKeyCertificate()));
        }
        if (configuration.getClientCustomizer() != null) {
            configuration.getClientCustomizer().accept(builder);
        }
        return builder.build();
    }

    protected void configureKubeconfigProxy(final String kubeconfigProxy, final HttpClient.Builder builder) {
        final URI proxy;
        try {
            proxy = URI.create(kubeconfigProxy);
        } catch (final IllegalArgumentException e) {
            // Do not include the URL, which can contain credentials, in the exception.
            throw new IllegalArgumentException("Invalid kubeconfig proxy-url");
        }
        if ("socks5".equalsIgnoreCase(proxy.getScheme())) {
            try {
                final var bridge = new Socks5Bridge(proxy);
                socks5Bridge = bridge;
                builder.proxy(bridge.proxySelector());
            } catch (final IllegalArgumentException e) {
                throw new IllegalArgumentException("Invalid kubeconfig proxy-url: expected a valid SOCKS5 proxy URL");
            }
            return;
        }
        if (!"http".equalsIgnoreCase(proxy.getScheme()) || proxy.getHost() == null ||
                proxy.getPort() == 0 || proxy.getPort() > 65535 ||
                proxy.getRawQuery() != null || proxy.getRawFragment() != null ||
                !(proxy.getRawPath().isEmpty() || "/".equals(proxy.getRawPath()))) {
            throw new IllegalArgumentException("Invalid kubeconfig proxy-url: expected an HTTP or SOCKS5 proxy URL without query, fragment or path");
        }
        final var host = proxy.getHost().startsWith("[") ? proxy.getHost().substring(1, proxy.getHost().length() - 1) : proxy.getHost();
        final var port = proxy.getPort() < 0 ? 80 : proxy.getPort();
        final var selector = ProxySelector.of(InetSocketAddress.createUnresolved(host, port));
        final var userInfo = proxy.getRawUserInfo();
        if (userInfo != null) {
            final var separator = userInfo.indexOf(':');
            // User info is URI encoded, not form encoded: a literal '+' must remain a plus.
            final var username = URLDecoder.decode((separator < 0 ? userInfo : userInfo.substring(0, separator)).replace("+", "%2B"), UTF_8);
            final var password = separator < 0 ? "" : URLDecoder.decode(userInfo.substring(separator + 1).replace("+", "%2B"), UTF_8);
            final var authorization = "Basic " + Base64.getEncoder()
                    .encodeToString((username + ':' + password).getBytes(ISO_8859_1));
            builder.proxy(new KubeconfigProxySelector(selector, authorization));
        } else {
            builder.proxy(selector);
        }
    }

    protected SSLContext createSSLContext(final boolean skipTls, final String certificates, final String key, final String keyCertificate) {
        byte[] data = null;
        if (certificates != null && certificates.contains("-BEGIN CERT")) {
            data = certificates.getBytes(StandardCharsets.UTF_8);
        } else {
            final var file = certificates == null ? null : Paths.get(certificates);
            if (file != null && Files.exists(file)) {
                try {
                    data = Files.readAllBytes(file);
                } catch (final IOException e) {
                    throw new IllegalArgumentException("Invalid certificate", e);
                }
            } else if (!skipTls) {
                try {
                    return SSLContext.getDefault();
                } catch (final NoSuchAlgorithmException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
        try {
            final var ks = KeyStore.getInstance(KeyStore.getDefaultType());
            ks.load(null, null);

            final TrustManager[] trustManagers;
            if (skipTls) {
                trustManagers = newNoopTrustManager();
            } else {
                final var certificateFactory = CertificateFactory.getInstance("X.509");
                try (final var caInput = new ByteArrayInputStream(data)) {
                    final var counter = new AtomicInteger();
                    final var certs = certificateFactory.generateCertificates(caInput);
                    certs.forEach(c -> {
                        try {
                            ks.setCertificateEntry("ca-" + counter.incrementAndGet(), c);
                        } catch (final KeyStoreException e) {
                            throw new IllegalArgumentException(e);
                        }
                    });
                } catch (final CertificateException | IOException e) {
                    throw new IllegalArgumentException(e);
                }
                final var tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                tmf.init(ks);
                trustManagers = tmf.getTrustManagers();
            }

            final KeyManager[] keyManagers;
            if (key != null && !key.isBlank() && !"-".equals(key)) {
                final var privateKey = PrivateKeyReader.readPrivateKey(key.strip());
                try (final var certStream = new ByteArrayInputStream(keyCertificate.getBytes(StandardCharsets.UTF_8))) {
                    final var chain = toCertificateChain(CertificateFactory.getInstance("X509").generateCertificates(certStream));
                    ks.setKeyEntry(
                            chain[0].getSubjectX500Principal().getName(),
                            privateKey, new char[0], chain);
                    final var keyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                    keyManagerFactory.init(ks, new char[0]);
                    keyManagers = keyManagerFactory.getKeyManagers();
                }
            } else {
                keyManagers = null;
            }

            final var context = SSLContext.getInstance("TLSv1.2");
            context.init(keyManagers, trustManagers, null);
            return context;
        } catch (final IOException e) {
            throw new IllegalArgumentException("Invalid certificate/key: " + e.getMessage(), e);
        } catch (final KeyStoreException | CertificateException | NoSuchAlgorithmException | KeyManagementException |
                       UnrecoverableKeyException e) {
            throw new IllegalArgumentException("Can't create SSLContext: " + e.getMessage(), e);
        }
    }

    // the client certificate is the first one, then only keep its issuers since the keystore rejects unordered or unrelated certificates
    private X509Certificate[] toCertificateChain(final Collection<? extends Certificate> certificates) {
        final var remaining = new ArrayList<X509Certificate>();
        certificates.forEach(it -> remaining.add((X509Certificate) it));
        if (remaining.isEmpty()) {
            throw new IllegalArgumentException("No client certificate found");
        }

        final var chain = new ArrayList<X509Certificate>();
        var current = remaining.remove(0);
        while (current != null) {
            chain.add(current);
            final var issuer = current.getIssuerX500Principal();
            current = issuer.equals(current.getSubjectX500Principal()) ? null : remaining.stream()
                    .filter(it -> issuer.equals(it.getSubjectX500Principal()))
                    .findFirst()
                    .orElse(null);
            remaining.remove(current);
        }
        return chain.toArray(X509Certificate[]::new);
    }

    public HttpRequest prepare(final HttpRequest request) {
        final var uri = request.uri();
        final var actualUri = fixUri(uri, () -> base);
        final var builder = HttpRequest.newBuilder();
        builder.expectContinue(request.expectContinue());
        request.version().ifPresent(builder::version);
        builder.method(request.method(), request.bodyPublisher().orElseGet(HttpRequest.BodyPublishers::noBody));
        builder.uri(actualUri);
        request.timeout().ifPresent(builder::timeout);
        request.headers().map().forEach((k, v) -> v.forEach(it -> builder.header(k, it)));
        if (request.headers().firstValue("Authorization").isEmpty()) {
            final var auth = authorization();
            if (auth != null) {
                builder.header("Authorization", auth);
            }
        }
        if (request.headers().firstValue("Proxy-Authorization").isEmpty()) {
            kubeconfigProxyAuthorization().ifPresent(auth -> builder.header("Proxy-Authorization", auth));
        }
        return builder.build();
    }

    private Optional<String> kubeconfigProxyAuthorization() {
        // On JDK 21, installing an Authenticator strips the origin's bearer header.
        // Only use the credentials while the original kubeconfig proxy selector is active.
        return delegate.authenticator().isEmpty() && delegate.proxy().orElse(null) instanceof KubeconfigProxySelector proxy ?
                of(proxy.authorization) : empty();
    }

    protected String authorization() {
        final var now = clock.instant();
        if (isExpired(now)) {
            lock.lock();
            try {
                if (isExpired(now)) {
                    init();
                    this.lastRefresh = now;
                }
            } finally {
                lock.unlock();
            }
        }
        return authorization;
    }

    private boolean isExpired(final Instant instant) {
        if (lastRefresh == null) {
            return true;
        }
        // todo: make it configurable
        return lastRefresh.isBefore(instant.minusSeconds(60));
    }

    private void init() {
        if (token != null && Files.exists(token)) {
            try {
                authorization = "Bearer " + Files.readString(token, StandardCharsets.UTF_8).strip();
            } catch (final IOException e) {
                throw new IllegalStateException(e);
            }
        } else if (token != null) {
            authorization = "Bearer " + token;
        } else if (tokenEvaluator != null) {
            authorization = "Bearer " + tokenEvaluator.get();
        }
    }

    @Override
    public void close() {
        closeResources();
    }

    private void closeResources() {
        try {
            if (jsonMapper != null) {
                jsonMapper.close();
            }
        } finally {
            if (socks5Bridge != null) {
                try {
                    socks5Bridge.close();
                } catch (final RuntimeException e) {
                    throw e;
                } catch (final Exception e) {
                    throw new IllegalStateException("Unable to close kubeconfig proxy", e);
                }
            }
        }
    }

    // enables to not handle exceptions in caller code
    public HttpResponse<String> send(final HttpRequest request) {
        try {
            return send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (final RuntimeException e) {
            throw e;
        } catch (final Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public <T> HttpResponse<T> send(final HttpRequest request, final HttpResponse.BodyHandler<T> responseBodyHandler) throws IOException, InterruptedException {
        return delegate.send(prepare(request), responseBodyHandler);
    }

    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(final HttpRequest request, final HttpResponse.BodyHandler<T> responseBodyHandler) {
        return delegate.sendAsync(prepare(request), responseBodyHandler);
    }

    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(final HttpRequest request, final HttpResponse.BodyHandler<T> responseBodyHandler,
                                                            final HttpResponse.PushPromiseHandler<T> pushPromiseHandler) {
        return delegate.sendAsync(prepare(request), responseBodyHandler, pushPromiseHandler);
    }

    @Override
    public Optional<CookieHandler> cookieHandler() {
        return delegate.cookieHandler();
    }

    @Override
    public Optional<Duration> connectTimeout() {
        return delegate.connectTimeout();
    }

    @Override
    public Redirect followRedirects() {
        return delegate.followRedirects();
    }

    @Override
    public Optional<ProxySelector> proxy() {
        return delegate.proxy();
    }

    @Override
    public SSLContext sslContext() {
        return delegate.sslContext();
    }

    @Override
    public SSLParameters sslParameters() {
        return delegate.sslParameters();
    }

    @Override
    public Optional<Authenticator> authenticator() {
        return delegate.authenticator();
    }

    @Override
    public Version version() {
        return delegate.version();
    }

    @Override
    public Optional<Executor> executor() {
        return delegate.executor();
    }

    @Override
    public WebSocket.Builder newWebSocketBuilder() {
        return new WebSocketBuilderDelegate(delegate.newWebSocketBuilder()) {
            private boolean authorization;
            private boolean proxyAuthorization;

            @Override
            public WebSocket.Builder header(final String name, final String value) {
                if (!authorization) {
                    authorization = "authorization".equalsIgnoreCase(name);
                }
                if (!proxyAuthorization) {
                    proxyAuthorization = "proxy-authorization".equalsIgnoreCase(name);
                }
                return super.header(name, value);
            }

            @Override
            public CompletableFuture<WebSocket> buildAsync(final URI uri, final WebSocket.Listener listener) {
                final var actualUri = fixUri(uri, () -> {
                    try {
                        return new URI("https".equals(base.getScheme()) ? "wss" : "ws", base.getUserInfo(), base.getHost(), base.getPort(), base.getPath(), base.getQuery(), base.getFragment());
                    } catch (final URISyntaxException e) {
                        throw new IllegalArgumentException(e);
                    }
                });
                if (!authorization) {
                    final var auth = authorization();
                    if (auth != null) {
                        header("Authorization", auth);
                    }
                }
                if (!proxyAuthorization) {
                    kubeconfigProxyAuthorization().ifPresent(auth -> header("Proxy-Authorization", auth));
                }
                return super.buildAsync(actualUri, listener);
            }
        };
    }

    private static final class KubeconfigProxySelector extends ProxySelector {
        private final ProxySelector delegate;
        private final String authorization;

        private KubeconfigProxySelector(final ProxySelector delegate, final String authorization) {
            this.delegate = delegate;
            this.authorization = authorization;
        }

        @Override
        public List<Proxy> select(final URI uri) {
            return delegate.select(uri);
        }

        @Override
        public void connectFailed(final URI uri, final SocketAddress address, final IOException failure) {
            delegate.connectFailed(uri, address, failure);
        }
    }

    private TrustManager[] newNoopTrustManager() {
        return new TrustManager[]{
                new X509TrustManager() {
                    @Override
                    public void checkClientTrusted(final X509Certificate[] chain, final String authType) {
                        // no-op
                    }

                    @Override
                    public void checkServerTrusted(final X509Certificate[] chain, final String authType) {
                        // no-op
                    }

                    @Override
                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }
                }
        };
    }

    private URI fixUri(final URI uri, final Supplier<URI> base) {
        return "kubernetes.api".equals(uri.getHost()) ?
                base.get().resolve(uri.getPath() + (uri.getRawQuery() == null || uri.getRawQuery().isBlank() ? "" : ("?" + uri.getRawQuery()))) :
                uri;
    }

    private URI normalizeEndpoint(final String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            throw new IllegalArgumentException("No Kubernetes API endpoint configured");
        }
        final var parsed = URI.create(endpoint.contains("://") ? endpoint : "http://" + endpoint);
        final var scheme = !endpoint.contains("://") && parsed.getPort() == 443 ? "https" : parsed.getScheme().toLowerCase(Locale.ROOT);
        if (!("http".equals(scheme) || "https".equals(scheme)) || parsed.getHost() == null) {
            throw new IllegalArgumentException("Invalid Kubernetes API endpoint: '" + endpoint + "'");
        }
        var path = parsed.getRawPath();
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return URI.create(scheme + "://" + parsed.getRawAuthority() + path +
                (parsed.getRawQuery() == null ? "" : "?" + parsed.getRawQuery()) +
                (parsed.getRawFragment() == null ? "" : "#" + parsed.getRawFragment()));
    }

    private Path resolveKubeconfigFile(final Path kubeconfig, final String file) {
        final var path = Path.of(file);
        return path.isAbsolute() ? path : kubeconfig.toAbsolutePath().getParent().resolve(path).normalize();
    }

    @SuppressWarnings("unchecked")
    private String fillFromKubeConfig(final KubernetesClientConfiguration configuration) {
        final var kubeconfig = configuration.getKubeconfig();
        final var conf = loadKubeConfig(kubeconfig);
        if (conf == null) {
            return null;
        }

        final var contexts = conf.get("contexts");
        if (!(contexts instanceof List<?> ctxs) || ctxs.isEmpty()) {
            Logger.getLogger(getClass().getName()).warning(() -> "No contexts in '" + kubeconfig + "' skipping autoconfiguration of k8s connection.");
            return null;
        }
        final var currentContext = conf.get("current-context");
        final var selectedContext = currentContext == null || "".equals(currentContext) ?
                (ctxs.get(0) instanceof Map<?, ?> first ? first.get("name") : null) : currentContext;
        if (!(selectedContext instanceof String currentCtx) || currentCtx.isBlank()) {
            Logger.getLogger(getClass().getName()).warning(() -> "No current-context in '" + kubeconfig + "' skipping autoconfiguration of k8s connection.");
            return null;
        }

        final var ctx = ctxs.stream()
                .map(it -> (Map<String, Object>) it)
                .filter(it -> it.getOrDefault("name", "").equals(currentCtx))
                .findFirst()
                .map(it -> (Map<String, Object>) it.get("context"))
                .orElse(null);
        if (ctx == null) {
            Logger.getLogger(getClass().getName()).warning(() -> "No context '" + currentCtx + "' in '" + kubeconfig + "' skipping autoconfiguration of k8s connection.");
            return null;
        }

        final var namespace = ofNullable(ctx.get("namespace")).map(Object::toString).orElse(null);
        final var selectedCluster = findIn(ctx, "cluster", conf, "clusters");
        final var selectedUser = findIn(ctx, "user", conf, "users");
        selectedCluster.map(it -> it.get("proxy-url"))
                .map(Object::toString)
                .filter(proxy -> !proxy.isBlank())
                .ifPresent(proxy -> {
                    final var customizer = configuration.getClientCustomizer();
                    final Consumer<HttpClient.Builder> proxyCustomizer = builder -> configureKubeconfigProxy(proxy, builder);
                    configuration.setClientCustomizer(customizer == null ? proxyCustomizer : proxyCustomizer.andThen(customizer));
                });

        selectedCluster
                .map(it -> it.get("server"))
                .map(Object::toString)
                .ifPresent(endpoint -> configuration.setMaster(normalizeEndpoint(endpoint).toString()));
        selectedCluster
                .map(it -> {
                    try {
                        if (it.get("certificate-authority") instanceof String filePath) {
                            return Files.readString(resolveKubeconfigFile(kubeconfig, filePath));
                        }
                        if (it.get("certificate-authority-data") instanceof String data) {
                            return new String(Base64.getDecoder().decode(data), UTF_8);
                        }
                    } catch (final IOException ioe) {
                        throw new IllegalStateException(ioe);
                    }
                    return null;
                })
                .ifPresent(configuration::setCertificates);
        selectedCluster
                .map(it -> it.get("insecure-skip-tls-verify"))
                .map(it -> Boolean.TRUE.equals(it) || it instanceof String skip && Boolean.parseBoolean(skip))
                .ifPresent(skip -> configuration.setSkipTls(configuration.isSkipTls() || skip));
        selectedUser
                .map(it -> {
                    if (it.get("token") instanceof String data) {
                        return data;
                    }
                    if (it.get("tokenFile") instanceof String path) {
                        return resolveKubeconfigFile(kubeconfig, path).toString(); // preserve file refresh
                    }
                    return null;
                })
                .ifPresent(configuration::setToken);
        if (configuration.getToken() == null ||
                "/var/run/secrets/kubernetes.io/serviceaccount/token"/*default*/.equals(configuration.getToken())) {  // aws cli for example
            selectedUser
                    .map(it -> {
                        if (!(it.get("exec") instanceof Map<?, ?> exec)) {
                            return null;
                        }
                        final var version = exec.get("apiVersion");
                        if (version != null && !(version instanceof String apiVersion &&
                                apiVersion.startsWith("client.authentication.k8s.io/v"))) {
                            return null;
                        }

                        final var command = exec.get("command");
                        if (!(command instanceof String cmd)) {
                            return null;
                        }

                        final var env = exec.get("env");
                        final var configuredEnv = env instanceof List<?> e ?
                                e.stream()
                                        .map(eit -> (Map<String, Object>) eit)
                                        .collect(toMap(m -> m.get("name").toString(), m -> m.get("value").toString())):
                                Map.<String, String>of();

                        final var prepareEnv = new HashMap<String, String>(configuredEnv.size() + 1);
                        prepareEnv.putAll(configuredEnv);

                        final var spec = new HashMap<String, Object>(2);
                        spec.put("interactive", !"Never".equals(exec.get("interactiveMode")));
                        if (Boolean.TRUE.equals(exec.get("provideClusterInfo"))) {
                            final var server = new HashMap<>(2);
                            server.put("server", configuration.getMaster());
                            if (configuration.getCertificates() != null) {
                                server.put("certificate-authority-data", Base64.getMimeEncoder().encode(configuration.getCertificates().getBytes(UTF_8)));
                            }
                            spec.put("cluster", server);
                        }
                        ensureJsonMapper();
                        prepareEnv.put("KUBERNETES_EXEC_INFO", jsonMapper.toString(Map.<String, Object>of(
                                "apiVersion", "client.authentication.k8s.io/v1",
                                "kind", "ExecCredential",
                                "spec", spec)));

                        final var args = exec.get("args");
                        final var fullCommand = Stream.concat(
                                Stream.of(cmd),
                                !(args instanceof List<?> al) ? Stream.empty() : al.stream().map(String.class::cast))
                                .toList();

                        return new Supplier<String>() {
                            private volatile LastToken last;
                            private final Lock lock = new ReentrantLock();

                            @Override
                            public String get() {
                                final var now = clock.instant();
                                final var previous = last;
                                if (previous != null && previous.expiry().isAfter(now)) {
                                    return previous.value();
                                }

                                // todo: do not make it synchronous?
                                lock.lock();
                                try {
                                    if (last != previous) { // it was updated
                                        return last.value();
                                    }

                                    final var builder = new ProcessBuilder();
                                    builder.command(fullCommand);
                                    if (!prepareEnv.isEmpty()){
                                        builder.environment().putAll(prepareEnv);
                                    }

                                    final var process = builder.start();
                                    final int exitCode = process.waitFor();
                                    if (exitCode != 0) {
                                        try (final var s = process.getErrorStream()) {
                                            throw new IllegalStateException("Can't obtain a token with '" + cmd + "': exitCode=" + exitCode + "\n" + new String(s.readAllBytes(), UTF_8));
                                        }
                                    }
                                /* output looks like:
                                {
                                    "kind": "ExecCredential",
                                    "apiVersion": "client.authentication.k8s.io/v1beta1",
                                    "spec": {},
                                    "status": {
                                        "expirationTimestamp": "2025-01-29T17:58:22Z",
                                        "token": "xxx"
                                    }
                                }
                                 */
                                    Object output;
                                    try (final var response = new InputStreamReader(process.getInputStream(), UTF_8)) {
                                        output = jsonMapper.read(Object.class, response);
                                    }
                                    if (!(output instanceof Map<?,?> map) ||
                                            !"ExecCredential".equals(map.get("kind")) ||
                                            !(map.get("status") instanceof Map<?, ?> status) ||
                                            !(status.get("token") instanceof String tkn)) {
                                        throw new IllegalStateException("Invalid response: " + output);
                                    }

                                    final var expiry = status.get("expirationTimestamp");
                                    last = new LastToken(tkn, expiry == null ? now : OffsetDateTime.parse(expiry.toString()).minusSeconds(30).toInstant());

                                    return tkn;
                                } catch (final IOException e) {
                                    throw new IllegalStateException("Can't obtain a token with '" + cmd + "'" +
                                            ofNullable((Object) exec.get("installHint")).map(v -> "\n" + v).orElse(""), e);
                                } catch (final InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                    throw new IllegalStateException(e);
                                } finally {
                                    lock.unlock();
                                }
                            }
                        };
                    })
                    .ifPresent(configuration::setTokenEvaluator);
        }
        if (configuration.getTokenEvaluator() == null &&
                (configuration.getToken() == null || "none".equals(configuration.getToken()) ||
                        "/var/run/secrets/kubernetes.io/serviceaccount/token".equals(configuration.getToken()))) {
            selectedUser.ifPresent(user -> {
                if (user.get("username") instanceof String username && user.get("password") instanceof String password) {
                    authorization = "Basic " + Base64.getEncoder().encodeToString((username + ':' + password).getBytes(UTF_8));
                    configuration.setToken(null); // do not replace kubeconfig credentials with the default service account token
                }
            });
        }
        selectedUser
                .map(it -> {
                    try {
                        if (it.get("client-key") instanceof String filePath) {
                            return Files.readString(resolveKubeconfigFile(kubeconfig, filePath));
                        }
                        if (it.get("client-key-data") instanceof String data) {
                            return new String(Base64.getDecoder().decode(data), UTF_8);
                        }
                    } catch (final IOException ioe) {
                        throw new IllegalStateException(ioe);
                    }
                    return null;
                })
                .map(Object::toString)
                .ifPresent(configuration::setPrivateKey);
        selectedUser
                .map(it -> {
                    try {
                        if (it.get("client-certificate") instanceof String filePath) {
                            return Files.readString(resolveKubeconfigFile(kubeconfig, filePath));
                        }
                        if (it.get("client-certificate-data") instanceof String data) {
                            return new String(Base64.getDecoder().decode(data), UTF_8);
                        }
                    } catch (final IOException ioe) {
                        throw new IllegalStateException(ioe);
                    }
                    return null;
                })
                .map(Object::toString)
                .ifPresent(configuration::setPrivateKeyCertificate);

        return namespace;
    }

    protected void ensureJsonMapper() {
        if (jsonMapper == null) {
            jsonMapper = new JsonMapperImpl(List.of(), c -> empty());
        }
    }

    @SuppressWarnings("unchecked")
    private Optional<Map<String, Object>> findIn(final Map<String, Object> ctx, final String attribute,
                                                 final Map<String, Object> conf, final String list) {
        final var name = ctx.get(attribute);
        if (name == null || "".equals(name)) {
            return empty();
        }
        if (conf.get(list) instanceof List<?> entries) {
            for (final var entry : entries) {
                if (entry instanceof Map<?, ?> named && name.equals(named.get("name")) &&
                        named.get(attribute) instanceof Map<?, ?> value) {
                    return of((Map<String, Object>) value);
                }
            }
        }
        Logger.getLogger(getClass().getName()).warning(() -> "No kubeconfig " + attribute + " '" + name + "', retaining configured " + attribute + " settings.");
        return empty();
    }

    @SuppressWarnings("unchecked")
    protected Map<String, Object> loadKubeConfig(final Path kubeconfig) {
        if (kubeconfig == null || Files.notExists(kubeconfig)) {
            return null;
        }
        try (final var reader = Files.newBufferedReader(kubeconfig)) {
            if (kubeconfig.getFileName().toString().endsWith(".json")) {
                ensureJsonMapper();
                return (Map<String, Object>) jsonMapper.read(Object.class, reader);
            }
            return (Map<String, Object>) new LightYamlParser().parse(reader);
        } catch (final IOException e) {
            throw new IllegalArgumentException("Can't parse kubeconfig: '" + kubeconfig + "'", e);
        }
    }

    private record LastToken(String value, Instant expiry) {}
}
