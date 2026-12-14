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

package com.netflix.graphql.dgs.context

import com.netflix.graphql.dgs.internal.DgsRequestData
import com.netflix.graphql.dgs.internal.DgsWebMvcRequestData
import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.execution.instrumentation.parameters.InstrumentationCreateStateParameters
import graphql.schema.DataFetcher
import graphql.schema.GraphQLSchema
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.reactivestreams.Publisher
import org.springframework.http.HttpHeaders
import reactor.core.publisher.Flux

class GraphQLContextContributorInstrumentationTest {
    private val schema: GraphQLSchema =
        SchemaGenerator().makeExecutableSchema(
            SchemaParser().parse(
                """
                type Query {
                    greeting: String
                }
                type Subscription {
                    events: String
                }
                """.trimIndent(),
            ),
            RuntimeWiring
                .newRuntimeWiring()
                .type("Query") { builder ->
                    builder.dataFetcher(
                        "greeting",
                        DataFetcher { env ->
                            env.graphQlContext.get<String>("contributed")
                        },
                    )
                }.type("Subscription") { builder ->
                    builder.dataFetcher(
                        "events",
                        DataFetcher<Publisher<String>> { env ->
                            val contributed = env.graphQlContext.get<String>("contributed")
                            Flux.just("event:$contributed")
                        },
                    )
                }.build(),
        )

    @Test
    fun `executes subscription when DgsContext is absent and contributors are registered`() {
        val capturedRequestData = mutableListOf<DgsRequestData?>()
        val contributor =
            GraphQLContextContributor { builder, extensions, requestData ->
                capturedRequestData += requestData
                builder.put("contributed", extensions?.get("traceHeader") ?: "none")
            }
        val graphQL =
            GraphQL
                .newGraphQL(schema)
                .instrumentation(GraphQLContextContributorInstrumentation(listOf(contributor)))
                .build()

        val executionInput =
            ExecutionInput
                .newExecutionInput()
                .query("subscription { events }")
                .extensions(mapOf("traceHeader" to "ft-v1"))
                .build()

        val result = graphQL.execute(executionInput)
        assertThat(result.errors).isEmpty()

        val publisher = result.getData<Publisher<ExecutionResult>>()!!
        val emitted = Flux.from(publisher).collectList().block()!!

        assertThat(emitted).hasSize(1)
        assertThat(emitted[0].getData<Map<String, String>>()).containsEntry("events", "event:ft-v1")
        assertThat(capturedRequestData).containsExactly(null)
    }

    @Test
    fun `passes requestData when DgsContext is present`() {
        val headers = HttpHeaders().apply { add("X-Test", "value") }
        val requestData = DgsWebMvcRequestData(headers = headers)
        val dgsContext = DgsContext(requestData = requestData)
        val contributor =
            GraphQLContextContributor { builder, _, data ->
                builder.put("contributed", data?.headers?.getFirst("X-Test") ?: "missing")
            }
        val graphQL =
            GraphQL
                .newGraphQL(schema)
                .instrumentation(GraphQLContextContributorInstrumentation(listOf(contributor)))
                .build()

        val executionInput =
            ExecutionInput
                .newExecutionInput()
                .query("{ greeting }")
                .graphQLContext(dgsContext)
                .build()

        val result = graphQL.execute(executionInput)

        assertThat(result.errors).isEmpty()
        assertThat(result.getData<Map<String, String>>()).containsEntry("greeting", "value")
    }

    @Test
    fun `skips when contributors list is empty`() {
        val instrumentation = GraphQLContextContributorInstrumentation(emptyList())
        val executionInput = ExecutionInput.newExecutionInput().query("{ greeting }").build()

        val state = instrumentation.createState(InstrumentationCreateStateParameters(schema, executionInput))

        assertThat(state).isNull()
        assertThat(executionInput.graphQLContext.get<Any>("contributed")).isNull()
    }
}
