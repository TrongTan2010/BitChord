package com.music.bitchord.data.spotify

import com.music.bitchord.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale
import java.util.TimeZone

/** A Spotify playlist's page id in the detail stack: this plus the playlist id (or [SpotifyLibrary.LIKED_ID]). */
const val SPOTIFY_PAGE_PREFIX = "spotify:playlist:"

/** A Spotify artist's page id in the detail stack. */
const val SPOTIFY_ARTIST_PREFIX = "spotify:artist:"

/** A Spotify album's page id in the detail stack. */
const val SPOTIFY_ALBUM_PREFIX = "spotify:album:"

data class SpotifyPlaylist(
    val id: String,
    val name: String,
    val owner: String?,
    val imageUrl: String?,
)

data class SpotifyTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String?,
    val durationMs: Int,
    val imageUrl: String?,
)

data class SpotifyArtist(
    val id: String,
    val name: String,
    val imageUrl: String?,
    val followers: Int = 0,
)

data class SpotifyAlbum(
    val id: String,
    val name: String,
    val artist: String,
    val year: Int? = null,
    val imageUrl: String?,
)

class SpotifyApiException(
    val statusCode: Int,
    override val message: String,
) : IllegalStateException(message)

object SpotifyLibrary {
    /** The web player's bearer, and its client token when there is one. */
    class Tokens(val bearer: String, val clientToken: String?)

    /**
     * Where the tokens come from: the phone mints them in a WebView, the desktop in JavaFX's.
     * Null tokens mean signed out or expired.
     */
    fun interface Auth {
        suspend fun tokens(): Tokens?
    }

    /** Installed by each application at start-up; until then every call fails as signed out. */
    @Volatile
    var auth: Auth? = null

    /** Invoked once when an API request receives HTTP 401 so cached tokens can be invalidated. */
    @Volatile
    var onUnauthorized: (suspend () -> Unit)? = null

    @Volatile
    internal var httpClientProvider: () -> okhttp3.OkHttpClient = { Http.client }

    @Volatile
    internal var gqlEndpoint: String = DEFAULT_GQL_ENDPOINT

    @Volatile
    internal var restEndpoint: String = DEFAULT_REST_ENDPOINT

    @Volatile
    internal var spclientEndpoint: String = DEFAULT_SPCLIENT_ENDPOINT

    private const val DEFAULT_GQL_ENDPOINT = "https://api-partner.spotify.com/pathfinder/v2/query"
    private const val DEFAULT_REST_ENDPOINT = "https://api.spotify.com/v1"
    private const val DEFAULT_SPCLIENT_ENDPOINT = "https://spclient.wg.spotify.com"
    private const val HOME = "b15801631eddd11480e2ffff75f2e7e68678c3f2fa4e9893829ee6b7dff1ff0b"
    private const val GET_ALBUM = "0b6ce3511e1b02e4a40fa95440f992acbe85080eb308af9194322d708fc1914f"
    private const val ARTIST_OVERVIEW = "eafb1620d783ece118e72fbfede2b0064483e029d3c1aafafa1c2de0e25a89e7"
    private const val SEARCH_TRACKS = "b02683192a98dde7966b5e6655a79eeb62713eab703eda9902c932818dd52751"
    private const val SEARCH_ARTISTS = "7bf95d754fdbe32c8b161fbbe54d1ae50974900df4dce4c8f1afcbcad153224d"
    private const val SEARCH_ALBUMS = "202cb3305e31e5a0767ba7925f28bd728cf8f8b0217e6da43909056071cd70e9"
    private const val SEARCH_PLAYLISTS = "d520014e748f9ea44f7707d8df1819867ac1205e8b7f3e28f22fe5fc858921b1"
    private const val LIBRARY = "83c39c86ce0bd2f045ba068154ef1bf7a75483951fa1c7f1bf28a77b9540f38c"
    private const val LIBRARY_LEGACY = "973e511ca44261fda7eebac8b653155e7caee3675abb4fb110cc1b8c78b091c3"
    private const val PLAYLIST = "9d10e82a075b6d371a5a8161fc8b1b802ca55971d52bb79d127a0251a432c57e"
    private const val PLAYLIST_LEGACY = "346811f856fb0b7e4f6c59f8ebea78dd081c6e2fb01b77c954b26259d5fc6763"
    private const val APP_VERSION_HEADER = "896000000"
    /** The pseudo-playlist id for the Liked Songs collection, which has no playlist uri. */
    const val LIKED_ID = "liked"
    /** Spotify's own Liked Songs artwork, the purple heart; the collection has no cover of its own. */
    private const val LIKED_COVER = "https://misc.scdn.co/liked-songs/liked-songs-640.png"
    private const val LIKED = "087278b20b743578a6262c2b0b4bcd20d879c503cc359a2285baf083ef944240"
    /** The phone's canvas client sent this one; kept so its requests look unchanged. */
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/122.0.0.0 Safari/537.36"
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val mediaType = "application/json; charset=utf-8".toMediaType()

    /** Every playlist in the library, however many pages it takes. */
    suspend fun playlists(): List<SpotifyPlaylist> = withContext(Dispatchers.IO) {
        val collected = mutableListOf<SpotifyPlaylist>()
        var offset = 0
        while (true) {
            val (items, total, raw) = withAuthRetry { headers -> playlistPage(headers, offset) }
            collected += items
            offset += raw
            if (raw == 0 || offset >= total) break
        }
        // Liked Songs is not a playlist to Spotify's library query, so it is
        // always offered first rather than depending on it turning up there.
        listOf(SpotifyPlaylist(id = LIKED_ID, name = "Liked Songs", owner = null, imageUrl = LIKED_COVER)) + collected
    }

    /**
     * Every track of a playlist, however long. [onPage] gets the running list
     * after each page, so a thousand-song playlist fills in as it loads
     * rather than appearing all at once at the end.
     */
    suspend fun tracks(
        playlistId: String,
        onPage: (List<SpotifyTrack>) -> Unit = {},
    ): List<SpotifyTrack> = withContext(Dispatchers.IO) {
        val collected = mutableListOf<SpotifyTrack>()
        var offset = 0
        while (true) {
            val (items, total, raw) = withAuthRetry { headers ->
                if (playlistId == LIKED_ID) {
                    likedPage(headers, offset)
                } else {
                    trackPage(headers, playlistId, offset)
                }
            }
            collected += items
            offset += raw
            onPage(collected.toList())
            if (raw == 0 || offset >= total) break
        }
        collected
    }

    private fun searchVariables(query: String, limit: Int): JsonObject = buildJsonObject {
        put("searchTerm", query)
        put("offset", 0)
        put("limit", limit)
        put("numberOfTopResults", 20)
        put("includeAudiobooks", false)
        put("includePreReleases", false)
        put("includeAlbumPreReleases", false)
        put("includeAuthors", false)
        put("includeEpisodeContentRatingsV2", false)
    }

    private fun preferPathfinderForSearch(): Boolean =
        restEndpoint == DEFAULT_REST_ENDPOINT || gqlEndpoint != DEFAULT_GQL_ENDPOINT

