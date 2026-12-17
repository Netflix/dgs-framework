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

package com.netflix.graphql.dgs.springgraphql.autoconfig

import com.netflix.graphql.dgs.DgsComponent
import com.netflix.graphql.dgs.DgsQuery
import com.netflix.graphql.dgs.DgsQueryExecutor
import com.netflix.graphql.dgs.autoconfig.DgsConfigurationProperties
import com.netflix.graphql.dgs.internal.QueryComplexityLimitsInstrumentation
import graphql.parser.Parser
import graphql.validation.QueryComplexityLimits
import graphql.validation.ValidationErrorType
import graphql.validation.Validator
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.InstanceOfAssertFactories.STRING
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.graphql.autoconfigure.GraphQlAutoConfiguration
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.ApplicationContext
import org.springframework.graphql.execution.GraphQlSource
import java.util.Locale

/**
 * graphql-java 26 enforces a maximum query depth and field count during validation whether you ask for it or not.
 * These tests drive the real DGS stack to show both limits firing on their defaults, and the
 * `dgs.graphql.query-complexity.*` properties moving them in either direction.
 */
class QueryComplexityLimitsTest {
    private val autoConfigurations =
        AutoConfigurations.of(
            DgsSpringGraphQLAutoConfiguration::class.java,
            GraphQlAutoConfiguration::class.java,
        )

    /**
     * Pinned deliberately. The DGS defaults are graphql-java's, so configuring nothing has to behave exactly as
     * graphql-java would on its own. If an upgrade moves either number this test says so rather than leaving an
     * application team to discover it.
     */
    @Test
    fun `the configured defaults are graphql-java's own`() {
        assertThat(QueryComplexityLimits.DEFAULT_MAX_DEPTH).isEqualTo(100)
        assertThat(QueryComplexityLimits.DEFAULT_MAX_FIELDS_COUNT).isEqualTo(100_000)

        contextRunner().run { context ->
            val configured = context.getBean(DgsConfigurationProperties::class.java).queryComplexity
            assertThat(configured.enabled).isTrue()
            assertThat(configured.maxDepth).isEqualTo(QueryComplexityLimits.DEFAULT_MAX_DEPTH)
            assertThat(configured.maxFieldsCount).isEqualTo(QueryComplexityLimits.DEFAULT_MAX_FIELDS_COUNT)
        }
    }

    @Test
    fun `the instrumentation is registered by default and can be turned off`() {
        contextRunner().run { context ->
            assertThat(context).hasSingleBean(QueryComplexityLimitsInstrumentation::class.java)
        }

        contextRunner("dgs.graphql.query-complexity.enabled=false").run { context ->
            assertThat(context).doesNotHaveBean(QueryComplexityLimitsInstrumentation::class.java)
        }
    }

    /**
     * Turning the instrumentation off hands the decision back to graphql-java, including anything a caller has
     * done with [QueryComplexityLimits.setDefaultLimits]. Left on, the configured values win.
     */
    @Test
    fun `the configured limits take precedence over globally set defaults`() {
        val original = QueryComplexityLimits.getDefaultLimits()
        val relaxedGlobally =
            QueryComplexityLimits
                .newLimits()
                .maxDepth(500)
                .maxFieldsCount(1_000_000)
                .build()
        try {
            QueryComplexityLimits.setDefaultLimits(relaxedGlobally)

            contextRunner().run { context ->
                assertThat(context.errorsFor(nestedQuery(depth = 150)))
                    .singleElement(STRING)
                    .contains("exceeds maximum allowed depth 100")
            }

            contextRunner("dgs.graphql.query-complexity.enabled=false").run { context ->
                assertThat(context.errorsFor(nestedQuery(depth = 150))).isEmpty()
            }
        } finally {
            QueryComplexityLimits.setDefaultLimits(original)
        }
    }

    @Test
    fun `a startup failure explains a non-positive limit`() {
        contextRunner("dgs.graphql.query-complexity.max-depth=0").run { context ->
            assertThat(context)
                .hasFailed()
                .failure
                .rootCause()
                .hasMessageContaining("max-depth must be positive")
        }
    }

    // ---- field count ------------------------------------------------------------------------------------------

    @Test
    fun `the default field count limit rejects a small document that expands past it`() {
        // Roughly a kilobyte of mutually nested fragments, 254,906 fields once expanded.
        assertThat(FRAGMENT_BOMB.length).isLessThan(1_500)

        contextRunner().run { context ->
            assertThat(context.errorsFor(FRAGMENT_BOMB))
                .singleElement(STRING)
                .contains("fields which exceeds maximum allowed 100,000")
        }
    }

    /**
     * One fan-out level shorter, 36,415 fields. Fragment reuse is not itself the problem, so the limit has to
     * leave a document of this shape alone.
     */
    @Test
    fun `the default field count limit accepts a fragment heavy document that stays under it`() {
        contextRunner().run { context ->
            assertThat(context.errorsFor(fragmentExpandedQuery(levels = 5, fanOut = 7))).isEmpty()
        }
    }

    @Test
    fun `raising the field count limit accepts the same document`() {
        contextRunner("dgs.graphql.query-complexity.max-fields-count=300000").run { context ->
            assertThat(context.errorsFor(FRAGMENT_BOMB)).isEmpty()
        }
    }

    @Test
    fun `lowering the field count limit rejects a document the default would accept`() {
        val query = "query { root { id child { id } } }"

        contextRunner().run { context ->
            assertThat(context.errorsFor(query)).isEmpty()
        }

        contextRunner("dgs.graphql.query-complexity.max-fields-count=3").run { context ->
            assertThat(context.errorsFor(query))
                .singleElement(STRING)
                .contains("fields which exceeds maximum allowed 3")
        }
    }

