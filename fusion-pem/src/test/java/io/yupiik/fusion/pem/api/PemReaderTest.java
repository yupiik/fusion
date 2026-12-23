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
package io.yupiik.fusion.pem.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PemReaderTest {
    private final PemReader reader = new PemReader();

    @ParameterizedTest
    @ValueSource(strings = {"prime256v1", "secp384r1", "secp521r1"})
    void ecSec1(final String curve) throws IOException {
        assertSameEcKey(curve, load("ec-" + curve + "-sec1.pem"));
    }

    @Test
    void ecSec1WithParametersBlock() throws IOException { // "openssl ecparam -genkey" without "-noout"
        assertSameEcKey("prime256v1", """
                -----BEGIN EC PARAMETERS-----
                BggqhkjOPQMBBw==
                -----END EC PARAMETERS-----
                """ + load("ec-prime256v1-sec1.pem"));
    }

    @Test
    void pkcs8WithEcMarker() throws IOException {
        assertSameEcKey("prime256v1", load("ec-prime256v1-pkcs8.pem").replace(" PRIVATE KEY", " EC PRIVATE KEY"));
    }

    @Test
    void ecSec1WithoutCurve() {
        final var der = new byte[39]; // SEQUENCE { INTEGER 1, OCTET STRING (32 bytes) }
        System.arraycopy(new byte[]{0x30, 0x25, 0x02, 0x01, 0x01, 0x04, 0x20}, 0, der, 0, 7);
        der[38] = 1;
        assertError("Missing EC curve OID in SEC1 private key", pem("EC PRIVATE KEY", der));
    }

    @Test
    void rsa() throws IOException {
        final var pkcs1 = assertInstanceOf(RSAPrivateCrtKey.class, reader.privateKey(load("rsa-pkcs1.pem")));
        assertEquals(pkcs1, reader.privateKey(load("rsa-pkcs8.pem")));

        final var publicKey = assertInstanceOf(RSAPublicKey.class, reader.publicKey(load("rsa-public.pem")));
        assertEquals(pkcs1.getModulus(), publicKey.getModulus());
        assertEquals(publicKey, reader.publicKey(load("rsa-public-pkcs1.pem")));
    }

    @Test
    void multiPrimeRsaIsRejected() throws IOException { // else it would only fail when signing
        assertError("Invalid RSA private key", load("rsa-3-primes.pem"));
    }

    @ParameterizedTest
    @CsvSource({"RSA,RSA", "EC,EC", "Ed25519,EdDSA", "Ed448,EdDSA"})
    void detectsAlgorithm(final String generator, final String algorithm) throws Exception {
        final var keys = KeyPairGenerator.getInstance(generator).generateKeyPair();
        for (final var pem : List.of(
                pem("PRIVATE KEY", keys.getPrivate().getEncoded()),
                Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()))) {
            final var key = reader.privateKey(pem);
            assertEquals(algorithm, key.getAlgorithm());
            assertEquals(keys.getPrivate(), key);
        }
        for (final var pem : List.of(
                pem("PUBLIC KEY", keys.getPublic().getEncoded()),
                Base64.getEncoder().encodeToString(keys.getPublic().getEncoded()))) {
            assertEquals(keys.getPublic(), reader.publicKey(pem));
        }
    }

    @Test
    void unsupportedAlgorithm() throws Exception {
        assertError(
                "Unsupported key algorithm, OID (hexadecimal)=2b656e", // X25519 is not a signature algorithm
                pem("PRIVATE KEY", KeyPairGenerator.getInstance("X25519").generateKeyPair().getPrivate().getEncoded()));
    }

    @Test
    void encrypted() throws IOException {
        final var pem = load("ec-prime256v1-encrypted.pem");
        assertEquals(reader.privateKey(load("ec-prime256v1-pkcs8.pem")), reader.privateKey(pem, "changeit".toCharArray()));
        assertError("Encrypted private key, a password is required", pem);
        assertEquals(
                "Can't decrypt the private key",
                assertThrows(IllegalArgumentException.class, () -> reader.privateKey(pem, "wrong".toCharArray())).getMessage());
        assertError("Unsupported legacy PEM encryption (DEK-Info), convert the key to PKCS#8", """
                -----BEGIN RSA PRIVATE KEY-----
                Proc-Type: 4,ENCRYPTED
                DEK-Info: AES-128-CBC,B5A53CB8B7E50064B5A53CB8B7E50064

                c2VjcmV0
                -----END RSA PRIVATE KEY-----
                """);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "3005", "3080", "30847fffffff", "3084ffffffff", "0201", "30030201"})
    void invalidDer(final String hex) {
        final var der = HexFormat.of().parseHex(hex);
        for (final var type : List.of("PRIVATE KEY", "RSA PRIVATE KEY", "EC PRIVATE KEY")) {
            assertThrows(IllegalArgumentException.class, () -> reader.privateKey(pem(type, der)), type);
        }
        assertThrows(IllegalArgumentException.class, () -> reader.publicKey(pem("PUBLIC KEY", der)));
    }

    @Test
    void contentDoesNotLeakInErrors() {
        final var pem = "-----BEGIN PRIVATE KEY-----\nc2VjcmV0\n"; // no end
        final var error = assertThrows(IllegalArgumentException.class, () -> reader.privateKey(pem));
        assertEquals("Invalid PEM: incomplete block", error.getMessage());
        assertFalse(assertThrows(IllegalArgumentException.class, () -> reader.publicKey(pem)).getMessage().contains("c2VjcmV0"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "-----BEGIN PRIVATE KEY",
            "-----BEGIN PRIVATE KEY-----\nc2VjcmV0\n-----END PRIVATE KEY",
            "-----BEGIN PRIVATE KEY-----\nc2VjcmV0\n-----END PUBLIC KEY-----\n",
            "-----BEGIN PRIVATE KEY-----\nc2VjcmV0\n-----BEGIN PRIVATE KEY-----\nc2VjcmV0\n-----END PRIVATE KEY-----\n"
    })
    void incompleteBlock(final String pem) {
        assertError("Invalid PEM: incomplete block", pem);
        assertThrows(IllegalArgumentException.class, () -> reader.certificates(pem));
    }

    @Test
    void noKey() throws IOException {
        assertError("No supported private key found", load("certificate-1.pem"));
        assertEquals(
                "No supported public key found",
                assertThrows(IllegalArgumentException.class, () -> reader.publicKey(load("certificate-1.pem"))).getMessage());
    }

    @Test
    void certificates() throws IOException {
        final var client = load("certificate-1.pem");
        final var other = load("certificate-2.pem");
        assertEquals(
                List.of("CN=1", "CN=2"),
                reader.certificates("some text\r\n" + client.replace("\n", "\r\n") + load("rsa-public.pem") + other).stream()
                        .map(it -> it.getSubjectX500Principal().getName())
                        .toList());
        assertEquals(List.of(), reader.certificates(""));
        assertThrows(IllegalArgumentException.class, () -> reader.certificates(pem("CERTIFICATE", new byte[]{1})));
    }

    @Test
    void blocks() {
        final var blocks = reader.blocks("  -----BEGIN custom-----\n  c2Vj\n  cmV0\n  -----END custom-----\n");
        assertEquals(1, blocks.size());
        assertEquals("CUSTOM", blocks.get(0).type());
        assertEquals("secret", new String(blocks.get(0).der(), UTF_8));
    }

    private void assertError(final String message, final String pem) {
        assertEquals(message, assertThrows(IllegalArgumentException.class, () -> reader.privateKey(pem)).getMessage());
    }

    private void assertSameEcKey(final String curve, final String pem) throws IOException {
        final var expected = assertInstanceOf(ECPrivateKey.class, reader.privateKey(load("ec-" + curve + "-pkcs8.pem")));
        final var actual = assertInstanceOf(ECPrivateKey.class, reader.privateKey(pem));
        assertEquals(expected.getS(), actual.getS());
        assertEquals(expected.getParams().getCurve(), actual.getParams().getCurve());
    }

    private String pem(final String type, final byte[] der) {
        return "-----BEGIN " + type + "-----\n" +
                Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(der) +
                "\n-----END " + type + "-----\n";
    }

    private String load(final String name) throws IOException {
        try (final var stream = requireNonNull(getClass().getResourceAsStream("/keys/" + name))) {
            return new String(stream.readAllBytes(), UTF_8);
        }
    }
}
