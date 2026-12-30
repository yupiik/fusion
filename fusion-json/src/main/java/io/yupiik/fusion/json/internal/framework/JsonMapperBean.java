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
package io.yupiik.fusion.json.internal.framework;

import io.yupiik.fusion.framework.api.Instance;
import io.yupiik.fusion.framework.api.RuntimeContainer;
import io.yupiik.fusion.framework.api.configuration.Configuration;
import io.yupiik.fusion.framework.api.container.FusionBean;
import io.yupiik.fusion.framework.api.container.Types;
import io.yupiik.fusion.framework.api.scope.ApplicationScoped;
import io.yupiik.fusion.json.JsonMapper;
import io.yupiik.fusion.json.internal.JsonMapperImpl;
import io.yupiik.fusion.json.serialization.JsonCodec;
import io.yupiik.fusion.json.spi.JsonNullHandler;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class JsonMapperBean implements FusionBean<JsonMapper> {
    private static final Type NULL_HANDLER = new Types.ParameterizedTypeImpl(Optional.class, JsonNullHandler.class);

    @Override
    public Type type() {
        return JsonMapper.class;
    }

    @Override
    public Class<?> scope() {
        return ApplicationScoped.class;
    }

    @Override
    @SuppressWarnings("rawtypes")
    public JsonMapper create(final RuntimeContainer container, final List<Instance<?>> dependents) {
        final var codecs = container.lookups(JsonCodec.class, i -> i.stream().map(it -> (JsonCodec<?>) it.instance()).toList());
        dependents.add(codecs);
        final var conf = container.lookup(Configuration.class);
        dependents.add(conf);
        final var nullHandler = container.<Optional<JsonNullHandler>>lookup(NULL_HANDLER);
        final var handler = nullHandler.instance();
        if (handler.isEmpty()) {
            nullHandler.close();
        } else {
            dependents.add(nullHandler);
        }
        return new JsonMapperImpl(new ArrayList<>(codecs.instance()), conf.instance(), null,
                handler.orElse(JsonNullHandler.DEFAULT));
    }

    @Override
    public void destroy(final RuntimeContainer container, final JsonMapper instance) {
        instance.close();
    }
}
