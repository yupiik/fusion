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

import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyFactory;

// JOSE parameter sets and RFC 9881 AlgorithmIdentifier OIDs.
enum MlDsa {
    ML_DSA_44("ML-DSA-44", 1312, 2420, "608648016503040311"),
    ML_DSA_65("ML-DSA-65", 1952, 3309, "608648016503040312"),
    ML_DSA_87("ML-DSA-87", 2592, 4627, "608648016503040313");

    final String algorithm;
    final int publicSize;
    final int signatureSize;
    final String oid;

    MlDsa(final String algorithm, final int publicSize, final int signatureSize, final String oid) {
        this.algorithm = algorithm;
        this.publicSize = publicSize;
        this.signatureSize = signatureSize;
        this.oid = oid;
    }

    static MlDsa of(final String algorithm) {
        for (final var set : values()) {
            if (set.algorithm.equals(algorithm)) {
                return set;
            }
        }
        throw new IllegalArgumentException("Expected ML-DSA-44, ML-DSA-65 or ML-DSA-87");
    }

    static boolean supports(final String algorithm) {
        return ML_DSA_44.algorithm.equals(algorithm) || ML_DSA_65.algorithm.equals(algorithm) || ML_DSA_87.algorithm.equals(algorithm);
    }

    static void checkKey(final String algorithm, final Key key) {
        // JDK keys report only ML-DSA; the parameter-specific factory checks the actual set.
        try {
            KeyFactory.getInstance(algorithm).translateKey(key);
        } catch (final GeneralSecurityException e) {
            throw new IllegalArgumentException("A matching key and provider are required for " + algorithm, e);
        }
    }
}
