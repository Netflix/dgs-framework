/*
 * Copyright 2026 Netflix, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.netflix.graphql.dgs.metrics.micrometer

import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.Test
import org.springframework.boot.data.metrics.AutoTimer

internal class DgsGraphQLMetricsInstrumentationTest {
    @Test
    fun `disabled resolver timers leave the field environment lazy`() {
        val registry = SimpleMeterRegistry()
        val limitedTagMetricResolver = mockk<LimitedTagMetricResolver>()
        val instrumentation =
            DgsGraphQLMetricsInstrumentation(
                schemaProvider = mockk(),
                registrySupplier = DgsMeterRegistrySupplier { registry },
                tagsProvider = mockk(),
                properties =
                    DgsGraphQLMetricsProperties(
                        resolver = DgsGraphQLMetricsProperties.ResolverMetricProperties(enabled = false),
                    ),
                limitedTagMetricResolver = limitedTagMetricResolver,
                autoTimer = AutoTimer.DISABLED,
            )
        val state = DgsGraphQLMetricsInstrumentation.MetricsInstrumentationState(registry, limitedTagMetricResolver)
        val parameters =
            InstrumentationFieldFetchParameters(
                mockk(),
                { throw AssertionError("resolver metrics built the field environment") },
                mockk(),
                false,
            )

        assertThatCode {
            instrumentation.beginFieldFetching(parameters, state)
        }.doesNotThrowAnyException()
    }

    @Test
    fun `trivial data fetchers leave the field environment lazy and skip instrumentation`() {
        val registry = SimpleMeterRegistry()
        val limitedTagMetricResolver = mockk<LimitedTagMetricResolver>()
        val instrumentation =
            DgsGraphQLMetricsInstrumentation(
                schemaProvider = mockk(),
                registrySupplier = DgsMeterRegistrySupplier { registry },
                tagsProvider = mockk(),
                properties = DgsGraphQLMetricsProperties(),
                limitedTagMetricResolver = limitedTagMetricResolver,
                autoTimer = AutoTimer.DISABLED,
            )
        val state = DgsGraphQLMetricsInstrumentation.MetricsInstrumentationState(registry, limitedTagMetricResolver)
        val parameters =
            InstrumentationFieldFetchParameters(
                mockk(),
                { throw AssertionError("resolver metrics built the field environment") },
                mockk(),
                true,
            )

        val context = instrumentation.beginFieldFetching(parameters, state)
        context?.onDispatched()
        context?.onCompleted(null, null)

        assertThat(registry.meters).isEmpty()
    }

    @Test
    fun `introspection queries leave the field environment lazy and skip instrumentation`() {
        val registry = SimpleMeterRegistry()
        val limitedTagMetricResolver = mockk<LimitedTagMetricResolver>()
        val instrumentation =
            DgsGraphQLMetricsInstrumentation(
                schemaProvider = mockk(),
                registrySupplier = DgsMeterRegistrySupplier { registry },
                tagsProvider = mockk(),
                properties = DgsGraphQLMetricsProperties(),
                limitedTagMetricResolver = limitedTagMetricResolver,
                autoTimer = AutoTimer.DISABLED,
            )
        val state =
            DgsGraphQLMetricsInstrumentation.MetricsInstrumentationState(registry, limitedTagMetricResolver).apply {
                isIntrospectionQuery = true
            }
        val parameters =
            InstrumentationFieldFetchParameters(
                mockk(),
                { throw AssertionError("resolver metrics built the field environment") },
                mockk(),
                false,
            )

        val context = instrumentation.beginFieldFetching(parameters, state)
        context?.onDispatched()
        context?.onCompleted(null, null)

        assertThat(registry.meters).isEmpty()
    }
}
