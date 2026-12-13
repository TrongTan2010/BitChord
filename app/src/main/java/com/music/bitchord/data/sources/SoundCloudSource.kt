package com.music.bitchord.data.sources

import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.soundcloud.SoundCloudApi
import com.music.bitchord.data.soundcloud.SoundCloudApiClient
import com.music.bitchord.data.soundcloud.SoundCloudApiClient.Companion.toSong
import com.music.bitchord.data.soundcloud.SoundCloudClientIdManager
import com.music.bitchord.playback.StreamContainer
import kotlinx.coroutines.CancellationException

/**
 * Built-in [MusicSource] for SoundCloud tracks, remixes, and charts.
 *
 * Resolves progressive MP3 or HLS Opus streams natively (declaring HLS manifests via
 * [StreamContainer.declare]), and cleanly returns null on 401/403/network errors so
 * [SourceResolver] and [PlaybackService] automatically fall back to YouTube Music.
 */
class SoundCloudSource(
    config: SourceConfig,
    private val api: SoundCloudApiClient = SoundCloudApi,
    private val clientIdManager: SoundCloudClientIdManager = SoundCloudClientIdManager,
) : MusicSource {

    override val configId: String = config.id
    override val kind: SourceKind get() = SourceKind.SOUNDCLOUD
    override val displayName: String = config.label.ifBlank { SourceKind.SOUNDCLOUD.label }

    override suspend fun health(): SourceHealth {
        val clientId = clientIdManager.getClientId(forceRefresh = false)
        return if (!clientId.isNullOrBlank()) {
            SourceHealth.Ok("MP3 / HLS Opus ready")
        } else {
            SourceHealth.Unreachable("Could not obtain SoundCloud client_id")
        }
    }

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
        target: TrackMatcher.Target?,
    ): List<Song> = try {
        api.searchTracks(query, limit).map { it.toSong(configId) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        TrackLog.w(TAG, "SoundCloud search failed for '$query': ${e.message}")
        emptyList()
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
        return try {
            val resolved = api.resolveStream(trackId) ?: return null
            if (resolved.isHls) {
                StreamContainer.declare(resolved.streamUrl, "hls")
            }
            SourceStream(
                url = resolved.streamUrl,
                headers = mapOf(
                    "Origin" to "https://soundcloud.com",
                    "Referer" to "https://soundcloud.com/",
                    "User-Agent" to SoundCloudClientIdManager.DESKTOP_UA,
                ),
                format = StreamFormat(
                    codec = resolved.codec,
                    kbps = resolved.bitrateKbps,
                ),
                sourceConfigId = configId,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TrackLog.w(TAG, "SoundCloud stream($trackId) failed, allowing YouTube fallback: ${e.message}")
            null
        }
    }

    private companion object {
        const val TAG = "BitChordSoundCloud"
    }
}
