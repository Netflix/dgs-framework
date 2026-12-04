/*
 * Copyright 2026 Netflix, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.netflix.graphql.dgs.metrics.micrometer

import com.netflix.graphql.dgs.internal.DgsSchemaProvider
import com.netflix.graphql.dgs.metrics.micrometer.tagging.DgsGraphQLMetricsTagsProvider
import graphql.execution.ExecutionContext
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters
import graphql.schema.DataFetcher
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.boot.data.metrics.AutoTimer
import java.util.Optional

internal class DgsGraphQLMetricsInstrumentationResolverGuardTest {
    private val registry = SimpleMeterRegistry()
    private val limitedTagMetricResolver = mockk<LimitedTagMetricResolver>()

    private fun instrumentation(resolverEnabled: Boolean): DgsGraphQLMetricsInstrumentation =
        DgsGraphQLMetricsInstrumentation(
            schemaProvider = mockk<DgsSchemaProvider>(),
            registrySupplier = DgsMeterRegistrySupplier { registry },
            tagsProvider = mockk<DgsGraphQLMetricsTagsProvider>(),
            properties =
                DgsGraphQLMetricsProperties(
                    resolver = DgsGraphQLMetricsProperties.ResolverMetricProperties(enabled = resolverEnabled),
                ),
            limitedTagMetricResolver = limitedTagMetricResolver,
            optQuerySignatureRepository = Optional.empty(),
            autoTimer = AutoTimer.DISABLED,
        )

    private fun state() = DgsGraphQLMetricsInstrumentation.MetricsInstrumentationState(registry, limitedTagMetricResolver)

    private fun throwingStepParameters(): InstrumentationFieldFetchParameters =
        InstrumentationFieldFetchParameters(
            mockk<ExecutionContext>(),
            { throw AssertionError("the fetch hook materialized the field environment") },
            null,
            false,
        )

    @Test
    fun `disabled resolver timers return the fetcher before the tag lookup reads the execution step`() {
        val fetcher = DataFetcher { "untouched" }
        val instrumented =
            instrumentation(resolverEnabled = false)
                .instrumentDataFetcher(fetcher, throwingStepParameters(), state())

        assertThat(instrumented).isSameAs(fetcher)
    }

    @Test
    fun `enabled resolver timers still resolve the execution step for the resolver tag`() {
        val fetcher = DataFetcher { "untouched" }

        assertThatThrownBy {
            instrumentation(resolverEnabled = true)
                .instrumentDataFetcher(fetcher, throwingStepParameters(), state())
        }.isInstanceOf(AssertionError::class.java)
            .hasMessageContaining("materialized the field environment")
    }
}
