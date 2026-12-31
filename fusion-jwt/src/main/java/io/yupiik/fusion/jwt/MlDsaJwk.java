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

import io.yupiik.fusion.jwt.JwtValidatorConfiguration.JwkKey;
import io.yupiik.fusion.pem.api.KeyDecoder;
import io.yupiik.fusion.pem.api.der.DerReader;
import io.yupiik.fusion.pem.api.der.DerTag;
import io.yupiik.fusion.pem.api.der.DerWriter;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

import static java.nio.charset.StandardCharsets.UTF_8;

/** RFC 9964 AKP keys. The public model never stores the private seed. */
public class MlDsaJwk {
    private final DerWriter der = new DerWriter();
    private final Jws jws = new Jws();

    public JwkKey fromPublicKey(final String kid, final String algorithm, final PublicKey key) {
        final var set = MlDsa.of(algorithm);
        final var encoded = key.getEncoded();
        if (encoded == null || !"X.509".equals(key.getFormat())) {
            throw new IllegalArgumentException("An exportable X.509 public key is required");
        }
        final var spki = new DerReader(encoded).read(DerTag.SEQUENCE).content();
        final var oid = spki.read(DerTag.SEQUENCE).content().read(DerTag.OBJECT_IDENTIFIER).value();
        final var bits = spki.read(DerTag.BIT_STRING).value();
        if (!set.oid.equals(HexFormat.of().formatHex(oid)) || bits.length != set.publicSize + 1 || bits[0] != 0) {
            throw new IllegalArgumentException("Invalid public key for " + algorithm);
        }
        return new JwkKey(kid, "AKP", algorithm, "sig", null, null, null, null, null, null,
                jws.base64Url(Arrays.copyOfRange(bits, 1, bits.length)));
    }

    public PublicKey publicKey(final JwkKey jwk) {
        final var set = validate(jwk);
        return new KeyDecoder().x509(der.write(DerTag.SEQUENCE, identifier(set),
                der.write(DerTag.BIT_STRING, new byte[]{0}, decode(jwk.pub(), set.publicSize))));
    }

    /** Import the base64url priv member separately and check it against the mandatory pub member. */
    public PrivateKey privateKey(final JwkKey jwk, final String priv) {
        final var publicKey = publicKey(jwk);
        final var seed = decode(priv, 32);
        try {
            // RFC 9881: seed is an implicitly tagged [0] OCTET STRING.
            final var pkcs8 = der.write(DerTag.SEQUENCE, der.write(DerTag.INTEGER, new byte[]{0}),
                    identifier(MlDsa.of(jwk.alg())), der.write(DerTag.OCTET_STRING, der.write(0x80, seed)));
            final PrivateKey key;
            try {
                key = new KeyDecoder().pkcs8(pkcs8);
            } finally {
                Arrays.fill(pkcs8, (byte) 0);
            }
            final var input = new byte[0];
            if (!jws.verify(jwk.alg(), publicKey, input, jws.sign(jwk.alg(), key, input))) {
                throw new IllegalArgumentException("AKP public key does not match private seed");
            }
            return key;
        } finally {
            Arrays.fill(seed, (byte) 0);
        }
    }

    /** Base64url SHA-256 thumbprint over the three required public members only. */
    public String thumbprint(final JwkKey jwk) {
        decode(jwk.pub(), validate(jwk).publicSize);
        final var canonical = "{\"alg\":\"" + jwk.alg() + "\",\"kty\":\"AKP\",\"pub\":\"" + jwk.pub() + "\"}";
        try {
            return jws.base64Url(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(UTF_8)));
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private MlDsa validate(final JwkKey jwk) {
        if (!"AKP".equals(jwk.kty()) || (jwk.use() != null && !"sig".equals(jwk.use()))) {
            throw new IllegalArgumentException("Expected an AKP signature key");
        }
        return MlDsa.of(jwk.alg());
    }

    private byte[] identifier(final MlDsa set) {
        return der.write(DerTag.SEQUENCE, der.write(DerTag.OBJECT_IDENTIFIER, HexFormat.of().parseHex(set.oid)));
    }

    private byte[] decode(final String value, final int size) {
        if (value == null || value.length() != (size * 8 + 5) / 6) {
            throw new IllegalArgumentException("Invalid AKP key length");
        }
        final var bytes = Base64.getUrlDecoder().decode(value);
        if (bytes.length != size || !value.equals(jws.base64Url(bytes))) {
            throw new IllegalArgumentException("Invalid AKP encoding");
        }
        return bytes;
    }
}
