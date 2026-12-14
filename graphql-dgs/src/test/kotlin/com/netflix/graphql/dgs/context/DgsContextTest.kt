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

import com.netflix.graphql.dgs.internal.DgsWebMvcRequestData
import graphql.GraphQLContext
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatIllegalArgumentException
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders

class DgsContextTest {
    @Test
    fun `fromOrNull returns null when DgsContext is absent`() {
        val graphQLContext = GraphQLContext.newContext().build()

        assertThat(DgsContext.fromOrNull(graphQLContext)).isNull()
    }

    @Test
    fun `fromOrNull returns DgsContext when present`() {
        val requestData = DgsWebMvcRequestData(headers = HttpHeaders())
        val dgsContext = DgsContext(customContext = "custom", requestData = requestData)
        val graphQLContext = GraphQLContext.newContext().apply { dgsContext.accept(this) }.build()

        val resolved = DgsContext.fromOrNull(graphQLContext)

        assertThat(resolved).isSameAs(dgsContext)
        assertThat(resolved?.customContext).isEqualTo("custom")
        assertThat(resolved?.requestData).isSameAs(requestData)
    }

    @Test
    fun `from throws IllegalArgumentException when DgsContext is absent`() {
        val graphQLContext = GraphQLContext.newContext().build()

        assertThatIllegalArgumentException().isThrownBy {
            DgsContext.from(graphQLContext)
        }
    }

    @Test
    fun `ReactiveDgsContext from returns null when DgsContext is absent`() {
        val graphQLContext = GraphQLContext.newContext().build()

        assertThat(ReactiveDgsContext.from(graphQLContext)).isNull()
    }

    @Test
    fun `ReactiveDgsContext from returns null when context is not ReactiveDgsContext`() {
        val dgsContext = DgsContext(customContext = "custom", requestData = null)
        val graphQLContext = GraphQLContext.newContext().apply { dgsContext.accept(this) }.build()

        assertThat(ReactiveDgsContext.from(graphQLContext)).isNull()
    }

    @Test
    fun `ReactiveDgsContext from returns ReactiveDgsContext when present`() {
        val reactiveContext = ReactiveDgsContext(customContext = "reactive", requestData = null)
        val graphQLContext = GraphQLContext.newContext().apply { reactiveContext.accept(this) }.build()

        assertThat(ReactiveDgsContext.from(graphQLContext)).isSameAs(reactiveContext)
    }
}
