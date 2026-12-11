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
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters
import graphql.validation.QueryComplexityLimits

/**
 * Applies the configured [QueryComplexityLimits] to every execution by putting them in the [graphql.GraphQLContext],
 * which is where graphql-java reads them from during validation.
 *
 * graphql-java 26 enforces a maximum query depth ([QueryComplexityLimits.DEFAULT_MAX_DEPTH]) and a maximum field
 * count ([QueryComplexityLimits.DEFAULT_MAX_FIELDS_COUNT]) during validation, always on and with no opt-in.
 * Violations surface as [graphql.validation.ValidationErrorType.MaxQueryDepthExceeded] and
 * [graphql.validation.ValidationErrorType.MaxQueryFieldsExceeded], and reject the operation before it executes.
 *
 * The field count is measured *after* fragment expansion, counting the fields of a fragment once per spread site.
 * Mutually nested fragments therefore multiply, and a document of well under a kilobyte can expand past the default
 * of 100,000 fields. Code generated operations that reuse fragments are the common way to hit this.
 *
 * The defaults here are graphql-java's own, so an application that configures nothing behaves exactly as it would
 * without this instrumentation. What it buys is a named place to raise or lower the limits, and a value that is
 * visible in configuration rather than buried in a library constant.
 *
 * Precedence, from strongest:
 *  1. limits already in the request's [graphql.GraphQLContext], which are left untouched;
 *  2. the values given here;
 *  3. [QueryComplexityLimits.setDefaultLimits], which this instrumentation overrides once registered.
 *
 * Note that this limit is deliberately uniform for the whole application rather than per request. graphql-java runs
 * validation inside the [graphql.execution.preparsed.PreparsedDocumentProvider] compute function and caches the
 * resulting validation errors alongside the document, so with a document cache enabled the limits of whichever
 * request populated the cache entry would decide the verdict for every later request.
 *
 * Note too the scope: graphql-java reads the context key on the `GraphQL.execute` path only. Code that validates a
 * document directly — `new Validator().validateDocument(schema, document, locale)` or
 * `ParseAndValidate.parseAndValidate(schema, executionInput)`, as build-time checks over generated operations tend
 * to — always uses the JVM-wide defaults and is unaffected by this instrumentation. Such a caller has to pass its
 * own limits to the five argument `Validator.validateDocument`, or change the defaults with
 * [QueryComplexityLimits.setDefaultLimits].
 *
 * @param maxDepth maximum nesting of selections
 * @param maxFieldsCount maximum number of fields after fragment expansion
 */
class QueryComplexityLimitsInstrumentation(
    maxDepth: Int = QueryComplexityLimits.DEFAULT_MAX_DEPTH,
    maxFieldsCount: Int = QueryComplexityLimits.DEFAULT_MAX_FIELDS_COUNT,
) : SimplePerformantInstrumentation() {
    /**
     * Built once, because the value is the same for every request. Both limits are always set explicitly:
     * [QueryComplexityLimits.newLimits] starts them at [Int.MAX_VALUE] rather than inheriting the defaults, so
     * leaving one off the builder would remove that limit rather than keep it.
     */
    private val limits: QueryComplexityLimits

    init {
        require(maxDepth > 0) { "dgs.graphql.query-complexity.max-depth must be positive, but was $maxDepth" }
        require(maxFieldsCount > 0) {
            "dgs.graphql.query-complexity.max-fields-count must be positive, but was $maxFieldsCount"
        }
        limits =
            QueryComplexityLimits
                .newLimits()
                .maxDepth(maxDepth)
                .maxFieldsCount(maxFieldsCount)
                .build()
    }

    override fun instrumentExecutionInput(
        executionInput: ExecutionInput,
        parameters: InstrumentationExecutionParameters,
        state: InstrumentationState?,
    ): ExecutionInput {
        val context = executionInput.graphQLContext
        if (!context.hasKey(QueryComplexityLimits.KEY)) {
            context.put(QueryComplexityLimits.KEY, limits)
        }
        return executionInput
    }
}