    suspend fun searchTracks(query: String, limit: Int = 25): List<SpotifyTrack> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) return@withContext emptyList()
        val safeLimit = limit.coerceIn(1, 50)
        withAuthRetry { headers ->
            if (preferPathfinderForSearch()) {
                val gqlResult = try {
                    val root = gql("searchTracks", SEARCH_TRACKS, searchVariables(clean, safeLimit), headers)
                    if (root.obj("data")?.obj("searchV2") != null) parseGqlSearchTracks(root) else null
                } catch (e: SpotifyApiException) {
                    if (e.statusCode == 401) throw e
                    null
                } catch (_: Exception) {
                    null
                }
                if (gqlResult != null) return@withAuthRetry gqlResult
            }
            val encoded = java.net.URLEncoder.encode(clean, "UTF-8")
            val root = restGet("$restEndpoint/search?q=$encoded&type=track&limit=$safeLimit", headers)
            parseRestSearchTracks(root)
        }
    }

    suspend fun searchArtists(query: String, limit: Int = 15): List<SpotifyArtist> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) return@withContext emptyList()
        val safeLimit = limit.coerceIn(1, 30)
        withAuthRetry { headers ->
            if (preferPathfinderForSearch()) {
                val gqlResult = try {
                    val root = gql("searchArtists", SEARCH_ARTISTS, searchVariables(clean, safeLimit), headers)
                    if (root.obj("data")?.obj("searchV2") != null) parseGqlSearchArtists(root) else null
                } catch (e: SpotifyApiException) {
                    if (e.statusCode == 401) throw e
                    null
                } catch (_: Exception) {
                    null
                }
                if (gqlResult != null) return@withAuthRetry gqlResult
            }
            val encoded = java.net.URLEncoder.encode(clean, "UTF-8")
            val root = restGet("$restEndpoint/search?q=$encoded&type=artist&limit=$safeLimit", headers)
            parseRestSearchArtists(root)
        }
    }

    suspend fun searchAlbums(query: String, limit: Int = 15): List<SpotifyAlbum> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) return@withContext emptyList()
        val safeLimit = limit.coerceIn(1, 30)
        withAuthRetry { headers ->
            if (preferPathfinderForSearch()) {
                val gqlResult = try {
                    val root = gql("searchAlbums", SEARCH_ALBUMS, searchVariables(clean, safeLimit), headers)
                    if (root.obj("data")?.obj("searchV2") != null) parseGqlSearchAlbums(root) else null
                } catch (e: SpotifyApiException) {
                    if (e.statusCode == 401) throw e
                    null
                } catch (_: Exception) {
                    null
                }
                if (gqlResult != null) return@withAuthRetry gqlResult
            }
            val encoded = java.net.URLEncoder.encode(clean, "UTF-8")
            val root = restGet("$restEndpoint/search?q=$encoded&type=album&limit=$safeLimit", headers)
            parseRestSearchAlbums(root)
        }
    }

    suspend fun searchPlaylists(query: String, limit: Int = 15): List<SpotifyPlaylist> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) return@withContext emptyList()
        val safeLimit = limit.coerceIn(1, 30)
        withAuthRetry { headers ->
            if (preferPathfinderForSearch()) {
                val gqlResult = try {
                    val root = gql("searchPlaylists", SEARCH_PLAYLISTS, searchVariables(clean, safeLimit), headers)
                    if (root.obj("data")?.obj("searchV2") != null) parseGqlSearchPlaylists(root) else null
                } catch (e: SpotifyApiException) {
                    if (e.statusCode == 401) throw e
                    null
                } catch (_: Exception) {
                    null
                }
                if (gqlResult != null) return@withAuthRetry gqlResult
            }
            val encoded = java.net.URLEncoder.encode(clean, "UTF-8")
            val root = restGet("$restEndpoint/search?q=$encoded&type=playlist&limit=$safeLimit", headers)
            parseRestSearchPlaylists(root)
        }
    }

    suspend fun artistTopTracks(artistId: String): List<SpotifyTrack> = withContext(Dispatchers.IO) {
        val cleanId = artistId.removePrefix(SPOTIFY_ARTIST_PREFIX).trim()
        if (cleanId.isEmpty()) return@withContext emptyList()
        withAuthRetry { headers ->
            val gqlTracks = runCatching {
                val variables = buildJsonObject {
                    put("uri", "spotify:artist:$cleanId")
                    put("locale", "")
                    put("preReleaseV2", false)
                    put("includeMusicVideoPreviews", false)
                }
                val root = gql(
                    operation = "queryArtistOverview",
                    hash = ARTIST_OVERVIEW,
                    variables = variables,
                    headers = headers + ("spotify-app-version" to APP_VERSION_HEADER),
                )
                parseArtistOverviewTopTracks(root)
            }.getOrNull()?.takeIf { it.isNotEmpty() }
            if (gqlTracks != null) return@withAuthRetry gqlTracks

            val root = runCatching {
                restGet("$restEndpoint/artists/$cleanId/top-tracks?market=from_token", headers)
            }.getOrElse {
                restGet("$restEndpoint/artists/$cleanId/top-tracks?market=US", headers)
            }
            root.arr("tracks").orEmpty().mapNotNull { entry ->
                val obj = runCatching { entry.jsonObject }.getOrNull() ?: return@mapNotNull null
                parseRestTrack(obj)
            }
        }
    }

    suspend fun albumTracks(albumId: String): List<SpotifyTrack> = withContext(Dispatchers.IO) {
        val cleanId = albumId.removePrefix(SPOTIFY_ALBUM_PREFIX).trim()
        if (cleanId.isEmpty()) return@withContext emptyList()
        withAuthRetry { headers ->
            val gqlTracks = runCatching {
                val variables = buildJsonObject {
                    put("uri", "spotify:album:$cleanId")
                    put("locale", "")
                    put("offset", 0)
                    put("limit", 50)
                }
                val root = gql(
                    operation = "getAlbum",
                    hash = GET_ALBUM,
                    variables = variables,
                    headers = headers + ("spotify-app-version" to APP_VERSION_HEADER),
                )
                parseAlbumTracks(root)
            }.getOrNull()?.takeIf { it.isNotEmpty() }
            if (gqlTracks != null) return@withAuthRetry gqlTracks

            val root = restGet("$restEndpoint/albums/$cleanId", headers)
            parseRestAlbumTracks(root)
        }
    }

    suspend fun trackDetails(trackId: String): SpotifyTrack? = withContext(Dispatchers.IO) {
        val cleanId = trackId.trim()
        if (cleanId.isEmpty()) return@withContext null
        withAuthRetry { headers ->
            val root = restGet("$restEndpoint/tracks/$cleanId", headers)
            parseRestTrack(root)
        }
    }

    /**
     * Fetches synced/unsynced lyrics for [trackId] from Spotify's `color-lyrics/v2` endpoint
     * using the signed-in WebPlayer session (`sp_dc`). Returns null when not signed in or
     * when Spotify reports no lyrics (HTTP 404).
     */
    suspend fun colorLyrics(trackId: String, imageUrl: String? = null): JsonObject? = withContext(Dispatchers.IO) {
        val cleanId = trackId.trim()
        if (cleanId.isEmpty() || auth == null) return@withContext null
        val encodedId = java.net.URLEncoder.encode(cleanId, "UTF-8")
        val urls = buildList {
            if (!imageUrl.isNullOrBlank()) {
                val encodedImage = java.net.URLEncoder.encode(imageUrl, "UTF-8")
                add("$spclientEndpoint/color-lyrics/v2/track/$encodedId/image/$encodedImage?format=json&vocalRemoval=false&market=from_token")
            }
            add("$spclientEndpoint/color-lyrics/v2/track/$encodedId?format=json&vocalRemoval=false&market=from_token")
        }
        try {
            withAuthRetry { headers ->
                for (url in urls) {
                    val request = Request.Builder()
                        .url(url)
                        .apply { headers.forEach { (name, value) -> header(name, value) } }
                        .get()
                        .build()
                    val result = httpClientProvider().newCall(request).execute().use { response ->
                        val payload = response.body?.string().orEmpty()
                        when {
                            response.isSuccessful -> payload
                            response.code == 401 -> throw SpotifyApiException(401, "Spotify color-lyrics unauthorized")
                            response.code == 404 -> null
                            else -> null
                        }
                    }
                    if (!result.isNullOrBlank()) {
                        return@withAuthRetry json.parseToJsonElement(result).jsonObject
                    }
                }
                null
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    suspend fun homeShelves(
        trackKeyFactory: (String) -> String,
        onShelves: ((List<com.music.bitchord.data.model.HomeShelf>) -> Unit)? = null,
    ): List<com.music.bitchord.data.model.HomeShelf> = withContext(Dispatchers.IO) {
        // Mint/read auth headers once before fanning out so every parallel call reuses them immediately.
        authHeaders()
        coroutineScope {
            val homeFeedDeferred = async {
                runCatching {
                    withAuthRetry { headers ->
                        val variables = buildJsonObject {
                            put("timeZone", TimeZone.getDefault().id)
                            put("sp_t", "")
                            put("facet", "")
                            put("sectionItemsLimit", 12)
                            put("includeHomeChapterVideoCards", false)
                            put("homeEndUserIntegration", "INTEGRATION_WEB_PLAYER")
                            put("includeEpisodeContentRatingsV2", false)
                        }
                        val root = gql("home", HOME, variables, headers)
                        parseHomeFeedShelves(root, trackKeyFactory)
                    }
                }.also { res ->
                    val list = res.getOrDefault(emptyList())
                    if (list.isNotEmpty()) onShelves?.invoke(list)
                }
            }
            val recentDeferred = async {
                runCatching {
                    withTimeoutOrNull(4_000L) {
                        withAuthRetry { headers ->
                            val root = restGet("$restEndpoint/me/player/recently-played?limit=20", headers)
                            parseRecentlyPlayedTracks(root)
                        }
                    }.orEmpty()
                }.also { res ->
                    val tracks = res.getOrDefault(emptyList())
                    if (tracks.isNotEmpty()) {
                        onShelves?.invoke(
                            listOf(
                                com.music.bitchord.data.model.HomeShelf(
                                    title = "Recently Played on Spotify",
                                    items = tracks.map { track -> track.toShelfItem(trackKeyFactory) },
                                ),
                            ),
                        )
                    }
                }
            }
            val likedDeferred = async {
                runCatching {
                    withTimeoutOrNull(5_000L) {
                        withAuthRetry { headers -> likedPage(headers, 0).first.take(25) }
                    }.orEmpty()
                }.also { res ->
                    val tracks = res.getOrDefault(emptyList())
                    if (tracks.isNotEmpty()) {
                        onShelves?.invoke(
                            listOf(
                                com.music.bitchord.data.model.HomeShelf(
                                    title = "Liked Songs on Spotify",
                                    items = tracks.map { track -> track.toShelfItem(trackKeyFactory) },
                                ),
                            ),
                        )
                    }
                }
            }
            val topTracksDeferred = async {
                runCatching {
                    withTimeoutOrNull(4_000L) {
                        withAuthRetry { headers ->
                            val root = restGet("$restEndpoint/me/top/tracks?limit=20&time_range=short_term", headers)
                            root.arr("items").orEmpty().mapNotNull { entry ->
                                parseRestTrack(runCatching { entry.jsonObject }.getOrNull() ?: return@mapNotNull null)
                            }
                        }
                    }.orEmpty()
                }.also { res ->
                    val tracks = res.getOrDefault(emptyList())
                    if (tracks.isNotEmpty()) {
                        onShelves?.invoke(
                            listOf(
                                com.music.bitchord.data.model.HomeShelf(
                                    title = "Your Top Tracks on Spotify",
                                    items = tracks.map { track -> track.toShelfItem(trackKeyFactory) },
                                ),
                            ),
                        )
                    }
                }
            }
            val savedAlbumsDeferred = async {
                runCatching {
                    withTimeoutOrNull(5_000L) {
                        withAuthRetry { headers -> savedAlbumsPage(headers) }
                    }.orEmpty()
                }.also { res ->
                    val items = res.getOrDefault(emptyList())
                    if (items.isNotEmpty()) {
                        onShelves?.invoke(
                            listOf(
                                com.music.bitchord.data.model.HomeShelf(
                                    title = "Saved Albums on Spotify",
                                    items = items,
                                ),
                            ),
                        )
                    }
                }
            }
            val followedArtistsDeferred = async {
                runCatching {
                    withTimeoutOrNull(5_000L) {
                        withAuthRetry { headers -> followedArtistsPage(headers) }
                    }.orEmpty()
                }.also { res ->
                    val items = res.getOrDefault(emptyList())
                    if (items.isNotEmpty()) {
                        onShelves?.invoke(
                            listOf(
                                com.music.bitchord.data.model.HomeShelf(
                                    title = "Followed Artists on Spotify",
                                    items = items,
                                ),
                            ),
                        )
                    }
                }
            }
            // Fetch only the first page of playlists (up to 50) for fast Home loading.
            val playlistsDeferred = async {
                runCatching {
                    withTimeoutOrNull(5_000L) {
                        val firstPage = withAuthRetry { headers -> playlistPage(headers, 0).first }
                        listOf(SpotifyPlaylist(id = LIKED_ID, name = "Liked Songs", owner = null, imageUrl = LIKED_COVER)) + firstPage
                    }.orEmpty()
                }.also { res ->
                    val pls = res.getOrDefault(emptyList())
                    if (pls.isNotEmpty()) {
                        onShelves?.invoke(
                            listOf(
                                com.music.bitchord.data.model.HomeShelf(
                                    title = "Your Spotify Playlists",
                                    items = pls.map { pl ->
                                        com.music.bitchord.data.model.ShelfItem(
                                            title = pl.name,
                                            subtitle = pl.owner ?: "Spotify",
                                            thumbnailUrl = pl.imageUrl,
                                            videoId = null,
                                            browseId = SPOTIFY_PAGE_PREFIX + pl.id,
                                        )
                                    },
                                ),
                            ),
                        )
                    }
                }
            }

            val homeFeedResult = homeFeedDeferred.await()
            val recentResult = recentDeferred.await()
            val likedResult = likedDeferred.await()
            val topTracksResult = topTracksDeferred.await()
            val savedAlbumsResult = savedAlbumsDeferred.await()
            val followedArtistsResult = followedArtistsDeferred.await()
            val playlistsResult = playlistsDeferred.await()

            val recentShelf = recentResult.getOrDefault(emptyList())
                .takeIf { it.isNotEmpty() }
                ?.let { tracks ->
                    com.music.bitchord.data.model.HomeShelf(
                        title = "Recently Played on Spotify",
                        items = tracks.map { track -> track.toShelfItem(trackKeyFactory) },
                    )
                }

            val likedShelf = likedResult.getOrDefault(emptyList())
                .takeIf { it.isNotEmpty() }
                ?.let { tracks ->
                    com.music.bitchord.data.model.HomeShelf(
                        title = "Liked Songs on Spotify",
                        items = tracks.map { track -> track.toShelfItem(trackKeyFactory) },
                    )
                }

            val topTracksShelf = topTracksResult.getOrDefault(emptyList())
                .takeIf { it.isNotEmpty() }
                ?.let { tracks ->
                    com.music.bitchord.data.model.HomeShelf(
                        title = "Your Top Tracks on Spotify",
                        items = tracks.map { track -> track.toShelfItem(trackKeyFactory) },
                    )
                }

            val savedAlbumsShelf = savedAlbumsResult.getOrDefault(emptyList())
                .takeIf { it.isNotEmpty() }
                ?.let { items ->
                    com.music.bitchord.data.model.HomeShelf(
                        title = "Saved Albums on Spotify",
                        items = items,
                    )
                }

            val followedArtistsShelf = followedArtistsResult.getOrDefault(emptyList())
                .takeIf { it.isNotEmpty() }
                ?.let { items ->
                    com.music.bitchord.data.model.HomeShelf(
                        title = "Followed Artists on Spotify",
                        items = items,
                    )
                }

            val playlistShelf = playlistsResult.getOrDefault(emptyList())
                .takeIf { it.isNotEmpty() }
                ?.let { pls ->
                    com.music.bitchord.data.model.HomeShelf(
                        title = "Your Spotify Playlists",
                        items = pls.map { pl ->
                            com.music.bitchord.data.model.ShelfItem(
                                title = pl.name,
                                subtitle = pl.owner ?: "Spotify",
                                thumbnailUrl = pl.imageUrl,
                                videoId = null,
                                browseId = SPOTIFY_PAGE_PREFIX + pl.id,
                            )
                        },
                    )
                }

            val seenTitles = HashSet<String>()
            val combined = (
                homeFeedResult.getOrDefault(emptyList()) +
                    listOfNotNull(
                        recentShelf,
                        likedShelf,
                        topTracksShelf,
                        savedAlbumsShelf,
                        followedArtistsShelf,
                        playlistShelf,
                    )
                ).filter { it.items.isNotEmpty() && seenTitles.add(it.title.trim().lowercase(Locale.ROOT)) }

            if (combined.isEmpty()) {
                val failure = homeFeedResult.exceptionOrNull()
                    ?: playlistsResult.exceptionOrNull()
                    ?: likedResult.exceptionOrNull()
                    ?: recentResult.exceptionOrNull()
                if (failure != null) throw failure
            }
            combined
        }
    }

    private fun playlistPage(headers: Map<String, String>, offset: Int): Triple<List<SpotifyPlaylist>, Int, Int> {
        val variables = libraryVariables(filter = "Playlists", limit = 50, offset = offset)
        return parsePlaylistPage(gqlWithFallback("libraryV3", listOf(LIBRARY, LIBRARY_LEGACY), variables, headers))
    }

    private fun savedAlbumsPage(headers: Map<String, String>): List<com.music.bitchord.data.model.ShelfItem> {
        val variables = libraryVariables(filter = "Albums", limit = 25, offset = 0)
        return parseSavedAlbumsPage(gqlWithFallback("libraryV3", listOf(LIBRARY, LIBRARY_LEGACY), variables, headers))
    }

    private fun followedArtistsPage(headers: Map<String, String>): List<com.music.bitchord.data.model.ShelfItem> {
        val variables = libraryVariables(filter = "Artists", limit = 25, offset = 0)
        return parseFollowedArtistsPage(gqlWithFallback("libraryV3", listOf(LIBRARY, LIBRARY_LEGACY), variables, headers))
    }

    private fun libraryVariables(filter: String, limit: Int, offset: Int): JsonObject = buildJsonObject {
        putJsonArray("filters") { add(filter) }
        put("order", null as String?)
        put("textFilter", "")
        putJsonArray("features") {
            add("LIKED_SONGS")
            add("YOUR_EPISODES_V2")
            add("PRERELEASES")
            add("EVENTS")
        }
        put("limit", limit)
        put("offset", offset)
        put("flatten", true)
        putJsonArray("expandedFolders") {}
        put("folderUri", null as String?)
        put("includeFoldersWhenFlattening", false)
    }

    private fun trackPage(
        headers: Map<String, String>,
        playlistId: String,
        offset: Int,
    ): Triple<List<SpotifyTrack>, Int, Int> {
        val variables = buildJsonObject {
            put("uri", "spotify:playlist:$playlistId")
            put("offset", offset)
            put("limit", 100)
            put("enableWatchFeedEntrypoint", false)
        }
        return parseTrackPage(gqlWithFallback("fetchPlaylist", listOf(PLAYLIST, PLAYLIST_LEGACY), variables, headers))
    }

    /**
     * The playlist's cover at its largest. The library list only carries a
     * thumbnail, which looks soft once it fills a playlist page's header, so
     * the page asks for the real image after it opens.
     */
    suspend fun cover(playlistId: String): String? = withContext(Dispatchers.IO) {
        if (playlistId == LIKED_ID) return@withContext LIKED_COVER
        val variables = buildJsonObject {
            put("uri", "spotify:playlist:$playlistId")
            put("offset", 0)
            put("limit", 1)
            put("enableWatchFeedEntrypoint", false)
        }
        val root = withAuthRetry { headers ->
            gqlWithFallback("fetchPlaylist", listOf(PLAYLIST, PLAYLIST_LEGACY), variables, headers)
        }
        largestSource(root.obj("data")?.obj("playlistV2")?.obj("images"))
    }

    private fun likedPage(headers: Map<String, String>, offset: Int): Triple<List<SpotifyTrack>, Int, Int> {
        val variables = buildJsonObject {
            put("offset", offset)
            put("limit", 100)
        }
        return parseLikedPage(gql("fetchLibraryTracks", LIKED, variables, headers))
    }

    private suspend fun <T> withAuthRetry(block: (Map<String, String>) -> T): T {
        val headers = authHeaders()
        return try {
            block(headers)
        } catch (e: SpotifyApiException) {
            if (e.statusCode != 401) throw e
            onUnauthorized?.invoke()
            val refreshed = authHeaders()
            block(refreshed)
        }
    }

    private suspend fun authHeaders(): Map<String, String> {
        val tokens = auth?.tokens()
            ?: throw SpotifyApiException(401, "Spotify sign-in expired")
        return buildMap {
            put("Authorization", "Bearer ${tokens.bearer}")
            put("Accept", "application/json")
            put("app-platform", "WebPlayer")
            put("Origin", "https://open.spotify.com")
            put("Referer", "https://open.spotify.com/")
            put("User-Agent", USER_AGENT)
            tokens.clientToken?.let { put("Client-Token", it) }
        }
    }

    private fun restGet(url: String, headers: Map<String, String>): JsonObject {
        val request = Request.Builder()
            .url(url)
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .get()
            .build()
        val text = httpClientProvider().newCall(request).execute().use { response ->
            val payload = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw SpotifyApiException(response.code, "Spotify REST failed (${response.code})")
            }
            payload
        }
        return json.parseToJsonElement(text).jsonObject
    }

    private fun gqlWithFallback(
        operation: String,
        hashes: List<String>,
        variables: JsonObject,
        headers: Map<String, String>,
    ): JsonObject {
        var lastError: Throwable? = null
        for (hash in hashes) {
            try {
                return gql(operation, hash, variables, headers)
            } catch (e: SpotifyApiException) {
                if (e.statusCode == 401 || e.statusCode == 403) throw e
                lastError = e
            } catch (e: IllegalStateException) {
                if (e.message?.contains("PersistedQueryNotFound", ignoreCase = true) == true) {
                    lastError = e
                } else {
                    throw e
                }
            }
        }
        throw lastError ?: IllegalStateException("Spotify $operation failed")
    }

    private fun gql(operation: String, hash: String, variables: JsonObject, headers: Map<String, String>): JsonObject {
        val body = buildJsonObject {
            put("variables", variables)
            put("operationName", operation)
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("version", 1)
                    put("sha256Hash", hash)
                }
            }
        }
        val request = Request.Builder()
            .url(gqlEndpoint)
            .post(body.toString().toRequestBody(mediaType))
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .build()
        val text = httpClientProvider().newCall(request).execute().use { response ->
            val payload = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw SpotifyApiException(response.code, "Spotify $operation failed (${response.code})")
            }
            payload
        }
        val root = json.parseToJsonElement(text).jsonObject
        val error = root.arr("errors")?.firstOrNull()?.jsonObject?.str("message")
        if (!error.isNullOrBlank()) throw IllegalStateException(error)
        return root
    }
}

