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

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.math.BigInteger;
import java.security.KeyFactory;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPrivateCrtKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

public final class PrivateKeyReader {
    private static final byte[] PKCS8_VERSION = {0x02, 0x01, 0x00};
    private static final byte[] EC_PUBLIC_KEY_OID = {0x06, 0x07, 0x2A, (byte) 0x86, 0x48, (byte) 0xCE, 0x3D, 0x02, 0x01}; // 1.2.840.10045.2.1

    private PrivateKeyReader() {
        // no-op
    }

    public static PrivateKey readPrivateKey(final String pem) throws IOException {
        return readPEMObjects(pem).stream()
                // ignore the other blocks, "openssl ecparam -genkey" writes "EC PARAMETERS" before the key for example
                .filter(object -> PEMType.fromBegin(object.beginMarker()) != null)
                .map(object -> switch (PEMType.fromBegin(object.beginMarker())) {
                    case PRIVATE_KEY_PKCS1 -> rsaPrivateKeyFromPKCS1(object.derBytes());
                    case PRIVATE_EC_KEY_SEC1 -> ecPrivateKeyFromSEC1(object.derBytes());
                    case PRIVATE_KEY_PKCS8 -> {
                        try {
                            yield rsaPrivateKeyFromPKCS8(object.derBytes());
                        } catch (final RuntimeException re) {
                            try {
                                yield ecPrivateKeyFromPKCS8(object.derBytes());
                            } catch (final RuntimeException re2) {
                                re.addSuppressed(re2);
                                throw re;
                            }
                        }
                    }
                })
                .filter(Objects::nonNull)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Invalid key: no supported private key found"));
    }

    private static PrivateKey rsaPrivateKeyFromPKCS8(final byte[] pkcs8) {
        try {
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
        } catch (final NoSuchAlgorithmException | InvalidKeySpecException e) {
            throw new IllegalStateException(e);
        }
    }

    private static PrivateKey rsaPrivateKeyFromPKCS1(final byte[] pkcs1) {
        try {
            return KeyFactory.getInstance("RSA").generatePrivate(newRSAPrivateCrtKeySpec(pkcs1));
        } catch (final IOException e) {
            throw new IllegalArgumentException(e);
        } catch (final NoSuchAlgorithmException | InvalidKeySpecException e) {
            throw new IllegalStateException(e);
        }
    }

    private static RSAPrivateCrtKeySpec newRSAPrivateCrtKeySpec(final byte[] keyInPkcs1) throws IOException {
        final var parser = new DerReader(keyInPkcs1);
        final var sequence = parser.read();
        if (sequence.type() != DerReader.SEQUENCE) {
            throw new IllegalArgumentException("Invalid DER: not a sequence");
        }

        final DerReader derReader = sequence.getParser();
        derReader.read(); // version
        return new RSAPrivateCrtKeySpec(
                derReader.read().getInteger(),
                derReader.read().getInteger(),
                derReader.read().getInteger(),
                derReader.read().getInteger(),
                derReader.read().getInteger(),
                derReader.read().getInteger(),
                derReader.read().getInteger(),
                derReader.read().getInteger());
    }

