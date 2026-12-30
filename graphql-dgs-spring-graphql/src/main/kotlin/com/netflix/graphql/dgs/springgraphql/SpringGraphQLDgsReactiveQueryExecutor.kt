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

package com.netflix.graphql.dgs.springgraphql

import com.jayway.jsonpath.DocumentContext
import com.jayway.jsonpath.JsonPath
import com.jayway.jsonpath.ParseContext
import com.jayway.jsonpath.TypeRef
import com.jayway.jsonpath.spi.mapper.MappingException
import com.netflix.graphql.dgs.exceptions.DgsQueryExecutionDataExtractionException
import com.netflix.graphql.dgs.exceptions.QueryException
import com.netflix.graphql.dgs.internal.DgsDataLoaderProvider
import com.netflix.graphql.dgs.json.DgsJsonMapper
import com.netflix.graphql.dgs.reactive.DgsReactiveQueryExecutor
import com.netflix.graphql.dgs.reactive.internal.DefaultDgsReactiveGraphQLContextBuilder
import com.netflix.graphql.dgs.reactive.internal.DgsReactiveRequestData
import graphql.ExecutionResult
import org.dataloader.DataLoaderRegistry
import org.intellij.lang.annotations.Language
import org.springframework.graphql.ExecutionGraphQlService
import org.springframework.graphql.support.DefaultExecutionGraphQlRequest
import org.springframework.http.HttpHeaders
import org.springframework.web.reactive.function.server.ServerRequest
import reactor.core.publisher.Mono

class SpringGraphQLDgsReactiveQueryExecutor(
    private val executionService: ExecutionGraphQlService,
    private val dgsContextBuilder: DefaultDgsReactiveGraphQLContextBuilder,
    private val dgsDataLoaderProvider: DgsDataLoaderProvider,
    private val dgsJsonMapper: DgsJsonMapper,
) : DgsReactiveQueryExecutor {
    private val parseContext: ParseContext = JsonPath.using(dgsJsonMapper.jsonPathConfiguration())

    override fun execute(
        @Language("graphql") query: String,
        variables: Map<String, Any>?,
        extensions: Map<String, Any>?,
        headers: HttpHeaders?,
        operationName: String?,
        serverRequest: ServerRequest?,
    ): Mono<ExecutionResult> =
        dgsContextBuilder
            .build(DgsReactiveRequestData(extensions.orEmpty(), headers, serverRequest))
            .flatMap { context ->
                val request =
                    DefaultExecutionGraphQlRequest(
                        query,
                        operationName,
                        variables,
                        extensions,
                        "",
                        null,
                    )

                // A ticker mode registry keeps rescheduling itself until it is closed, see SpringGraphQLDgsQueryExecutor.
                var dataLoaderRegistry: DataLoaderRegistry? = null
                request.configureExecutionInput { e, builder ->
                    val registry = dgsDataLoaderProvider.buildRegistryWithContextSupplier { e.graphQLContext }
                    dataLoaderRegistry = registry
                    builder
                        .graphQLContext(context)
                        .dataLoaderRegistry(registry)
                        .build()
                }

                executionService
                    .execute(request)
                    .doFinally { (dataLoaderRegistry as? AutoCloseable)?.close() }
            }.map { response ->
                response.executionResult
            }

    override fun <T : Any> executeAndExtractJsonPath(
        @Language("graphql") query: String,
        jsonPath: String,
        variables: Map<String, Any>?,
        serverRequest: ServerRequest?,
    ): Mono<T> = getJsonResult(query, variables, serverRequest).map { JsonPath.read(it, jsonPath) }

    override fun executeAndGetDocumentContext(
        @Language("graphql") query: String,
        variables: Map<String, Any>,
    ): Mono<DocumentContext> = getJsonResult(query, variables, null).map(parseContext::parse)

    override fun <T : Any> executeAndExtractJsonPathAsObject(
        @Language("graphql") query: String,
        jsonPath: String,
        variables: Map<String, Any>,
        clazz: Class<T>,
    ): Mono<T> =
        getJsonResult(query, variables, null)
            .map(parseContext::parse)
            .map {
                try {
                    it.read(jsonPath, clazz)
                } catch (ex: MappingException) {
                    throw DgsQueryExecutionDataExtractionException(ex, it.jsonString(), jsonPath, clazz)
                }
            }

    override fun <T : Any> executeAndExtractJsonPathAsObject(
        @Language("graphql") query: String,
        jsonPath: String,
        variables: Map<String, Any>,
        typeRef: TypeRef<T>,
    ): Mono<T> =
        getJsonResult(query, variables, null)
            .map(parseContext::parse)
            .map {
                try {
                    it.read(jsonPath, typeRef)
                } catch (ex: MappingException) {
                    throw DgsQueryExecutionDataExtractionException(ex, it.jsonString(), jsonPath, typeRef)
                }
            }

    private fun getJsonResult(
        @Language("graphql") query: String,
        variables: Map<String, Any>?,
        serverRequest: ServerRequest?,
    ): Mono<String> {
        val httpHeaders = serverRequest?.headers()?.asHttpHeaders()
        return execute(query, variables, null, httpHeaders, null, serverRequest).map { executionResult ->
            if (executionResult.errors.isNotEmpty()) {
                throw QueryException(executionResult.errors)
            }

            dgsJsonMapper.writeValueAsString(executionResult.toSpecification())
        }
    }
}
