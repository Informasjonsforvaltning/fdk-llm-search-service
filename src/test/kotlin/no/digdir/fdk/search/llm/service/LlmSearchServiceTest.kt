package no.digdir.fdk.search.llm.service

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.github.resilience4j.ratelimiter.RequestNotPermitted
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import no.digdir.fdk.search.llm.configuration.AiProperties
import no.digdir.fdk.search.llm.configuration.SearchProperties
import no.digdir.fdk.search.llm.model.AIResult
import no.digdir.fdk.search.llm.model.AIResultHit
import no.digdir.fdk.search.llm.model.LlmSearchOperation
import no.digdir.fdk.search.llm.model.SearchType
import no.digdir.fdk.search.llm.model.TextEmbedding
import no.digdir.fdk.search.llm.repository.SearchQueryRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.test.context.ActiveProfiles
import kotlin.test.assertEquals

@ActiveProfiles("test")
class LlmSearchServiceTest {
    private val searchAssistant = mockk<SearchAssistant>()
    private val embeddingService = mockk<EmbeddingService>()
    private val searchQueryRepository = mockk<SearchQueryRepository>()
    private val aiProperties = AiProperties(search = SearchProperties(numMatches = 10, simThreshold = 0.3f, candidatePoolSize = 10))
    private val meterRegistry = SimpleMeterRegistry()

    private val llmSearchService = LlmSearchService(searchAssistant, embeddingService, searchQueryRepository, aiProperties, meterRegistry)

    private val logAppender = ListAppender<ILoggingEvent>()
    private val serviceLogger = LoggerFactory.getLogger(LlmSearchService::class.java) as Logger

    @BeforeEach
    fun attachAppender() {
        logAppender.start()
        serviceLogger.addAppender(logAppender)
    }

    @AfterEach
    fun detachAppender() {
        serviceLogger.detachAppender(logAppender)
        logAppender.list.clear()
    }

    private fun llmSearchEvent(): ILoggingEvent? = logAppender.list.find { it.message == "llm_search completed" }

    @Test
    fun `llm search should return three hits`() {
        val aiResult =
            AIResult(
                sensitive = false,
                hits =
                listOf(
                    AIResultHit("12345", "Kjøretøystatistikk", "Inneholder informasjon om Tesla-biler."),
                    AIResultHit("12346", "Teknisk kjøretøyinformasjon", "Inneholder teknisk informasjon om elbiler."),
                    AIResultHit("12347", "Kjøretøyopplysninger", "Inneholder informasjon om registrerte kjøretøy."),
                ),
            )

        every { searchQueryRepository.saveSearchQuery("Tesla", any(), any(), false) } returns Unit
        every { searchAssistant.answer(any(), "Tesla") } returns aiResult
        every { embeddingService.similaritySearch("Tesla", SearchType.DATASET, 0.3f, 10, true) } returns
            listOf(
                TextEmbedding(
                    "12345",
                    "content",
                    false,
                    1612137600000,
                    mapOf(
                        "title" to "Kjøretøystatistikk",
                        "publisher" to "Statistisk sentralbyrå",
                        "publisherId" to "1234",
                        "type" to SearchType.DATASET.name,
                        "description" to "Statistikk over registrerte kjøretøy.",
                    ),
                ),
                TextEmbedding(
                    "12346",
                    "content",
                    false,
                    1612137600000,
                    mapOf(
                        "title" to "Teknisk kjøretøyinformasjon",
                        "publisher" to "Statistisk sentralbyrå",
                        "publisherId" to "1234",
                        "type" to SearchType.DATASET.name,
                    ),
                ),
                TextEmbedding(
                    "12347",
                    "content",
                    false,
                    1612137600000,
                    mapOf(
                        "title" to "Kjøretøyopplysninger",
                        "publisher" to "Statistisk sentralbyrå",
                        "publisherId" to "1234",
                        "type" to SearchType.DATASET.name,
                    ),
                ),
            )

        val result = llmSearchService.search(LlmSearchOperation("Tesla"))
        assertEquals(3, result.hits.size)

        assertEquals("Kjøretøystatistikk", result.hits[0].title)
        assertEquals("Teknisk kjøretøyinformasjon", result.hits[1].title)
        assertEquals("Kjøretøyopplysninger", result.hits[2].title)

        assertEquals("Statistisk sentralbyrå", result.hits[0].publisher)
        assertEquals("1234", result.hits[0].publisherId)
        assertEquals("Statistikk over registrerte kjøretøy.", result.hits[0].description)
        assertEquals("Inneholder informasjon om Tesla-biler.", result.hits[0].rationale)
        assertEquals("", result.hits[1].description)
        assertEquals("Inneholder teknisk informasjon om elbiler.", result.hits[1].rationale)

        verify {
            searchQueryRepository.saveSearchQuery("Tesla", 3, 3, false)
        }
    }

