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

/**
 * Reads PEM contents. Invalid contents fail with an {@link IllegalArgumentException} which never contains the PEM itself.
 * It is thread safe.
 */
public class PemReader {
    private static final String BEGIN = "-----BEGIN ";
    private static final String END = "-----END ";
    private static final String BOUNDARY = "-----";

    private final KeyDecoder decoder;

    public PemReader() {
        this(new KeyDecoder());
    }

    public PemReader(final KeyDecoder decoder) {
        this.decoder = decoder;
    }

    /**
     * @param pem the PEM content, text around the blocks is ignored.
     * @return all the blocks, in order.
     */
    public List<PemBlock> blocks(final String pem) {
        final var blocks = new ArrayList<PemBlock>();
        int from = 0;
        int begin;
        while ((begin = pem.indexOf(BEGIN, from)) >= 0) {
            final int typeStart = begin + BEGIN.length();
            final int typeEnd = pem.indexOf(BOUNDARY, typeStart);
            if (typeEnd < 0) {
                throw new IllegalArgumentException("Invalid PEM: incomplete block");
            }

            final var type = pem.substring(typeStart, typeEnd);
            final int contentStart = typeEnd + BOUNDARY.length();
            final int contentEnd = pem.indexOf(BOUNDARY, contentStart); // base64 does not use dashes so it must be the end of this block
            final var end = END + type + BOUNDARY;
            if (contentEnd < 0 || !pem.startsWith(end, contentEnd)) {
                throw new IllegalArgumentException("Invalid PEM: incomplete block");
            }

            final var content = pem.substring(contentStart, contentEnd);
            if (content.contains("DEK-Info:")) {
                throw new IllegalArgumentException("Unsupported legacy PEM encryption (DEK-Info), convert the key to PKCS#8");
            }
            blocks.add(new PemBlock(type.strip().toUpperCase(Locale.ROOT), decode(content)));
            from = contentEnd + end.length();
        }
        return blocks;
    }

    /**
     * @param pem a PEM containing a RSA (PKCS#1, PKCS#8), EC (SEC1, PKCS#8), EdDSA or ML-DSA (PKCS#8) private key, or a bare base64 PKCS#8 key.
     * @return the first private key.
     */
    public PrivateKey privateKey(final String pem) {
        return privateKey(pem, null);
    }

    /**
     * @param pem      same as {@link #privateKey(String)} but the key can also be an encrypted PKCS#8 one.
     * @param password the password to use if the key is encrypted, ignored otherwise.
     * @return the first private key.
     */
    public PrivateKey privateKey(final String pem, final char[] password) {
        if (isBare(pem)) {
            return decoder.pkcs8(decode(pem));
        }
        for (final var block : blocks(pem)) {
            switch (block.type()) {
                case "PRIVATE KEY":
                    return decoder.pkcs8(block.der());
                case "RSA PRIVATE KEY":
                    return decoder.pkcs1(block.der());
                case "EC PRIVATE KEY":
                    return decoder.sec1(block.der());
                case "ENCRYPTED PRIVATE KEY":
                    return decoder.encryptedPkcs8(block.der(), password);
                default: // "openssl ecparam -genkey" writes "EC PARAMETERS" before the key for example
            }
        }
        throw new IllegalArgumentException("No supported private key found");
    }

    /**
     * @param pem a PEM containing a RSA (PKCS#1, X.509), EC, EdDSA or ML-DSA (X.509) public key, or a bare base64 X.509 SubjectPublicKeyInfo.
     * @return the first public key.
     */
    public PublicKey publicKey(final String pem) {
        if (isBare(pem)) {
            return decoder.x509(decode(pem));
        }
        for (final var block : blocks(pem)) {
            switch (block.type()) {
                case "PUBLIC KEY":
                    return decoder.x509(block.der());
                case "RSA PUBLIC KEY":
                    return decoder.pkcs1Public(block.der());
                default: // ignored
            }
        }
        throw new IllegalArgumentException("No supported public key found");
    }

    /**
     * @param pem a PEM containing X.509 certificates.
     * @return all the certificates, in order, empty if there is none.
     */
    public List<X509Certificate> certificates(final String pem) {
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

    private boolean isBare(final String pem) {
        return !pem.contains(BOUNDARY);
    }

    private byte[] decode(final String base64) {
        return Base64.getMimeDecoder().decode(base64);
    }
}
