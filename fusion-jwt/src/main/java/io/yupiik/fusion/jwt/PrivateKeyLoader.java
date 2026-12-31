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
        if (MlDsa.supports(algorithm)) {
            final var key = new PemReader().privateKey(pem);
            MlDsa.checkKey(algorithm, key);
            return key;
        }
        if (!"RSA".equals(algorithm) && !"EC".equals(algorithm) &&
                !"EdDSA".equals(algorithm) && !"Ed25519".equals(algorithm) && !"Ed448".equals(algorithm)) {
            throw new IllegalArgumentException("Unsupported key algorithm: " + algorithm);
        }
        final var key = new PemReader().privateKey(pem); // Ed25519 and Ed448 keys are EdDSA ones, Jws validates the curve
        if (!(algorithm.startsWith("Ed") ? "EdDSA" : algorithm).equals(key.getAlgorithm())) {
            throw new IllegalStateException("Expected a " + algorithm + " key but got a " + key.getAlgorithm() + " one");
        }
        return key;
    }
}
