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

import com.netflix.graphql.dgs.internal.DgsSchemaProvider
import com.netflix.graphql.dgs.metrics.DgsMetrics.GqlMetric
import com.netflix.graphql.dgs.metrics.DgsMetrics.GqlTag
import com.netflix.graphql.dgs.metrics.micrometer.tagging.DgsGraphQLMetricsTagsProvider
import com.netflix.graphql.dgs.metrics.micrometer.utils.QuerySignatureRepository
import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.ExecutionResultImpl
import graphql.execution.DataFetcherResult
import graphql.execution.ExecutionStepInfo
import graphql.execution.MergedField
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters
import graphql.language.Field
import graphql.language.OperationDefinition.Operation
import graphql.schema.DataFetchingEnvironment
import graphql.schema.GraphQLObjectType
import io.micrometer.core.instrument.Tag
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.Test
import org.springframework.boot.data.metrics.AutoTimer
import java.util.Optional
import java.util.concurrent.CompletableFuture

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
    fun `state caches computed tags across repeated calls`() {
        val registry = SimpleMeterRegistry()
        val limitedTagMetricResolver =
            spyk(
                object : LimitedTagMetricResolver {
                    override fun tag(
                        key: String,
                        value: String,
                    ): Optional<Tag> = Optional.of(Tag.of(key, value))
                },
            )
        val state =
            DgsGraphQLMetricsInstrumentation.MetricsInstrumentationState(registry, limitedTagMetricResolver).apply {
                queryComplexityValue = 10
                operationValue = Operation.QUERY
                operationNameValue = "myOp"
                querySignatureValue = QuerySignatureRepository.QuerySignature("sig", "hash1")
                queryTypeValue = DgsGraphQLMetricsInstrumentation.PersistedQueryType.APQ.name
            }

        val first = state.tags()
        val second = state.tags()

        assertThat(second).isSameAs(first)
        assertThat(first).containsExactly(
            Tag.of(GqlTag.QUERY_COMPLEXITY.key, "10"),
            Tag.of(GqlTag.OPERATION.key, "QUERY"),
            Tag.of(GqlTag.OPERATION_NAME.key, "myOp"),
            Tag.of(GqlTag.QUERY_SIG_HASH.key, "hash1"),
            Tag.of(GqlTag.PERSISTED_QUERY_TYPE.key, "APQ"),
        )
        verify(exactly = 1) { limitedTagMetricResolver.tags(GqlTag.OPERATION_NAME.key, "myOp") }
        verify(exactly = 1) { limitedTagMetricResolver.tags(GqlTag.QUERY_SIG_HASH.key, "hash1") }
    }

    @Test
    fun `state invalidates cached tags when any backing property changes`() {
        val registry = SimpleMeterRegistry()
        val limitedTagMetricResolver =
            object : LimitedTagMetricResolver {
                override fun tag(
                    key: String,
                    value: String,
                ): Optional<Tag> = Optional.of(Tag.of(key, value))
            }
        val state = DgsGraphQLMetricsInstrumentation.MetricsInstrumentationState(registry, limitedTagMetricResolver)

        val initialTags = state.tags()
        assertThat(initialTags).containsExactly(
            Tag.of(GqlTag.QUERY_COMPLEXITY.key, "none"),
            Tag.of(GqlTag.OPERATION.key, "none"),
            Tag.of(GqlTag.OPERATION_NAME.key, "anonymous"),
            Tag.of(GqlTag.QUERY_SIG_HASH.key, "none"),
            Tag.of(GqlTag.PERSISTED_QUERY_TYPE.key, "NOT_APQ"),
        )

        state.queryComplexityValue = 25
        val afterComplexity = state.tags()
        assertThat(afterComplexity).isNotSameAs(initialTags)
        assertThat(afterComplexity).contains(Tag.of(GqlTag.QUERY_COMPLEXITY.key, "25"))

        state.operationValue = Operation.MUTATION
        val afterOperation = state.tags()
        assertThat(afterOperation).isNotSameAs(afterComplexity)
        assertThat(afterOperation).contains(Tag.of(GqlTag.OPERATION.key, "MUTATION"))

        state.operationNameValue = "createItem"
        val afterOperationName = state.tags()
        assertThat(afterOperationName).isNotSameAs(afterOperation)
        assertThat(afterOperationName).contains(Tag.of(GqlTag.OPERATION_NAME.key, "createItem"))

        state.querySignatureValue = QuerySignatureRepository.QuerySignature("sig", "abc123")
        val afterQuerySignature = state.tags()
        assertThat(afterQuerySignature).isNotSameAs(afterOperationName)
        assertThat(afterQuerySignature).contains(Tag.of(GqlTag.QUERY_SIG_HASH.key, "abc123"))

        state.queryTypeValue = DgsGraphQLMetricsInstrumentation.PersistedQueryType.FULL_APQ.name
        val afterQueryType = state.tags()
        assertThat(afterQueryType).isNotSameAs(afterQuerySignature)
        assertThat(afterQueryType).containsExactly(
            Tag.of(GqlTag.QUERY_COMPLEXITY.key, "25"),
            Tag.of(GqlTag.OPERATION.key, "MUTATION"),
            Tag.of(GqlTag.OPERATION_NAME.key, "createItem"),
            Tag.of(GqlTag.QUERY_SIG_HASH.key, "abc123"),
            Tag.of(GqlTag.PERSISTED_QUERY_TYPE.key, "FULL_APQ"),
        )
        assertThat(state.tags()).isSameAs(afterQueryType)
    }

    @Test
    fun `beginFieldFetching captures contextual tags on calling thread and emits expected resolver and query tags`() {
        val registry = SimpleMeterRegistry()
        val limitedTagMetricResolver =
            spyk(
                object : LimitedTagMetricResolver {
                    override fun tag(
                        key: String,
                        value: String,
                    ): Optional<Tag> = Optional.of(Tag.of(key, value))
                },
            )
        val schemaProvider =
            mockk<DgsSchemaProvider> {
                every { isFieldMetricsInstrumentationEnabled(any()) } returns true
            }
        val contextualTagHolder = ThreadLocal<String>()
        val tagsProvider =
            object : DgsGraphQLMetricsTagsProvider {
                override fun getContextualTags(): Iterable<Tag> =
                    contextualTagHolder.get()?.let { listOf(Tag.of("contextual-tag", it)) } ?: emptyList()

                override fun getExecutionTags(
                    state: DgsGraphQLMetricsInstrumentation.MetricsInstrumentationState,
                    parameters: InstrumentationExecutionParameters,
                    result: ExecutionResult,
                    exception: Throwable?,
                ): Iterable<Tag> = listOf(Tag.of("execution-tag", "exec"), Tag.of("outcome", "success"))

                override fun getFieldFetchTags(
                    state: DgsGraphQLMetricsInstrumentation.MetricsInstrumentationState,
                    parameters: InstrumentationFieldFetchParameters,
                    exception: Throwable?,
                ): Iterable<Tag> = listOf(Tag.of("field-fetch-tag", "ff"))

                override fun getFieldFetchDataFetcherResultTags(
                    state: DgsGraphQLMetricsInstrumentation.MetricsInstrumentationState,
                    parameters: InstrumentationFieldFetchParameters,
                    dataFetcherResult: DataFetcherResult<*>?,
                ): Iterable<Tag> = listOf(Tag.of("outcome", "success"))
            }
        val instrumentation =
            DgsGraphQLMetricsInstrumentation(
                schemaProvider = schemaProvider,
                registrySupplier = DgsMeterRegistrySupplier { registry },
                tagsProvider = tagsProvider,
                properties = DgsGraphQLMetricsProperties(),
                limitedTagMetricResolver = limitedTagMetricResolver,
                autoTimer = AutoTimer.ENABLED,
            )
        val state = DgsGraphQLMetricsInstrumentation.MetricsInstrumentationState(registry, limitedTagMetricResolver)
        val executionInput =
            ExecutionInput
                .newExecutionInput("{ alpha beta }")
                .operationName("fetchBoth")
                .build()
        val executionParams =
            mockk<InstrumentationExecutionParameters> {
                every { this@mockk.executionInput } returns executionInput
                every { operation } returns "fetchBoth"
            }

        val executionContext = instrumentation.beginExecution(executionParams, state)
        state.operationValue = Operation.QUERY
        state.queryComplexityValue = 5
        state.querySignatureValue = QuerySignatureRepository.QuerySignature("sig", "sig-hash")

        val alphaParams = fieldFetchParameters("Query", "alpha")
        val betaParams = fieldFetchParameters("Query", "beta")

        contextualTagHolder.set("request-thread")
        val alphaContext: FieldFetchingInstrumentationContext
        val betaContext: FieldFetchingInstrumentationContext
        try {
            alphaContext = instrumentation.beginFieldFetching(alphaParams, state)!!
            betaContext = instrumentation.beginFieldFetching(betaParams, state)!!
        } finally {
            contextualTagHolder.remove()
        }

        alphaContext.onDispatched()
        betaContext.onDispatched()

        CompletableFuture
            .runAsync {
                alphaContext.onCompleted("a", null)
                betaContext.onCompleted("b", null)
            }.join()

        contextualTagHolder.set("request-thread")
        try {
            executionContext.onCompleted(ExecutionResultImpl.newExecutionResult().build(), null)
        } finally {
            contextualTagHolder.remove()
        }

        val expectedOperationTags =
            listOf(
                Tag.of("contextual-tag", "request-thread"),
                Tag.of(GqlTag.OPERATION.key, "QUERY"),
                Tag.of(GqlTag.OPERATION_NAME.key, "fetchBoth"),
                Tag.of(GqlTag.QUERY_COMPLEXITY.key, "5"),
                Tag.of(GqlTag.QUERY_SIG_HASH.key, "sig-hash"),
                Tag.of(GqlTag.PERSISTED_QUERY_TYPE.key, "NOT_APQ"),
                Tag.of("outcome", "success"),
            )

        val queryTimer = registry.find(GqlMetric.QUERY.key).timer()
        assertThat(queryTimer).isNotNull
        assertThat(queryTimer!!.id.tags)
            .containsExactlyInAnyOrderElementsOf(expectedOperationTags + Tag.of("execution-tag", "exec"))

        val alphaTimer = registry.find(GqlMetric.RESOLVER.key).tag(GqlTag.FIELD.key, "Query.alpha").timer()
        assertThat(alphaTimer).isNotNull
        assertThat(alphaTimer!!.id.tags)
            .containsExactlyInAnyOrderElementsOf(
                expectedOperationTags + Tag.of(GqlTag.FIELD.key, "Query.alpha") + Tag.of("field-fetch-tag", "ff"),
            )

        val betaTimer = registry.find(GqlMetric.RESOLVER.key).tag(GqlTag.FIELD.key, "Query.beta").timer()
        assertThat(betaTimer).isNotNull
        assertThat(betaTimer!!.id.tags)
            .containsExactlyInAnyOrderElementsOf(
                expectedOperationTags + Tag.of(GqlTag.FIELD.key, "Query.beta") + Tag.of("field-fetch-tag", "ff"),
            )

        verify(exactly = 1) { limitedTagMetricResolver.tags(GqlTag.OPERATION_NAME.key, "fetchBoth") }
        verify(exactly = 1) { limitedTagMetricResolver.tags(GqlTag.QUERY_SIG_HASH.key, "sig-hash") }
    }

    private fun fieldFetchParameters(
        parentTypeName: String,
        fieldName: String,
    ): InstrumentationFieldFetchParameters {
        val parentType = GraphQLObjectType.newObject().name(parentTypeName).build()
        val parentStep = mockk<ExecutionStepInfo> { every { type } returns parentType }
        val stepInfo =
            mockk<ExecutionStepInfo> {
                every { field } returns MergedField.newMergedField(Field.newField(fieldName).build()).build()
                every { parent } returns parentStep
            }
        val env = mockk<DataFetchingEnvironment> { every { executionStepInfo } returns stepInfo }
        return InstrumentationFieldFetchParameters(mockk(), { env }, mockk(), false)
    }
}
