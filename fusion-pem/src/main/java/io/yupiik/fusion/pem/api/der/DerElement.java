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
package io.yupiik.fusion.pem.api.der;

/**
 * A DER element.
 *
 * @param tag   the raw tag, see {@link DerTag}.
 * @param value the raw value, without the tag and length.
 */
public record DerElement(int tag, byte[] value) {
    /**
     * @return a reader on the nested elements, only makes sense for constructed elements like the sequences.
     */
    public DerReader content() {
        return new DerReader(value);
    }
}