    @Test
    fun `llm search fetches a candidate pool and sends only the newest member of a series to the llm`() {
        val service =
            LlmSearchService(
                searchAssistant,
                embeddingService,
                searchQueryRepository,
                AiProperties(search = SearchProperties(numMatches = 10, simThreshold = 0.3f, candidatePoolSize = 40, maxPerSeries = 1)),
                meterRegistry,
            )
        val summaries = mutableListOf<String>()

        every { searchQueryRepository.saveSearchQuery("tilskudd", any(), any(), false) } returns Unit
        every { searchAssistant.answer(capture(summaries), "tilskudd") } returns AIResult(false, emptyList())
        every { embeddingService.similaritySearch("tilskudd", SearchType.DATASET, 0.3f, 40, true) } returns
            listOf(2014, 2015, 2026).map { year ->
                TextEmbedding(
                    "id-$year",
                    "content",
                    false,
                    1612137600000,
                    mapOf("title" to "Tilskudd $year", "publisherId" to "1234", "type" to SearchType.DATASET.name),
                )
            }

        service.search(LlmSearchOperation("tilskudd"))

        assert(summaries.single().contains("id-2026"))
        assert(!summaries.single().contains("id-2014"))
        verify { searchQueryRepository.saveSearchQuery("tilskudd", 1, 0, false) }
    }

    @Test
    fun `llm search sends id, content and metadata but not harvest timestamp to the llm`() {
        val summaries = mutableListOf<String>()

        every { searchQueryRepository.saveSearchQuery("tilskudd", any(), any(), false) } returns Unit
        every { searchAssistant.answer(capture(summaries), "tilskudd") } returns AIResult(false, emptyList())
        every { embeddingService.similaritySearch("tilskudd", SearchType.DATASET, 0.3f, 10, true) } returns
            listOf(
                TextEmbedding(
                    "id-2026",
                    "content",
                    false,
                    1612137600000,
                    mapOf("title" to "Tilskudd 2026", "type" to SearchType.DATASET.name, "issued" to "2026-04-09"),
                ),
            )

        llmSearchService.search(LlmSearchOperation("tilskudd"))

        assertEquals(
            """[{"id":"id-2026","content":"content","metadata":{"title":"Tilskudd 2026","type":"DATASET","issued":"2026-04-09"}}]""",
            summaries.single(),
        )
    }

    @Test
    fun `llm search should return no hits when no embeddings match`() {
        every { searchQueryRepository.saveSearchQuery("Noe som ikke finnes", any(), any(), false) } returns Unit
        every { searchAssistant.answer(any(), "Noe som ikke finnes") } returns AIResult(false, emptyList())
        every { embeddingService.similaritySearch("Noe som ikke finnes", SearchType.DATASET, 0.3f, 10, true) } returns emptyList()

        val result = llmSearchService.search(LlmSearchOperation("Noe som ikke finnes"))
        assertEquals(0, result.hits.size)

        verify {
            searchQueryRepository.saveSearchQuery("Noe som ikke finnes", 0, 0, false)
        }
    }

