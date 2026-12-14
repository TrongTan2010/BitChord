package com.music.bitchord.data.soundcloud

import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder

class SoundCloudApiException(
    val statusCode: Int,
    override val message: String,
) : IOException(message)

/**
 * SoundCloud API v2 client supporting search, charts/trending/user shelves,
 * playlists, track metadata, OAuth profile lookup, and MP3 progressive / HLS Opus stream resolution.
 */
open class SoundCloudApiClient(
    private val httpClient: () -> OkHttpClient = { Http.client },
    private val apiBase: String = DEFAULT_API_BASE,
    private val clientIdManager: SoundCloudClientIdManager = SoundCloudClientIdManager,
    private val oauthTokenProvider: () -> String? = {
        AppSettings.soundcloudOauthToken.value.takeIf { it.isNotBlank() }
    },
    private val onAuthRejected: (() -> Unit)? = null,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    @Volatile
    private var rejectedOAuthToken: String? = null

    private fun activeOAuthToken(): String? {
        val raw = oauthTokenProvider()?.takeIf { it.isNotBlank() } ?: return null
        return if (raw == rejectedOAuthToken) null else raw
    }

    open suspend fun searchTracks(query: String, limit: Int = 25): List<SoundCloudTrack> =
        withContext(Dispatchers.IO) {
            val cleanQuery = query.trim()
            if (cleanQuery.isEmpty()) return@withContext emptyList()
            val safeLimit = limit.coerceIn(1, 50)
            val encoded = URLEncoder.encode(cleanQuery, "UTF-8")
            val (root, _) = apiGetJson("/search/tracks?q=$encoded&limit=$safeLimit&offset=0", allowOAuth = true)
            val collection = root.arr("collection") ?: return@withContext emptyList()
            val parsed = collection.mapNotNull { element ->
                (element as? JsonObject)?.let(::parseTrack)
            }
            val full = parsed.filter { !it.isPreviewOnly }
            full.ifEmpty { parsed }
        }

    open suspend fun searchUsers(query: String, limit: Int = 15): List<SoundCloudUser> =
        withContext(Dispatchers.IO) {
            val cleanQuery = query.trim()
            if (cleanQuery.isEmpty()) return@withContext emptyList()
            val safeLimit = limit.coerceIn(1, 30)
            val encoded = URLEncoder.encode(cleanQuery, "UTF-8")
            val (root, _) = apiGetJson("/search/users?q=$encoded&limit=$safeLimit&offset=0", allowOAuth = true)
            val collection = root.arr("collection") ?: return@withContext emptyList()
            collection.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val id = obj.long("id") ?: return@mapNotNull null
                val username = obj.str("username")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val avatar = obj.str("avatar_url")?.replace("-large.", "-t500x500.")
                SoundCloudUser(
                    id = id,
                    username = username,
                    avatarUrl = avatar,
                    trackCount = obj.int("track_count") ?: 0,
                    followersCount = obj.int("followers_count") ?: 0,
                )
            }
        }

    open suspend fun userTracks(
        userId: String,
        configId: String = SourceRegistry.builtInConfigId(SourceKind.SOUNDCLOUD),
        limit: Int = 30,
    ): List<Song> = withContext(Dispatchers.IO) {
        val cleanId = userId.removePrefix(SOUNDCLOUD_ARTIST_PREFIX).trim()
        if (cleanId.isEmpty()) return@withContext emptyList()
        val safeLimit = limit.coerceIn(1, 50)
        val (root, _) = apiGetJson("/users/$cleanId/tracks?limit=$safeLimit&offset=0", allowOAuth = true)
        val collection = root.arr("collection") ?: return@withContext emptyList()
        val parsed = collection.mapNotNull { element ->
            (element as? JsonObject)?.let(::parseTrack)
        }
        val usable = parsed.filter { !it.isPreviewOnly }.ifEmpty { parsed }
        with(Companion) { usable.map { it.toSong(configId) } }
    }

    open suspend fun trackDetails(rawId: String): SoundCloudTrack? =
        withContext(Dispatchers.IO) {
            val cleanId = rawId.trim()
            if (cleanId.isEmpty()) return@withContext null
            val (root, _) = apiGetJson("/tracks/$cleanId", allowOAuth = true)
            parseTrack(root)
        }

    open suspend fun relatedTracks(
        rawId: String,
        configId: String = SourceRegistry.builtInConfigId(SourceKind.SOUNDCLOUD),
        limit: Int = 15,
    ): List<Song> = withContext(Dispatchers.IO) {
        val cleanId = rawId.trim()
        if (cleanId.isEmpty()) return@withContext emptyList()
        val safeLimit = limit.coerceIn(1, 30)
        val (root, _) = apiGetJson("/tracks/$cleanId/related?limit=$safeLimit", allowOAuth = true)
        val collection = root.arr("collection") ?: return@withContext emptyList()
        val parsed = collection.mapNotNull { element ->
            (element as? JsonObject)?.let(::parseTrack)
        }
        val usable = parsed.filter { !it.isPreviewOnly }.ifEmpty { parsed }
        with(Companion) { usable.map { it.toSong(configId) } }
    }

    open suspend fun resolveStream(rawId: String): SoundCloudStream? =
        withContext(Dispatchers.IO) {
            val cleanId = rawId.trim()
            if (cleanId.isEmpty()) return@withContext null
            val (track, initialClientId) = apiGetJson("/tracks/$cleanId", allowOAuth = true)
            val transcodings = track.obj("media")?.arr("transcodings")
                ?.mapNotNull { it as? JsonObject }
                ?: return@withContext null
            val candidates = orderedTranscodings(transcodings)
            if (candidates.isEmpty()) return@withContext null

            val auth = track.str("track_authorization")
            var activeClientId = initialClientId
            var lastError: SoundCloudApiException? = null

            for (chosen in candidates) {
                val transcodeUrl = chosen.str("url") ?: continue
                val sep = if (transcodeUrl.contains("?")) "&" else "?"
                fun buildResolveUrl(cid: String) = buildString {
                    append(transcodeUrl).append(sep).append("client_id=").append(cid)
                    if (!auth.isNullOrBlank()) {
                        append("&track_authorization=").append(URLEncoder.encode(auth, "UTF-8"))
                    }
                }

                val token = activeOAuthToken()
                val (code, body) = executeGet(buildResolveUrl(activeClientId), oauthToken = token, includeOrigin = true)
                val resolvedJson = when {
                    code in 200..299 -> body
                    code == 401 || code == 403 -> {
                        var retryBody: String? = null
                        if (token != null) {
                            val (noAuthCode, noAuthBody) = executeGet(
                                buildResolveUrl(activeClientId),
                                oauthToken = null,
                                includeOrigin = true,
                            )
                            if (noAuthCode in 200..299) {
                                rejectedOAuthToken = token
                                onAuthRejected?.invoke()
                                retryBody = noAuthBody
                            }
                        }
                        if (retryBody == null) {
                            val freshId = clientIdManager.getClientId(forceRefresh = true)
                            if (freshId != null) {
                                activeClientId = freshId
                                val (freshCode, freshBody) = executeGet(
                                    buildResolveUrl(freshId),
                                    oauthToken = null,
                                    includeOrigin = true,
                                )
                                if (freshCode in 200..299) {
                                    if (token != null) {
                                        rejectedOAuthToken = token
                                        onAuthRejected?.invoke()
                                    }
                                    retryBody = freshBody
                                } else {
                                    lastError = SoundCloudApiException(freshCode, "SoundCloud stream failed ($freshCode)")
                                }
                            } else {
                                lastError = SoundCloudApiException(code, "SoundCloud stream blocked ($code)")
                            }
                        }
                        retryBody
                    }
                    else -> {
                        lastError = SoundCloudApiException(code, "SoundCloud stream failed ($code)")
                        null
                    }
                } ?: continue

                val streamUrl = runCatching { json.parseToJsonElement(resolvedJson).jsonObject.str("url") }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: continue

                val format = chosen.obj("format")
                val protocol = format?.str("protocol").orEmpty()
                val isHls = protocol.equals("hls", ignoreCase = true)
                val rawMime = format?.str("mime_type") ?: "audio/mpeg"
                val preset = chosen.str("preset").orEmpty()
                val mimeType = if (isHls) "application/x-mpegURL" else rawMime.substringBefore(";").trim()
                val codec = when {
                    rawMime.contains("opus", ignoreCase = true) -> "opus"
                    rawMime.contains("mp4a", ignoreCase = true) || rawMime.contains("mp4", ignoreCase = true) -> "aac"
                    else -> "mp3"
                }
                val bitrateKbps = when {
                    preset.contains("160", ignoreCase = true) -> 160
                    preset.contains("96", ignoreCase = true) -> 96
                    isHls && codec == "opus" -> 64
                    else -> 128
                }

                return@withContext SoundCloudStream(
                    streamUrl = streamUrl,
                    mimeType = mimeType,
                    isHls = isHls,
                    codec = codec,
                    bitrateKbps = bitrateKbps,
                )
            }

            if (lastError != null) throw lastError
            null
        }

    open suspend fun fetchCurrentUser(oauthToken: String): SoundCloudUser? =
        withContext(Dispatchers.IO) {
            val token = oauthToken.trim()
                .removePrefix("OAuth ")
                .removePrefix("oauth ")
                .removePrefix("Bearer ")
                .removePrefix("bearer ")
                .trim()
                .trim('"')
            if (token.isEmpty()) return@withContext null
            val firstClientId = clientIdManager.getClientId(forceRefresh = false)
            val firstSuffix = if (!firstClientId.isNullOrBlank()) "?client_id=$firstClientId" else ""
            var (code, body) = executeGet(
                url = "$apiBase/me$firstSuffix",
                oauthToken = token,
                includeOrigin = true,
            )
            if (code == 401 || code == 403) {
                val refreshed = clientIdManager.getClientId(forceRefresh = true)
                val retrySuffix = if (!refreshed.isNullOrBlank()) "?client_id=$refreshed" else ""
                val retry = executeGet(
                    url = "$apiBase/me$retrySuffix",
                    oauthToken = token,
                    includeOrigin = true,
                )
                code = retry.first
                body = retry.second
            }
            if (code !in 200..299) return@withContext null
            val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return@withContext null
            val id = obj.long("id") ?: return@withContext null
            val username = obj.str("username")?.takeIf { it.isNotBlank() } ?: return@withContext null
            val avatar = obj.str("avatar_url")?.replace("-large.", "-t500x500.")
            SoundCloudUser(id = id, username = username, avatarUrl = avatar)
        }

    open suspend fun homeShelves(
        configId: String = SourceRegistry.builtInConfigId(SourceKind.SOUNDCLOUD),
        onShelves: ((List<HomeShelf>) -> Unit)? = null,
    ): List<HomeShelf> =
        withContext(Dispatchers.IO) {
            coroutineScope {
                val trendingDeferred = async {
                    withTimeoutOrNull(HOME_REQUEST_TIMEOUT_MS) {
                        runCatching { chartShelf("Trending Now", "trending", "soundcloud:genres:all-music", configId) }.getOrNull()
                    }?.also { shelf ->
                        if (shelf.items.isNotEmpty()) onShelves?.invoke(listOf(shelf))
                    }
                }
                val selectionsDeferred = async {
                    withTimeoutOrNull(HOME_REQUEST_TIMEOUT_MS) {
                        runCatching { mixedSelectionsShelves() }.getOrDefault(emptyList())
                    }.orEmpty().also { list ->
                        if (list.isNotEmpty()) onShelves?.invoke(list)
                    }
                }
                val hasOAuth = !oauthTokenProvider().isNullOrBlank()
                val likedDeferred = if (hasOAuth) {
                    async {
                        withTimeoutOrNull(HOME_REQUEST_TIMEOUT_MS) {
                            runCatching { userLikesShelf(configId) }.getOrNull()
                        }?.also { shelf ->
                            if (shelf.items.isNotEmpty()) onShelves?.invoke(listOf(shelf))
                        }
                    }
                } else {
                    null
                }
                val playlistsDeferred = if (hasOAuth) {
                    async {
                        withTimeoutOrNull(HOME_REQUEST_TIMEOUT_MS) {
                            runCatching { userPlaylistsShelf() }.getOrNull()
                        }?.also { shelf ->
                            if (shelf.items.isNotEmpty()) onShelves?.invoke(listOf(shelf))
                        }
                    }
                } else {
                    null
                }

                val seenTitles = HashSet<String>()
                val shelves = (
                    listOfNotNull(
                        likedDeferred?.await(),
                        playlistsDeferred?.await(),
                        trendingDeferred.await(),
                    ) + selectionsDeferred.await()
                    ).filter { it.items.isNotEmpty() && seenTitles.add(it.title.trim().lowercase()) }

                if (shelves.isEmpty()) {
                    // Probe trending chart synchronously so network/API failure surfaces cleanly to UI
                    val trending = chartShelf("Trending Now", "trending", "soundcloud:genres:all-music", configId)
                    if (trending.items.isEmpty()) emptyList() else listOf(trending)
                } else {
                    shelves
                }
            }
        }

    open suspend fun playlistTracks(
        playlistId: String,
        configId: String = SourceRegistry.builtInConfigId(SourceKind.SOUNDCLOUD),
    ): List<Song> = withContext(Dispatchers.IO) {
        val cleanId = playlistId.removePrefix(SOUNDCLOUD_PAGE_PREFIX).trim()
        val endpointPath = if (cleanId.startsWith("soundcloud:system-playlists:")) {
            "/system-playlists/${URLEncoder.encode(cleanId, "UTF-8")}"
        } else {
            "/playlists/$cleanId"
        }
        val (playlistObj, activeClientId) = apiGetJson(endpointPath, allowOAuth = true)
        val rawTracks = playlistObj.arr("tracks")?.mapNotNull { it as? JsonObject }.orEmpty()
        if (rawTracks.isEmpty()) return@withContext emptyList()

        val readyById = LinkedHashMap<Long, SoundCloudTrack>(rawTracks.size)
        val missingIds = mutableListOf<Long>()
        val orderedIds = mutableListOf<Long>()

        for (item in rawTracks) {
            val id = item.long("id") ?: continue
            orderedIds += id
            val full = parseTrack(item)
            if (full != null) {
                readyById[id] = full
            } else {
                missingIds += id
            }
        }

        if (missingIds.isNotEmpty()) {
            missingIds.chunked(50).forEach { chunk ->
                val joined = chunk.joinToString(",")
                runCatching {
                    val (code, body) = executeGet(
                        url = "$apiBase/tracks?ids=$joined&client_id=$activeClientId",
                        oauthToken = oauthTokenProvider(),
                        includeOrigin = true,
                    )
                    if (code in 200..299) {
                        val arr = json.parseToJsonElement(body).jsonArray
                        arr.mapNotNull { (it as? JsonObject)?.let(::parseTrack) }
                            .forEach { readyById[it.rawId] = it }
                    }
                }
            }
        }

        orderedIds.mapNotNull { id -> readyById[id]?.toSong(configId) }
    }

    private suspend fun mixedSelectionsShelves(): List<HomeShelf> {
        val (root, _) = apiGetJson("/mixed-selections?limit=10", allowOAuth = true)
        return parseMixedSelections(root)
    }

    internal fun parseMixedSelections(root: JsonObject): List<HomeShelf> {
        val selections = root.arr("collection").orEmpty()
        return selections.mapNotNull { entry ->
            val sel = entry as? JsonObject ?: return@mapNotNull null
            val title = sel.str("title")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val rawItems = sel.obj("items")?.arr("collection").orEmpty()
            val items = rawItems.mapNotNull { itemEl ->
                val obj = itemEl as? JsonObject ?: return@mapNotNull null
                val rawId = obj["id"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                    ?: obj.str("urn")?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val itemTitle = obj.str("title")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val user = obj.obj("user")?.str("username")?.takeIf { it.isNotBlank() }
                val count = obj.int("track_count") ?: obj.arr("tracks")?.size ?: 0
                val art = (
                    obj.str("artwork_url")?.takeIf { it.isNotBlank() }
                        ?: obj.str("calculated_artwork_url")?.takeIf { it.isNotBlank() }
                        ?: obj.arr("tracks")?.firstOrNull()?.let { first ->
                            (first as? JsonObject)?.str("artwork_url")?.takeIf { it.isNotBlank() }
                        }
                    )?.replace("-large.", "-t500x500.")
                ShelfItem(
                    title = itemTitle,
                    subtitle = listOfNotNull(user, "$count tracks".takeIf { count > 0 }).joinToString(" · "),
                    thumbnailUrl = art,
                    videoId = null,
                    browseId = SOUNDCLOUD_PAGE_PREFIX + rawId,
                )
            }
            if (items.isEmpty()) null else HomeShelf(title = title, items = items)
        }
    }

    private suspend fun chartShelf(
        title: String,
        kind: String,
        genre: String,
        configId: String,
    ): HomeShelf {
        val encodedGenre = URLEncoder.encode(genre, "UTF-8")
        val (root, _) = apiGetJson("/charts?kind=$kind&genre=$encodedGenre&limit=25", allowOAuth = true)
        val collection = root.arr("collection").orEmpty()
        val items = collection.mapNotNull { entry ->
            val obj = entry as? JsonObject ?: return@mapNotNull null
            val trackObj = obj.obj("track") ?: obj
            val track = parseTrack(trackObj) ?: return@mapNotNull null
            ShelfItem(
                title = track.title,
                subtitle = track.artist,
                thumbnailUrl = track.artworkUrl,
                videoId = SourceRegistry.trackKey(configId, track.rawId.toString()),
                browseId = null,
                durationText = formatDuration(track.durationSec),
                albumName = track.album,
            )
        }
        return HomeShelf(title = title, items = items)
    }

    private suspend fun userLikesShelf(configId: String): HomeShelf? {
        val (root, _) = apiGetJson("/me/likes/tracks?limit=25", allowOAuth = true, requireOAuth = true)
        val collection = root.arr("collection").orEmpty()
        val items = collection.mapNotNull { entry ->
            val obj = entry as? JsonObject ?: return@mapNotNull null
            val trackObj = obj.obj("track") ?: return@mapNotNull null
            val track = parseTrack(trackObj) ?: return@mapNotNull null
            ShelfItem(
                title = track.title,
                subtitle = track.artist,
                thumbnailUrl = track.artworkUrl,
                videoId = SourceRegistry.trackKey(configId, track.rawId.toString()),
                browseId = null,
                durationText = formatDuration(track.durationSec),
                albumName = track.album,
            )
        }
        return if (items.isEmpty()) null else HomeShelf(title = "Liked on SoundCloud", items = items)
    }

    private suspend fun userPlaylistsShelf(): HomeShelf? {
        val (root, _) = apiGetJson("/me/playlists?limit=20", allowOAuth = true, requireOAuth = true)
        val collection = root.arr("collection").orEmpty()
        val items = collection.mapNotNull { entry ->
            val obj = entry as? JsonObject ?: return@mapNotNull null
            val id = obj.long("id") ?: return@mapNotNull null
            val title = obj.str("title")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val user = obj.obj("user")?.str("username")
            val count = obj.int("track_count") ?: 0
            val art = obj.str("artwork_url")?.replace("-large.", "-t500x500.")
                ?: obj.arr("tracks")?.firstOrNull()?.let { first ->
                    (first as? JsonObject)?.str("artwork_url")?.replace("-large.", "-t500x500.")
                }
            ShelfItem(
                title = title,
                subtitle = listOfNotNull(user, "$count tracks".takeIf { count > 0 }).joinToString(" · "),
                thumbnailUrl = art,
                videoId = null,
                browseId = SOUNDCLOUD_PAGE_PREFIX + id,
            )
        }
        return if (items.isEmpty()) null else HomeShelf(title = "Your SoundCloud Playlists", items = items)
    }

    internal suspend fun apiGetJson(
        pathAndQuery: String,
        allowOAuth: Boolean = true,
        requireOAuth: Boolean = false,
    ): Pair<JsonObject, String> = withContext(Dispatchers.IO) {
        var clientId = clientIdManager.getClientId(forceRefresh = false)
            ?: clientIdManager.getClientId(forceRefresh = true)
            ?: throw SoundCloudApiException(0, "Unable to acquire SoundCloud client_id")

        val token = if (allowOAuth) {
            if (requireOAuth) oauthTokenProvider() else activeOAuthToken()
        } else {
            null
        }
        if (requireOAuth && token.isNullOrBlank()) {
            throw SoundCloudApiException(401, "SoundCloud account not connected")
        }

        val sep = if (pathAndQuery.contains("?")) "&" else "?"
        val firstUrl = "$apiBase$pathAndQuery${sep}client_id=$clientId"
        val (code, body) = executeGet(firstUrl, oauthToken = token, includeOrigin = true)

        if (code in 200..299) {
            return@withContext parseObject(body, code) to clientId
        }

        if (code == 401 || code == 403) {
            if (requireOAuth) {
                if (token != null) rejectedOAuthToken = token
                onAuthRejected?.invoke()
                throw SoundCloudApiException(code, "SoundCloud session rejected ($code)")
            }
            // If a user OAuth token caused the 401/403 on a public endpoint, drop OAuth first
            // using the current client_id so we avoid an unnecessary web scrape.
            if (token != null) {
                val (noAuthCode, noAuthBody) = executeGet(firstUrl, oauthToken = null, includeOrigin = true)
                if (noAuthCode in 200..299) {
                    rejectedOAuthToken = token
                    onAuthRejected?.invoke()
                    return@withContext parseObject(noAuthBody, noAuthCode) to clientId
                }
            }
            // Otherwise refresh client_id once in case the public client_id rotated.
            val freshClientId = clientIdManager.getClientId(forceRefresh = true)
                ?: throw SoundCloudApiException(code, "SoundCloud API error $code")
            val retryUrl = "$apiBase$pathAndQuery${sep}client_id=$freshClientId"
            val (retryCode, retryBody) = executeGet(retryUrl, oauthToken = null, includeOrigin = true)
            if (retryCode in 200..299) {
                if (token != null) {
                    rejectedOAuthToken = token
                    onAuthRejected?.invoke()
                }
                return@withContext parseObject(retryBody, retryCode) to freshClientId
            }
            throw SoundCloudApiException(retryCode, "SoundCloud API error $retryCode")
        }

        throw SoundCloudApiException(code, "SoundCloud API error $code")
    }

    private fun parseObject(raw: String, code: Int): JsonObject {
        val trimmed = raw.trim()
        // Playlists / charts sometimes return JSON array on certain v2 endpoints, wrap safely if needed
        return runCatching {
            val el = json.parseToJsonElement(trimmed)
            if (el is JsonObject) el else JsonObject(mapOf("collection" to el))
        }.getOrElse {
            throw SoundCloudApiException(code, "Invalid SoundCloud JSON payload")
        }
    }

    private fun executeGet(
        url: String,
        oauthToken: String?,
        includeOrigin: Boolean,
    ): Pair<Int, String> {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", SoundCloudClientIdManager.DESKTOP_UA)
            .header("Accept", "application/json, text/plain, */*")
        if (includeOrigin) {
            builder.header("Origin", "https://soundcloud.com")
            builder.header("Referer", "https://soundcloud.com/")
        }
        if (!oauthToken.isNullOrBlank()) {
            builder.header("Authorization", "OAuth $oauthToken")
        }
        return try {
            httpClient().newCall(builder.build()).execute().use { response ->
                response.code to response.body?.string().orEmpty()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw SoundCloudApiException(0, e.message ?: "Network error contacting SoundCloud")
        }
    }

    internal fun parseTrack(item: JsonObject): SoundCloudTrack? {
        val kind = item.str("kind")
        if (!kind.isNullOrBlank() && kind != "track") return null
        val id = item.long("id") ?: return null
        val title = item.str("title")?.takeIf { it.isNotBlank() } ?: return null
        val transcodings = item.obj("media")?.arr("transcodings")?.mapNotNull { it as? JsonObject }.orEmpty()
        if (transcodings.isEmpty()) return null

        val hasFull = transcodings.any { it.bool("snipped") != true }
        val pub = item.obj("publisher_metadata")
        val user = item.obj("user")
        val artist = pub?.str("artist")?.takeIf { it.isNotBlank() }
            ?: user?.str("username")?.takeIf { it.isNotBlank() }
            ?: "Unknown Artist"
        val album = pub?.str("album_title")?.takeIf { it.isNotBlank() }
            ?: item.str("genre")?.takeIf { it.isNotBlank() }
            ?: "SoundCloud"
        val rawArt = item.str("artwork_url")?.takeIf { it.isNotBlank() }
            ?: user?.str("avatar_url")?.takeIf { it.isNotBlank() }
        val durationMs = item.long("duration") ?: 0L

        return SoundCloudTrack(
            rawId = id,
            title = title,
            artist = artist,
            album = album,
            durationSec = (durationMs / 1000L).toInt(),
            artworkUrl = rawArt?.replace("-large.", "-t500x500."),
            permalinkUrl = item.str("permalink_url")?.takeIf { it.isNotBlank() },
            genre = item.str("genre")?.takeIf { it.isNotBlank() },
            isPreviewOnly = !hasFull,
        )
    }

    internal fun pickBestTranscoding(transcodings: List<JsonObject>): JsonObject? =
        orderedTranscodings(transcodings).firstOrNull()

    /**
     * Ranks SoundCloud transcodings from best directly playable format down to fallback.
     *
     * Note: SoundCloud's adaptive `abr_sq` / `abr_hq` entries declare `mime_type: "audio/mpegurl"`,
     * which does NOT resolve to a plain playlist URL and contains the substring `"mpeg"`. We
     * match `audio/mpeg` strictly on its base MIME type and rank `audio/mpegurl` last so modern
     * tracks pick their working `aac_160k` (`hls`, `audio/mp4`) stream instead.
     */
    internal fun orderedTranscodings(transcodings: List<JsonObject>): List<JsonObject> {
        val nonSnipped = transcodings.filter { it.bool("snipped") != true }
        val pool = nonSnipped.ifEmpty { transcodings }
        return pool.sortedBy { tr ->
            val fmt = tr.obj("format")
            val protocol = fmt?.str("protocol")?.lowercase().orEmpty()
            val rawMime = fmt?.str("mime_type")?.lowercase().orEmpty()
            val baseMime = rawMime.substringBefore(";").trim()
            val preset = tr.str("preset")?.lowercase().orEmpty()
            val isAbrManifest = baseMime == "audio/mpegurl" || preset.startsWith("abr_")
            when {
                isAbrManifest -> 90
                protocol == "progressive" && baseMime == "audio/mpeg" -> 0
                protocol == "progressive" -> 10
                protocol == "hls" && (rawMime.contains("mp4a") || baseMime == "audio/mp4") -> {
                    when {
                        preset.contains("160") -> 20
                        preset.contains("96") -> 22
                        else -> 21
                    }
                }
                protocol == "hls" && rawMime.contains("opus") -> 30
                protocol == "hls" && baseMime == "audio/mpeg" -> 40
                else -> 50
            }
        }
    }

    companion object {
        const val DEFAULT_API_BASE = "https://api-v2.soundcloud.com"
        private const val HOME_REQUEST_TIMEOUT_MS = 7_000L

        fun SoundCloudTrack.toSong(configId: String): Song = Song(
            videoId = SourceRegistry.trackKey(configId, rawId.toString()),
            title = title,
            artist = artist,
            thumbnailUrl = artworkUrl,
            durationText = formatDuration(durationSec),
            albumName = album,
        )

        internal fun formatDuration(sec: Int): String? {
            if (sec <= 0) return null
            val hours = sec / 3600
            val mins = (sec % 3600) / 60
            val rem = sec % 60
            return if (hours > 0) {
                String.format("%d:%02d:%02d", hours, mins, rem)
            } else {
                String.format("%d:%02d", mins, rem)
            }
        }
    }
}

object SoundCloudApi : SoundCloudApiClient(
    onAuthRejected = {
        TrackLog.w("BitChordSoundCloud", "SoundCloud OAuth session unauthorized; continuing with public client_id")
    },
)

private fun JsonObject.obj(key: String): JsonObject? =
    this[key]?.takeIf { it !is JsonNull }?.let { runCatching { it.jsonObject }.getOrNull() }

private fun JsonObject.arr(key: String): JsonArray? =
    this[key]?.takeIf { it !is JsonNull }?.let { runCatching { it.jsonArray }.getOrNull() }

private fun JsonObject.str(key: String): String? =
    this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull

private fun JsonObject.long(key: String): Long? =
    this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.longOrNull

private fun JsonObject.int(key: String): Int? =
    this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.intOrNull

private fun JsonObject.bool(key: String): Boolean? =
    this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.booleanOrNull
