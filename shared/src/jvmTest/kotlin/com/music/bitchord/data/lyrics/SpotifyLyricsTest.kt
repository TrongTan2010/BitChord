package com.music.bitchord.data.lyrics

import com.music.bitchord.data.spotify.SpotifyLibrary
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SpotifyLyricsTest {

    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var server: MockWebServer
    private lateinit var originalClientProvider: () -> OkHttpClient
    private lateinit var originalSpclientEndpoint: String
    private var originalAuth: SpotifyLibrary.Auth? = null

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        originalClientProvider = SpotifyLibrary.httpClientProvider
        originalSpclientEndpoint = SpotifyLibrary.spclientEndpoint
        originalAuth = SpotifyLibrary.auth
    }

    @After
    fun tearDown() {
        SpotifyLibrary.httpClientProvider = originalClientProvider
        SpotifyLibrary.spclientEndpoint = originalSpclientEndpoint
        SpotifyLibrary.auth = originalAuth
        server.shutdown()
    }

    @Test
    fun parseLineSyncedColorLyricsWithInstrumentalMarker() {
        val root = json.parseToJsonElement(
            """
            {
              "lyrics": {
                "syncType": "LINE_SYNCED",
                "lines": [
                  {"startTimeMs": "5000", "words": "First line", "endTimeMs": "8000"},
                  {"startTimeMs": "8000", "words": "♪", "endTimeMs": "14000"},
                  {"startTimeMs": "14000", "words": "Second line", "endTimeMs": "18000"}
                ]
              }
            }
            """.trimIndent(),
        ).jsonObject

        val lines = parseSpotifyColorLyrics(root)
        assertNotNull(lines)
        val sung = lines!!.filterNot { it.isGap }
        assertEquals(listOf("First line", "Second line"), sung.map { it.text })
        assertEquals(listOf(5_000L, 14_000L), sung.map { it.timeMs })
        assertEquals(8_000L, sung[0].sungUntilMs)
        assertTrue(lines.any { it.isGap })
    }

    @Test
    fun parseSyllableSyncedColorLyricsIntoWordsAndSyllables() {
        val root = json.parseToJsonElement(
            """
            {
              "lyrics": {
                "syncType": "SYLLABLE_SYNCED",
                "lines": [
                  {
                    "startTimeMs": "1000",
                    "words": "long enough",
                    "endTimeMs": "2600",
                    "syllables": [
                      {"startTimeMs": "1000", "numChars": 5},
                      {"startTimeMs": "1500", "numChars": 1},
                      {"startTimeMs": "1800", "numChars": 5}
                    ]
                  }
                ]
              }
            }
            """.trimIndent(),
        ).jsonObject

        val lines = parseSpotifyColorLyrics(root)
        assertNotNull(lines)
        val line = lines!!.single { !it.isGap }
        assertTrue(line.isWordSynced)
        assertEquals(listOf("long", "enough"), line.words.map { it.text })
        assertEquals(2, line.words[1].syllables.size)
        assertEquals(1_500L, line.words[1].startMs)
        assertEquals(2_600L, line.words[1].endMs)
    }

    @Test
    fun parseUnsyncedColorLyricsReturnsPlainLines() {
        val root = json.parseToJsonElement(
            """
            {
              "lyrics": {
                "syncType": "UNSYNCED",
                "lines": [
                  {"startTimeMs": "0", "words": "Plain one"},
                  {"startTimeMs": "0", "words": "♪"},
                  {"startTimeMs": "0", "words": "Plain two"}
                ]
              }
            }
            """.trimIndent(),
        ).jsonObject

        val lines = parseSpotifyColorLyrics(root)
        assertNotNull(lines)
        assertEquals(listOf("Plain one", "Plain two"), lines!!.map { it.text })
        assertTrue(lines.all { it.timeMs == 0L })
    }

    @Test
    fun directSpotifyTrackIdFetchesColorLyricsWithoutSearch() = runBlocking {
        SpotifyLibrary.httpClientProvider = { OkHttpClient() }
        SpotifyLibrary.spclientEndpoint = server.url("").toString().trimEnd('/')
        SpotifyLibrary.auth = SpotifyLibrary.Auth {
            SpotifyLibrary.Tokens(bearer = "sp_bearer", clientToken = "sp_client")
        }

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "lyrics": {
                    "syncType": "LINE_SYNCED",
                    "lines": [
                      {"startTimeMs": "1200", "words": "Hello Spotify", "endTimeMs": "3200"}
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val videoId = "src:0e5efd62-e1b7-42a3-b6b7-10389fc79a96::4VOvgsv31ZInH0KiCpBgXc"
        val result = SpotifyLyrics.lyrics(videoId, "Title", "Artist", 93_000L)
        assertNotNull(result)
        assertEquals(listOf("Hello Spotify"), result!!.filterNot { it.isGap }.map { it.text })

        val req = server.takeRequest()
        assertTrue(req.path!!.startsWith("/color-lyrics/v2/track/4VOvgsv31ZInH0KiCpBgXc?"))
        assertEquals("Bearer sp_bearer", req.getHeader("Authorization"))
        assertEquals("sp_client", req.getHeader("Client-Token"))
        assertEquals("WebPlayer", req.getHeader("app-platform"))
    }

    @Test
    fun returnsNullWhenSpotifyReturns404() = runBlocking {
        SpotifyLibrary.httpClientProvider = { OkHttpClient() }
        SpotifyLibrary.spclientEndpoint = server.url("").toString().trimEnd('/')
        SpotifyLibrary.auth = SpotifyLibrary.Auth {
            SpotifyLibrary.Tokens(bearer = "sp_bearer", clientToken = null)
        }

        server.enqueue(MockResponse().setResponseCode(404))
        assertNull(SpotifyLibrary.colorLyrics("4VOvgsv31ZInH0KiCpBgXc"))
    }
}