    @Test
    fun `llm search should return no hits when llm filters summaries`() {
        every { searchQueryRepository.saveSearchQuery("Noe som ikke finnes", any(), any(), false) } returns Unit
        every { searchAssistant.answer(any(), "Noe som ikke finnes") } returns AIResult(false, emptyList())
        every { embeddingService.similaritySearch("Noe som ikke finnes", SearchType.DATASET, 0.3f, 10, true) } returns
            listOf(
                TextEmbedding(
                    "12345",
                    "content",
                    false,
                    1612137600000,
                    mapOf(
                        "title" to "Kjøretøystatistikk",
                        "publisher" to "Statistisk sentralbyrå",
                        "publisherId" to "1234",
                        "type" to SearchType.DATASET.name,
                    ),
                ),
                TextEmbedding(
                    "12346",
                    "content",
                    false,
                    1612137600000,
                    mapOf(
                        "title" to "Teknisk kjøretøyinformasjon",
                        "publisher" to "Statistisk sentralbyrå",
                        "publisherId" to "1234",
                        "type" to SearchType.DATASET.name,
                    ),
                ),
                TextEmbedding(
                    "12347",
                    "content",
                    false,
                    1612137600000,
                    mapOf(
                        "title" to "Kjøretøyopplysninger",
                        "publisher" to "Statistisk sentralbyrå",
                        "publisherId" to "1234",
                        "type" to SearchType.DATASET.name,
                    ),
                ),
            )

        val result = llmSearchService.search(LlmSearchOperation("Noe som ikke finnes"))
        assertEquals(0, result.hits.size)

        verify {
            searchQueryRepository.saveSearchQuery("Noe som ikke finnes", 3, 0, false)
        }
    }

    @Test
    fun `llm search should return no hits when assistant throws`() {
        every { searchQueryRepository.saveSearchQuery("Tesla", any(), any(), false) } returns Unit
        every { searchAssistant.answer(any(), "Tesla") } throws RuntimeException("malformed response")
        every { embeddingService.similaritySearch("Tesla", SearchType.DATASET, 0.3f, 10, true) } returns
            listOf(
                TextEmbedding(
                    "12345",
                    "content",
                    false,
                    1612137600000,
                    mapOf(
                        "title" to "Kjøretøystatistikk",
                        "publisher" to "Statistisk sentralbyrå",
                        "publisherId" to "1234",
                        "type" to SearchType.DATASET.name,
                    ),
                ),
            )

        val result = llmSearchService.search(LlmSearchOperation("Tesla"))
        assertEquals(0, result.hits.size)

        verify {
            searchQueryRepository.saveSearchQuery("Tesla", 1, 0, false)
        }
    }

    @Test
    fun `llm search query must have a minimal length of 3 characters`() {
        val exception =
            assertThrows(IllegalArgumentException::class.java) {
                llmSearchService.search(LlmSearchOperation("ab"))
            }
        assertEquals("Query must be at least 3 characters long", exception.message)
    }

    @Test
    fun `llm search query cannot be longer than 255 characters`() {
        val exception =
            assertThrows(IllegalArgumentException::class.java) {
                llmSearchService.search(LlmSearchOperation("a".repeat(256)))
            }
        assertEquals("Query cannot be longer than 255 characters", exception.message)
    }

    @Test
    fun `llm search with concept type should filter by concept`() {
        val aiResult =
            AIResult(
                sensitive = false,
                hits = listOf(AIResultHit("concept-123", "Test Concept", "Relevant concept")),
            )

        every { searchQueryRepository.saveSearchQuery("concept search", any(), any(), false) } returns Unit
        every { searchAssistant.answer(any(), "concept search") } returns aiResult
        every { embeddingService.similaritySearch("concept search", SearchType.CONCEPT, 0.3f, 10, true) } returns
            listOf(
                TextEmbedding(
                    "concept-123",
                    "content",
                    false,
                    1612137600000,
                    mapOf(
                        "title" to "Test Concept",
                        "publisher" to "Test Publisher",
                        "publisherId" to "pub-123",
                        "type" to SearchType.CONCEPT.name,
                    ),
                ),
            )

        val result = llmSearchService.search(LlmSearchOperation("concept search", SearchType.CONCEPT))
        assertEquals(1, result.hits.size)
        assertEquals("Test Concept", result.hits[0].title)
        assertEquals(SearchType.CONCEPT.name, result.hits[0].type)

        verify {
            embeddingService.similaritySearch("concept search", SearchType.CONCEPT, 0.3f, 10, true)
        }
    }

