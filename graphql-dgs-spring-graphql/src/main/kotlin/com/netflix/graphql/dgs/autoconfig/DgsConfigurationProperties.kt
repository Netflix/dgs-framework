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

package com.netflix.graphql.dgs.autoconfig

import com.netflix.graphql.dgs.internal.DgsSchemaProvider.Companion.DEFAULT_SCHEMA_LOCATION
import graphql.validation.QueryComplexityLimits
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.bind.DefaultValue

/**
 * Configuration properties for DGS framework.
 */
@ConfigurationProperties(prefix = "dgs.graphql")
data class DgsConfigurationProperties(
    /** Location of the GraphQL schema files. */
    @DefaultValue(DEFAULT_SCHEMA_LOCATION) val schemaLocations: List<String>,
    @DefaultValue("true") val schemaWiringValidationEnabled: Boolean,
    @DefaultValue("false") val enableEntityFetcherCustomScalarParsing: Boolean,
    val preparsedDocumentProvider: DgsPreparsedDocumentProviderConfigurationProperties =
        DgsPreparsedDocumentProviderConfigurationProperties(),
    val introspection: DgsIntrospectionConfigurationProperties = DgsIntrospectionConfigurationProperties(),
    val strictMode: DgsStrictModeProperties = DgsStrictModeProperties(),
    val federation: DgsFederationProperties = DgsFederationProperties(),
    val queryComplexity: DgsQueryComplexityConfigurationProperties = DgsQueryComplexityConfigurationProperties(),
) {
    data class DgsPreparsedDocumentProviderConfigurationProperties(
        val enabled: Boolean = false,
        val maximumCacheSize: Long = 2000,
        /** How long cache entries are valid for since creation, replacement or last access, specified with an ISO-8601 duration string. **/
        val cacheValidityDuration: String = "PT1H",
    )

    data class DgsIntrospectionConfigurationProperties(
        /** Due to legacy reasons, SDL comments (i.e. # comments) are shown in introspection queries by default.
         * This property toggles that visibility. */
        val showSdlComments: Boolean = true,
    )

    data class DgsStrictModeProperties(
        val enabled: Boolean = true,
    )

    data class DgsFederationProperties(
        val enabled: Boolean = true,
    )

    /**
     * The query complexity limits graphql-java enforces during validation. graphql-java applies these on every
     * request whether you configure them or not; these properties are what make them visible and adjustable.
     *
     * The defaults are graphql-java's own, so leaving them alone changes nothing. They are compile-time constants
     * and so are fixed at the graphql-java version this release builds against rather than tracking a later one;
     * `QueryComplexityLimitsTest` fails if an upgrade moves either number. Note that once applied they take
     * precedence over [QueryComplexityLimits.setDefaultLimits]; set `enabled` to false to leave whatever
     * graphql-java resolves on its own in force.
     */
    data class DgsQueryComplexityConfigurationProperties(
        val enabled: Boolean = true,
        /** Maximum nesting of selections. Must be positive. */
        val maxDepth: Int = QueryComplexityLimits.DEFAULT_MAX_DEPTH,
        /** Maximum number of fields, counted after fragment expansion. Must be positive. */
        val maxFieldsCount: Int = QueryComplexityLimits.DEFAULT_MAX_FIELDS_COUNT,
    )
}
