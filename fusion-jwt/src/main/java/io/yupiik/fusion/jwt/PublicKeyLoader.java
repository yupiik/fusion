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

import java.security.PublicKey;

public class PublicKeyLoader {
    public PublicKey loadPublicKey(final String pem, final String rawAlgo) {
        if (MlDsa.supports(rawAlgo)) {
            final var key = new PemReader().publicKey(pem);
            MlDsa.checkKey(rawAlgo, key);
            return key;
        }
        final var algorithm = switch (rawAlgo) {
            case "RSA", "RS256", "RS384", "RS512", "PS256", "PS384", "PS512" -> "RSA";
            case "EC", "ES256", "ES384", "ES512" -> "EC";
            case "OKP", "EdDSA", "Ed25519", "Ed448" -> "EdDSA"; // Jws validates the curve
            default -> throw new IllegalArgumentException("Unsupported key algorithm: " + rawAlgo);
        };
        final var key = new PemReader().publicKey(pem);
        if (!algorithm.equals(key.getAlgorithm())) {
            throw new IllegalStateException("Expected a " + algorithm + " key but got a " + key.getAlgorithm() + " one");
        }
        return key;
    }
}
