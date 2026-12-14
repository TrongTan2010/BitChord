package com.music.bitchord.data.soundcloud

import android.content.Context
import android.content.SharedPreferences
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

    @Volatile
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        val savedId = p.getString(KEY_CLIENT_ID, null)?.takeIf { it.isNotBlank() }
        val savedAt = p.getLong(KEY_CACHED_AT, 0L)
        if (savedId != null && clockMs() - savedAt < CLIENT_ID_TTL_MS) {
            cachedClientId = savedId
            cachedAtMs = savedAt
        }
    }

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
                val ts = clockMs()
                cachedClientId = discovered
                cachedAtMs = ts
                persist(discovered, ts)
                return@withLock discovered
            }
            if (forceRefresh) {
                // Clear stale ID if forced refresh could not recover one.
                cachedClientId = null
                cachedAtMs = 0L
                clearPersisted()
                null
            } else {
                lockedCurrent
            }
        }
    }

    open fun invalidate() {
        cachedClientId = null
        cachedAtMs = 0L
        clearPersisted()
    }

    private fun persist(clientId: String, fetchedAtMs: Long) {
        runCatching {
            prefs?.edit()
                ?.putString(KEY_CLIENT_ID, clientId)
                ?.putLong(KEY_CACHED_AT, fetchedAtMs)
                ?.apply()
        }
    }

    private fun clearPersisted() {
        runCatching {
            prefs?.edit()?.remove(KEY_CLIENT_ID)?.remove(KEY_CACHED_AT)?.apply()
        }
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

        // SoundCloud almost always places client_id in its very last asset bundle;
        // check it first to avoid downloading megabytes of extra JS on mobile networks.
        extractClientIdFromText(fetchText(scripts.last()).orEmpty())?.let { return it }
        val remaining = scripts.dropLast(1)
        if (remaining.isEmpty()) return null

        return coroutineScope {
            val tail = remaining.takeLast(5).reversed()
            tail.map { url -> async { extractClientIdFromText(fetchText(url).orEmpty()) } }
                .awaitAll()
                .firstOrNull { !it.isNullOrBlank() }
                ?: remaining.dropLast(5).reversed()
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
        private const val PREFS_NAME = "soundcloud_client_id_cache"
        private const val KEY_CLIENT_ID = "client_id"
        private const val KEY_CACHED_AT = "cached_at_ms"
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