/** The playlists kept, the library's total, and how many entries the page held before filtering. */
internal fun parsePlaylistPage(root: JsonObject): Triple<List<SpotifyPlaylist>, Int, Int> {
    val library = root.obj("data")?.obj("me")?.obj("libraryV3")
        ?: throw IllegalStateException("Spotify library response was empty")
    val rawItems = library.arr("items").orEmpty()
    val items = rawItems.mapNotNull { element ->
        val wrapper = element.jsonObject.obj("item") ?: return@mapNotNull null
        val typeName = wrapper.str("__typename").orEmpty()
        if (!typeName.contains("Playlist", ignoreCase = true)) return@mapNotNull null
        val data = wrapper.obj("data") ?: return@mapNotNull null
        if (data.str("__typename") != "Playlist") return@mapNotNull null
        val uri = wrapper.str("_uri") ?: return@mapNotNull null
        val name = data.str("name").orEmpty()
        if (name.isBlank()) return@mapNotNull null
        SpotifyPlaylist(
            id = uri.substringAfterLast(":"),
            name = name,
            owner = data.obj("ownerV2")?.obj("data")?.str("name"),
            imageUrl = coverUrl(data.obj("images")),
        )
    }
    return Triple(items, library.int("totalCount") ?: rawItems.size, rawItems.size)
}