    @Test
    fun `llm search with data service type should filter by data service`() {
        val aiResult =
            AIResult(
                sensitive = false,
                hits = listOf(AIResultHit("dataservice-123", "Test DataService", "Relevant data service")),
            )

        every { searchQueryRepository.saveSearchQuery("dataservice search", any(), any(), false) } returns Unit
        every { searchAssistant.answer(any(), "dataservice search") } returns aiResult
        every { embeddingService.similaritySearch("dataservice search", SearchType.DATA_SERVICE, 0.3f, 10, true) } returns
            listOf(
                TextEmbedding(
                    "dataservice-123",
                    "content",
                    false,
                    1612137600000,
                    mapOf(
                        "title" to "Test DataService",
                        "publisher" to "Test Publisher",
                        "publisherId" to "pub-123",
                        "type" to SearchType.DATA_SERVICE.name,
                    ),
                ),
            )

        val result = llmSearchService.search(LlmSearchOperation("dataservice search", SearchType.DATA_SERVICE))
        assertEquals(1, result.hits.size)
        assertEquals("Test DataService", result.hits[0].title)
        assertEquals(SearchType.DATA_SERVICE.name, result.hits[0].type)

        verify {
            embeddingService.similaritySearch("dataservice search", SearchType.DATA_SERVICE, 0.3f, 10, true)
        }
    }

    @Test
    fun `llm search defaults to dataset type when not specified`() {
        val aiResult =
            AIResult(
                sensitive = false,
                hits = listOf(AIResultHit("dataset-123", "Test Dataset", "Relevant dataset")),
            )

        every { searchQueryRepository.saveSearchQuery("default search", any(), any(), false) } returns Unit
        every { searchAssistant.answer(any(), "default search") } returns aiResult
        every { embeddingService.similaritySearch("default search", SearchType.DATASET, 0.3f, 10, true) } returns
            listOf(
                TextEmbedding(
                    "dataset-123",
                    "content",
                    false,
                    1612137600000,
                    mapOf(
                        "title" to "Test Dataset",
                        "publisher" to "Test Publisher",
                        "publisherId" to "pub-123",
                        "type" to SearchType.DATASET.name,
                    ),
                ),
            )

        val result = llmSearchService.search(LlmSearchOperation("default search"))
        assertEquals(1, result.hits.size)
        assertEquals("Test Dataset", result.hits[0].title)
        assertEquals(SearchType.DATASET.name, result.hits[0].type)

        verify {
            embeddingService.similaritySearch("default search", SearchType.DATASET, 0.3f, 10, true)
        }
    }

    @Test
    fun `records metrics counter with expected tags on normal search`() {
        val aiResult =
            AIResult(
                sensitive = false,
                hits = listOf(AIResultHit("12345", "Kjøretøystatistikk", "Inneholder informasjon om Tesla-biler.")),
            )

        every { searchQueryRepository.saveSearchQuery("Tesla metric", any(), any(), false) } returns Unit
        every { searchAssistant.answer(any(), "Tesla metric") } returns aiResult
        every { embeddingService.similaritySearch("Tesla metric", SearchType.DATASET, 0.3f, 10, true) } returns
            listOf(
                TextEmbedding(
                    "12345",
                    "content",
                    false,
                    1612137600000,
                    mapOf(
                        "title" to "Kjøretøystatistikk",
                        "publisher" to "Statistisk sentralbyrå",
                        "publisherId" to "1234",
                        "type" to SearchType.DATASET.name,
                    ),
                ),
            )

        llmSearchService.search(LlmSearchOperation("Tesla metric"))

        val counter =
            meterRegistry
                .find("fdk_llm_search_queries_total")
                .tag("type", SearchType.DATASET.name)
                .tag("zero_hits", "false")
                .tag("llm_failed", "false")
                .tag("sensitive", "false")
                .counter()
        assertEquals(1.0, counter?.count())

        val embeddingSummary =
            meterRegistry
                .find("fdk_llm_search_hits")
                .tag("stage", "embedding")
                .summary()
        assertEquals(1L, embeddingSummary?.count())

        val llmSummary =
            meterRegistry
                .find("fdk_llm_search_hits")
                .tag("stage", "llm")
                .summary()
        assertEquals(1L, llmSummary?.count())
    }