    // ---- depth ------------------------------------------------------------------------------------------------

    @Test
    fun `the default depth limit rejects a deeply nested document`() {
        contextRunner().run { context ->
            assertThat(context.errorsFor(nestedQuery(depth = 150)))
                .singleElement(STRING)
                .contains("exceeds maximum allowed depth 100")
        }
    }

    @Test
    fun `raising the depth limit accepts the same document`() {
        contextRunner("dgs.graphql.query-complexity.max-depth=200").run { context ->
            assertThat(context.errorsFor(nestedQuery(depth = 150))).isEmpty()
        }
    }

    @Test
    fun `lowering the depth limit rejects a document the default would accept`() {
        val query = nestedQuery(depth = 5)

        contextRunner().run { context ->
            assertThat(context.errorsFor(query)).isEmpty()
        }

        contextRunner("dgs.graphql.query-complexity.max-depth=3").run { context ->
            assertThat(context.errorsFor(query))
                .singleElement(STRING)
                .contains("exceeds maximum allowed depth 3")
        }
    }

    // ---- the two limits are independent -------------------------------------------------------------------------

    /**
     * `QueryComplexityLimits.newLimits()` starts both values at `Int.MAX_VALUE` rather than inheriting the defaults,
     * so configuring one limit must not quietly lift the other.
     */
    @Test
    fun `configuring only the depth leaves the default field count in force`() {
        contextRunner("dgs.graphql.query-complexity.max-depth=200").run { context ->
            assertThat(context.errorsFor(FRAGMENT_BOMB))
                .singleElement(STRING)
                .contains("fields which exceeds maximum allowed 100,000")
        }
    }

    @Test
    fun `configuring only the field count leaves the default depth in force`() {
        contextRunner("dgs.graphql.query-complexity.max-fields-count=300000").run { context ->
            assertThat(context.errorsFor(nestedQuery(depth = 150)))
                .singleElement(STRING)
                .contains("exceeds maximum allowed depth 100")
        }
    }

    // ---- scope --------------------------------------------------------------------------------------------------

    /**
     * graphql-java reads the context key on the execute path only, so this property does not reach a caller that
     * validates a document itself. Build-time checks over generated operations typically do exactly that, and have
     * to pass limits to the five argument `validateDocument` or move the JVM defaults instead.
     */
    @Test
    fun `the property does not reach code that validates a document directly`() {
        contextRunner("dgs.graphql.query-complexity.max-fields-count=300000").run { context ->
            val schema = context.getBean(GraphQlSource::class.java).schema()

            val ignoringTheProperty = Validator().validateDocument(schema, Parser.parse(FRAGMENT_BOMB), Locale.ENGLISH)
            assertThat(ignoringTheProperty.map { it.validationErrorType })
                .containsExactly(ValidationErrorType.MaxQueryFieldsExceeded)

            val passingLimitsExplicitly =
                Validator().validateDocument(
                    schema,
                    Parser.parse(FRAGMENT_BOMB),
                    { true },
                    Locale.ENGLISH,
                    QueryComplexityLimits
                        .newLimits()
                        .maxDepth(100)
                        .maxFieldsCount(300_000)
                        .build(),
                )
            assertThat(passingLimitsExplicitly).isEmpty()
        }
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    private fun contextRunner(vararg properties: String) =
        ApplicationContextRunner()
            .withConfiguration(autoConfigurations)
            .withUserConfiguration(TestApp::class.java)
            .withPropertyValues(
                "dgs.graphql.schema-locations=classpath:/query-complexity-limits-test.graphqls",
                *properties,
            )

    /**
     * Error messages rather than [graphql.validation.ValidationError] instances, because DGS's own
     * [com.netflix.graphql.dgs.internal.GraphQLJavaErrorInstrumentation] rewrites validation errors into
     * `TypedGraphQLError`, preserving the message. The message carries both which limit tripped and its value.
     */
    private fun ApplicationContext.errorsFor(query: String): List<String> =
        getBean(DgsQueryExecutor::class.java).execute(query).errors.map { it.message }

    @TestConfiguration
    open class TestApp {
        @DgsComponent
        open class RootDataFetcher {
            /**
             * Returning null keeps execution trivial for the documents that do pass validation, which is the only
             * part these tests care about.
             */
            @DgsQuery
            fun root(): Any? = null
        }
    }

    private companion object {
        /**
         * Mutually nested fragments multiply: the field count is measured after expansion, counting a fragment's
         * fields once per spread site. Six levels at a fan-out of seven expand to 254,906 fields from a document
         * small enough to pass review unnoticed.
         */
        val FRAGMENT_BOMB = fragmentExpandedQuery(levels = 6, fanOut = 7)

        fun fragmentExpandedQuery(
            levels: Int,
            fanOut: Int,
        ): String =
            buildString {
                append("query { root { ...F0 } }\n")
                repeat(levels) { level ->
                    append("fragment F$level on Node { ")
                    repeat(fanOut) { branch -> append("${'a' + branch}: child { ...F${level + 1} } ") }
                    append("}\n")
                }
                append("fragment F$levels on Node { id }\n")
            }

        fun nestedQuery(depth: Int): String {
            var selection = "id"
            repeat(depth - 1) { selection = "child { $selection }" }
            return "query { root { $selection } }"
        }
    }
}
