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

package com.netflix.graphql.dgs.springgraphql

import com.netflix.graphql.dgs.internal.DgsDataLoaderProvider
import com.netflix.graphql.dgs.internal.Jackson3DgsJsonMapper
import com.netflix.graphql.dgs.reactive.internal.DefaultDgsReactiveGraphQLContextBuilder
import graphql.GraphQLContext
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.dataloader.registries.ScheduledDataLoaderRegistry
import org.junit.jupiter.api.Test
import org.springframework.graphql.ExecutionGraphQlRequest
import org.springframework.graphql.ExecutionGraphQlResponse
import org.springframework.graphql.ExecutionGraphQlService
import reactor.core.publisher.Mono
import java.util.function.Supplier

class SpringGraphQLDgsReactiveQueryExecutorTest {
    private val registries = mutableListOf<ScheduledDataLoaderRegistry>()
    private val contextSuppliers = mutableListOf<Supplier<GraphQLContext>>()

    private val dataLoaderProvider =
        mockk<DgsDataLoaderProvider> {
            every { buildRegistryWithContextSupplier(capture(contextSuppliers)) } answers {
                mockk<ScheduledDataLoaderRegistry>(relaxed = true).also { registries += it }
            }
        }

    /**
     * A ticker mode registry reschedules itself until it is closed, so failing to close it leaks a
     * task on the shared scheduled executor for every executed query.
     */
    @Test
    fun `closes the data loader registry once the query completes`() {
        val queryExecutor = queryExecutor { request -> Mono.just(responseFor(request)) }

        queryExecutor.execute("{ __typename }").block()

        assertThat(registries).hasSize(1)
        verify(exactly = 1) { registries.single().close() }
    }

    @Test
    fun `closes the data loader registry when execution fails`() {
        val queryExecutor =
            queryExecutor { request ->
                request.toExecutionInput()
                Mono.error(RuntimeException("boom"))
            }

        assertThatThrownBy { queryExecutor.execute("{ __typename }").block() }.hasMessage("boom")

        assertThat(registries).hasSize(1)
        verify(exactly = 1) { registries.single().close() }
    }

    @Test
    fun `builds and closes a data loader registry for each subscription`() {
        val queryExecutor = queryExecutor { request -> Mono.just(responseFor(request)) }
        val result = queryExecutor.execute("{ __typename }")

        result.block()
        result.block()

        assertThat(registries).hasSize(2)
        registries.forEach { registry -> verify(exactly = 1) { registry.close() } }
    }

    @Test
    fun `data loaders get the GraphQL context of the executed query`() {
        lateinit var executionContext: GraphQLContext
        val queryExecutor =
            queryExecutor { request ->
                executionContext = request.toExecutionInput().graphQLContext
                Mono.just(mockk<ExecutionGraphQlResponse>(relaxed = true))
            }

        queryExecutor.execute("{ __typename }").block()

        assertThat(contextSuppliers.single().get()).isSameAs(executionContext)
    }

    private fun queryExecutor(executionService: ExecutionGraphQlService): SpringGraphQLDgsReactiveQueryExecutor =
        SpringGraphQLDgsReactiveQueryExecutor(
            executionService = executionService,
            dgsContextBuilder = DefaultDgsReactiveGraphQLContextBuilder(),
            dgsDataLoaderProvider = dataLoaderProvider,
            dgsJsonMapper = Jackson3DgsJsonMapper(),
        )

    private fun responseFor(request: ExecutionGraphQlRequest): ExecutionGraphQlResponse {
        // Building the execution input is what applies the configurer that creates the registry.
        request.toExecutionInput()
        return mockk(relaxed = true)
    }
}
