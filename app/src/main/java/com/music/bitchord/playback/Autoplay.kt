package com.music.bitchord.playback

import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.soundcloud.SoundCloudApi
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.playback.QueueCoordinator.asQueueEntry
import kotlinx.coroutines.CancellationException

/** Most AutoPlay-suggested tracks kept queued ahead of the current one at once. */
const val MAX_QUEUED_AUTOPLAY = 10

/**
 * Whether AutoPlay is on for the music this device is playing.
 *
 * In a party it is the party's setting and not this phone's: AutoPlay is shared
 * there, so one member's preference cannot be what decides. [localPreference] is
 * `AppSettings.autoplay` and applies everywhere else.
 *
 * Shared by the playback service and by every surface that draws the toggle,
 * because they went their own ways once and the result was a button that lied:
 * the player read the local preference while the service obeyed the party's, so
 * a listener could sit under "AutoPlay on" getting no suggestions at all, press
 * it, and watch the label stay exactly as it was.
 */
fun autoplayEnabledFor(party: ListenTogether.State, localPreference: Boolean): Boolean =
    if (party.inParty) party.playback.autoplayEnabled else localPreference

/**
 * The one device in a party that tops the queue up, or null if there is none.
 *
 * Everybody runs this over the same membership and gets the same answer, which
 * is what stops five phones appending five different sets of suggestions to one
 * queue. The host supplies while it is connected; otherwise the lowest member id
 * takes over, chosen for being stable rather than for meaning anything.
 *
 * Except in a party locked to its host, where there is no stand-in. The server
 * refuses a `queueAdd` from a listener outright — `host_only`, whatever the
 * listener believes it is doing — so electing one produced a control that was
 * always refused, an error on that listener's phone and suggestions for nobody.
 * Returning null instead lets AutoPlay wait for the host, which is what the
 * party's own policy already says should happen.
 */
fun autoplaySupplierId(party: ListenTogether.State): String? {
    if (!party.inParty) return null
    val host = party.members.firstOrNull { it.isHost && it.connected }?.memberId
    if (party.hostOnlyControl) return host
    return host ?: party.members.asSequence()
        .filter { it.connected }
        .minByOrNull { it.memberId }
        ?.memberId
}

/**
 * Whether AutoPlay should forget its last seed and try the current track again.
 *
 * A completed load normally leaves its seed behind to de-duplicate the several
 * player callbacks caused by one queue edit. If that edit leaves the current
 * track with nothing after it, however, the seed is no longer useful: keeping
 * it would make an enabled AutoPlay queue stay empty forever.
 */
fun autoplayQueueNeedsRefresh(
    enabled: Boolean,
    repeatAll: Boolean,
    currentIndex: Int,
    itemCount: Int,
    loadInProgress: Boolean,
): Boolean = enabled &&
    !repeatAll &&
    !loadInProgress &&
    currentIndex >= 0 &&
    currentIndex == itemCount - 1

/**
 * Finds the YouTube id that should seed AutoPlay for a song. Module / Spotify / SoundCloud
 * tracks do not carry YouTube ids, so they are matched on YouTube before the radio request.
 *
 * Unlike strict stream substitution, seeding an Up Next radio station benefits from a close
 * match even on remixes, edits, or differently-credited uploads — so we walk every query on
 * Songs, try Videos, and fall back to the top search hit rather than leaving the queue empty.
 */
suspend fun youtubeSeedFor(song: Song): String? {
    if (SourceRegistry.parseTrackKey(song.videoId) == null) return song.videoId
    val target = TrackMatcher.targetOf(song)
    val queries = TrackMatcher.queries(target).ifEmpty {
        listOfNotNull(
            listOf(song.title, song.artist).filter { it.isNotBlank() }.joinToString(" ").takeIf { it.isNotBlank() },
        )
    }
    var firstSongFallback: String? = null
    for (query in queries) {
        val songs = YtMusicRepository.search(query, SearchFilter.SONGS)
            .getOrNull()
            ?.filterIsInstance<SearchResult.Track>()
            ?.map { it.song }
            .orEmpty()
        if (firstSongFallback == null) firstSongFallback = songs.firstOrNull()?.videoId
        TrackMatcher.best(songs, target)?.videoId?.let { return it }
    }
    val primaryQuery = queries.firstOrNull() ?: return firstSongFallback
    val videos = YtMusicRepository.search(primaryQuery, SearchFilter.VIDEOS)
        .getOrNull()
        ?.filterIsInstance<SearchResult.Track>()
        ?.map { it.song }
        .orEmpty()
    TrackMatcher.best(videos, target)?.videoId?.let { return it }
    return firstSongFallback ?: videos.firstOrNull()?.videoId
}

