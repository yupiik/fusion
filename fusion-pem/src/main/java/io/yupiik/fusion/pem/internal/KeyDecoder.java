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
package io.yupiik.fusion.pem.internal;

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
 * The JDK only reads PKCS#8 (private) and X.509 (public) keys, both naming their algorithm, so the other formats are wrapped in them.
 */
public final class KeyDecoder {
    private static final byte[] VERSION_0 = {Der.INTEGER, 0x01, 0x00};
    private static final byte[] NULL = {0x05, 0x00};
    private static final byte[] RSA = HexFormat.of().parseHex("2a864886f70d010101"); // 1.2.840.113549.1.1.1
    private static final byte[] EC = HexFormat.of().parseHex("2a8648ce3d0201"); // 1.2.840.10045.2.1

    private KeyDecoder() {
        // no-op
    }

    public static PrivateKey pkcs8(final byte[] der) {
        // PrivateKeyInfo ::= SEQUENCE { version INTEGER, algorithm SEQUENCE { OID, parameters }, privateKey OCTET STRING }
        final var content = new Der(der).read(Der.SEQUENCE).content();
        content.read(Der.INTEGER);
        final var algorithm = algorithm(content);
        try {
            return KeyFactory.getInstance(algorithm).generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (final GeneralSecurityException e) {
            throw new IllegalArgumentException("Invalid " + algorithm + " private key", e);
        }
    }

    public static PublicKey x509(final byte[] der) {
        // SubjectPublicKeyInfo ::= SEQUENCE { algorithm SEQUENCE { OID, parameters }, publicKey BIT STRING }
        final var algorithm = algorithm(new Der(der).read(Der.SEQUENCE).content());
        try {
            return KeyFactory.getInstance(algorithm).generatePublic(new X509EncodedKeySpec(der));
        } catch (final GeneralSecurityException e) {
            throw new IllegalArgumentException("Invalid " + algorithm + " public key", e);
        }
    }

    public static PrivateKey pkcs1(final byte[] der) {
        return pkcs8(Der.write(
                Der.SEQUENCE,
                VERSION_0,
                Der.write(Der.SEQUENCE, Der.write(Der.OBJECT_IDENTIFIER, RSA), NULL),
                Der.write(Der.OCTET_STRING, der)));
    }

    public static PublicKey pkcs1Public(final byte[] der) {
        return x509(Der.write(
                Der.SEQUENCE,
                Der.write(Der.SEQUENCE, Der.write(Der.OBJECT_IDENTIFIER, RSA), NULL),
                Der.write(Der.BIT_STRING, new byte[]{0x00}, der))); // no unused bit
    }

    public static PrivateKey sec1(final byte[] der) {
        // ECPrivateKey ::= SEQUENCE { version INTEGER, privateKey OCTET STRING, [0] parameters OPTIONAL, [1] publicKey OPTIONAL }
        final var content = new Der(der).read(Der.SEQUENCE).content();
        content.read(Der.INTEGER);
        if (content.read().tag() == Der.SEQUENCE) { // algorithm and not the key: already PKCS#8 despite the marker
            return pkcs8(der);
        }
        return pkcs8(Der.write(
                Der.SEQUENCE,
                VERSION_0,
                Der.write(Der.SEQUENCE, Der.write(Der.OBJECT_IDENTIFIER, EC), Der.write(Der.OBJECT_IDENTIFIER, curve(content))),
                Der.write(Der.OCTET_STRING, der)));
    }

    public static PrivateKey encryptedPkcs8(final byte[] der, final char[] password) {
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

    private static byte[] curve(final Der sec1) {
        while (sec1.hasNext()) {
            final var element = sec1.read();
            if (element.tag() == Der.CONTEXT_0) {
                final var parameters = element.content().read();
                if (parameters.tag() == Der.OBJECT_IDENTIFIER) {
                    return parameters.value();
                }
                break; // explicit parameters, not supported by the JDK
            }
        }
        throw new IllegalArgumentException("Missing EC curve OID in SEC1 private key");
    }

    private static String algorithm(final Der der) {
        final var oid = HexFormat.of().formatHex(der.read(Der.SEQUENCE).content().read(Der.OBJECT_IDENTIFIER).value());
        return switch (oid) {
            case "2a864886f70d010101" -> "RSA";
            case "2a8648ce3d0201" -> "EC";
            case "2b6570", "2b6571" -> "EdDSA"; // Ed25519 (1.3.101.112), Ed448 (1.3.101.113)
            default -> throw new IllegalArgumentException("Unsupported key algorithm, OID (hexadecimal)=" + oid);
        };
    }
}
