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

import com.sun.net.httpserver.HttpServer;
import io.yupiik.fusion.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WithoutSocks5BridgeTest {
    @Test
    void runsWithoutBridgeOnClasspath(@TempDir final Path work) throws Exception {
        final var origin = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        origin.createContext("/", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, -1);
            }
        });
        origin.start();
        try (final var loader = new URLClassLoader(new URL[]{
                KubernetesClient.class.getProtectionDomain().getCodeSource().getLocation(),
                JsonMapper.class.getProtectionDomain().getCodeSource().getLocation()}, ClassLoader.getPlatformClassLoader())) {
            assertThrows(ClassNotFoundException.class, () -> loader.loadClass("io.yupiik.fusion.socks5.bridge.api.Socks5Bridge"));
            // Deliberately isolated: consumer code must still load and run when the optional transport is excluded.
            final var configuration = loader.loadClass(KubernetesClientConfiguration.class.getName());
            final var clientType = loader.loadClass(KubernetesClient.class.getName());
            for (final var proxied : new boolean[]{false, true}) {
                final var config = configuration.getConstructor().newInstance();
                configuration.getMethod("setToken", String.class).invoke(config, "none");
                if (proxied) {
                    final var yaml = work.resolve("without-socks.yaml");
                    Files.writeString(yaml, """
                            current-context: local
                            contexts:
                            - name: local
                              context:
                                cluster: local
                            clusters:
                            - name: local
                              cluster:
                                server: http://cluster.invalid
                                proxy-url: http://127.0.0.1:%d
                            """.formatted(origin.getAddress().getPort()));
                    configuration.getMethod("setKubeconfig", Path.class).invoke(config, yaml);
                } else {
                    configuration.getMethod("setKubeconfig", Path.class).invoke(config, (Object) null);
                    configuration.getMethod("setMaster", String.class).invoke(config, "http://127.0.0.1:" + origin.getAddress().getPort());
                }
                final var client = (HttpClient) clientType.getConstructor(configuration).newInstance(config);
                try (final var closeable = (AutoCloseable) client) {
                    assertEquals(200, client.send(HttpRequest.newBuilder(URI.create("http://kubernetes.api/test"))
                            .timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.discarding()).statusCode());
                }
            }
        } finally {
            origin.stop(0);
        }
    }
}
