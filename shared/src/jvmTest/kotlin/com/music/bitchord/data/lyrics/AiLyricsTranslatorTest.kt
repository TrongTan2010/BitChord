package com.music.bitchord.data.lyrics

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AiLyricsTranslatorTest {

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OkHttpClient()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun fetchModels_geminiFiltersGenerateContentAndSortsFlashFirst() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "models": [
                        {
                          "name": "models/embedding-001",
                          "displayName": "Embedding",
                          "supportedGenerationMethods": ["embedContent"]
                        },
                        {
                          "name": "models/gemini-2.0-pro",
                          "displayName": "Gemini 2.0 Pro",
                          "supportedGenerationMethods": ["generateContent"]
                        },
                        {
                          "name": "models/gemini-2.5-flash",
                          "displayName": "Gemini 2.5 Flash",
                          "supportedGenerationMethods": ["generateContent"]
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )

        val config = AiLyricsConfig(
            provider = AiLyricsProvider.GEMINI_AI_STUDIO,
            apiKey = "test-gemini-key",
        )
        val result = AiLyricsTranslator.fetchModels(
            config = config,
            client = client,
            geminiBaseUrl = server.url("").toString().trimEnd('/'),
        )

        val models = result.getOrThrow()
        assertEquals(2, models.size)
        assertEquals("gemini-2.5-flash", models[0].id)
        assertEquals("gemini-2.0-pro", models[1].id)
        val req = server.takeRequest()
        assertTrue(req.path!!.contains("key=test-gemini-key"))
    }

    @Test
    fun testKey_returnsFailureOn401() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":{"message":"Invalid API key"}}"""),
        )

        val config = AiLyricsConfig(
            provider = AiLyricsProvider.OPENAI_COMPATIBLE,
            apiKey = "bad-key",
            baseUrl = server.url("/v1").toString().trimEnd('/'),
            model = "gpt-4o-mini",
        )
        val res = AiLyricsTranslator.testKey(config = config, client = client)
        assertTrue(res is KeyTestResult.Failure)
        val failure = res as KeyTestResult.Failure
        assertTrue(failure.error.contains("Invalid API key"))
    }

    @Test
    fun translateLines_geminiReturnsExactLineCount() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "candidates": [
                        {
                          "content": {
                            "parts": [
                              {"text": "[\"Dòng một\",\"Dòng hai\"]"}
                            ]
                          }
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )

        val config = AiLyricsConfig(
            provider = AiLyricsProvider.GEMINI_AI_STUDIO,
            apiKey = "gem-key",
            model = "gemini-2.5-flash",
        )
        val translated = AiLyricsTranslator.translateLines(
            lines = listOf("Line one", "Line two"),
            targetLanguage = "Vietnamese",
            config = config,
            client = client,
            geminiBaseUrl = server.url("").toString().trimEnd('/'),
        )

        assertEquals(listOf("Dòng một", "Dòng hai"), translated)
        val req = server.takeRequest()
        assertTrue(req.path!!.contains("/v1beta/models/gemini-2.5-flash:generateContent"))
    }

    @Test
    fun translateLines_openaiStripsMarkdownFenceAndHandlesLineMismatch() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "choices": [
                        {
                          "message": {
                            "content": "```json\n[\"Xin chào\", \"Thế giới\"]\n```"
                          }
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )

        val base = server.url("/v1").toString().trimEnd('/')
        val config = AiLyricsConfig(
            provider = AiLyricsProvider.OPENAI_COMPATIBLE,
            apiKey = "openai-key",
            baseUrl = base,
            model = "gpt-4o-mini",
        )
        val ok = AiLyricsTranslator.translateLines(
            lines = listOf("Hello", "World"),
            targetLanguage = "Vietnamese",
            config = config,
            client = client,
        )
        assertEquals(listOf("Xin chào", "Thế giới"), ok)

        // Now return mismatched array size (1 instead of 2) -> must return null cleanly
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"choices":[{"message":{"content":"[\"Only one line\"]"}}]}"""),
        )
        val mismatch = AiLyricsTranslator.translateLines(
            lines = listOf("Hello", "World"),
            targetLanguage = "Vietnamese",
            config = config,
            client = client,
        )
        assertNull(mismatch)
    }
}
