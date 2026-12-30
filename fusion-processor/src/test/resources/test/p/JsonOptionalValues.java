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
package test.p;

import io.yupiik.fusion.framework.build.api.json.JsonModel;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;

@JsonModel
public record JsonOptionalValues(
        Optional<String> text, OptionalInt count, OptionalLong total, OptionalDouble ratio,
        Optional<Nested> nested, Optional<Choice> choice, Optional<List<Nested>> models,
        List<Optional<String>> labels, Map<String, OptionalInt> counts) {
    @JsonModel
    public record Nested(String id) {
    }

    @JsonModel
    public enum Choice {
        FIRST, SECOND
    }
}
