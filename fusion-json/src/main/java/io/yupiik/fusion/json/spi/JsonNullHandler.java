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
package io.yupiik.fusion.json.spi;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;

/** Supplies the Java value for an explicit JSON null. Implementations must be safe to share across reads. */
@FunctionalInterface
public interface JsonNullHandler {
    /** Primitive zero values, empty optionals, and Java null otherwise. */
    JsonNullHandler DEFAULT = defaults();

    /**
     * @param type declared target type
     * @return the Java value to use; readers may reuse it for repeated nulls of the same type
     */
    Object nullValue(Type type);

    private static JsonNullHandler defaults() {
        // Float and Double do not generally cache boxed values.
        final Float zeroFloat = 0f;
        final Double zeroDouble = 0d;
        return type -> {
            if (type == boolean.class) {
                return false;
            }
            if (type == int.class) {
                return 0;
            }
            if (type == long.class) {
                return 0L;
            }
            if (type == float.class) {
                return zeroFloat;
            }
            if (type == double.class) {
                return zeroDouble;
            }
            if (type == byte.class) {
                return (byte) 0;
            }
            if (type == short.class) {
                return (short) 0;
            }
            if (type == char.class) {
                return '\0';
            }
            if (type == Optional.class || (type instanceof ParameterizedType pt && pt.getRawType() == Optional.class)) {
                return Optional.empty();
            }
            if (type == OptionalInt.class) {
                return OptionalInt.empty();
            }
            if (type == OptionalLong.class) {
                return OptionalLong.empty();
            }
            if (type == OptionalDouble.class) {
                return OptionalDouble.empty();
            }
            return null;
        };
    }
}