    // the JDK only reads PKCS#8 (RFC 5958) so wrap the SEC1 (RFC 5915) structure in a PrivateKeyInfo
    private static PrivateKey ecPrivateKeyFromSEC1(final byte[] sec1) {
        try {
            final var sequence = new DerReader(sec1).read();
            if (sequence.type() != DerReader.SEQUENCE) {
                throw new IllegalArgumentException("Invalid DER: not a sequence");
            }

            final var derReader = sequence.getParser();
            derReader.read(); // version
            if (derReader.read().type() == DerReader.SEQUENCE) { // algorithm and not the key: already PKCS#8 despite the marker
                return ecPrivateKeyFromPKCS8(sec1);
            }
            return ecPrivateKeyFromPKCS8(der(
                    DerReader.CONSTRUCTED | DerReader.SEQUENCE,
                    PKCS8_VERSION,
                    der(DerReader.CONSTRUCTED | DerReader.SEQUENCE, EC_PUBLIC_KEY_OID, readCurveOid(derReader)),
                    der(DerReader.OCTET_STRING, sec1)));
        } catch (final IOException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static byte[] readCurveOid(final DerReader derReader) throws IOException {
        while (derReader.hasNext()) {
            final var object = derReader.read();
            if (object.tag() == DerReader.EC_PARAMETERS) {
                final var curve = object.getParser().read();
                if (curve.tag() == DerReader.OBJECT_IDENTIFIER) {
                    return der(DerReader.OBJECT_IDENTIFIER, curve.value());
                }
                break; // explicit parameters, not supported by the JDK
            }
        }
        throw new IllegalArgumentException("Missing EC curve OID in SEC1 private key");
    }

    private static byte[] der(final int tag, final byte[]... contents) {
        final var value = new ByteArrayOutputStream();
        for (final var content : contents) {
            value.writeBytes(content);
        }

        final int length = value.size();
        final var out = new ByteArrayOutputStream();
        out.write(tag);
        if (length > 0xFF) {
            out.write(0x82);
            out.write(length >> 8);
        } else if (length > 0x7F) {
            out.write(0x81);
        }
        out.write(length);
        out.writeBytes(value.toByteArray());
        return out.toByteArray();
    }

    private static PrivateKey ecPrivateKeyFromPKCS8(final byte[] pkcs8) {
        try {
            return KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
        } catch (final InvalidKeySpecException | NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<PEMObject> readPEMObjects(final String pem) throws IOException {
        try (final var reader = new BufferedReader(new StringReader(pem))) {
            final var pemContents = new ArrayList<PEMObject>();
            boolean readingContent = false;
            String beginMarker = null;
            String endMarker = null;
            StringBuffer sb = null;
            String line;
            while ((line = reader.readLine()) != null) {
                if (readingContent) {
                    if (line.contains(endMarker)) {
                        pemContents.add(new PEMObject(beginMarker, Base64.getDecoder().decode(sb.toString())));
                        readingContent = false;
                    } else {
                        sb.append(line.trim());
                    }
                } else if (line.contains("-----BEGIN ")) {
                    readingContent = true;
                    beginMarker = line.trim();
                    endMarker = beginMarker.replace("BEGIN", "END");
                    sb = new StringBuffer();
                }
            }
            return pemContents;
        }
    }

    private record Asn1Object(int type, int length, byte[] value, int tag) {
        private boolean isConstructed() {
            return (tag & DerReader.CONSTRUCTED) == DerReader.CONSTRUCTED;
        }

        private DerReader getParser() throws IOException {
            if (!isConstructed()) {
                throw new IOException("Invalid DER: can't parse primitive entity");
            }

            return new DerReader(value);
        }

        private BigInteger getInteger() throws IOException {
            if (type != DerReader.INTEGER) {
                throw new IOException("Invalid DER: object is not integer");
            }

            return new BigInteger(value);
        }
    }

    private static class DerReader {
        private final static int CONSTRUCTED = 0x20;
        private final static int INTEGER = 0x02;
        private final static int OCTET_STRING = 0x04;
        private final static int OBJECT_IDENTIFIER = 0x06;
        private final static int SEQUENCE = 0x10;
        private final static int EC_PARAMETERS = 0xA0; // [0] in SEC1 ECPrivateKey

        private final InputStream in;

        private DerReader(final byte[] bytes) {
            in = new ByteArrayInputStream(bytes);
        }

        private boolean hasNext() throws IOException {
            return in.available() > 0;
        }

        private Asn1Object read() throws IOException {
            final int tag = in.read();
            if (tag == -1) {
                throw new IOException("Invalid DER: stream too short, missing tag");
            }

            final int length = length();
            final byte[] value = new byte[length];
            final int n = in.read(value);
            if (n < length) {
                throw new IOException("Invalid DER: stream too short, missing value");
            }
            return new Asn1Object(tag & 0x1F, length, value, tag);
        }

        private int length() throws IOException {
            final int i = in.read();
            if (i == -1) {
                throw new IOException("Invalid DER: length missing");
            }
            if ((i & ~0x7F) == 0) {
                return i;
            }
            final int num = i & 0x7F;
            if (i == 0xFF || num > 4) {
                throw new IOException("Invalid DER: length field too big (" + i + ")");
            }
            final byte[] bytes = new byte[num];
            final int n = in.read(bytes);
            if (n < num) {
                throw new IOException("Invalid DER: length too short");
            }
            return new BigInteger(1, bytes).intValue();
        }
    }

    private record PEMObject(String beginMarker, byte[] derBytes) {
    }

    private enum PEMType {
        PRIVATE_KEY_PKCS1("-----BEGIN RSA PRIVATE KEY-----"),
        PRIVATE_EC_KEY_SEC1("-----BEGIN EC PRIVATE KEY-----"),
        PRIVATE_KEY_PKCS8("-----BEGIN PRIVATE KEY-----");

        private final String beginMarker;

        PEMType(final String beginMarker) {
            this.beginMarker = beginMarker;
        }

        private static PEMType fromBegin(final String beginMarker) {
            return Stream.of(values())
                    .filter(it -> it.beginMarker.equalsIgnoreCase(beginMarker))
                    .findFirst()
                    .orElse(null);
        }
    }
}
