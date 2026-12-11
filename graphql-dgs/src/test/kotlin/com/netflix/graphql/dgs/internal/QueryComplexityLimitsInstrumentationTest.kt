/*
 * Copyright 2025 Netflix, Inc.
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

package com.netflix.graphql.dgs.internal

import graphql.ExecutionInput
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters
import graphql.schema.GraphQLSchema
import graphql.validation.QueryComplexityLimits
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class QueryComplexityLimitsInstrumentationTest {
    private val schema = mockk<GraphQLSchema>()

    @AfterEach
    fun restoreDefaultLimits() {
        QueryComplexityLimits.setDefaultLimits(QueryComplexityLimits.DEFAULT)
    }

    @Test
    fun `applies both limits to the context`() {
        val limits = applyTo(QueryComplexityLimitsInstrumentation(maxDepth = 25, maxFieldsCount = 500))

        assertThat(limits?.maxDepth).isEqualTo(25)
        assertThat(limits?.maxFieldsCount).isEqualTo(500)
    }

    @Test
    fun `defaults to graphql-java's own limits`() {
        val limits = applyTo(QueryComplexityLimitsInstrumentation())

        assertThat(limits?.maxDepth).isEqualTo(QueryComplexityLimits.DEFAULT_MAX_DEPTH)
        assertThat(limits?.maxFieldsCount).isEqualTo(QueryComplexityLimits.DEFAULT_MAX_FIELDS_COUNT)
    }

    /**
     * [QueryComplexityLimits.newLimits] starts both values at [Int.MAX_VALUE], so building from it without
     * setting both explicitly would silently remove the limit that was not configured.
     */
    @Test
    fun `keeps the default field count when only the depth is configured`() {
        val limits = applyTo(QueryComplexityLimitsInstrumentation(maxDepth = 25))

        assertThat(limits?.maxDepth).isEqualTo(25)
        assertThat(limits?.maxFieldsCount).isEqualTo(QueryComplexityLimits.DEFAULT_MAX_FIELDS_COUNT)
    }

    @Test
    fun `keeps the default depth when only the field count is configured`() {
        val limits = applyTo(QueryComplexityLimitsInstrumentation(maxFieldsCount = 500))

        assertThat(limits?.maxDepth).isEqualTo(QueryComplexityLimits.DEFAULT_MAX_DEPTH)
        assertThat(limits?.maxFieldsCount).isEqualTo(500)
    }

    /**
     * The configured value is the application's answer, so a JVM-wide default set elsewhere does not change it.
     * Code that wants [QueryComplexityLimits.setDefaultLimits] to decide has to leave this instrumentation off.
     */
    @Test
    fun `ignores a globally overridden default`() {
        QueryComplexityLimits.setDefaultLimits(
            QueryComplexityLimits
                .newLimits()
                .maxDepth(7)
                .maxFieldsCount(70)
                .build(),
        )

        val limits = applyTo(QueryComplexityLimitsInstrumentation(maxFieldsCount = 500))

        assertThat(limits?.maxDepth).isEqualTo(QueryComplexityLimits.DEFAULT_MAX_DEPTH)
        assertThat(limits?.maxFieldsCount).isEqualTo(500)
    }

    @Test
    fun `leaves limits already present in the context alone`() {
        val explicit =
            QueryComplexityLimits
                .newLimits()
                .maxDepth(3)
                .maxFieldsCount(30)
                .build()
        val executionInput =
            ExecutionInput
                .newExecutionInput("{ __typename }")
                .graphQLContext { it.put(QueryComplexityLimits.KEY, explicit) }
                .build()

        val limits = applyTo(QueryComplexityLimitsInstrumentation(maxDepth = 25, maxFieldsCount = 500), executionInput)

        assertThat(limits).isSameAs(explicit)
    }

    @Test
    fun `rejects non-positive limits`() {
        assertThatThrownBy { QueryComplexityLimitsInstrumentation(maxDepth = 0) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("max-depth must be positive")

        assertThatThrownBy { QueryComplexityLimitsInstrumentation(maxFieldsCount = -1) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("max-fields-count must be positive")
    }

    private fun applyTo(
        instrumentation: QueryComplexityLimitsInstrumentation,
        executionInput: ExecutionInput = ExecutionInput.newExecutionInput("{ __typename }").build(),
    ): QueryComplexityLimits? {
        instrumentation.instrumentExecutionInput(
            executionInput,
            InstrumentationExecutionParameters(executionInput, schema),
            null,
        )
        return executionInput.graphQLContext.get(QueryComplexityLimits.KEY)
    }
}
