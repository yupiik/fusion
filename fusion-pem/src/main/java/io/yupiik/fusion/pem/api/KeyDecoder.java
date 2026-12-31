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

import io.yupiik.fusion.pem.api.der.DerReader;
import io.yupiik.fusion.pem.api.der.DerTag;
import io.yupiik.fusion.pem.api.der.DerWriter;

import javax.crypto.Cipher;
import javax.crypto.EncryptedPrivateKeyInfo;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.HexFormat;

/**
 * Converts DER encoded keys to JDK keys.
 * The JDK only reads PKCS#8 (private) and X.509 (public) keys, both naming their algorithm, so the other formats are wrapped in them.
 * Invalid contents fail with an {@link IllegalArgumentException}. It is thread safe.
 */
public class KeyDecoder {
    private static final byte[] VERSION_0 = {DerTag.INTEGER, 0x01, 0x00};
    private static final byte[] NULL = {DerTag.NULL, 0x00};
    private static final byte[] RSA = HexFormat.of().parseHex("2a864886f70d010101"); // 1.2.840.113549.1.1.1
    private static final byte[] EC = HexFormat.of().parseHex("2a8648ce3d0201"); // 1.2.840.10045.2.1

    private final DerWriter writer = new DerWriter();

    public PrivateKey pkcs8(final byte[] der) {
        // PrivateKeyInfo ::= SEQUENCE { version INTEGER, algorithm SEQUENCE { OID, parameters }, privateKey OCTET STRING }
        final var content = new DerReader(der).read(DerTag.SEQUENCE).content();
        content.read(DerTag.INTEGER);
        final var algorithm = algorithm(content);
        try {
            return KeyFactory.getInstance(algorithm).generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (final GeneralSecurityException e) {
            throw new IllegalArgumentException("Invalid " + algorithm + " private key", e);
        }
    }

    public PublicKey x509(final byte[] der) {
        // SubjectPublicKeyInfo ::= SEQUENCE { algorithm SEQUENCE { OID, parameters }, publicKey BIT STRING }
        final var algorithm = algorithm(new DerReader(der).read(DerTag.SEQUENCE).content());
        try {
            return KeyFactory.getInstance(algorithm).generatePublic(new X509EncodedKeySpec(der));
        } catch (final GeneralSecurityException e) {
            throw new IllegalArgumentException("Invalid " + algorithm + " public key", e);
        }
    }

    public PrivateKey pkcs1(final byte[] der) {
        return pkcs8(writer.write(
                DerTag.SEQUENCE,
                VERSION_0,
                writer.write(DerTag.SEQUENCE, writer.write(DerTag.OBJECT_IDENTIFIER, RSA), NULL),
                writer.write(DerTag.OCTET_STRING, der)));
    }

    public PublicKey pkcs1Public(final byte[] der) {
        return x509(writer.write(
                DerTag.SEQUENCE,
                writer.write(DerTag.SEQUENCE, writer.write(DerTag.OBJECT_IDENTIFIER, RSA), NULL),
                writer.write(DerTag.BIT_STRING, new byte[]{0x00}, der))); // no unused bit
    }

    public PrivateKey sec1(final byte[] der) {
        // ECPrivateKey ::= SEQUENCE { version INTEGER, privateKey OCTET STRING, [0] parameters OPTIONAL, [1] publicKey OPTIONAL }
        final var content = new DerReader(der).read(DerTag.SEQUENCE).content();
        content.read(DerTag.INTEGER);
        if (content.read().tag() == DerTag.SEQUENCE) { // algorithm and not the key: already PKCS#8 despite the marker
            return pkcs8(der);
        }
        return pkcs8(writer.write(
                DerTag.SEQUENCE,
                VERSION_0,
                writer.write(DerTag.SEQUENCE, writer.write(DerTag.OBJECT_IDENTIFIER, EC), writer.write(DerTag.OBJECT_IDENTIFIER, curve(content))),
                writer.write(DerTag.OCTET_STRING, der)));
    }

    public PrivateKey encryptedPkcs8(final byte[] der, final char[] password) {
        if (password == null) {
            throw new IllegalArgumentException("Encrypted private key, a password is required");
        }
        final var spec = new PBEKeySpec(password);
        try {
            final var info = new EncryptedPrivateKeyInfo(der);
            final var parameters = info.getAlgParameters();
            // PBES2 is generic, the JDK only exposes the actual algorithm (PBEWithHmacSHA256AndAES_256 for example) there
            final var algorithm = String.valueOf(parameters);
            if (!algorithm.startsWith("PBEWith")) {
                throw new IllegalArgumentException("Unsupported private key encryption, only PBES2 with PBKDF2 is supported");
            }
            final var cipher = Cipher.getInstance(algorithm);
            cipher.init(Cipher.DECRYPT_MODE, SecretKeyFactory.getInstance(algorithm).generateSecret(spec), parameters);
            return pkcs8(info.getKeySpec(cipher).getEncoded());
        } catch (final GeneralSecurityException | IOException e) {
            throw new IllegalArgumentException("Can't decrypt the private key", e);
        } finally {
            spec.clearPassword();
        }
    }

    private byte[] curve(final DerReader sec1) {
        while (sec1.hasNext()) {
            final var element = sec1.read();
            if (element.tag() == DerTag.CONTEXT_0) {
                final var parameters = element.content().read();
                if (parameters.tag() == DerTag.OBJECT_IDENTIFIER) {
                    return parameters.value();
                }
                break; // explicit parameters, not supported by the JDK
            }
        }
        throw new IllegalArgumentException("Missing EC curve OID in SEC1 private key");
    }

    private String algorithm(final DerReader der) {
        final var oid = HexFormat.of().formatHex(der.read(DerTag.SEQUENCE).content().read(DerTag.OBJECT_IDENTIFIER).value());
        return switch (oid) {
            case "2a864886f70d010101" -> "RSA";
            case "2a8648ce3d0201" -> "EC";
            // RFC 9881, id-ml-dsa-44/65/87
            case "608648016503040311" -> "ML-DSA-44";
            case "608648016503040312" -> "ML-DSA-65";
            case "608648016503040313" -> "ML-DSA-87";
            case "2b6570", "2b6571" -> "EdDSA"; // Ed25519 (1.3.101.112), Ed448 (1.3.101.113)
            default -> throw new IllegalArgumentException("Unsupported key algorithm, OID (hexadecimal)=" + oid);
        };
    }
}
