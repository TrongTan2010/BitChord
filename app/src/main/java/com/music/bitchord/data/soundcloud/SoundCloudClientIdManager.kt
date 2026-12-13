package com.music.bitchord.data.soundcloud

import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * Thread-safe manager for SoundCloud web v2 `client_id` values.
 *
 * Automatically scrapes `client_id` from SoundCloud's web page / JS bundles when absent,
 * stale (6h TTL), or rejected with 401/403 — without ever throwing a null assertion (`!!`).
 */
open class SoundCloudClientIdManager(
    private val httpClient: () -> OkHttpClient = { Http.client },
    private val webUrl: String = DEFAULT_WEB_URL,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val scriptRegex: Regex? = null,
) {
    private val mutex = Mutex()

    @Volatile
    private var cachedClientId: String? = null

    @Volatile
    private var cachedAtMs: Long = 0L

    open suspend fun getClientId(forceRefresh: Boolean = false): String? = withContext(Dispatchers.IO) {
        val now = clockMs()
        val current = cachedClientId
        if (!forceRefresh && !current.isNullOrBlank() && now - cachedAtMs < CLIENT_ID_TTL_MS) {
            return@withContext current
        }
        mutex.withLock {
            val recheckNow = clockMs()
            val lockedCurrent = cachedClientId
            if (!forceRefresh && !lockedCurrent.isNullOrBlank() && recheckNow - cachedAtMs < CLIENT_ID_TTL_MS) {
                return@withLock lockedCurrent
            }
            val discovered = discoverClientId()
            if (!discovered.isNullOrBlank()) {
                cachedClientId = discovered
                cachedAtMs = clockMs()
                return@withLock discovered
            }
            if (forceRefresh) {
                // Clear stale ID if forced refresh could not recover one.
                cachedClientId = null
                cachedAtMs = 0L
                null
            } else {
                lockedCurrent
            }
        }
    }

    open fun invalidate() {
        cachedClientId = null
        cachedAtMs = 0L
    }

    fun seedForTests(clientId: String, fetchedAtMs: Long = clockMs()) {
        cachedClientId = clientId
        cachedAtMs = fetchedAtMs
    }

    private suspend fun discoverClientId(): String? {
        val html = fetchText(webUrl) ?: return null
        extractClientIdFromText(html)?.let { return it }

        val scripts = (scriptRegex ?: SCRIPT_REGEX).findAll(html).map { it.value }.distinct().toList()
        if (scripts.isEmpty()) return null

        return coroutineScope {
            val tail = scripts.takeLast(6).reversed()
            tail.map { url -> async { extractClientIdFromText(fetchText(url).orEmpty()) } }
                .awaitAll()
                .firstOrNull { !it.isNullOrBlank() }
                ?: scripts.dropLast(6).reversed()
                    .map { url -> async { extractClientIdFromText(fetchText(url).orEmpty()) } }
                    .awaitAll()
                    .firstOrNull { !it.isNullOrBlank() }
        }
    }

    private fun extractClientIdFromText(text: String): String? {
        if (text.isBlank()) return null
        return CLIENT_ID_REGEX.find(text)?.groupValues?.getOrNull(1)
            ?: CLIENT_ID_QUERY_REGEX.find(text)?.groupValues?.getOrNull(1)
    }

    private fun fetchText(url: String): String? {
        return try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", DESKTOP_UA)
                .header("Accept", "text/html,application/javascript,application/json,*/*")
                .build()
            httpClient().newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                response.body?.string()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            TrackLog.w(TAG, "SoundCloud client_id lookup failed for $url: ${e.message}")
            null
        } catch (e: Exception) {
            TrackLog.w(TAG, "SoundCloud client_id parse failed for $url: ${e.message}")
            null
        }
    }

    companion object : SoundCloudClientIdManager() {
        private const val TAG = "BitChordSoundCloud"
        const val DEFAULT_WEB_URL = "https://soundcloud.com"
        const val CLIENT_ID_TTL_MS = 6L * 60L * 60L * 1000L
        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

        private val SCRIPT_REGEX = Regex("""https://a-v2\.sndcdn\.com/assets/[^"'\s<>]+\.js""")
        private val CLIENT_ID_REGEX = Regex("""client_id\s*[:=]\s*["']([a-zA-Z0-9]{32})["']""")
        private val CLIENT_ID_QUERY_REGEX = Regex("""client_id=([a-zA-Z0-9]{32})""")
    }
}