    @Test
    fun `records llm_failed=true when assistant throws`() {
        every { searchQueryRepository.saveSearchQuery("Tesla fail", any(), any(), false) } returns Unit
        every { searchAssistant.answer(any(), "Tesla fail") } throws RuntimeException("malformed response")
        every { embeddingService.similaritySearch("Tesla fail", SearchType.DATASET, 0.3f, 10, true) } returns
            listOf(
                TextEmbedding(
                    "12345",
                    "content",
                    false,
                    1612137600000,
                    mapOf(
                        "title" to "Kjøretøystatistikk",
                        "publisher" to "Statistisk sentralbyrå",
                        "publisherId" to "1234",
                        "type" to SearchType.DATASET.name,
                    ),
                ),
            )

        llmSearchService.search(LlmSearchOperation("Tesla fail"))

        val counter =
            meterRegistry
                .find("fdk_llm_search_queries_total")
                .tag("type", SearchType.DATASET.name)
                .tag("zero_hits", "true")
                .tag("llm_failed", "true")
                .counter()
        assertEquals(1.0, counter?.count())
    }

    @Test
    fun `records zero_hits=true when llm returns no hits`() {
        every { searchQueryRepository.saveSearchQuery("empty query", any(), any(), false) } returns Unit
        every { searchAssistant.answer(any(), "empty query") } returns AIResult(false, emptyList())
        every { embeddingService.similaritySearch("empty query", SearchType.DATASET, 0.3f, 10, true) } returns emptyList()

        llmSearchService.search(LlmSearchOperation("empty query"))

        val counter =
            meterRegistry
                .find("fdk_llm_search_queries_total")
                .tag("zero_hits", "true")
                .tag("llm_failed", "false")
                .counter()
        assertEquals(1.0, counter?.count())
    }

    @Test
    fun `records sensitive=true tag when result is flagged sensitive`() {
        every { searchQueryRepository.saveSearchQuery("Personnummer 12345678901", any(), any(), true) } returns Unit
        every { searchAssistant.answer(any(), "Personnummer 12345678901") } returns AIResult(sensitive = true, hits = emptyList())
        every { embeddingService.similaritySearch("Personnummer 12345678901", SearchType.DATASET, 0.3f, 10, true) } returns emptyList()

        llmSearchService.search(LlmSearchOperation("Personnummer 12345678901"))

        val counter =
            meterRegistry
                .find("fdk_llm_search_queries_total")
                .tag("sensitive", "true")
                .counter()
        assertEquals(1.0, counter?.count())
    }

    @Test
    fun `llm search with ALL type should search across all resource types`() {
        val aiResult =
            AIResult(
                sensitive = false,
                hits = listOf(AIResultHit("mixed-123", "Mixed Resource", "Relevant resource")),
            )

        every { searchQueryRepository.saveSearchQuery("all types search", any(), any(), false) } returns Unit
        every { searchAssistant.answer(any(), "all types search") } returns aiResult
        every { embeddingService.similaritySearch("all types search", null, 0.3f, 10, true) } returns
            listOf(
                TextEmbedding(
                    "mixed-123",
                    "content",
                    false,
                    1612137600000,
                    mapOf(
                        "title" to "Mixed Resource",
                        "publisher" to "Test Publisher",
                        "publisherId" to "pub-123",
                        "type" to SearchType.DATASET.name,
                    ),
                ),
            )

        val result = llmSearchService.search(LlmSearchOperation("all types search", SearchType.ALL))
        assertEquals(1, result.hits.size)
        assertEquals("Mixed Resource", result.hits[0].title)

        verify {
            embeddingService.similaritySearch("all types search", null, 0.3f, 10, true)
        }
    }

