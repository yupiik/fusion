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

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.Base64;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class KubeconfigClientCertificateTest {
    @Test
    void ecSec1ClientKey(@TempDir final Path work) throws Exception { // k3s like kubeconfig
        final var certificate = load("/keys/ec-prime256v1-certificate.pem");
        assertClientCertificate(work, certificate, certificate);
    }

    @Test
    void intermediateCertificate(@TempDir final Path work) throws Exception { // the server only knows the root
        assertClientCertificate(work, load("/keys/chain-root.pem"), load("/keys/chain-client.pem") + load("/keys/chain-intermediate.pem"));
    }

    @Test
    void selfSignedRootInTheChain(@TempDir final Path work) throws Exception {
        assertClientCertificate(
                work, load("/keys/chain-root.pem"),
                load("/keys/chain-client.pem") + load("/keys/chain-intermediate.pem") + load("/keys/chain-root.pem"));
    }

    @Test
    void invalidChainFails(@TempDir final Path work) throws Exception {
        final var client = load("/keys/chain-client.pem");
        final var intermediate = load("/keys/chain-intermediate.pem");
        final var root = load("/keys/chain-root.pem");
        for (final var chain : List.of(
                client + root + intermediate, // unordered
                client + load("/test.pem") + intermediate, // unrelated certificate
                client + client)) {
            final var error = assertThrows(IllegalArgumentException.class, () -> assertClientCertificate(work, root, chain));
            assertEquals("Can't create SSLContext: Certificate chain is not valid", error.getMessage());
        }
        assertEquals(
                "No client certificate found",
                assertThrows(IllegalArgumentException.class, () -> assertClientCertificate(work, root, "invalid")).getMessage());
    }

    private void assertClientCertificate(final Path work, final String trusted, final String certificate) throws Exception {
        assertClientCertificate(work, trusted, certificate, "TLSv1.3");
    }

    @Test
    void tls12Compatibility(@TempDir final Path work) throws Exception {
        assertClientCertificate(work, load("/keys/chain-root.pem"),
                load("/keys/chain-client.pem") + load("/keys/chain-intermediate.pem"), "TLSv1.2");
    }

    private void assertClientCertificate(final Path work, final String trusted, final String certificate, final String protocol) throws Exception {
        final var server = HttpsServer.create(new InetSocketAddress("localhost", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(serverContext(trusted)) {
            @Override
            public void configure(final HttpsParameters params) {
                final var parameters = getSSLContext().getDefaultSSLParameters();
                parameters.setProtocols(new String[]{protocol});
                parameters.setNeedClientAuth(true);
                params.setSSLParameters(parameters);
            }
        });
        server.createContext("/").setHandler(exchange -> {
            final var user = ((HttpsExchange) exchange).getSSLSession().getPeerPrincipal().getName().getBytes(UTF_8);
            exchange.sendResponseHeaders(200, user.length);
            exchange.getResponseBody().write(user);
            exchange.close();
        });
        server.start();
        try {
            final var kubeconfig = Files.writeString(work.resolve("config.yaml"), """
                    apiVersion: v1
                    kind: Config
                    current-context: default
                    clusters:
                    - name: default
                      cluster:
                        server: https://localhost:%d
                        certificate-authority-data: %s
                    contexts:
                    - name: default
                      context:
                        cluster: default
                        user: default
                    users:
                    - name: default
                      user:
                        client-certificate-data: %s
                        client-key-data: %s
                    """.formatted(
                    server.getAddress().getPort(), base64(load("/test.pem")),
                    base64(certificate), base64(load("/keys/ec-prime256v1-sec1.pem"))));
            try (final var client = new KubernetesClient(new KubernetesClientConfiguration().setKubeconfig(kubeconfig).setToken("none"))) {
                final var response = client.send(
                        HttpRequest.newBuilder(URI.create("https://kubernetes.api/version")).build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(200, response.statusCode());
                assertEquals(protocol, response.sslSession().orElseThrow().getProtocol());
                assertEquals("CN=system:admin,O=system:masters", response.body());
            }
        } finally {
            server.stop(0);
        }
    }

    private SSLContext serverContext(final String trustedCertificate) throws Exception {
        final var keys = KeyStore.getInstance("PKCS12");
        try (final var p12 = requireNonNull(getClass().getResourceAsStream("/test.p12"))) {
            keys.load(p12, "changeit".toCharArray());
        }
        final var kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keys, "changeit".toCharArray());

        final var trusted = KeyStore.getInstance("PKCS12");
        trusted.load(null, null);
        trusted.setCertificateEntry("trusted", CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(trustedCertificate.getBytes(UTF_8))));
        final var tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trusted);

        final var context = SSLContext.getInstance("TLS");
        context.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);
        return context;
    }

    private String base64(final String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(UTF_8));
    }

    private String load(final String name) throws IOException {
        try (final var stream = requireNonNull(getClass().getResourceAsStream(name))) {
            return new String(stream.readAllBytes(), UTF_8);
        }
    }
}