/** The tracks kept, the playlist's total, and how many entries the page held before filtering. */
internal fun parseTrackPage(root: JsonObject): Triple<List<SpotifyTrack>, Int, Int> {
    val content = root.obj("data")?.obj("playlistV2")?.obj("content")
        ?: throw IllegalStateException("Spotify playlist response was empty")
    val rawItems = content.arr("items").orEmpty()
    val items = rawItems.mapNotNull { element ->
        val data = element.jsonObject.obj("itemV2")?.obj("data") ?: return@mapNotNull null
        val title = data.str("name").orEmpty()
        if (title.isBlank()) return@mapNotNull null
        val uri = data.str("uri") ?: data.str("_uri") ?: return@mapNotNull null
        val artist = data.obj("artists")?.arr("items").orEmpty().mapNotNull { artist ->
            artist.jsonObject.obj("profile")?.str("name")?.takeIf { it.isNotBlank() }
        }.joinToString(", ")
        val album = data.obj("albumOfTrack")
        SpotifyTrack(
            id = uri.substringAfterLast(":"),
            title = title,
            artist = artist,
            album = album?.str("name"),
            durationMs = data.obj("duration")?.int("totalMilliseconds") ?: 0,
            imageUrl = album?.obj("coverArt")?.arr("sources")?.lastUrl(),
        )
    }
    return Triple(items, content.int("totalCount") ?: rawItems.size, rawItems.size)
}

