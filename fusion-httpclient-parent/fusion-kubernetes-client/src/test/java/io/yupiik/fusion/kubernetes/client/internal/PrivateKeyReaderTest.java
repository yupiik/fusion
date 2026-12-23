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
package io.yupiik.fusion.kubernetes.client.internal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.security.interfaces.ECPrivateKey;
import java.util.Base64;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PrivateKeyReaderTest {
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
        final var pem = "-----BEGIN EC PRIVATE KEY-----\n" + Base64.getEncoder().encodeToString(der) + "\n-----END EC PRIVATE KEY-----\n";
        final var error = assertThrows(IllegalArgumentException.class, () -> PrivateKeyReader.readPrivateKey(pem));
        assertEquals("Missing EC curve OID in SEC1 private key", error.getMessage());
    }

    @Test
    void unsupportedPemDoesNotLeakInError() {
        final var error = assertThrows(IllegalArgumentException.class, () -> PrivateKeyReader.readPrivateKey(
                "-----BEGIN ENCRYPTED PRIVATE KEY-----\nc2VjcmV0\n-----END ENCRYPTED PRIVATE KEY-----\n"));
        assertEquals("Invalid key: no supported private key found", error.getMessage());
    }

    @Test
    void rsa() throws IOException {
        final var pkcs1 = PrivateKeyReader.readPrivateKey(load("rsa-pkcs1.pem"));
        assertEquals("RSA", pkcs1.getAlgorithm());
        assertEquals(pkcs1, PrivateKeyReader.readPrivateKey(load("rsa-pkcs8.pem")));
    }

    private void assertSameEcKey(final String curve, final String pem) throws IOException {
        final var expected = assertInstanceOf(ECPrivateKey.class, PrivateKeyReader.readPrivateKey(load("ec-" + curve + "-pkcs8.pem")));
        final var actual = assertInstanceOf(ECPrivateKey.class, PrivateKeyReader.readPrivateKey(pem));
        assertEquals(expected.getS(), actual.getS());
        assertEquals(expected.getParams().getCurve(), actual.getParams().getCurve());
    }

    private String load(final String name) throws IOException {
        try (final var stream = requireNonNull(getClass().getResourceAsStream("/keys/" + name))) {
            return new String(stream.readAllBytes(), UTF_8);
        }
    }
}
