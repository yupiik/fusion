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
package io.yupiik.fusion.documentation.clisample.included;

import io.yupiik.fusion.framework.build.api.cli.Command;
import io.yupiik.fusion.framework.build.api.configuration.Property;
import io.yupiik.fusion.framework.build.api.configuration.RootConfiguration;

@Command(name = "included", description = "Command in the filtered package.")
public class IncludedCommand implements Runnable {
    private final Conf conf;

    public IncludedCommand(final Conf conf) {
        this.conf = conf;
    }

    @Override
    public void run() {
        // no-op, only documented
    }

    @RootConfiguration("included")
    public record Conf(@Property(documentation = "The name.") String name) {
    }
}