/** The Liked Songs page: `me.library.tracks`, each entry wrapping the track under `track`. */
internal fun parseLikedPage(root: JsonObject): Triple<List<SpotifyTrack>, Int, Int> {
    val tracks = root.obj("data")?.obj("me")?.obj("library")?.obj("tracks")
        ?: throw IllegalStateException("Spotify liked songs response was empty")
    val rawItems = tracks.arr("items").orEmpty()
    val items = rawItems.mapNotNull { element ->
        val wrapper = element.jsonObject.obj("track") ?: return@mapNotNull null
        val data = wrapper.obj("data") ?: return@mapNotNull null
        val title = data.str("name").orEmpty()
        if (title.isBlank()) return@mapNotNull null
        val uri = wrapper.str("_uri") ?: data.str("uri") ?: return@mapNotNull null
        val album = data.obj("albumOfTrack")
        SpotifyTrack(
            id = uri.substringAfterLast(":"),
            title = title,
            artist = data.obj("artists")?.arr("items").orEmpty().mapNotNull { artist ->
                artist.jsonObject.obj("profile")?.str("name")?.takeIf { it.isNotBlank() }
            }.joinToString(", "),
            album = album?.str("name"),
            durationMs = (data.obj("trackDuration") ?: data.obj("duration"))?.int("totalMilliseconds") ?: 0,
            imageUrl = album?.obj("coverArt")?.arr("sources")?.lastUrl(),
        )
    }
    return Triple(items, tracks.int("totalCount") ?: rawItems.size, rawItems.size)
}

