package com.music.bitchord.data.sources

import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.spotify.SpotifyLibrary
import com.music.bitchord.data.spotify.SpotifyTrack
import kotlinx.coroutines.CancellationException

/**
 * Built-in [MusicSource] for Spotify's catalogue and signed-in library.
 *
 * Searches tracks and provides metadata via Spotify's authenticated session (`sp_dc`),
 * while [stream] intentionally returns null so playback automatically resolves through
 * YouTube Music via [SourceResolver] and [PlaybackService].
 */
class SpotifySource(
    config: SourceConfig,
    private val spdcTokenProvider: () -> String = { AppSettings.spotifySpdcToken.value },
) : MusicSource {

    override val configId: String = config.id
    override val kind: SourceKind get() = SourceKind.SPOTIFY
    override val displayName: String = config.label.ifBlank { SourceKind.SPOTIFY.label }

    override suspend fun health(): SourceHealth {
        return if (spdcTokenProvider().isNotBlank()) {
            SourceHealth.Ok("Connected · YT Music playback")
        } else {
            SourceHealth.Rejected("Sign in to Spotify with sp_dc cookie")
        }
    }

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
        target: TrackMatcher.Target?,
    ): List<Song> {
        if (spdcTokenProvider().isBlank()) return emptyList()
        return try {
            SpotifyLibrary.searchTracks(query, limit).map { it.toCatalogSong(configId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TrackLog.w(TAG, "Spotify search failed for '$query': ${e.message}")
            emptyList()
        }
    }

    /** Spotify does not expose raw direct streams; return null so playback falls back to YouTube Music. */
    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? = null

    private companion object {
        const val TAG = "BitChordSpotify"

        fun SpotifyTrack.toCatalogSong(configId: String): Song {
            val sec = durationMs / 1000
            val durationText = if (sec > 0) String.format("%d:%02d", sec / 60, sec % 60) else null
            return Song(
                videoId = SourceRegistry.trackKey(configId, id),
                title = title,
                artist = artist,
                thumbnailUrl = imageUrl,
                durationText = durationText,
                albumName = album,
            )
        }
    }
}
