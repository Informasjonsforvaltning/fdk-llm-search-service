package no.digdir.fdk.search.llm.configuration

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties("ai")
data class AiProperties(var vertex: VertexProperties? = null, var search: SearchProperties? = null)

data class VertexProperties(
    var endpoint: String? = null,
    var project: String? = null,
    var location: String? = null,
    var llmEndpoint: String? = null,
    var llmLocation: String? = null,
    var llmModelName: String? = null,
    var embeddingModelName: String? = null,
    var maxOutputTokens: Int? = null,
    var topP: Float? = null,
    var temperature: Float? = null,
    var seed: Int? = null,
)

data class SearchProperties(
    var numMatches: Int = 10,
    var simThreshold: Float = 0.3f,
    var candidatePoolSize: Int = 40,
    var maxPerSeries: Int = 2,
    var hybridSearch: Boolean = true,
    // Per replica, across all clients
    var maxPerMinute: Int = 15,
)
