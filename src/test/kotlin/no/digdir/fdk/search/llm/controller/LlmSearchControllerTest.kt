package no.digdir.fdk.search.llm.controller

import io.github.resilience4j.ratelimiter.RateLimiter
import io.github.resilience4j.ratelimiter.RequestNotPermitted
import io.mockk.every
import io.mockk.mockk
import no.digdir.fdk.search.llm.model.LlmSearchOperation
import no.digdir.fdk.search.llm.service.LlmSearchService
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import kotlin.test.assertEquals

class LlmSearchControllerTest {
    private val llmSearchService = mockk<LlmSearchService>()

    @Test
    fun `answers 429 when the search limit is reached`() {
        every { llmSearchService.search(any()) } throws
            RequestNotPermitted.createRequestNotPermitted(RateLimiter.ofDefaults("test"))

        val exception =
            assertThrows(ResponseStatusException::class.java) {
                LlmSearchController(llmSearchService).search(LlmSearchOperation("tesla"))
            }

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, exception.statusCode)
    }
}