/** Parses Spotify's Pathfinder `home` query into music shelves (tracks, albums, artists, playlists). */
internal fun parseHomeFeedShelves(
    root: JsonObject,
    trackKeyFactory: (String) -> String,
): List<com.music.bitchord.data.model.HomeShelf> {
    val sections = root.obj("data")?.obj("home")?.obj("sectionContainer")?.obj("sections")?.arr("items").orEmpty()
    return sections.mapNotNull { sectionEl ->
        val section = runCatching { sectionEl.jsonObject }.getOrNull() ?: return@mapNotNull null
        val sectionData = section.obj("data")
        val sectionType = sectionData?.str("__typename").orEmpty()
        val rawTitle = sectionData?.obj("title")?.str("transformedLabel")?.trim().orEmpty()
        val title = when {
            rawTitle.isNotBlank() -> rawTitle
            sectionType == "HomeShortsSectionData" -> "Jump back in"
            else -> return@mapNotNull null
        }
        val rawItems = section.obj("sectionItems")?.arr("items").orEmpty()
        val items = rawItems.mapNotNull { entryEl ->
            val content = runCatching { entryEl.jsonObject }.getOrNull()?.obj("content") ?: return@mapNotNull null
            parseHomeContentItem(content, trackKeyFactory)
        }
        if (items.isEmpty()) null else com.music.bitchord.data.model.HomeShelf(title = title, items = items)
    }
}

private fun parseHomeContentItem(
    wrapper: JsonObject,
    trackKeyFactory: (String) -> String,
): com.music.bitchord.data.model.ShelfItem? {
    val wrapperType = wrapper.str("__typename").orEmpty()
    val data = wrapper.obj("data") ?: return null
    val dataType = data.str("__typename").orEmpty()
    val uri = data.str("uri") ?: wrapper.str("_uri") ?: return null
    val id = uri.substringAfterLast(":").takeIf { it.isNotBlank() } ?: return null

    return when {
        wrapperType == "TrackResponseWrapper" && dataType == "Track" -> {
            val name = data.str("name")?.takeIf { it.isNotBlank() } ?: return null
            val artist = gqlArtists(data.obj("artists")).ifBlank { "Spotify" }
            val art = largestImageFromSources(data.obj("albumOfTrack")?.obj("coverArt")?.arr("sources"))
            com.music.bitchord.data.model.ShelfItem(
                title = name,
                subtitle = artist,
                thumbnailUrl = art,
                videoId = trackKeyFactory(id),
                browseId = null,
            )
        }
        wrapperType == "AlbumResponseWrapper" && dataType == "Album" -> {
            val name = data.str("name")?.takeIf { it.isNotBlank() } ?: return null
            val artist = gqlArtists(data.obj("artists")).ifBlank { "Album" }
            val art = largestImageFromSources(data.obj("coverArt")?.arr("sources"))
            com.music.bitchord.data.model.ShelfItem(
                title = name,
                subtitle = artist,
                thumbnailUrl = art,
                videoId = null,
                browseId = SPOTIFY_ALBUM_PREFIX + id,
            )
        }
        wrapperType == "ArtistResponseWrapper" && dataType == "Artist" -> {
            val name = data.obj("profile")?.str("name")?.takeIf { it.isNotBlank() } ?: return null
            val art = largestImageFromSources(data.obj("visuals")?.obj("avatarImage")?.arr("sources"))
            com.music.bitchord.data.model.ShelfItem(
                title = name,
                subtitle = "Artist",
                thumbnailUrl = art,
                videoId = null,
                browseId = SPOTIFY_ARTIST_PREFIX + id,
            )
        }
        wrapperType == "PlaylistResponseWrapper" && dataType == "Playlist" -> {
            val name = data.str("name")?.takeIf { it.isNotBlank() } ?: return null
            val owner = data.obj("ownerV2")?.obj("data")?.str("name")?.takeIf { it.isNotBlank() }
                ?: data.str("description")?.replace(Regex("<[^>]+>"), "")?.trim()?.takeIf { it.isNotBlank() }
                ?: "Playlist"
            val art = coverUrl(data.obj("images"))
            com.music.bitchord.data.model.ShelfItem(
                title = name,
                subtitle = owner,
                thumbnailUrl = art,
                videoId = null,
                browseId = SPOTIFY_PAGE_PREFIX + id,
            )
        }
        else -> null
    }
}

internal fun parseSavedAlbumsPage(root: JsonObject): List<com.music.bitchord.data.model.ShelfItem> {
    val rawItems = root.obj("data")?.obj("me")?.obj("libraryV3")?.arr("items").orEmpty()
    return rawItems.mapNotNull { element ->
        val wrapper = runCatching { element.jsonObject }.getOrNull()?.obj("item") ?: return@mapNotNull null
        if (!wrapper.str("__typename").orEmpty().contains("Album", ignoreCase = true)) return@mapNotNull null
        val data = wrapper.obj("data") ?: return@mapNotNull null
        if (data.str("__typename") != "Album") return@mapNotNull null
        val uri = wrapper.str("_uri") ?: data.str("uri") ?: return@mapNotNull null
        val id = uri.substringAfterLast(":").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val name = data.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val artist = gqlArtists(data.obj("artists")).ifBlank { "Album" }
        val art = largestImageFromSources(data.obj("coverArt")?.arr("sources"))
        com.music.bitchord.data.model.ShelfItem(
            title = name,
            subtitle = artist,
            thumbnailUrl = art,
            videoId = null,
            browseId = SPOTIFY_ALBUM_PREFIX + id,
        )
    }
}

internal fun parseFollowedArtistsPage(root: JsonObject): List<com.music.bitchord.data.model.ShelfItem> {
    val rawItems = root.obj("data")?.obj("me")?.obj("libraryV3")?.arr("items").orEmpty()
    return rawItems.mapNotNull { element ->
        val wrapper = runCatching { element.jsonObject }.getOrNull()?.obj("item") ?: return@mapNotNull null
        if (!wrapper.str("__typename").orEmpty().contains("Artist", ignoreCase = true)) return@mapNotNull null
        val data = wrapper.obj("data") ?: return@mapNotNull null
        if (data.str("__typename") != "Artist") return@mapNotNull null
        val uri = wrapper.str("_uri") ?: data.str("uri") ?: return@mapNotNull null
        val id = uri.substringAfterLast(":").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val name = data.obj("profile")?.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val art = largestImageFromSources(data.obj("visuals")?.obj("avatarImage")?.arr("sources"))
        com.music.bitchord.data.model.ShelfItem(
            title = name,
            subtitle = "Artist",
            thumbnailUrl = art,
            videoId = null,
            browseId = SPOTIFY_ARTIST_PREFIX + id,
        )
    }
}

internal fun parseAlbumTracks(root: JsonObject): List<SpotifyTrack> {
    val album = root.obj("data")?.obj("albumUnion") ?: return emptyList()
    if (album.str("__typename") != "Album") return emptyList()
    val albumName = album.str("name")
    val albumCover = largestImageFromSources(album.obj("coverArt")?.arr("sources"))
    val items = (album.obj("tracksV2") ?: album.obj("tracks"))?.arr("items").orEmpty()
    return items.mapNotNull { entry ->
        val track = runCatching { entry.jsonObject }.getOrNull()?.obj("track") ?: return@mapNotNull null
        val title = track.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val uri = track.str("uri") ?: track.str("_uri") ?: return@mapNotNull null
        val id = uri.substringAfterLast(":").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val artist = gqlArtists(track.obj("artists")).ifBlank { "Unknown Artist" }
        val durationMs = track.obj("duration")?.int("totalMilliseconds") ?: 0
        SpotifyTrack(
            id = id,
            title = title,
            artist = artist,
            album = albumName,
            durationMs = durationMs,
            imageUrl = albumCover,
        )
    }
}

