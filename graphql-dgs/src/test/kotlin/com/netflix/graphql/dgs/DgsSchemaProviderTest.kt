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

package com.netflix.graphql.dgs

import com.netflix.graphql.dgs.exceptions.DataFetcherInputArgumentSchemaMismatchException
import com.netflix.graphql.dgs.exceptions.DataFetcherSchemaMismatchException
import com.netflix.graphql.dgs.exceptions.InvalidDgsConfigurationException
import com.netflix.graphql.dgs.exceptions.InvalidTypeResolverException
import com.netflix.graphql.dgs.exceptions.NoSchemaFoundException
import com.netflix.graphql.dgs.internal.DataFetcherResultProcessor
import com.netflix.graphql.dgs.internal.DefaultInputObjectMapper
import com.netflix.graphql.dgs.internal.DgsSchemaProvider
import com.netflix.graphql.dgs.internal.kotlin.test.Show
import com.netflix.graphql.dgs.internal.kotlin.test.Video
import com.netflix.graphql.dgs.internal.method.DataFetchingEnvironmentArgumentResolver
import com.netflix.graphql.dgs.internal.method.InputArgumentResolver
import com.netflix.graphql.dgs.internal.method.MethodDataFetcherFactory
import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.language.FieldDefinition
import graphql.language.InputValueDefinition
import graphql.language.ObjectTypeExtensionDefinition
import graphql.language.TypeName
import graphql.schema.DataFetcher
import graphql.schema.FieldCoordinates
import graphql.schema.GraphQLCodeRegistry
import graphql.schema.GraphQLScalarType
import graphql.schema.TypeResolver
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import graphql.schema.idl.errors.StrictModeWiringException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatNoException
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.dataloader.BatchLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.fail
import org.junit.jupiter.api.io.TempDir
import org.reactivestreams.Publisher
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import reactor.core.publisher.Flux
import reactor.test.StepVerifier
import java.nio.file.Files
import java.nio.file.Path
import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.function.Consumer
import kotlin.io.path.createTempFile
import kotlin.reflect.KClass
import kotlin.reflect.full.hasAnnotation

@Suppress("GraphQLUnresolvedReference")
internal class DgsSchemaProviderTest {
    private val contextRunner = ApplicationContextRunner()

    data class MovieSearch(
        val title: String,
        val length: Int,
    )

    data class SeriesSearch(
        val name: String,
        val episodes: Int,
    )

    private fun schemaProvider(
        applicationContext: ApplicationContext,
        typeDefinitionRegistry: TypeDefinitionRegistry? = null,
        schemaLocations: List<String> = listOf(DgsSchemaProvider.DEFAULT_SCHEMA_LOCATION),
        componentFilter: ((Any) -> Boolean)? = null,
        schemaWiringValidationEnabled: Boolean = true,
        dataFetcherResultProcessors: List<DataFetcherResultProcessor> = emptyList(),
        fallbackTypeResolver: TypeResolver? = null,
        strictMode: Boolean = true,
        federationEnabled: Boolean = true,
    ): DgsSchemaProvider =
        DgsSchemaProvider(
            applicationContext = applicationContext,
            federationResolver = Optional.empty(),
            schemaLocations = schemaLocations,
            existingTypeDefinitionRegistry = Optional.ofNullable(typeDefinitionRegistry),
            methodDataFetcherFactory =
                MethodDataFetcherFactory(
                    listOf(
                        InputArgumentResolver(DefaultInputObjectMapper()),
                        DataFetchingEnvironmentArgumentResolver(applicationContext),
                    ),
                ),
            componentFilter = componentFilter,
            schemaWiringValidationEnabled = schemaWiringValidationEnabled,
            dataFetcherResultProcessors = dataFetcherResultProcessors,
            fallbackTypeResolver = fallbackTypeResolver,
            enableStrictMode = strictMode,
            federationEnabled = federationEnabled,
        )

    @DgsComponent
    class HelloFetcher {
        @DgsData(parentType = "Query", field = "hello")
        fun someFetcher(): String = "Hello"
    }

    @DgsComponent
    class VideoFetcher {
        @DgsData(parentType = "Query", field = "video")
        fun someFetcher(): Video = Show("ShowA")
    }

    private interface DefaultHelloFetcherInterface {
        @DgsData(parentType = "Query", field = "hello")
        fun someFetcher(): String
    }

    @DgsComponent
    class FetcherImplementingInterface : DefaultHelloFetcherInterface {
        override fun someFetcher(): String = "Hello"
    }

    @DgsComponent
    class SearchFetcher {
        @DgsData(parentType = "Query", field = "search")
        fun someFetcher(): List<Any> =
            listOf(
                MovieSearch("Extraction", 90),
                SeriesSearch("The Witcher", 15),
            )
    }

    @Test
    fun findSchemaFiles() {
        contextRunner.run { context ->
            val schemaFiles = schemaProvider(applicationContext = context).findSchemaFiles()
            assertThat(schemaFiles.size).isGreaterThan(1)
            assertEquals("schema1.graphqls", schemaFiles.first().filename)
        }
    }

    @Test
    fun findMultipleSchemaFilesSingleLocation() {
        contextRunner.run { context ->
            val schemaFiles =
                schemaProvider(applicationContext = context, schemaLocations = listOf("classpath*:location1/**/*.graphql*"))
                    .findSchemaFiles()
            assertThat(schemaFiles.size).isGreaterThan(2)
            assertEquals("location1-schema1.graphqls", schemaFiles[0].filename)
            assertEquals("location1-schema2.graphqls", schemaFiles[1].filename)
        }
    }

    @Test
    fun findMultipleSchemaFilesMultipleLocations() {
        contextRunner.run { context ->
            val schemaFiles =
                schemaProvider(
                    applicationContext = context,
                    schemaLocations = listOf("classpath*:location1/**/*.graphql*", "classpath*:location2/**/*.graphql*"),
                ).findSchemaFiles()
            assertThat(schemaFiles.size).isGreaterThan(4)
            assertEquals("location1-schema1.graphqls", schemaFiles[0].filename)
            assertEquals("location1-schema2.graphqls", schemaFiles[1].filename)
            assertEquals("location2-schema1.graphqls", schemaFiles[2].filename)
            assertEquals("location2-schema2.graphqls", schemaFiles[3].filename)
        }
    }

    @Test
    fun `Should specify sourceName on SourceLocation`() {
        contextRunner.run { context ->
            val schemaProvider =
                schemaProvider(
                    applicationContext = context,
                    schemaLocations = listOf("classpath*:schema/**/*.graphql*"),
                )

            val schema = schemaProvider.schema().graphQLSchema

            for (type in schema.allTypesAsList) {
                if (type.definition?.sourceLocation != null) {
                    assertNotNull(type.definition?.sourceLocation?.sourceName)
                }
            }
        }
    }

    @Test
    fun findSchemaFilesEmptyDir() {
        contextRunner.run { context ->
            assertThrows<NoSchemaFoundException> {
                schemaProvider(
                    applicationContext = context,
                    schemaLocations = listOf("classpath*:notexists/**/*.graphql*"),
                ).findSchemaFiles()
            }
        }
    }

    @Test
    fun allowNoSchemasWhenTypeRegistryProvided() {
        contextRunner.run { context ->
            schemaProvider(
                applicationContext = context,
                typeDefinitionRegistry = TypeDefinitionRegistry(),
                schemaLocations = listOf("classpath*:notexists/**/*.graphql*"),
            ).findSchemaFiles()
        }
    }

    @Test
    fun findSchemaFilesIgnoreNonGraphQLFiles() {
        contextRunner.run { context ->
            val schemaFiles =
                schemaProvider(
                    applicationContext = context,
                    schemaLocations = listOf("classpath*:location3/**/*.graphql*"),
                ).findSchemaFiles()
            assertEquals("location3-schema1.graphql", schemaFiles[0].filename)
            assertEquals("location3-schema2.graphqls", schemaFiles[1].filename)

            // Check that the .graphqlconfig file has been ignored
            val schemaFilesNames = mutableListOf<String>()
            for (schemaFile in schemaFiles) {
                schemaFilesNames.add(schemaFile.filename ?: error(""))
            }
            assertTrue(!schemaFilesNames.contains("location3-ignore.graphqlconfig"))
        }
    }

