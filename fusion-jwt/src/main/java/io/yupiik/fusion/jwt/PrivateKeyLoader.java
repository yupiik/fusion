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
package io.yupiik.fusion.jwt;

import io.yupiik.fusion.pem.api.PemReader;

import java.security.PrivateKey;

public class PrivateKeyLoader {
    public PrivateKey loadPrivateKey(final String pem) {
        return loadPrivateKey(pem, "RSA");
    }

    /** Loads a PKCS#8 RSA, EC, EdDSA or ML-DSA key, a PKCS#1 RSA key or a SEC1 EC key. */
    public PrivateKey loadPrivateKey(final String pem, final String algorithm) {
        final var family = switch (algorithm) {
            case "RSA", "EC" -> algorithm;
            case "EdDSA", "Ed25519", "Ed448" -> "EdDSA";
            case "ML-DSA-44", "ML-DSA-65", "ML-DSA-87" -> "ML-DSA"; // JCA validates the parameter set
            default -> throw new IllegalArgumentException("Unsupported key algorithm: " + algorithm);
        };
        final var key = new PemReader().privateKey(pem);
        if (!family.equals(key.getAlgorithm())) {
            throw new IllegalStateException("Expected a " + algorithm + " key but got a " + key.getAlgorithm() + " one");
        }
        return key;
    }
}
