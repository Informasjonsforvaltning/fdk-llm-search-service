package no.digdir.fdk.search.llm.configuration

import com.google.cloud.vertexai.VertexAI
import com.google.cloud.vertexai.generativeai.GenerativeModel
import dev.langchain4j.model.chat.ChatModel
import no.digdir.fdk.search.llm.service.SearchAssistant
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.test.util.ReflectionTestUtils
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class LlmConfigTest {
    @EnableConfigurationProperties(AiProperties::class)
    private class PropertiesConfig

    private val contextRunner =
        ApplicationContextRunner()
            .withInitializer(ConfigDataApplicationContextInitializer())
            .withUserConfiguration(PropertiesConfig::class.java, LlmConfig::class.java)
            .withPropertyValues(
                "ai.vertex.endpoint=embedding.example.com:443",
                "ai.vertex.project=test-project",
                "ai.vertex.location=embedding-location",
            )

    @Test
    fun chatModelUsesItsOwnEndpointAndLocation() {
        contextRunner.run { context ->
            val chatModel = context.getBean(ChatModel::class.java)
            val vertexAI = ReflectionTestUtils.getField(chatModel, "vertexAI") as VertexAI

            assertEquals("aiplatform.eu.rep.googleapis.com", vertexAI.apiEndpoint)
            assertEquals("eu", vertexAI.location)
            assertEquals("test-project", vertexAI.projectId)
            assertNotNull(context.getBean(SearchAssistant::class.java))
        }
    }

    @Test
    fun chatModelIsConfiguredForStableAnswers() {
        contextRunner.run { context ->
            val chatModel = context.getBean(ChatModel::class.java)
            val generativeModel = ReflectionTestUtils.getField(chatModel, "generativeModel") as GenerativeModel

            assertEquals("gemini-3.1-flash-lite", generativeModel.modelName)
            assertEquals(0.0f, generativeModel.generationConfig.temperature)
            assertEquals(42, generativeModel.generationConfig.seed)
        }
    }

    @Test
    fun chatModelFailsFastWithoutVertexSettings() {
        assertFailsWith<IllegalArgumentException> { LlmConfig().chatModel(AiProperties()) }
    }
}