    @Test
    fun addFetchers() {
        @DgsComponent
        class Fetcher {
            @DgsData(parentType = "Query", field = "hello")
            fun someFetcher(): String = "Hello"
        }

        contextRunner.withBeans(Fetcher::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context)
            assertThat(schemaProvider.resolvedDataFetchers()).isEmpty()
            val schema = schemaProvider.schema().graphQLSchema
            assertThat(schemaProvider.resolvedDataFetchers())
                .isNotEmpty
                .hasSize(1)
                .first()
                .satisfies(
                    Consumer {
                        assertThat(it.parentType).isEqualTo("Query")
                        assertThat(it.field).isEqualTo("hello")
                    },
                )

            val build = GraphQL.newGraphQL(schema).build()
            assertHello(build)
        }
    }

    @Test
    fun addPrivateFetchers() {
        @DgsComponent
        class Fetcher {
            @DgsData(parentType = "Query", field = "hello")
            private fun someFetcher(): String = "Hello"
        }

        contextRunner.withBeans(Fetcher::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context)
            assertThat(schemaProvider.resolvedDataFetchers()).isEmpty()
            val schema = schemaProvider.schema().graphQLSchema
            assertThat(schemaProvider.resolvedDataFetchers())
                .isNotEmpty
                .hasSize(1)
                .first()
                .satisfies(
                    Consumer {
                        assertThat(it.parentType).isEqualTo("Query")
                        assertThat(it.field).isEqualTo("hello")
                    },
                )

            val build = GraphQL.newGraphQL(schema).build()
            assertHello(build)
        }
    }

    @Test
    fun withDuplicateFetchers() {
        @DgsComponent
        class Fetcher {
            @DgsData(parentType = "Query", field = "hello")
            fun fetcher1(): String = "fetcher1"

            @DgsData(parentType = "Query", field = "hello")
            fun fetcher2(): String = "fetcher2"
        }

        contextRunner.withBeans(Fetcher::class).run { context ->
            val exc =
                assertThrows<InvalidDgsConfigurationException> {
                    GraphQL.newGraphQL(schemaProvider(applicationContext = context).schema().graphQLSchema).build()
                }
            assertThat(exc.message).isEqualTo("Duplicate data fetchers registered for Query.hello")
        }
    }

    open class BaseClassFetcher {
        @DgsData(parentType = "Query", field = "hello")
        private fun someFetcher(): String = "Hello"
    }

    @Test
    fun addSubClassFetchers() {
        @DgsComponent
        class Fetcher : BaseClassFetcher() {
            // We're only interested in the base class for this test
        }

        contextRunner.withBeans(Fetcher::class).run { context ->
            val schema = schemaProvider(applicationContext = context).schema().graphQLSchema
            val build = GraphQL.newGraphQL(schema).build()
            assertHello(build)
        }
    }

    @Test
    fun withNoTypeResolversOfInterface() {
        val schema =
            """
            type Query {
                video: Video
            }

            interface Video {
                title: String
            }
            """.trimIndent()

        contextRunner.withBeans(VideoFetcher::class).run { context ->
            val error =
                assertThrows<InvalidTypeResolverException> {
                    val build = GraphQL.newGraphQL(schemaProvider(applicationContext = context).schema(schema).graphQLSchema).build()
                    build.execute("{video{title}}")
                }
            assertThat(
                error.message,
            ).isEqualTo(
                "The default type resolver could not find a suitable Java type for GraphQL interface type `Video`. Provide a @DgsTypeResolver for `Show`.",
            )
        }
    }

    @Test
    fun withNoTypeResolversOfUnion() {
        val schema =
            """
            type Query {
                search: [SearchResult]
            }
            
            union SearchResult = MovieSearchResult | SeriesSearchResult
            
            type MovieSearchResult {
                title: String
                length: Int
            }
            
            type SeriesSearchResult {
                title: String
                episodes: Int
            }
            """.trimIndent()

        contextRunner.withBean(SearchFetcher::class.java).run { context ->
            val error =
                assertThrows<InvalidTypeResolverException> {
                    val build = GraphQL.newGraphQL(schemaProvider(applicationContext = context).schema(schema).graphQLSchema).build()
                    build.execute(
                        """
                         query {
                            search {
                                ...on MovieSearchResult {
                                    title
                                    length
                                }
                                ...on SeriesSearchResult {
                                    title
                                    episodes
                                }
                            }
                        }
                        """.trimIndent(),
                    )
                }
            assertThat(
                error.message,
            ).isEqualTo(
                "The default type resolver could not find a suitable Java type for GraphQL union type `SearchResult`. Provide a @DgsTypeResolver for `MovieSearch`.",
            )
        }
    }

    @Test
    fun addDefaultTypeResolvers() {
        val schema =
            """
            type Query {
                video: Video
            }

            interface Video {
                title: String
            }
            """.trimIndent()

        @DgsComponent
        class FetcherWithDefaultResolver {
            @DgsTypeResolver(name = "Video")
            @DgsDefaultTypeResolver
            fun resolveType(
                @Suppress("unused_parameter") type: Any,
            ): String? = null
        }

        contextRunner.withBean(FetcherWithDefaultResolver::class.java).withBean(VideoFetcher::class.java).run { context ->
            assertThatNoException().isThrownBy {
                // verify that it should not trigger a build failure
                GraphQL
                    .newGraphQL(
                        schemaProvider(applicationContext = context).schema(schema).graphQLSchema,
                    ).build()
                    .execute("{video{title}}")
            }
        }
    }

    @Test
    fun `Use fallback type resolver when no @DgsTypeResolver is present`() {
        val schema =
            """
            type Query {
                video: Video
            }

            interface Video {
                title: String
            }
            type Show implements Video {
                title: String
            }
            """.trimIndent()

        class MyTypeResolverConfig {
            fun myTypeResolver(): TypeResolver = TypeResolver { env -> env.schema.getObjectType("Show") }
        }

        contextRunner.withBean(VideoFetcher::class.java).run { context ->
            assertThatNoException().isThrownBy {
                // verify that it should not trigger a build failure
                GraphQL
                    .newGraphQL(
                        schemaProvider(
                            applicationContext = context,
                            fallbackTypeResolver = MyTypeResolverConfig().myTypeResolver(),
                        ).schema(schema).graphQLSchema,
                    ).build()
                    .execute("{video{title}}")
            }
        }
    }

    @Test
    fun `@DgsTypeResolver should be preferred over fallback type resolver`() {
        val schema =
            """
            type Query {
                video: Video
            }

            interface Video {
                title: String
            }
            type Show implements Video {
                title: String
            }
            """.trimIndent()

        class MyTypeResolverConfig {
            fun myTypeResolver(): TypeResolver = TypeResolver { env -> env.schema.getObjectType("FakeType") }
        }

        @DgsComponent
        class FetcherWithResolver {
            @DgsTypeResolver(name = "Video")
            fun resolveType(
                @Suppress("unused_parameter") type: Any,
            ): String? = null
        }

        contextRunner.withBean(FetcherWithResolver::class.java).withBean(VideoFetcher::class.java).run { context ->
            assertThatNoException().isThrownBy {
                // verify that it should not trigger a build failure
                GraphQL
                    .newGraphQL(
                        schemaProvider(
                            applicationContext = context,
                            fallbackTypeResolver = MyTypeResolverConfig().myTypeResolver(),
                        ).schema(schema).graphQLSchema,
                    ).build()
                    .execute("{video{title}}")
            }
        }
    }

    @Test
    fun addOverrideTypeResolvers() {
        val schema =
            """
            type Query {
                video: Video
            }

            interface Video {
                title: String
            }

            type Show implements Video {
                title: String
            }
            """.trimIndent()

        @DgsComponent
        class FetcherWithDefaultResolver {
            @DgsTypeResolver(name = "Video")
            @DgsDefaultTypeResolver
            fun resolveType(
                @Suppress("unused_parameter") type: Any,
            ): String? {
                fail { "We are not expecting to resolve via the default resolver" }
            }
        }

        @DgsComponent
        class FetcherWithResolverOverride {
            @DgsTypeResolver(name = "Video")
            fun resolveType(
                @Suppress("unused_parameter") type: Any,
            ): String = "Show"
        }

        contextRunner.withBeans(FetcherWithDefaultResolver::class, FetcherWithResolverOverride::class, VideoFetcher::class).run { context ->
            val build = GraphQL.newGraphQL(schemaProvider(applicationContext = context).schema(schema).graphQLSchema).build()
            assertVideo(build)
        }
    }

    @Test
    fun addFetchersWithoutDataFetchingEnvironment() {
        contextRunner.withBeans(HelloFetcher::class).run { context ->
            val schema = schemaProvider(applicationContext = context).schema().graphQLSchema
            val build = GraphQL.newGraphQL(schema).build()
            assertHello(build)
        }
    }

    @DgsComponent
    class MethodReferenceCodeRegistryComponent {
        @DgsCodeRegistry
        fun registry(
            builder: DgsCodeRegistryBuilder,
            @Suppress("unused_parameter") registry: TypeDefinitionRegistry?,
        ): DgsCodeRegistryBuilder =
            builder.dataFetcher(
                FieldCoordinates.coordinates("Query", "greeting"),
                this,
                this::class.java.getMethod("greeting", String::class.java),
            )

        fun greeting(
            @InputArgument name: String,
        ): String = "Hello $name"
    }

    @DgsComponent
    class MismatchedMethodReferenceCodeRegistryComponent {
        @DgsCodeRegistry
        fun registry(
            builder: DgsCodeRegistryBuilder,
            @Suppress("unused_parameter") registry: TypeDefinitionRegistry?,
        ): DgsCodeRegistryBuilder =
            builder.dataFetcher(
                FieldCoordinates.coordinates("Query", "greeting"),
                this,
                this::class.java.getMethod("greeting", String::class.java),
            )

        fun greeting(
            @InputArgument nope: String,
        ): String = "Hello $nope"
    }

    private fun greetingExtension(): TypeDefinitionRegistry =
        TypeDefinitionRegistry().apply {
            add(
                ObjectTypeExtensionDefinition
                    .newObjectTypeExtensionDefinition()
                    .name("Query")
                    .fieldDefinition(
                        FieldDefinition
                            .newFieldDefinition()
                            .name("greeting")
                            .inputValueDefinition(InputValueDefinition("name", TypeName("String")))
                            .type(TypeName("String"))
                            .build(),
                    ).build(),
            )
        }

    @Test
    fun `DgsCodeRegistryBuilder registers a method data fetcher that resolves InputArgument`() {
        contextRunner.withBeans(HelloFetcher::class, MethodReferenceCodeRegistryComponent::class).run { context ->
            val schema =
                schemaProvider(applicationContext = context, typeDefinitionRegistry = greetingExtension())
                    .schema()
                    .graphQLSchema
            val result = GraphQL.newGraphQL(schema).build().execute("""{greeting(name: "DGS")}""")
            assertEquals("Hello DGS", result.getData<Map<String, *>>()!!["greeting"])
        }
    }

    @Test
    fun `DgsCodeRegistryBuilder method data fetcher is validated against the schema arguments`() {
        contextRunner.withBeans(HelloFetcher::class, MismatchedMethodReferenceCodeRegistryComponent::class).run { context ->
            assertThrows<DataFetcherInputArgumentSchemaMismatchException> {
                schemaProvider(applicationContext = context, typeDefinitionRegistry = greetingExtension())
                    .schema()
            }
        }
    }

    @DgsComponent
    class ProgrammaticMethodFetchers {
        @DgsCodeRegistry
        fun registry(
            builder: DgsCodeRegistryBuilder,
            @Suppress("unused_parameter") registry: TypeDefinitionRegistry?,
        ): DgsCodeRegistryBuilder =
            builder
                .dataFetcher(FieldCoordinates.coordinates("Query", "futureField"), this, javaClass.getMethod("futureField"))
                .dataFetcher(FieldCoordinates.coordinates("Query", "noInstrumentation"), this, javaClass.getMethod("noInstrumentation"))
                .dataFetcher(FieldCoordinates.coordinates("Query", "hidden"), this, javaClass.getDeclaredMethod("hidden"))

        fun futureField(): CompletableFuture<String> = CompletableFuture.completedFuture("future")

        @DgsEnableDataFetcherInstrumentation(false)
        fun noInstrumentation(): String = "plain"

        @Suppress("unused")
        private fun hidden(): String = "private"
    }

    @DgsComponent
    class DuplicateProgrammaticFetcher {
        @DgsCodeRegistry
        fun registry(
            builder: DgsCodeRegistryBuilder,
            @Suppress("unused_parameter") registry: TypeDefinitionRegistry?,
        ): DgsCodeRegistryBuilder = builder.dataFetcher(FieldCoordinates.coordinates("Query", "hello"), this, javaClass.getMethod("hello"))

        fun hello(): String = "Duplicate"
    }

    @DgsComponent
    class ForeignMethodFetcher {
        @DgsCodeRegistry
        fun registry(
            builder: DgsCodeRegistryBuilder,
            @Suppress("unused_parameter") registry: TypeDefinitionRegistry?,
        ): DgsCodeRegistryBuilder =
            builder.dataFetcher(FieldCoordinates.coordinates("Query", "hello"), this, HelloFetcher::class.java.getMethod("someFetcher"))
    }

    @DgsComponent
    class InterfaceFetcher {
        @DgsData(parentType = "Node", field = "id")
        fun id(): String = "from-interface"

        @DgsCodeRegistry
        fun registry(
            builder: DgsCodeRegistryBuilder,
            @Suppress("unused_parameter") registry: TypeDefinitionRegistry?,
        ): DgsCodeRegistryBuilder =
            builder
                .dataFetcher(FieldCoordinates.coordinates("Query", "foo"), DataFetcher { Any() })
                .dataFetcher(FieldCoordinates.coordinates("Foo", "id"), this, javaClass.getMethod("programmaticId"))

        fun programmaticId(): String = "from-programmatic"
    }

    private fun fieldsExtension(vararg names: String): TypeDefinitionRegistry =
        TypeDefinitionRegistry().apply {
            add(
                ObjectTypeExtensionDefinition
                    .newObjectTypeExtensionDefinition()
                    .name("Query")
                    .fieldDefinitions(
                        names.map {
                            FieldDefinition
                                .newFieldDefinition()
                                .name(it)
                                .type(TypeName("String"))
                                .build()
                        },
                    ).build(),
            )
        }

    @Test
    fun `DgsCodeRegistryBuilder method data fetchers honor instrumentation, result processors and are reported`() {
        contextRunner.withBeans(HelloFetcher::class, ProgrammaticMethodFetchers::class).run { context ->
            val processor =
                object : DataFetcherResultProcessor {
                    override fun supportsType(originalResult: Any): Boolean = originalResult == "plain"

                    override fun process(
                        originalResult: Any,
                        dfe: DgsDataFetchingEnvironment,
                    ): Any = "$originalResult+processed"
                }
            val provider =
                schemaProvider(
                    applicationContext = context,
                    typeDefinitionRegistry = fieldsExtension("futureField", "noInstrumentation", "hidden"),
                    dataFetcherResultProcessors = listOf(processor),
                )
            val schema = provider.schema().graphQLSchema

            // CompletableFuture return type: tracing off, metrics on (same as @DgsData)
            assertFalse(provider.isFieldTracingInstrumentationEnabled("Query.futureField"))
            assertTrue(provider.isFieldMetricsInstrumentationEnabled("Query.futureField"))
            // @DgsEnableDataFetcherInstrumentation(false) is honored
            assertFalse(provider.isFieldTracingInstrumentationEnabled("Query.noInstrumentation"))
            assertFalse(provider.isFieldMetricsInstrumentationEnabled("Query.noInstrumentation"))

            val reported = provider.resolvedDataFetchers().map { "${it.parentType}.${it.field}" }
            assertTrue(reported.containsAll(listOf("Query.futureField", "Query.noInstrumentation", "Query.hidden")))

            val data =
                GraphQL
                    .newGraphQL(schema)
                    .build()
                    .execute("{futureField noInstrumentation hidden}")
                    .getData<Map<String, *>>()!!
            assertEquals("future", data["futureField"])
            assertEquals("plain+processed", data["noInstrumentation"])
            assertEquals("private", data["hidden"])
        }
    }

    @Test
    fun `DgsCodeRegistryBuilder method data fetcher colliding with a DgsData fetcher is rejected`() {
        contextRunner.withBeans(HelloFetcher::class, DuplicateProgrammaticFetcher::class).run { context ->
            assertThrows<InvalidDgsConfigurationException> { schemaProvider(applicationContext = context).schema() }
        }
    }

    @Test
    fun `DgsCodeRegistryBuilder rejects a method that does not belong to the bean`() {
        contextRunner.withBeans(HelloFetcher::class, ForeignMethodFetcher::class).run { context ->
            assertThrows<IllegalArgumentException> { schemaProvider(applicationContext = context).schema() }
        }
    }

    @Test
    fun `DgsCodeRegistryBuilder method data fetcher skips argument validation when schema wiring validation is disabled`() {
        contextRunner.withBeans(HelloFetcher::class, MismatchedMethodReferenceCodeRegistryComponent::class).run { context ->
            schemaProvider(
                applicationContext = context,
                typeDefinitionRegistry = greetingExtension(),
                schemaWiringValidationEnabled = false,
            ).schema()
        }
    }

    @Test
    fun `DgsCodeRegistryBuilder method data fetcher for an implementing type overrides the interface fetcher`() {
        contextRunner.withBeans(InterfaceFetcher::class).run { context ->
            val registry =
                SchemaParser().parse(
                    """
                    extend type Query { foo: Foo }
                    interface Node { id: String }
                    type Foo implements Node { id: String }
                    """.trimIndent(),
                )
            val schema =
                schemaProvider(applicationContext = context, typeDefinitionRegistry = registry, strictMode = false)
                    .schema()
                    .graphQLSchema
            val data =
                GraphQL
                    .newGraphQL(schema)
                    .build()
                    .execute("{foo{id}}")
                    .getData<Map<String, Map<String, *>>>()!!
            assertEquals("from-programmatic", data["foo"]!!["id"])
        }
    }

    @Test
    fun allowMergingStaticAndDynamicSchema() {
        @DgsComponent
        class CodeRegistryComponent {
            // Result should not be processed by DataFetcherResultProcessors
            @DgsCodeRegistry
            fun registry(
                codeRegistryBuilder: GraphQLCodeRegistry.Builder,
                @Suppress("unused_parameter") registry: TypeDefinitionRegistry?,
            ): GraphQLCodeRegistry.Builder {
                val df = DataFetcher { "Runtime added field" }
                val coordinates = FieldCoordinates.coordinates("Query", "myField")
                return codeRegistryBuilder.dataFetcher(coordinates, df)
            }

            // Result should be processed by DataFetcherResultProcessors
            @DgsCodeRegistry
            fun dgsProcessedRegistry(
                codeRegistryBuilder: DgsCodeRegistryBuilder,
                @Suppress("unused_parameter") registry: TypeDefinitionRegistry?,
            ): DgsCodeRegistryBuilder {
                val df = DataFetcher { "Runtime added field" }
                val coordinates = FieldCoordinates.coordinates("Query", "myProcessedField")
                return codeRegistryBuilder.dataFetcher(coordinates, df)
            }
        }

        contextRunner.withBeans(HelloFetcher::class, CodeRegistryComponent::class).run { context ->
            val typeDefinitionRegistry = TypeDefinitionRegistry()
            val objectTypeExtensionDefinition =
                ObjectTypeExtensionDefinition
                    .newObjectTypeExtensionDefinition()
                    .name("Query")
                    .fieldDefinitions(
                        listOf(
                            FieldDefinition
                                .newFieldDefinition()
                                .name("myField")
                                .type(TypeName("String"))
                                .build(),
                            FieldDefinition
                                .newFieldDefinition()
                                .name("myProcessedField")
                                .type(TypeName("String"))
                                .build(),
                        ),
                    ).build()

            val processor =
                object : DataFetcherResultProcessor {
                    override fun supportsType(originalResult: Any): Boolean = true

                    override fun process(
                        originalResult: Any,
                        dfe: DgsDataFetchingEnvironment,
                    ): Any {
                        // Avoid processing other results apart from the one for this test
                        if (originalResult != "Runtime added field") {
                            return originalResult
                        }
                        return originalResult as String + " [suffixFromProcessor]"
                    }
                }

            typeDefinitionRegistry.add(objectTypeExtensionDefinition)
            val schema =
                schemaProvider(
                    applicationContext = context,
                    typeDefinitionRegistry = typeDefinitionRegistry,
                    dataFetcherResultProcessors = listOf(processor),
                ).schema().graphQLSchema
            val build = GraphQL.newGraphQL(schema).build()
            assertHello(build)

            val executionResult = build.execute("{myField}")
            assertTrue(executionResult.isDataPresent)
            val data = executionResult.getData<Map<String, *>>()!!
            assertEquals("Runtime added field", data["myField"])

            val processedExecutionResult = build.execute("{myProcessedField}")
            assertTrue(processedExecutionResult.isDataPresent)
            val processedData = processedExecutionResult.getData<Map<String, *>>()!!
            assertEquals("Runtime added field [suffixFromProcessor]", processedData["myProcessedField"])
        }

        contextRunner.withBeans(HelloFetcher::class, CodeRegistryComponent::class).run { context ->
            val typeDefinitionRegistry = TypeDefinitionRegistry()
            val objectTypeExtensionDefinition =
                ObjectTypeExtensionDefinition
                    .newObjectTypeExtensionDefinition()
                    .name("Query")
                    .fieldDefinition(
                        FieldDefinition
                            .newFieldDefinition()
                            .name("myField")
                            .type(TypeName("String"))
                            .build(),
                    ).build()

            typeDefinitionRegistry.add(objectTypeExtensionDefinition)
            val schema =
                schemaProvider(
                    applicationContext = context,
                    typeDefinitionRegistry = typeDefinitionRegistry,
                ).schema().graphQLSchema
            val build = GraphQL.newGraphQL(schema).build()
            assertHello(build)

            val executionResult2 = build.execute("{myField}")
            assertTrue(executionResult2.isDataPresent)

            val data = executionResult2.getData<Map<String, *>>()!!
            assertEquals("Runtime added field", data["myField"])
        }
    }

    @Test
    fun defaultEntitiesFetcher() {
        val schema =
            """
                type Movie @key(fields: "movieId") {
                movieId: Int!
                originalTitle: String
            }
            """.trimIndent()

        contextRunner.run { context ->
            schemaProvider(applicationContext = context).schema(schema)
        }
    }

    @Test
    fun notRequiredEntitiesFetcherWithoutFederation() {
        val schema =
            """
            type Movie {
                movieId: Int!
            }
            """.trimIndent()

        contextRunner.run { context ->
            val dgsSchemaProvider = schemaProvider(applicationContext = context)
            assertThat(dgsSchemaProvider.schema(schema).graphQLSchema).isNotNull
        }
    }

    @Test
    fun enableInstrumentationForDataFetchers() {
        contextRunner.withBeans(HelloFetcher::class).run { context ->
            val provider = schemaProvider(applicationContext = context)
            provider.schema()
            assertThat(provider.isFieldTracingInstrumentationEnabled("Query.hello")).isTrue
            assertThat(provider.isFieldMetricsInstrumentationEnabled("Query.hello")).isTrue
        }
    }

    @Test
    fun enableInstrumentationForDataFetchersFromInterfaces() {
        contextRunner.withBeans(FetcherImplementingInterface::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context)
            schemaProvider.schema()
            assertThat(schemaProvider.isFieldTracingInstrumentationEnabled("Query.hello")).isTrue
            assertThat(schemaProvider.isFieldMetricsInstrumentationEnabled("Query.hello")).isTrue
        }
    }

    @Test
    fun disableInstrumentationForDataFetchersWithAnnotation() {
        @DgsComponent
        class NoTracingFetcher {
            @DgsEnableDataFetcherInstrumentation(false)
            @DgsData(parentType = "Query", field = "hello")
            fun someFetcher(): String = "Hello"
        }

        contextRunner.withBeans(NoTracingFetcher::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context)
            schemaProvider.schema()
            assertThat(schemaProvider.isFieldTracingInstrumentationEnabled("Query.hello")).isFalse
            assertThat(schemaProvider.isFieldMetricsInstrumentationEnabled("Query.hello")).isFalse
        }
    }

    @Test
    fun disableTracingInstrumentationAndEnableMetricsForAsyncDataFetchers() {
        @DgsComponent
        class NoTracingDataFetcher {
            @DgsData(parentType = "Query", field = "hello")
            fun someFetcher(): CompletableFuture<String> = CompletableFuture.supplyAsync { "hello" }
        }

        contextRunner.withBeans(NoTracingDataFetcher::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context)
            schemaProvider.schema()
            assertThat(schemaProvider.isFieldTracingInstrumentationEnabled("Query.hello")).isFalse
            assertThat(schemaProvider.isFieldMetricsInstrumentationEnabled("Query.hello")).isTrue
        }
    }

    @Test
    fun enableInstrumentationForAsyncDataFetchersWithAnnotation() {
        @DgsComponent
        class TracingDataFetcher {
            @DgsEnableDataFetcherInstrumentation(true)
            @DgsData(parentType = "Query", field = "hello")
            fun someFetcher(): CompletableFuture<String> = CompletableFuture.supplyAsync { "hello" }
        }

        contextRunner.withBeans(TracingDataFetcher::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context)
            schemaProvider.schema()
            assertThat(schemaProvider.isFieldTracingInstrumentationEnabled("Query.hello")).isTrue
            assertThat(schemaProvider.isFieldMetricsInstrumentationEnabled("Query.hello")).isTrue
        }
    }

    @Test
    fun enableInstrumentationForInterfaceDataFetcher() {
        val schema =
            """
              type Query {
                video: Video
            }

            interface Video {
                title: String
            }

            type Show implements Video {
                title: String
            }                   
            """.trimIndent()

        @DgsComponent
        class TitleFetcher {
            @DgsData(parentType = "Video", field = "title")
            fun someFetcher(): String = "Title on Interface"
        }

        contextRunner.withBeans(TitleFetcher::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context)
            schemaProvider.schema(schema)
            assertThat(schemaProvider.isFieldTracingInstrumentationEnabled("Video.title")).isTrue
            assertThat(schemaProvider.isFieldMetricsInstrumentationEnabled("Show.title")).isTrue
        }
    }

    @Test
    fun disableInstrumentationForInterfaceDataFetcherWithAnnotation() {
        val schema =
            """
              type Query {
                video: Video
            }

            interface Video {
                title: String
            }

            type Show implements Video {
                title: String
            }                   
            """.trimIndent()

        @DgsComponent
        class TitleFetcher {
            @DgsEnableDataFetcherInstrumentation(false)
            @DgsData(parentType = "Video", field = "title")
            fun someFetcher(): String = "Title on Interface"
        }

        contextRunner.withBeans(VideoFetcher::class, TitleFetcher::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context)
            schemaProvider.schema(schema)
            assertThat(schemaProvider.isFieldTracingInstrumentationEnabled("Video.title")).isFalse
            assertThat(schemaProvider.isFieldMetricsInstrumentationEnabled("Show.title")).isFalse
        }
    }

    @Test
    fun disableTracingInstrumentationAndEnableMetricsForAsyncInterfaceDataFetcher() {
        val schema =
            """
              type Query {
                video: Video
            }

            interface Video {
                title: String
            }

            type Show implements Video {
                title: String
            }                   
            """.trimIndent()

        @DgsComponent
        class TitleFetcher {
            @DgsData(parentType = "Video", field = "title")
            fun someFetcher(): CompletableFuture<String> = CompletableFuture.supplyAsync { "Title on Interface" }
        }

        contextRunner.withBeans(VideoFetcher::class, TitleFetcher::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context)
            schemaProvider.schema(schema)
            assertThat(schemaProvider.isFieldTracingInstrumentationEnabled("Video.title")).isFalse
            assertThat(schemaProvider.isFieldMetricsInstrumentationEnabled("Show.title")).isTrue
        }
    }

    @Test
    fun `DataFetcher with @DgsQuery annotation without field name`() {
        @DgsComponent
        class Fetcher {
            @DgsQuery
            fun hello(): String = "Hello"
        }

        contextRunner.withBeans(Fetcher::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context)
            val schema = schemaProvider.schema().graphQLSchema
            val build = GraphQL.newGraphQL(schema).build()
            assertHello(build)
        }
    }

    @Test
    fun `DataFetcher with @DgsData annotation without field name`() {
        @DgsComponent
        class Fetcher {
            @DgsData(parentType = "Query")
            fun hello(): String = "Hello"
        }

        contextRunner.withBeans(Fetcher::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context)
            val schema = schemaProvider.schema().graphQLSchema
            val build = GraphQL.newGraphQL(schema).build()
            assertHello(build)
        }
    }

    @Test
    fun `DataFetcher with @DgsQuery annotation with field name`() {
        @DgsComponent
        class Fetcher {
            @DgsQuery(field = "hello")
            fun someName(): String = "Hello"
        }

        contextRunner.withBeans(Fetcher::class).run { context ->
            val schema = schemaProvider(applicationContext = context).schema().graphQLSchema
            val build = GraphQL.newGraphQL(schema).build()
            assertHello(build)
        }
    }

    @Test
    fun `DataFetcher with @DgsMutation annotation without field name`() {
        @DgsComponent
        class Fetcher {
            @DgsMutation
            fun addMessage(
                @InputArgument message: String,
            ): String = message
        }

        contextRunner.withBeans(Fetcher::class).run { context ->
            val schema =
                schemaProvider(applicationContext = context)
                    .schema(
                        """
                        type Mutation {
                            addMessage(message: String): String
                        }
                        """.trimIndent(),
                    ).graphQLSchema
            val build = GraphQL.newGraphQL(schema).build()
            assertInputMessage(build)
        }
    }

    @Test
    fun `DataFetcher with @DgsMutation annotation with field name`() {
        @DgsComponent
        class Fetcher {
            @DgsMutation(field = "addMessage")
            fun someName(
                @InputArgument message: String,
            ): String = message
        }

        contextRunner.withBeans(Fetcher::class).run { context ->
            val schema =
                schemaProvider(applicationContext = context)
                    .schema(
                        """
                        type Mutation {
                            addMessage(message: String): String
                        }
                        """.trimIndent(),
                    ).graphQLSchema
            val build = GraphQL.newGraphQL(schema).build()
            assertInputMessage(build)
        }
    }

    @Test
    fun `Subscription dataFetcher with @DgsSubscription annotation without field name`() {
        @DgsComponent
        class Fetcher {
            @DgsSubscription
            fun messages(): Publisher<String> = Flux.just("hello")
        }

        contextRunner.withBeans(Fetcher::class).run { context ->
            val schema =
                schemaProvider(applicationContext = context)
                    .schema(
                        """
                        type Subscription {
                            messages: String
                        }
                        """.trimIndent(),
                    ).graphQLSchema
            val build = GraphQL.newGraphQL(schema).build()
            assertSubscription(build)
        }
    }

    @Test
    fun `Subscription dataFetcher with @DgsSubscription annotation with field name`() {
        @DgsComponent
        class Fetcher {
            @DgsSubscription(field = "messages")
            fun someMethod(): Publisher<String> = Flux.just("hello")
        }

        contextRunner.withBeans(Fetcher::class).run { context ->
            val schema =
                schemaProvider(applicationContext = context)
                    .schema(
                        """
                        type Subscription {
                            messages: String
                        }
                        """.trimIndent(),
                    ).graphQLSchema
            val build = GraphQL.newGraphQL(schema).build()
            assertSubscription(build)
        }
    }

    @Test
    fun `Schema provider works when a schema file is not terminated by a newline`(
        @TempDir tempDir: Path,
    ) {
        val path = createTempFile(directory = tempDir, prefix = "foo", suffix = ".graphql")
        val anotherPath = createTempFile(directory = tempDir, prefix = "bar", suffix = ".graphql")

        Files.writeString(path, """type Foo { name: String }""")
        Files.writeString(anotherPath, """directive @bar on FIELD_DEFINITION""")

        contextRunner.run { context ->
            val schema = schemaProvider(context, schemaLocations = listOf("file:$tempDir/*.graphql")).schema().graphQLSchema
            assertThat(schema.getType("Foo")).isNotNull
            assertThat(schema.getDirective("bar")).isNotNull
        }
    }

    annotation class TestAnnotation

    @Test
    fun `SchemaProvider with component filter`() {
        @DgsComponent
        @TestAnnotation
        class Fetcher1 {
            @DgsQuery(field = "hello")
            fun someName(): String = "Goodbye"
        }

        @DgsComponent
        class Fetcher2 {
            @DgsQuery(field = "hello")
            fun someName(): String = "Hello"
        }

        contextRunner.withBeans(Fetcher1::class, Fetcher2::class).run { context ->
            val schema =
                schemaProvider(
                    applicationContext = context,
                    componentFilter = { !it::class.hasAnnotation<TestAnnotation>() },
                ).schema().graphQLSchema
            val build = GraphQL.newGraphQL(schema).build()
            assertHello(build)
        }
    }

    @Test
    fun `@DgsData annotation not matching any field on the schema should fail`() {
        @DgsComponent
        class Fetcher {
            @DgsData(parentType = "Query")
            fun hell(): String = "Hello"
        }

        contextRunner.withBeans(Fetcher::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context)
            assertThrows<DataFetcherSchemaMismatchException> {
                schemaProvider.schema()
            }
        }
    }

    @Test
    fun `@DgsData annotation not matching a field on extension should not fail`() {
        @DgsComponent
        class Fetcher {
            @DgsData(parentType = "Query")
            fun world(): String = "World"
        }

        contextRunner.withBeans(Fetcher::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context)
            val schema = schemaProvider.schema().graphQLSchema
            val build = GraphQL.newGraphQL(schema).build()
            val executionResult = build.execute("{world}")
            assertTrue(executionResult.isDataPresent)
            val data = executionResult.getData<Map<String, *>>()!!
            assertEquals("World", data["world"])
        }
    }

    @Test
    fun `@DgsData annotation not matching any field on the schema should fail - interface`() {
        @DgsComponent
        class Fetcher {
            @DgsData(parentType = "Character")
            fun nam(): String = "Hello"
        }

        contextRunner.withBeans(Fetcher::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context)
            assertThrows<DataFetcherSchemaMismatchException> {
                schemaProvider.schema()
            }
        }
    }

    @Test
    fun `@DgsData annotation not matching a field on extension should not fail - interface`() {
        @DgsComponent
        class Fetcher {
            @DgsData(parentType = "Character")
            fun age(): Int = 42

            @DgsData(parentType = "Query")
            fun character(): Map<String, Any> = mapOf()
        }

        @DgsComponent
        class FetcherWithDefaultResolver {
            @DgsTypeResolver(name = "Character")
            @DgsDefaultTypeResolver
            fun resolveType(
                @Suppress("unused_parameter") type: Any,
            ): String = "Human"
        }

        contextRunner.withBeans(Fetcher::class, FetcherWithDefaultResolver::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context)
            val schema = schemaProvider.schema().graphQLSchema
            val build = GraphQL.newGraphQL(schema).build()
            val executionResult = build.execute("{character { age }}")
            assertTrue(executionResult.isDataPresent)
            val data = executionResult.getData<Map<String, *>>()!!
            assertNotNull(data["character"])
            assertEquals(42, (data["character"] as Map<*, *>)["age"])
        }
    }

    @Test
    fun `@DgsQuery annotation not matching any field on the schema should fail`() {
        @DgsComponent
        class Fetcher {
            @DgsQuery
            fun hell(): String = "Hello"
        }

        contextRunner.withBeans(Fetcher::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context)
            val ex =
                assertThrows<DataFetcherSchemaMismatchException> {
                    schemaProvider.schema()
                }
            assertThat(ex).message().contains("a")
        }
    }

    @Test
    fun `@DgsQuery annotation not matching a field on extension should not fail`() {
        @DgsComponent
        class Fetcher {
            @DgsQuery
            fun world(): String = "World"
        }

        contextRunner.withBeans(Fetcher::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context)
            val schema = schemaProvider.schema().graphQLSchema
            val build = GraphQL.newGraphQL(schema).build()
            val executionResult = build.execute("{world}")
            assertTrue(executionResult.isDataPresent)
            val data = executionResult.getData<Map<String, *>>()!!
            assertEquals("World", data["world"])
        }
    }

    @Test
    fun `When schemaWiringValidationEnabled is disabled declaring a data fetcher with no matching field should not fail`() {
        @DgsComponent
        class Fetcher {
            @DgsQuery
            fun hell(): String = "Hello"
        }

        contextRunner.withBeans(Fetcher::class).run { context ->
            val schemaWiringValidationEnabled = false
            val schemaProvider =
                schemaProvider(
                    applicationContext = context,
                    schemaWiringValidationEnabled = schemaWiringValidationEnabled,
                )
            assertDoesNotThrow { schemaProvider.schema() }
        }
    }

    private fun assertHello(build: GraphQL) {
        val executionResult = build.execute("{hello}")
        assertTrue(executionResult.isDataPresent)
        val data = executionResult.getData<Map<String, *>>()!!
        assertEquals("Hello", data["hello"])
    }

    private fun assertVideo(build: GraphQL) {
        val executionResult = build.execute("{video{title}}")
        assertThat(executionResult.isDataPresent).isTrue
        assertThat(executionResult.errors).isEmpty()
        val data = executionResult.getData<Map<String, *>>()!!
        assertThat(data).containsKey("video")
        assertThat(data["video"] as Map<*, *>).hasFieldOrPropertyWithValue("title", "ShowA")
    }

    private fun assertSubscription(build: GraphQL) {
        val executionResult = build.execute("subscription {messages}")
        assertTrue(executionResult.isDataPresent)
        val data = executionResult.getData<Publisher<ExecutionResult>>()!!

        StepVerifier
            .create(data)
            .expectSubscription()
            .assertNext { result ->
                assertThat(result.getData<Map<String, String>>()!!)
                    .hasEntrySatisfying("messages") { value -> assertThat(value).isEqualTo("hello") }
            }.verifyComplete()
    }

    private fun assertInputMessage(build: GraphQL) {
        val executionResult = build.execute("""mutation {addMessage(message: "hello")}""")
        assertTrue(executionResult.isDataPresent)
        val data = executionResult.getData<Map<String, *>>()!!
        assertEquals("hello", data["addMessage"])
    }

    private fun ApplicationContextRunner.withBeans(vararg beanClasses: KClass<*>): ApplicationContextRunner {
        var context = this
        for (klazz in beanClasses) {
            context = context.withBean(klazz.java)
        }
        return context
    }

    @Test
    fun `When showSdlComments is set to true, SDL # comments should be present in introspection query results`() {
        contextRunner.run { context ->
            val gqlSchema =
                schemaProvider(
                    applicationContext = context,
                ).schema(showSdlComments = true).graphQLSchema
            val executableSchema = GraphQL.newGraphQL(gqlSchema).build()

            // Execute introspection query.
            val executionResult =
                executableSchema.execute(
                    """
                    query {
                        __schema {
                            types {
                                name
                                description
                                fields {
                                    name
                                    description
                                }
                            }
                        }
                    }
                    """.trimIndent(),
                )
            assertTrue(executionResult.isDataPresent)
            val introspectedSchemaResult = executionResult.getData<Map<String, *>>()!!["__schema"] as Map<*, *>
            val introspectedTypesResult = introspectedSchemaResult["types"] as List<*>

            // Assert that SDL comments are present in the result. Description comments are always present.
            val sdlCommentKey = "SDL Comment"
            val descriptionCommentKey = "Description Comment"
            assertThat(introspectedTypesResult).isNotNull
            val descriptionCommentsInResult =
                introspectedTypesResult.filter {
                    (it as Map<*, *>)["description"] ==
                        descriptionCommentKey
                }
            val sdlCommentsInResult = introspectedTypesResult.filter { (it as Map<*, *>)["description"] == sdlCommentKey }

            assert(descriptionCommentsInResult.isNotEmpty())
            assert(sdlCommentsInResult.isNotEmpty())
        }
    }

    @Test
    fun `When showSdlComments is set to false, SDL # comments should not be present in introspection query results`() {
        contextRunner.run { context ->
            val gqlSchema =
                schemaProvider(
                    applicationContext = context,
                ).schema(showSdlComments = false).graphQLSchema
            val executableSchema = GraphQL.newGraphQL(gqlSchema).build()

            // Execute introspection query.
            val executionResult =
                executableSchema.execute(
                    """
                    query {
                        __schema {
                            types {
                                name
                                description
                                fields {
                                    name
                                    description
                                }
                            }
                        }
                    }
                    """.trimIndent(),
                )
            assertTrue(executionResult.isDataPresent)
            val introspectedSchemaResult = executionResult.getData<Map<String, *>>()!!["__schema"] as Map<*, *>
            val introspectedTypesResult = introspectedSchemaResult["types"] as List<*>

            // Assert that SDL comments are not present in the result. Description comments are always present.
            val sdlCommentKey = "SDL Comment"
            val descriptionCommentKey = "Description Comment"
            assertThat(introspectedTypesResult).isNotNull
            val descriptionCommentsInResult =
                introspectedTypesResult.filter {
                    (it as Map<*, *>)["description"] ==
                        descriptionCommentKey
                }
            val sdlCommentsInResult = introspectedTypesResult.filter { (it as Map<*, *>)["description"] == sdlCommentKey }

            assert(descriptionCommentsInResult.isNotEmpty())
            assert(sdlCommentsInResult.isEmpty())
        }
    }

    @Test
    fun `StrictMode should fail when enabled and duplicate scalars are registered`() {
        contextRunner.withBeans(DuplicateScalarWiring::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context, strictMode = true)
            assertThrows<StrictModeWiringException> { schemaProvider.schema() }
        }
    }

    @Test
    fun `StrictMode should not fail when disabled and duplicate scalars are registered`() {
        contextRunner.withBeans(DuplicateScalarWiring::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context, strictMode = false)
            assertDoesNotThrow { schemaProvider.schema() }
        }
    }

    @Test
    fun `StrictMode should not fail when enabled and @DgsRuntimeWiring registers type resolver`() {
        val locations = listOf("classpath:union/union.graphqls")
        contextRunner.withBeans(RegisterTypeResolverWithRuntimeWiring::class).run { context ->
            val schemaProvider = schemaProvider(applicationContext = context, schemaLocations = locations, strictMode = true)
            assertDoesNotThrow { schemaProvider.schema() }
        }
    }

    @DgsComponent
    class DuplicateScalarWiring {
        @DgsRuntimeWiring
        fun customWiring(builder: RuntimeWiring.Builder): RuntimeWiring.Builder {
            builder.scalar(
                GraphQLScalarType
                    .Builder()
                    .name("Test")
                    .coercing(LocalDateTimeScalar())
                    .build(),
            )
            return builder
        }

        @DgsRuntimeWiring
        fun customWiring2(builder: RuntimeWiring.Builder): RuntimeWiring.Builder {
            builder.scalar(
                GraphQLScalarType
                    .Builder()
                    .name("Test")
                    .coercing(LocalDateTimeScalar())
                    .build(),
            )
            return builder
        }
    }

    @DgsComponent
    class RegisterTypeResolverWithRuntimeWiring {
        @DgsRuntimeWiring
        fun customWiring(builder: RuntimeWiring.Builder): RuntimeWiring.Builder {
            builder.type("RequestType") { type ->
                type.typeResolver { env ->
                    env.schema.getObjectType("RequestType")
                }
            }
            builder.type("ResultType") { type ->
                type.typeResolver { env ->
                    env.schema.getObjectType("ResultType")
                }
            }
            return builder
        }
    }

    @Test
    fun `Federation enabled by default should include _service and _entities queries`() {
        data class Movie(
            val movieId: Int,
            val title: String,
        )

        val schema =
            """
            type Query {
                hello: String
            }

            type Movie @key(fields: "movieId") {
                movieId: Int!
                title: String
            }
            """.trimIndent()

        @DgsComponent
        class Fetcher {
            @DgsData(parentType = "Query", field = "hello")
            fun hello(): String = "Hello"

            @DgsEntityFetcher(name = "Movie")
            fun movieEntityFetcher(values: Map<String, Any>): Movie? {
                val movieId = values["movieId"] as? Int ?: return null
                return Movie(movieId, "Test Movie")
            }
        }

        contextRunner.withBeans(Fetcher::class).run { context ->
            val provider = schemaProvider(applicationContext = context, federationEnabled = true)
            val graphQLSchema = provider.schema(schema).graphQLSchema

            assertThat(graphQLSchema.queryType.getFieldDefinition("_service")).isNotNull
            assertThat(graphQLSchema.queryType.getFieldDefinition("_entities")).isNotNull

            assertThat(graphQLSchema.getType("_Entity")).isNotNull

            val build = GraphQL.newGraphQL(graphQLSchema).build()
            val executionResult = build.execute("{_service { sdl }}")
            assertTrue(executionResult.isDataPresent)
        }
    }

    @Test
    fun `Federation disabled should NOT include _service and _entities queries`() {
        data class Movie(
            val movieId: Int,
            val title: String,
        )

        val schema =
            """
            type Query {
                hello: String
            }

            type Movie {
                movieId: Int!
                title: String
            }
            """.trimIndent()

        @DgsComponent
        class Fetcher {
            @DgsData(parentType = "Query", field = "hello")
            fun hello(): String = "Hello"

            @DgsEntityFetcher(name = "Movie")
            fun movieEntityFetcher(values: Map<String, Any>): Movie? {
                val movieId = values["movieId"] as? Int ?: return null
                return Movie(movieId, "Test Movie")
            }
        }

        contextRunner.withBeans(Fetcher::class).run { context ->
            val provider = schemaProvider(applicationContext = context, federationEnabled = false)
            val graphQLSchema = provider.schema(schema).graphQLSchema

            assertThat(graphQLSchema.queryType.getFieldDefinition("_service")).isNull()
            assertThat(graphQLSchema.queryType.getFieldDefinition("_entities")).isNull()

            assertThat(graphQLSchema.getType("_Entity")).isNull()

            val build = GraphQL.newGraphQL(graphQLSchema).build()

            val executionResult = build.execute("{hello}")
            assertTrue(executionResult.isDataPresent)
            val data = executionResult.getData<Map<String, *>>()!!
            assertEquals("Hello", data["hello"])

            val serviceResult = build.execute("{_service { sdl }}")
            assertThat(serviceResult.errors).isNotEmpty
        }
    }

    /** Holds an [ApplicationContext] other than the one DGS is configured with. */
    class OtherContext(
        val context: ApplicationContext,
    )

    /** Not a `@DgsComponent`; registered only through [DgsCodeRegistryBuilder.dataFetcher]. */
    class OtherContextFetcher {
        fun greeting(
            @InputArgument name: String,
        ): String = "Hello $name"
    }

    @DgsComponent
    class OtherContextRegistration(
        private val other: OtherContext,
    ) {
        @DgsCodeRegistry
        fun registry(
            builder: DgsCodeRegistryBuilder,
            @Suppress("unused_parameter") registry: TypeDefinitionRegistry?,
        ): DgsCodeRegistryBuilder {
            val bean = other.context.getBean(OtherContextFetcher::class.java)
            return builder.dataFetcher(
                FieldCoordinates.coordinates("Query", "greeting"),
                bean,
                bean.javaClass.getMethod("greeting", String::class.java),
                other.context,
            )
        }
    }

    @Test
    fun `DgsCodeRegistryBuilder method data fetcher resolves a parent type declared only by an extension`() {
        contextRunner.withBean(OtherContextFetcher::class.java).run { other ->
            contextRunner
                .withBean(OtherContext::class.java, other)
                .withBean(OtherContextRegistration::class.java)
                .run { primary ->
                    val provider = schemaProvider(applicationContext = primary)
                    val schema = provider.schema("extend type Query { greeting(name: String!): String }").graphQLSchema

                    val data =
                        GraphQL
                            .newGraphQL(schema)
                            .build()
                            .execute("""{ greeting(name: "DGS") }""")
                            .getData<Map<String, *>>()!!

                    assertEquals("Hello DGS", data["greeting"])
                }
        }
    }

    @DgsComponent
    class LeakingRegistration {
        var leaked: DgsCodeRegistryBuilder? = null

        @DgsCodeRegistry
        fun registry(
            builder: DgsCodeRegistryBuilder,
            @Suppress("unused_parameter") registry: TypeDefinitionRegistry?,
        ): DgsCodeRegistryBuilder {
            leaked = builder
            return builder
        }

        fun hello(): String = "Hello"
    }

    @Test
    fun `DgsCodeRegistryBuilder method data fetcher registration and setInstrumentation fail once the schema has been built`() {
        contextRunner.withBean(LeakingRegistration::class.java).run { context ->
            schemaProvider(applicationContext = context).schema("type Query { hello: String }")
            val registration = context.getBean(LeakingRegistration::class.java)

            assertThatThrownBy {
                registration.leaked!!.dataFetcher(
                    FieldCoordinates.coordinates("Query", "hello"),
                    registration,
                    LeakingRegistration::class.java.getMethod("hello"),
                )
            }.isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("schema has already been built")
            assertThatThrownBy {
                registration.leaked!!.setInstrumentation(FieldCoordinates.coordinates("Query", "hello"))
            }.isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("schema has already been built")
        }
    }

    @DgsComponent
    class AsyncFetcherRegistration {
        @DgsCodeRegistry
        fun registry(
            builder: DgsCodeRegistryBuilder,
            @Suppress("unused_parameter") registry: TypeDefinitionRegistry?,
        ): DgsCodeRegistryBuilder {
            val coordinates = FieldCoordinates.coordinates("Query", "hello")
            return builder
                .dataFetcher(coordinates, DataFetcher { CompletableFuture.completedFuture("Hello") })
                .setInstrumentation(coordinates, tracing = false)
        }
    }

    @Test
    fun `setInstrumentation with tracing false keeps metrics and turns tracing off`() {
        contextRunner.withBean(AsyncFetcherRegistration::class.java).run { context ->
            val provider = schemaProvider(applicationContext = context)
            provider.schema("type Query { hello: String }")

            assertThat(provider.isFieldMetricsInstrumentationEnabled("Query.hello")).isTrue
            assertThat(provider.isFieldTracingInstrumentationEnabled("Query.hello")).isFalse
        }
    }

    @Test
    fun `setInstrumentation fails on a builder not provided by DGS`() {
        contextRunner.run { context ->
            val builder = DgsCodeRegistryBuilder(emptyList(), GraphQLCodeRegistry.newCodeRegistry(), context)

            assertThatThrownBy {
                builder.setInstrumentation(FieldCoordinates.coordinates("Query", "hello"))
            }.isInstanceOf(IllegalStateException::class.java)
        }
    }

    /** A data loader without `@DgsDataLoader` on its class; the annotation is on the `@Bean` method. */
    class BeanMethodDataLoader : BatchLoader<String, String> {
        override fun load(keys: List<String>): CompletionStage<List<String>> = CompletableFuture.completedFuture(keys)
    }

    @Configuration(proxyBeanMethods = false)
    open class BeanMethodDataLoaderConfiguration {
        @Bean
        @DgsDataLoader(name = "beanMethodLoader")
        open fun beanMethodDataLoader(): BeanMethodDataLoader = BeanMethodDataLoader()

        @Bean
        open fun dataLoaderFetcher(): DataLoaderFetcher = DataLoaderFetcher()
    }

    /** Not a `@DgsComponent`; registered only through [DgsCodeRegistryBuilder.dataFetcher]. */
    class DataLoaderFetcher {
        fun loader(dfe: DgsDataFetchingEnvironment): String {
            dfe.getDataLoader<String, String>(BeanMethodDataLoader::class.java)
            return "method"
        }
    }

    @DgsComponent
    class DataLoaderFetcherRegistration(
        private val other: OtherContext,
    ) {
        @DgsCodeRegistry
        fun registry(
            builder: DgsCodeRegistryBuilder,
            @Suppress("unused_parameter") registry: TypeDefinitionRegistry?,
        ): DgsCodeRegistryBuilder {
            val bean = other.context.getBean(DataLoaderFetcher::class.java)
            return builder.dataFetcher(
                FieldCoordinates.coordinates("Query", "loader"),
                bean,
                bean.javaClass.getMethod("loader", DgsDataFetchingEnvironment::class.java),
                other.context,
            )
        }
    }

    @Test
    fun `DgsCodeRegistryBuilder method data fetcher resolves data loaders declared by bean methods of the given context`() {
        contextRunner.withUserConfiguration(BeanMethodDataLoaderConfiguration::class.java).run { other ->
            contextRunner
                .withBean(OtherContext::class.java, other.sourceApplicationContext)
                .withBean(DataLoaderFetcherRegistration::class.java)
                .run { primary ->
                    val processor =
                        object : DataFetcherResultProcessor {
                            override fun supportsType(originalResult: Any): Boolean = originalResult == "method"

                            override fun process(
                                originalResult: Any,
                                dfe: DgsDataFetchingEnvironment,
                            ): Any {
                                dfe.getDataLoader<String, String>(BeanMethodDataLoader::class.java)
                                return "$originalResult+processor"
                            }
                        }
                    val provider = schemaProvider(applicationContext = primary, dataFetcherResultProcessors = listOf(processor))
                    val schema = provider.schema("type Query { loader: String }").graphQLSchema
                    val dataLoaderRegistry =
                        DataLoaderRegistry().apply {
                            register("beanMethodLoader", DataLoaderFactory.newDataLoader(BeanMethodDataLoader()))
                        }

                    val result =
                        GraphQL
                            .newGraphQL(schema)
                            .build()
                            .execute(ExecutionInput.newExecutionInput("{ loader }").dataLoaderRegistry(dataLoaderRegistry))

                    assertThat(result.errors).isEmpty()
                    assertEquals("method+processor", result.getData<Map<String, *>>()!!["loader"])
                }
        }
    }
}
