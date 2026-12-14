package com.music.bitchord.data.sources

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.soundcloud.SoundCloudApiClient
import com.music.bitchord.data.soundcloud.SoundCloudClientIdManager
import com.music.bitchord.playback.PlaybackFallback
import com.music.bitchord.playback.StreamContainer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class MultiSourceFallbackTest {

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .build()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun baseUrl(): String = server.url("").toString().trimEnd('/')

    private class FakeYouTubeSource(
        override val configId: String = "youtube",
        private val searchResults: List<Song> = listOf(
            Song(
                videoId = "yt_fallback_1",
                title = "Midnight City",
                artist = "M83",
                thumbnailUrl = null,
                durationText = "4:03",
            ),
        ),
        private val resolvedStreamUrl: String = "https://yt.example.com/audio.webm",
    ) : MusicSource {
        override val kind: SourceKind get() = SourceKind.YOUTUBE
        override val displayName: String = "YouTube Music"
        var streamCalls = 0

        override suspend fun health(): SourceHealth = SourceHealth.Ok("YouTube Music")

        override suspend fun search(
            query: String,
            limit: Int,
            waitForAll: Boolean,
            request: StreamRequest?,
            target: TrackMatcher.Target?,
        ): List<Song> = searchResults

        override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
            streamCalls++
            return SourceStream(
                url = resolvedStreamUrl,
                format = StreamFormat(codec = "opus", kbps = 128),
                sourceConfigId = configId,
            )
        }
    }

    @Test
    fun soundcloud_refreshesExpiredClientIdOn401AndResolvesMp3Stream() = runBlocking {
        val freshId = "fresh1234567890abcdef12345678901"
        val base = baseUrl()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/web" -> MockResponse().setResponseCode(200)
                        .setBody("""<html><script src="$base/assets/app.js"></script></html>""")
                    path == "/assets/app.js" -> MockResponse().setResponseCode(200)
                        .setBody("""var cfg={client_id:"$freshId"};""")
                    path.startsWith("/tracks/101") -> {
                        if (path.contains("client_id=stale_client_id")) {
                            MockResponse().setResponseCode(401).setBody("Unauthorized")
                        } else {
                            MockResponse().setResponseCode(200).setBody(
                                """
                                {
                                  "id": 101,
                                  "kind": "track",
                                  "title": "Test Track",
                                  "duration": 210000,
                                  "user": {"username": "Artist"},
                                  "track_authorization": "auth_sig",
                                  "media": {
                                    "transcodings": [
                                      {
                                        "url": "$base/transcode/101",
                                        "snipped": false,
                                        "format": {"protocol": "progressive", "mime_type": "audio/mpeg"}
                                      }
                                    ]
                                  }
                                }
                                """.trimIndent(),
                            )
                        }
                    }
                    path.startsWith("/transcode/101") -> MockResponse().setResponseCode(200)
                        .setBody("""{"url":"https://cdn.sndcdn.example/101.mp3"}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val idManager = SoundCloudClientIdManager(
            httpClient = { client },
            webUrl = "$base/web",
            scriptRegex = Regex("""${Regex.escape(base)}/assets/[^"'\s<>]+\.js"""),
        )
        idManager.seedForTests("stale_client_id")
        val api = SoundCloudApiClient(
            httpClient = { client },
            apiBase = base,
            clientIdManager = idManager,
            oauthTokenProvider = { null },
        )
        val scSource = SoundCloudSource(
            config = SourceConfig(id = "soundcloud", kind = SourceKind.SOUNDCLOUD, label = "SoundCloud", enabled = true),
            api = api,
            clientIdManager = idManager,
        )

        val stream = scSource.stream("101", StreamRequest.Best)
        assertNotNull(stream)
        assertEquals("https://cdn.sndcdn.example/101.mp3", stream!!.url)
        assertEquals("mp3", stream.format.codec)
    }

    @Test
    fun soundcloud_hlsOpusDeclaresHlsContainer() = runBlocking {
        val base = baseUrl()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/tracks/202") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "id": 202,
                          "kind": "track",
                          "title": "Opus Mix",
                          "duration": 240000,
                          "user": {"username": "DJ"},
                          "media": {
                            "transcodings": [
                              {
                                "url": "$base/transcode/202",
                                "snipped": false,
                                "format": {"protocol": "hls", "mime_type": "audio/ogg; codecs=\"opus\""}
                              }
                            ]
                          }
                        }
                        """.trimIndent(),
                    )
                    path.startsWith("/transcode/202") -> MockResponse().setResponseCode(200)
                        .setBody("""{"url":"https://cdn.sndcdn.example/playlist_202"}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val idManager = SoundCloudClientIdManager(httpClient = { client }, webUrl = "$base/web")
        idManager.seedForTests("valid1234567890abcdef12345678901")
        val api = SoundCloudApiClient(httpClient = { client }, apiBase = base, clientIdManager = idManager, oauthTokenProvider = { null })
        val scSource = SoundCloudSource(
            config = SourceConfig(id = "soundcloud", kind = SourceKind.SOUNDCLOUD, enabled = true),
            api = api,
            clientIdManager = idManager,
        )

        val stream = scSource.stream("202", StreamRequest.Best)
        assertNotNull(stream)
        assertEquals("opus", stream!!.format.codec)
        assertEquals("application/x-mpegURL", StreamContainer.manifestMimeOf(stream.url))
    }

    @Test
    fun soundcloud_missingClientIdAnd403AndNetworkFailureFallBackToYouTubeMusic() = runBlocking {
        val base = baseUrl()
        // 1) Page returns HTML with NO client_id -> must not throw clientId!! crash
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/web-empty" -> MockResponse().setResponseCode(200).setBody("<html>no client id</html>")
                    path.startsWith("/tracks/403") -> MockResponse().setResponseCode(403).setBody("Forbidden")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val emptyIdManager = SoundCloudClientIdManager(httpClient = { client }, webUrl = "$base/web-empty")
        val noIdApi = SoundCloudApiClient(httpClient = { client }, apiBase = base, clientIdManager = emptyIdManager, oauthTokenProvider = { null })
        val noIdSource = SoundCloudSource(
            config = SourceConfig(id = "soundcloud", kind = SourceKind.SOUNDCLOUD, enabled = true),
            api = noIdApi,
            clientIdManager = emptyIdManager,
        )
        val ytSource = FakeYouTubeSource()
        val target = TrackMatcher.Target(title = "Midnight City", artist = "M83", durationSec = 243)

        val resolvedFromNoId = SourceResolver.resolveFromSources(
            active = listOf(noIdSource, ytSource),
            configId = "soundcloud",
            trackId = "101",
            target = target,
            request = StreamRequest.Best,
        )
        assertNotNull(resolvedFromNoId)
        assertEquals("https://yt.example.com/audio.webm", resolvedFromNoId!!.url)
        assertEquals(1, ytSource.streamCalls)

        // 2) Persistent 403 blocked transcoding -> falls back to YouTube
        val seededManager = SoundCloudClientIdManager(httpClient = { client }, webUrl = "$base/web-empty")
        seededManager.seedForTests("valid1234567890abcdef12345678901")
        val blockedApi = SoundCloudApiClient(httpClient = { client }, apiBase = base, clientIdManager = seededManager, oauthTokenProvider = { null })
        val blockedSource = SoundCloudSource(
            config = SourceConfig(id = "soundcloud", kind = SourceKind.SOUNDCLOUD, enabled = true),
            api = blockedApi,
            clientIdManager = seededManager,
        )
        val resolvedFrom403 = SourceResolver.resolveFromSources(
            active = listOf(blockedSource, ytSource),
            configId = "soundcloud",
            trackId = "403",
            target = target,
            request = StreamRequest.Best,
        )
        assertNotNull(resolvedFrom403)
        assertEquals(2, ytSource.streamCalls)

        // 3) Network failure (shutdown server port) -> returns null in stream() and falls back to YouTube
        val closedServer = MockWebServer().apply { start() }
        val closedUrl = closedServer.url("").toString().trimEnd('/')
        closedServer.shutdown()
        val offlineApi = SoundCloudApiClient(httpClient = { client }, apiBase = closedUrl, clientIdManager = seededManager, oauthTokenProvider = { null })
        val offlineSource = SoundCloudSource(
            config = SourceConfig(id = "soundcloud", kind = SourceKind.SOUNDCLOUD, enabled = true),
            api = offlineApi,
            clientIdManager = seededManager,
        )
        assertNull(offlineSource.stream("999", StreamRequest.Best))
        assertTrue(offlineSource.search("Midnight City", 10).isEmpty())
        val resolvedFromOffline = SourceResolver.resolveFromSources(
            active = listOf(offlineSource, ytSource),
            configId = "soundcloud",
            trackId = "999",
            target = target,
            request = StreamRequest.Best,
        )
        assertNotNull(resolvedFromOffline)
        assertEquals(3, ytSource.streamCalls)
    }

    @Test
    fun spotify_hasNoDirectStreamAndFallsBackToYouTubeMusic() = runBlocking {
        val spotify = SpotifySource(
            config = SourceConfig(id = "spotify", kind = SourceKind.SPOTIFY, enabled = true),
            spdcTokenProvider = { "" },
        )
        val ytSource = FakeYouTubeSource()
        val target = TrackMatcher.Target(title = "Midnight City", artist = "M83", durationSec = 243)

        assertNull(spotify.stream("4iV5W9uYEdYUVa79Axb7Rh", StreamRequest.Best))
        assertTrue(spotify.search("Midnight City", 10).isEmpty())

        val resolved = SourceResolver.resolveFromSources(
            active = listOf(spotify, ytSource),
            configId = "spotify",
            trackId = "4iV5W9uYEdYUVa79Axb7Rh",
            target = target,
            request = StreamRequest.Best,
        )
        assertNotNull(resolved)
        assertEquals("https://yt.example.com/audio.webm", resolved!!.url)
        assertEquals(1, ytSource.streamCalls)
    }

    @Test
    fun playbackFallback_allowsSoundCloudAndSpotifyButNotAddonsOrMixOrDirectYt() {
        assertTrue(PlaybackFallback.allowsSourceFallbackToYouTube("bitchord://source?s=soundcloud&t=123", SourceKind.SOUNDCLOUD))
        assertTrue(PlaybackFallback.allowsSourceFallbackToYouTube("bitchord://source?s=spotify&t=abc", SourceKind.SPOTIFY))
        assertFalse(PlaybackFallback.allowsSourceFallbackToYouTube("bitchord://source?s=addon1&t=1", SourceKind.ADDON))
        assertFalse(PlaybackFallback.allowsSourceFallbackToYouTube("bitchord://source?s=addon1&t=1&mix=stereo", SourceKind.SOUNDCLOUD))
        assertFalse(PlaybackFallback.allowsSourceFallbackToYouTube("bitchord://watch?v=abc&direct_youtube=1", SourceKind.SOUNDCLOUD))
        assertFalse(PlaybackFallback.allowsSourceFallbackToYouTube("bitchord://watch?v=abc", SourceKind.YOUTUBE))
    }

    @Test
    fun soundcloud_homeShelvesLoadsTrendingMixedSelectionsAndSystemPlaylistTracks() = runBlocking {
        assertEquals("https://api-v2.soundcloud.com", SoundCloudApiClient.DEFAULT_API_BASE)
        val base = baseUrl()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/charts") && path.contains("kind=trending") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "collection": [
                            {
                              "track": {
                                "id": 501,
                                "kind": "track",
                                "title": "Night Drive",
                                "duration": 195000,
                                "artwork_url": "https://i1.sndcdn.com/art-large.jpg",
                                "user": {"username": "SynthWave"},
                                "media": {"transcodings": [{"url": "$base/t/501", "snipped": false, "format": {"protocol": "progressive", "mime_type": "audio/mpeg"}}]}
                              }
                            }
                          ]
                        }
                        """.trimIndent(),
                    )
                    path.startsWith("/mixed-selections") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "collection": [
                            {
                              "title": "Trending by genre",
                              "items": {
                                "collection": [
                                  {
                                    "kind": "system-playlist",
                                    "id": "soundcloud:system-playlists:trending-by-genre:trap",
                                    "title": "Trap",
                                    "artwork_url": "https://i1.sndcdn.com/trap-large.jpg",
                                    "user": {"username": "SoundCloud"},
                                    "tracks": [{"id": 501}]
                                  }
                                ]
                              }
                            }
                          ]
                        }
                        """.trimIndent(),
                    )
                    path.startsWith("/system-playlists/") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "tracks": [
                            {
                              "id": 501,
                              "kind": "track",
                              "title": "Night Drive",
                              "duration": 195000,
                              "user": {"username": "SynthWave"},
                              "media": {"transcodings": [{"url": "$base/t/501", "snipped": false, "format": {"protocol": "progressive", "mime_type": "audio/mpeg"}}]}
                            }
                          ]
                        }
                        """.trimIndent(),
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val idManager = SoundCloudClientIdManager(httpClient = { client }, webUrl = "$base/web")
        idManager.seedForTests("valid1234567890abcdef12345678901")
        val api = SoundCloudApiClient(
            httpClient = { client },
            apiBase = base,
            clientIdManager = idManager,
            oauthTokenProvider = { null },
        )

        val shelves = api.homeShelves()
        assertEquals(2, shelves.size)
        assertEquals("Trending Now", shelves[0].title)
        assertEquals("Night Drive", shelves[0].items.single().title)
        assertEquals("Trending by genre", shelves[1].title)
        val sysBrowseId = shelves[1].items.single().browseId
        assertEquals("soundcloud:playlist:soundcloud:system-playlists:trending-by-genre:trap", sysBrowseId)

        val tracks = api.playlistTracks(sysBrowseId!!)
        assertEquals(1, tracks.size)
        assertEquals("Night Drive", tracks.single().title)
    }

    @Test
    fun soundcloud_prefersHlsAac160OverBrokenAbrMpegurlAndFallsBackAcrossTranscodings() = runBlocking {
        val base = baseUrl()
        var webScrapeCount = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val hasAuth = request.getHeader("Authorization") != null
                return when {
                    path == "/web" -> {
                        webScrapeCount++
                        MockResponse().setResponseCode(200).setBody("<html>no id</html>")
                    }
                    path.startsWith("/tracks/308") && hasAuth ->
                        MockResponse().setResponseCode(401).setBody("Expired OAuth")
                    path.startsWith("/tracks/308") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "id": 308,
                          "kind": "track",
                          "title": "Modern HLS Track",
                          "duration": 210000,
                          "user": {"username": "Artist"},
                          "media": {
                            "transcodings": [
                              {
                                "url": "$base/transcode/abr",
                                "preset": "abr_sq",
                                "snipped": false,
                                "format": {"protocol": "hls", "mime_type": "audio/mpegurl"}
                              },
                              {
                                "url": "$base/transcode/aac96",
                                "preset": "aac_96k",
                                "snipped": false,
                                "format": {"protocol": "hls", "mime_type": "audio/mp4; codecs=\"mp4a.40.2\""}
                              },
                              {
                                "url": "$base/transcode/aac160",
                                "preset": "aac_160k",
                                "snipped": false,
                                "format": {"protocol": "hls", "mime_type": "audio/mp4; codecs=\"mp4a.40.2\""}
                              }
                            ]
                          }
                        }
                        """.trimIndent(),
                    )
                    path.startsWith("/transcode/abr") -> MockResponse().setResponseCode(200).setBody("""{}""")
                    path.startsWith("/transcode/aac160") -> MockResponse().setResponseCode(200)
                        .setBody("""{"url":"https://playback.media-streaming.soundcloud.cloud/track/aac_160k/playlist.m3u8"}""")
                    path.startsWith("/transcode/aac96") -> MockResponse().setResponseCode(200)
                        .setBody("""{"url":"https://playback.media-streaming.soundcloud.cloud/track/aac_96k/playlist.m3u8"}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val idManager = SoundCloudClientIdManager(httpClient = { client }, webUrl = "$base/web")
        idManager.seedForTests("valid1234567890abcdef12345678901")
        var rejectedCount = 0
        val api = SoundCloudApiClient(
            httpClient = { client },
            apiBase = base,
            clientIdManager = idManager,
            oauthTokenProvider = { "expired-oauth-token" },
            onAuthRejected = { rejectedCount++ },
        )
        val scSource = SoundCloudSource(
            config = SourceConfig(id = "soundcloud", kind = SourceKind.SOUNDCLOUD, enabled = true),
            api = api,
            clientIdManager = idManager,
        )

        val stream = scSource.stream("308", StreamRequest.Best)
        assertNotNull(stream)
        assertEquals("https://playback.media-streaming.soundcloud.cloud/track/aac_160k/playlist.m3u8", stream!!.url)
        assertEquals("aac", stream.format.codec)
        assertEquals(160, stream.format.kbps)
        assertEquals("application/x-mpegURL", StreamContainer.manifestMimeOf(stream.url))
        assertEquals(0, webScrapeCount)
        assertEquals(1, rejectedCount)
    }

    @Test
    fun soundcloud_relatedTracksPopulatesUpNextQueueCandidates() = runBlocking {
        val base = baseUrl()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/tracks/308/related") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "collection": [
                            {
                              "id": 901,
                              "kind": "track",
                              "title": "Related Mix 1",
                              "duration": 200000,
                              "user": {"username": "DJ One"},
                              "media": {"transcodings": [{"url": "$base/t/901", "snipped": false, "format": {"protocol": "hls", "mime_type": "audio/mp4"}}]}
                            },
                            {
                              "id": 902,
                              "kind": "track",
                              "title": "Related Mix 2",
                              "duration": 180000,
                              "user": {"username": "DJ Two"},
                              "media": {"transcodings": [{"url": "$base/t/902", "snipped": false, "format": {"protocol": "hls", "mime_type": "audio/mp4"}}]}
                            }
                          ]
                        }
                        """.trimIndent(),
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val idManager = SoundCloudClientIdManager(httpClient = { client }, webUrl = "$base/web")
        idManager.seedForTests("valid1234567890abcdef12345678901")
        val api = SoundCloudApiClient(
            httpClient = { client },
            apiBase = base,
            clientIdManager = idManager,
            oauthTokenProvider = { null },
        )
        val related = api.relatedTracks("308", configId = "sc-1", limit = 10)
        assertEquals(2, related.size)
        assertEquals("src:sc-1::901", related[0].videoId)
        assertEquals("Related Mix 1", related[0].title)
        assertEquals("DJ One", related[0].artist)
    }
}