/**
 * Loads, de-duplicates and resolves one AutoPlay batch. The playback service is
 * the only caller for the AutoPlay toggle; the player UI's explicit radio start
 * uses this same helper for its initial station batch.
 */
suspend fun loadAutoplayTracks(
    existing: List<Song>,
    seedSong: Song,
    limit: Int = MAX_QUEUED_AUTOPLAY,
): Result<List<Song>> {
    // SoundCloud has a native related-tracks endpoint; prefer it so SoundCloud listening
    // flows naturally into related SoundCloud tracks and mixes, falling back to YT radio.
    val parsedSource = SourceRegistry.parseTrackKey(seedSong.videoId)
    if (parsedSource != null) {
        val (configId, rawTrackId) = parsedSource
        val sourceKind = SourceRegistry.config(configId)?.kind
        val isSoundCloud = sourceKind == SourceKind.SOUNDCLOUD ||
            configId.contains("soundcloud", ignoreCase = true)
        if (isSoundCloud) {
            val scRelated = runCatching {
                SoundCloudApi.relatedTracks(
                    rawId = rawTrackId,
                    configId = configId,
                    limit = limit.coerceAtLeast(15),
                )
            }.getOrNull().orEmpty()
            val scExtra = QueueBuilder.extend(existing, scRelated, limit, preferVideos = false)
            if (scExtra.isNotEmpty()) {
                return Result.success(scExtra.map {
                    it.copy(
                        radioName = seedSong.radioName,
                        playbackSource = seedSong.playbackSource,
                        playbackSourceType = seedSong.playbackSourceType,
                        playbackSourceId = seedSong.playbackSourceId,
                    ).asQueueEntry(QueueTier.AUTOPLAY)
                })
            }
        }
    }

    val seed = youtubeSeedFor(seedSong) ?: return Result.success(emptyList())
    // A music video plays on with music videos, as YouTube Music does — unless
    // they would only be converted again, when the station's songs are the answer.
    val videos = seedSong.isVideo && seed == seedSong.videoId && !MusicOnlyPlayback.isActive()
    val related = YtMusicRepository.radio(seed, preferVideo = videos)
        .getOrElse { failure ->
            if (parsedSource == null) return Result.failure(failure)
            emptyList()
        }
        .ifEmpty {
            // Some video-seeded tracks (e.g. remixes or Douyin uploads matched from Spotify)
            // have no YouTube Music radio mix; fall back to related Songs search results so
            // AutoPlay still populates Up Next instead of stopping at one track.
            if (parsedSource != null) {
                val query = TrackMatcher.queries(TrackMatcher.targetOf(seedSong)).firstOrNull()
                    ?: seedSong.title
                YtMusicRepository.search(query, SearchFilter.SONGS)
                    .getOrNull()
                    ?.filterIsInstance<SearchResult.Track>()
                    ?.map { it.song }
                    .orEmpty()
            } else {
                emptyList()
            }
        }
    val extra = QueueBuilder.extend(existing, related, limit, preferVideos = videos)
    if (extra.isEmpty()) return Result.success(emptyList())

    return Result.success(extra.map {
        it.copy(
            radioName = seedSong.radioName,
            playbackSource = seedSong.playbackSource,
            playbackSourceType = seedSong.playbackSourceType,
            playbackSourceId = seedSong.playbackSourceId,
        ).asQueueEntry(QueueTier.AUTOPLAY)
    })
}
