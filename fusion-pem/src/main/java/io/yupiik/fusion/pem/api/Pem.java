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

import io.yupiik.fusion.pem.internal.KeyDecoder;

import java.io.ByteArrayInputStream;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Reads PEM contents. Invalid contents fail with an {@link IllegalArgumentException} which never contains the PEM itself.
 */
public final class Pem {
    private static final Pattern BLOCK = Pattern.compile("-----BEGIN ([^-\\r\\n]+)-----(.*?)-----END \\1-----", Pattern.DOTALL);

    private Pem() {
        // no-op
    }

    /**
     * @param pem the PEM content, text around the blocks is ignored.
     * @return all the blocks, in order.
     */
    public static List<PemBlock> blocks(final String pem) {
        final var blocks = new ArrayList<PemBlock>();
        final var matcher = BLOCK.matcher(pem);
        while (matcher.find()) {
            final var content = matcher.group(2);
            if (content.contains("DEK-Info:")) {
                throw new IllegalArgumentException("Unsupported legacy PEM encryption (DEK-Info), convert the key to PKCS#8");
            }
            blocks.add(new PemBlock(matcher.group(1).strip().toUpperCase(Locale.ROOT), decode(content)));
        }
        return blocks;
    }

    /**
     * @param pem a PEM containing a RSA (PKCS#1, PKCS#8), EC (SEC1, PKCS#8) or EdDSA (PKCS#8) private key, or a bare base64 PKCS#8 key.
     * @return the first private key.
     */
    public static PrivateKey privateKey(final String pem) {
        return privateKey(pem, null);
    }

    /**
     * @param pem      same as {@link #privateKey(String)} but the key can also be an encrypted PKCS#8 one.
     * @param password the password to use if the key is encrypted, ignored otherwise.
     * @return the first private key.
     */
    public static PrivateKey privateKey(final String pem, final char[] password) {
        if (isBare(pem)) {
            return KeyDecoder.pkcs8(decode(pem));
        }
        for (final var block : blocks(pem)) {
            switch (block.type()) {
                case "PRIVATE KEY":
                    return KeyDecoder.pkcs8(block.der());
                case "RSA PRIVATE KEY":
                    return KeyDecoder.pkcs1(block.der());
                case "EC PRIVATE KEY":
                    return KeyDecoder.sec1(block.der());
                case "ENCRYPTED PRIVATE KEY":
                    return KeyDecoder.encryptedPkcs8(block.der(), password);
                default: // "openssl ecparam -genkey" writes "EC PARAMETERS" before the key for example
            }
        }
        throw new IllegalArgumentException("No supported private key found");
    }

    /**
     * @param pem a PEM containing a RSA (PKCS#1, X.509), EC or EdDSA (X.509) public key, or a bare base64 X.509 SubjectPublicKeyInfo.
     * @return the first public key.
     */
    public static PublicKey publicKey(final String pem) {
        if (isBare(pem)) {
            return KeyDecoder.x509(decode(pem));
        }
        for (final var block : blocks(pem)) {
            switch (block.type()) {
                case "PUBLIC KEY":
                    return KeyDecoder.x509(block.der());
                case "RSA PUBLIC KEY":
                    return KeyDecoder.pkcs1Public(block.der());
                default: // ignored
            }
        }
        throw new IllegalArgumentException("No supported public key found");
    }

    /**
     * @param pem a PEM containing X.509 certificates.
     * @return all the certificates, in order, empty if there is none.
     */
    public static List<X509Certificate> certificates(final String pem) {
        try {
            final var factory = CertificateFactory.getInstance("X.509");
            final var certificates = new ArrayList<X509Certificate>();
            for (final var block : blocks(pem)) {
                if ("CERTIFICATE".equals(block.type()) || "X509 CERTIFICATE".equals(block.type())) {
                    certificates.add((X509Certificate) factory.generateCertificate(new ByteArrayInputStream(block.der())));
                }
            }
            return certificates;
        } catch (final CertificateException e) {
            throw new IllegalArgumentException("Invalid certificate", e);
        }
    }

    private static boolean isBare(final String pem) {
        return !pem.contains("-----");
    }

    private static byte[] decode(final String base64) {
        return Base64.getDecoder().decode(base64.replaceAll("\\s", ""));
    }
}