internal fun parseArtistOverviewTopTracks(root: JsonObject): List<SpotifyTrack> {
    val artist = root.obj("data")?.obj("artistUnion") ?: return emptyList()
    if (artist.str("__typename") != "Artist") return emptyList()
    val artistName = artist.obj("profile")?.str("name")?.takeIf { it.isNotBlank() }
    val items = artist.obj("discography")?.obj("topTracks")?.arr("items").orEmpty()
    return items.mapNotNull { entry ->
        val track = runCatching { entry.jsonObject }.getOrNull()?.obj("track") ?: return@mapNotNull null
        val title = track.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val uri = track.str("uri") ?: track.str("_uri") ?: return@mapNotNull null
        val id = uri.substringAfterLast(":").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val trackArtists = gqlArtists(track.obj("artists")).ifBlank { artistName ?: "Unknown Artist" }
        val album = track.obj("albumOfTrack")
        val art = largestImageFromSources(album?.obj("coverArt")?.arr("sources"))
        val durationMs = track.obj("duration")?.int("totalMilliseconds") ?: 0
        SpotifyTrack(
            id = id,
            title = title,
            artist = trackArtists,
            album = album?.str("name"),
            durationMs = durationMs,
            imageUrl = art,
        )
    }
}

private fun parseRestAlbumTracks(root: JsonObject): List<SpotifyTrack> {
    val albumName = root.str("name")
    val albumCover = root.arr("images").orEmpty()
        .mapNotNull { img ->
            val imgObj = runCatching { img.jsonObject }.getOrNull() ?: return@mapNotNull null
            val url = imgObj.str("url") ?: return@mapNotNull null
            url to (imgObj.int("width") ?: 0)
        }
        .maxByOrNull { it.second }
        ?.first
    val items = root.obj("tracks")?.arr("items").orEmpty()
    return items.mapNotNull { entry ->
        val obj = runCatching { entry.jsonObject }.getOrNull() ?: return@mapNotNull null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val title = obj.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val artist = obj.arr("artists").orEmpty().mapNotNull { artistEl ->
            runCatching { artistEl.jsonObject.str("name") }.getOrNull()?.takeIf { it.isNotBlank() }
        }.joinToString(", ").ifBlank { "Unknown Artist" }
        SpotifyTrack(
            id = id,
            title = title,
            artist = artist,
            album = albumName,
            durationMs = obj.int("duration_ms") ?: 0,
            imageUrl = albumCover,
        )
    }
}

private fun gqlArtists(artistsObj: JsonObject?): String =
    artistsObj?.arr("items").orEmpty().mapNotNull { artist ->
        runCatching { artist.jsonObject }.getOrNull()?.obj("profile")?.str("name")?.takeIf { it.isNotBlank() }
    }.joinToString(", ")

private fun largestImageFromSources(sources: JsonArray?): String? =
    sources?.mapNotNull { source ->
        val obj = runCatching { source.jsonObject }.getOrNull() ?: return@mapNotNull null
        val url = obj.str("url") ?: return@mapNotNull null
        url to (obj.int("width") ?: 0)
    }?.maxByOrNull { it.second }?.first

internal fun parseGqlSearchTracks(root: JsonObject): List<SpotifyTrack> {
    val items = root.obj("data")?.obj("searchV2")?.obj("tracksV2")?.arr("items").orEmpty()
    return items.mapNotNull { entry ->
        val obj = runCatching { entry.jsonObject }.getOrNull() ?: return@mapNotNull null
        val data = obj.obj("item")?.obj("data") ?: obj.obj("data") ?: return@mapNotNull null
        val typeName = data.str("__typename")
        if (typeName != null && !typeName.contains("Track", ignoreCase = true)) return@mapNotNull null
        val title = data.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val id = (data.str("uri") ?: data.str("_uri"))?.substringAfterLast(":")?.takeIf { it.isNotBlank() }
            ?: data.str("id")?.takeIf { it.isNotBlank() }
            ?: return@mapNotNull null
        val artist = gqlArtists(data.obj("artists")).ifBlank { "Unknown Artist" }
        val album = data.obj("albumOfTrack")
        val art = largestImageFromSources(album?.obj("coverArt")?.arr("sources"))
        val durationMs = data.obj("duration")?.int("totalMilliseconds") ?: 0
        SpotifyTrack(
            id = id,
            title = title,
            artist = artist,
            album = album?.str("name"),
            durationMs = durationMs,
            imageUrl = art,
        )
    }
}

internal fun parseGqlSearchArtists(root: JsonObject): List<SpotifyArtist> {
    val items = root.obj("data")?.obj("searchV2")?.obj("artists")?.arr("items").orEmpty()
    return items.mapNotNull { entry ->
        val obj = runCatching { entry.jsonObject }.getOrNull() ?: return@mapNotNull null
        val data = obj.obj("data") ?: obj.obj("item")?.obj("data") ?: return@mapNotNull null
        val typeName = data.str("__typename")
        if (typeName != null && !typeName.contains("Artist", ignoreCase = true)) return@mapNotNull null
        val id = (data.str("uri") ?: data.str("_uri"))?.substringAfterLast(":")?.takeIf { it.isNotBlank() }
            ?: data.str("id")?.takeIf { it.isNotBlank() }
            ?: return@mapNotNull null
        val name = (data.obj("profile")?.str("name") ?: data.str("name"))?.takeIf { it.isNotBlank() }
            ?: return@mapNotNull null
        val art = largestImageFromSources(data.obj("visuals")?.obj("avatarImage")?.arr("sources"))
        SpotifyArtist(id = id, name = name, imageUrl = art)
    }
}

internal fun parseGqlSearchAlbums(root: JsonObject): List<SpotifyAlbum> {
    val items = root.obj("data")?.obj("searchV2")?.obj("albumsV2")?.arr("items").orEmpty()
    return items.mapNotNull { entry ->
        val obj = runCatching { entry.jsonObject }.getOrNull() ?: return@mapNotNull null
        val data = obj.obj("data") ?: obj.obj("item")?.obj("data") ?: return@mapNotNull null
        val typeName = data.str("__typename")
        if (typeName != null && !typeName.contains("Album", ignoreCase = true)) return@mapNotNull null
        val id = (data.str("uri") ?: data.str("_uri"))?.substringAfterLast(":")?.takeIf { it.isNotBlank() }
            ?: data.str("id")?.takeIf { it.isNotBlank() }
            ?: return@mapNotNull null
        val name = data.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val artist = gqlArtists(data.obj("artists")).ifBlank { "Spotify" }
        val year = data.obj("date")?.int("year")
        val art = largestImageFromSources(data.obj("coverArt")?.arr("sources"))
        SpotifyAlbum(id = id, name = name, artist = artist, year = year, imageUrl = art)
    }
}