    @Test
    fun `logs embedding_hits when llm returns zero hits but embeddings exist`() {
        every { searchQueryRepository.saveSearchQuery("Noe som ikke finnes", any(), any(), false) } returns Unit
        every { searchAssistant.answer(any(), "Noe som ikke finnes") } returns AIResult(false, emptyList())
        every { embeddingService.similaritySearch("Noe som ikke finnes", SearchType.DATASET, 0.3f, 10, true) } returns
            listOf(
                TextEmbedding(
                    "12345",
                    "Kjøretøystatistikk innhold",
                    false,
                    1612137600000,
                    mapOf(
                        "publisherId" to "1234",
                        "type" to SearchType.DATASET.name,
                    ),
                ),
                TextEmbedding(
                    "12346",
                    "Teknisk kjøretøy innhold",
                    false,
                    1612137600000,
                    mapOf(
                        "publisherId" to "5678",
                        "type" to SearchType.DATASET.name,
                    ),
                ),
            )

        llmSearchService.search(LlmSearchOperation("Noe som ikke finnes"))

        val embeddingHits = llmSearchEvent()?.mdcPropertyMap?.get("embedding_hits")
        assertEquals(
            """[{"id":"12345","type":"DATASET","publisherId":"1234","content":"Kjøretøystatistikk innhold"},""" +
                """{"id":"12346","type":"DATASET","publisherId":"5678","content":"Teknisk kjøretøy innhold"}]""",
            embeddingHits,
        )
    }

    @Test
    fun `omits embedding_hits when llm returns hits`() {
        val aiResult =
            AIResult(
                sensitive = false,
                hits = listOf(AIResultHit("12345", "Kjøretøystatistikk", "Relevant")),
            )
        every { searchQueryRepository.saveSearchQuery("Tesla", any(), any(), false) } returns Unit
        every { searchAssistant.answer(any(), "Tesla") } returns aiResult
        every { embeddingService.similaritySearch("Tesla", SearchType.DATASET, 0.3f, 10, true) } returns
            listOf(
                TextEmbedding(
                    "12345",
                    "content",
                    false,
                    1612137600000,
                    mapOf(
                        "publisherId" to "1234",
                        "type" to SearchType.DATASET.name,
                    ),
                ),
            )

        llmSearchService.search(LlmSearchOperation("Tesla"))

        assertEquals(null, llmSearchEvent()?.mdcPropertyMap?.get("embedding_hits"))
    }

    @Test
    fun `omits embedding_hits when query is sensitive`() {
        every { searchQueryRepository.saveSearchQuery("Personnummer 12345678901", any(), any(), true) } returns Unit
        every { searchAssistant.answer(any(), "Personnummer 12345678901") } returns AIResult(sensitive = true, hits = emptyList())
        every { embeddingService.similaritySearch("Personnummer 12345678901", SearchType.DATASET, 0.3f, 10, true) } returns
            listOf(
                TextEmbedding(
                    "12345",
                    "content",
                    false,
                    1612137600000,
                    mapOf(
                        "publisherId" to "1234",
                        "type" to SearchType.DATASET.name,
                    ),
                ),
            )

        llmSearchService.search(LlmSearchOperation("Personnummer 12345678901"))

        assertEquals(null, llmSearchEvent()?.mdcPropertyMap?.get("embedding_hits"))
    }

    @Test
    fun `llm search should reject searches above the limit without calling the model`() {
        val limited =
            LlmSearchService(
                searchAssistant,
                embeddingService,
                searchQueryRepository,
                AiProperties(search = SearchProperties(maxPerMinute = 2)),
                meterRegistry,
            )
        every { embeddingService.similaritySearch(any(), any(), any(), any(), any()) } returns emptyList()
        every { searchAssistant.answer(any(), any()) } returns AIResult(sensitive = false, hits = emptyList())
        every { searchQueryRepository.saveSearchQuery(any(), any(), any(), any()) } returns Unit

        repeat(2) { limited.search(LlmSearchOperation("tesla")) }
        assertThrows(RequestNotPermitted::class.java) { limited.search(LlmSearchOperation("tesla")) }

        verify(exactly = 2) { searchAssistant.answer(any(), any()) }
        verify(exactly = 2) { embeddingService.similaritySearch(any(), any(), any(), any(), any()) }
        assertEquals(1.0, meterRegistry.counter("fdk_llm_search_rejected_total").count())
    }
}
