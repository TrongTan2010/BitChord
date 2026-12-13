package com.music.bitchord.data.spotify

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class SpotifyLibraryAuthRetryTest {

    private lateinit var server: MockWebServer
    private lateinit var originalClientProvider: () -> OkHttpClient
    private lateinit var originalRestEndpoint: String
    private var originalAuth: SpotifyLibrary.Auth? = null
    private var originalOnUnauthorized: (suspend () -> Unit)? = null

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        originalClientProvider = SpotifyLibrary.httpClientProvider
        originalRestEndpoint = SpotifyLibrary.restEndpoint
        originalAuth = SpotifyLibrary.auth
        originalOnUnauthorized = SpotifyLibrary.onUnauthorized
    }

    @After
    fun tearDown() {
        SpotifyLibrary.httpClientProvider = originalClientProvider
        SpotifyLibrary.restEndpoint = originalRestEndpoint
        SpotifyLibrary.auth = originalAuth
        SpotifyLibrary.onUnauthorized = originalOnUnauthorized
        server.shutdown()
    }

    @Test
    fun searchTracks_refreshesBearerTokenOnceOn401AndRetries() = runBlocking {
        val tokenCalls = AtomicInteger(0)
        val unauthorizedCallbacks = AtomicInteger(0)

        SpotifyLibrary.httpClientProvider = { OkHttpClient() }
        SpotifyLibrary.restEndpoint = server.url("").toString().trimEnd('/')
        SpotifyLibrary.auth = SpotifyLibrary.Auth {
            val n = tokenCalls.incrementAndGet()
            SpotifyLibrary.Tokens(
                bearer = if (n == 1) "expired_bearer" else "fresh_bearer",
                clientToken = "client_tok",
            )
        }
        SpotifyLibrary.onUnauthorized = {
            unauthorizedCallbacks.incrementAndGet()
        }

        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"status":401,"message":"The access token expired"}}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "tracks": {
                    "items": [
                      {
                        "id": "track_123",
                        "name": "Starboy",
                        "duration_ms": 230000,
                        "artists": [{"name": "The Weeknd"}],
                        "album": {"name": "Starboy", "images": [{"url": "https://img.example/s.jpg", "width": 640}]}
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val tracks = SpotifyLibrary.searchTracks("Starboy", limit = 10)
        assertEquals(1, unauthorizedCallbacks.get())
        assertEquals(1, tracks.size)
        assertEquals("track_123", tracks[0].id)
        assertEquals("Starboy", tracks[0].title)
        assertEquals("The Weeknd", tracks[0].artist)

        val firstReq = server.takeRequest()
        val secondReq = server.takeRequest()
        assertEquals("Bearer expired_bearer", firstReq.getHeader("Authorization"))
        assertEquals("Bearer fresh_bearer", secondReq.getHeader("Authorization"))
    }

    @Test
    fun searchTracks_throwsSpotifyApiExceptionOnPersistent403() = runBlocking {
        SpotifyLibrary.httpClientProvider = { OkHttpClient() }
        SpotifyLibrary.restEndpoint = server.url("").toString().trimEnd('/')
        SpotifyLibrary.auth = SpotifyLibrary.Auth {
            SpotifyLibrary.Tokens(bearer = "valid_bearer", clientToken = null)
        }
        SpotifyLibrary.onUnauthorized = {}

        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"status":403,"message":"Forbidden"}}"""))

        val error = runCatching { SpotifyLibrary.searchTracks("Blocked") }.exceptionOrNull()
        assertTrue(error is SpotifyApiException)
        assertEquals(403, (error as SpotifyApiException).statusCode)
    }
}