internal fun parseGqlSearchPlaylists(root: JsonObject): List<SpotifyPlaylist> {
    val items = root.obj("data")?.obj("searchV2")?.obj("playlists")?.arr("items").orEmpty()
    return items.mapNotNull { entry ->
        val obj = runCatching { entry.jsonObject }.getOrNull() ?: return@mapNotNull null
        val data = obj.obj("data") ?: obj.obj("item")?.obj("data") ?: return@mapNotNull null
        val typeName = data.str("__typename")
        if (typeName != null && !typeName.contains("Playlist", ignoreCase = true)) return@mapNotNull null
        val id = (data.str("uri") ?: data.str("_uri"))?.substringAfterLast(":")?.takeIf { it.isNotBlank() }
            ?: data.str("id")?.takeIf { it.isNotBlank() }
            ?: return@mapNotNull null
        val name = data.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val owner = data.obj("ownerV2")?.obj("data")?.let { it.str("name") ?: it.str("username") }
        val art = coverUrl(data.obj("images"))
        SpotifyPlaylist(id = id, name = name, owner = owner, imageUrl = art)
    }
}

private fun parseRestSearchAlbums(root: JsonObject): List<SpotifyAlbum> =
    root.obj("albums")?.arr("items").orEmpty().mapNotNull { entry ->
        val obj = runCatching { entry.jsonObject }.getOrNull() ?: return@mapNotNull null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val name = obj.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val artist = obj.arr("artists").orEmpty().mapNotNull { artistEl ->
            runCatching { artistEl.jsonObject.str("name") }.getOrNull()?.takeIf { it.isNotBlank() }
        }.joinToString(", ").ifBlank { "Spotify" }
        val year = obj.str("release_date")?.take(4)?.toIntOrNull()
        val art = obj.arr("images").orEmpty()
            .mapNotNull { img ->
                val imgObj = runCatching { img.jsonObject }.getOrNull() ?: return@mapNotNull null
                val url = imgObj.str("url") ?: return@mapNotNull null
                url to (imgObj.int("width") ?: 0)
            }
            .maxByOrNull { it.second }
            ?.first
        SpotifyAlbum(id = id, name = name, artist = artist, year = year, imageUrl = art)
    }

private fun parseRestSearchPlaylists(root: JsonObject): List<SpotifyPlaylist> =
    root.obj("playlists")?.arr("items").orEmpty().mapNotNull { entry ->
        val obj = runCatching { entry.jsonObject }.getOrNull() ?: return@mapNotNull null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val name = obj.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val owner = obj.obj("owner")?.str("display_name")
        val art = obj.arr("images").orEmpty()
            .mapNotNull { img ->
                val imgObj = runCatching { img.jsonObject }.getOrNull() ?: return@mapNotNull null
                val url = imgObj.str("url") ?: return@mapNotNull null
                url to (imgObj.int("width") ?: 0)
            }
            .maxByOrNull { it.second }
            ?.first
        SpotifyPlaylist(id = id, name = name, owner = owner, imageUrl = art)
    }

private fun parseRestSearchTracks(root: JsonObject): List<SpotifyTrack> {
    val items = root.obj("tracks")?.arr("items").orEmpty()
    return items.mapNotNull { el ->
        parseRestTrack(runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null)
    }
}

private fun parseRecentlyPlayedTracks(root: JsonObject): List<SpotifyTrack> {
    val items = root.arr("items").orEmpty()
    return items.mapNotNull { el ->
        val trackObj = runCatching { el.jsonObject.obj("track") }.getOrNull() ?: return@mapNotNull null
        parseRestTrack(trackObj)
    }.distinctBy { it.id }
}

private fun parseRestTrack(obj: JsonObject): SpotifyTrack? {
    val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
    val title = obj.str("name")?.takeIf { it.isNotBlank() } ?: return null
    val artist = obj.arr("artists").orEmpty().mapNotNull { artist ->
        runCatching { artist.jsonObject.str("name") }.getOrNull()?.takeIf { it.isNotBlank() }
    }.joinToString(", ").ifBlank { "Unknown Artist" }
    val album = obj.obj("album")
    val imageUrl = album?.arr("images").orEmpty()
        .mapNotNull { img ->
            val imgObj = runCatching { img.jsonObject }.getOrNull() ?: return@mapNotNull null
            val url = imgObj.str("url") ?: return@mapNotNull null
            url to (imgObj.int("width") ?: 0)
        }
        .maxByOrNull { it.second }
        ?.first
    return SpotifyTrack(
        id = id,
        title = title,
        artist = artist,
        album = album?.str("name"),
        durationMs = obj.int("duration_ms") ?: 0,
        imageUrl = imageUrl,
    )
}

private fun parseRestSearchArtists(root: JsonObject): List<SpotifyArtist> =
    root.obj("artists")?.arr("items").orEmpty().mapNotNull { entry ->
        val obj = runCatching { entry.jsonObject }.getOrNull() ?: return@mapNotNull null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val name = obj.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val imageUrl = obj.arr("images").orEmpty()
            .mapNotNull { img ->
                val imgObj = runCatching { img.jsonObject }.getOrNull() ?: return@mapNotNull null
                val url = imgObj.str("url") ?: return@mapNotNull null
                url to (imgObj.int("width") ?: 0)
            }
            .maxByOrNull { it.second }
            ?.first
        val followers = obj.obj("followers")?.int("total") ?: 0
        SpotifyArtist(
            id = id,
            name = name,
            imageUrl = imageUrl,
            followers = followers,
        )
    }

private fun SpotifyTrack.toShelfItem(trackKeyFactory: (String) -> String): com.music.bitchord.data.model.ShelfItem {
    val sec = durationMs / 1000
    val durationText = if (sec > 0) "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}" else null
    return com.music.bitchord.data.model.ShelfItem(
        title = title,
        subtitle = artist,
        thumbnailUrl = imageUrl,
        videoId = trackKeyFactory(id),
        browseId = null,
        durationText = durationText,
        albumName = album,
    )
}

/**
 * The widest source of an image's first entry. Spotify lists a playlist's
 * sizes in no fixed order — a 60px thumbnail can come last — so the list is
 * read by width rather than by position.
 */
private fun largestSource(images: JsonObject?): String? =
    images?.arr("items")?.firstOrNull()?.jsonObject?.arr("sources")
        ?.mapNotNull { source ->
            val url = source.jsonObject.str("url") ?: return@mapNotNull null
            url to (source.jsonObject.int("width") ?: 0)
        }
        ?.maxByOrNull { it.second }
        ?.first

private fun coverUrl(images: JsonObject?): String? = largestSource(images)

private fun JsonArray.lastUrl(): String? =
    mapNotNull { it.jsonObject.str("url") }.lastOrNull()

private fun JsonObject.obj(key: String): JsonObject? =
    this[key]?.takeIf { it !is JsonNull }?.let { runCatching { it.jsonObject }.getOrNull() }

private fun JsonObject.arr(key: String): JsonArray? =
    this[key]?.takeIf { it !is JsonNull }?.let { runCatching { it.jsonArray }.getOrNull() }

private fun JsonObject.str(key: String): String? =
    this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull

private fun JsonObject.int(key: String): Int? =
    this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.intOrNull
