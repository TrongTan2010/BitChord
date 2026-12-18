package com.music.bitchord.data.lyrics

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.SourceTrackKeys
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.data.spotify.SpotifyLibrary
import com.music.bitchord.data.spotify.SpotifyTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.Locale
import kotlin.math.abs

/**
 * Synced (and unsynced fallback) lyrics from Spotify's `color-lyrics/v2` endpoint,
 * using the user's signed-in Spotify WebPlayer session (`sp_dc`).
 *
 * - For tracks queued directly from Spotify (`src:<config>::<22-char-id>`), fetches
 *   by the exact Spotify track id with no extra search round-trip.
 * - For tracks from YouTube Music, SoundCloud, or local storage, searches Spotify
 *   via Pathfinder GraphQL and matches the recording with [TrackMatcher] before
 *   fetching `color-lyrics/v2`.
 */
object SpotifyLyrics {

    private val SPOTIFY_TRACK_ID = Regex("""[A-Za-z0-9]{22}""")
    private val YOUTUBE_ID = Regex("""[A-Za-z0-9_-]{11}""")

    /**
     * Maximum allowed length difference between a matched Spotify studio track and
     * the currently playing stream before timestamps are considered drifted (e.g.,
     * a YouTube music video with a long visual intro/outro).
     */
    internal const val DURATION_TOLERANCE_MS = 3_500L
    internal const val MAX_ALIGN_SHIFT_MS = 120_000L
    private const val ALIGN_CONSISTENCY_MS = 1_500L

    suspend fun lyrics(
        videoId: String,
        title: String,
        artist: String,
        durationMs: Long,
    ): List<LyricLine>? = withContext(Dispatchers.IO) {
        if (SpotifyLibrary.auth == null) return@withContext null

        val directId = extractDirectSpotifyTrackId(videoId)
        if (directId != null) {
            val payload = SpotifyLibrary.colorLyrics(directId)
            val parsed = payload?.let(::parseSpotifyColorLyrics)
            if (parsed != null) return@withContext parsed
        }

        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return@withContext null

        val matched = findBestSpotifyTrack(cleanTitle, artist.trim(), durationMs, excludeId = directId)
            ?: return@withContext null
        val payload = SpotifyLibrary.colorLyrics(matched.id, matched.imageUrl) ?: return@withContext null
        val parsed = parseSpotifyColorLyrics(payload) ?: return@withContext null

        val isSynced = parsed.any { it.timeMs > 0L }
        val durationDriftMs = if (durationMs > 0L && matched.durationMs > 0L) {
            abs(matched.durationMs - durationMs)
        } else {
            0L
        }
        if (isSynced && durationDriftMs > DURATION_TOLERANCE_MS) {
            // Playing audio differs meaningfully in duration from Spotify's studio master
            // (typical when playing a YouTube MV). Try to shift Spotify's synced lyrics
            // onto the playing video's own timed anchor; if no reliable alignment exists,
            // abstain rather than showing lyrics tens of seconds off.
            val anchor = fetchYouTubeAnchor(videoId)
            return@withContext anchor?.let { alignLyricsToAnchor(parsed, it) }
        }
        parsed
    }

    internal suspend fun fetchYouTubeAnchor(videoId: String): List<LyricLine>? {
        if (!YOUTUBE_ID.matches(videoId)) return null
        val ytm = runCatching { YouTubeMusicLyrics.lyrics(videoId) }.getOrNull()
            ?.takeIf { lines -> lines.any { !it.isGap && it.timeMs > 0L } }
        if (ytm != null) return ytm
        return runCatching { YouTubeTranscriptLyrics.lyrics(videoId) }.getOrNull()
            ?.takeIf { lines -> lines.any { !it.isGap && it.timeMs > 0L } }
    }

    internal fun extractDirectSpotifyTrackId(videoId: String): String? {
        val raw = SourceTrackKeys.parse(videoId)?.second ?: return null
        return raw.takeIf { SPOTIFY_TRACK_ID.matches(it) }
    }

    private suspend fun findBestSpotifyTrack(
        title: String,
        artist: String,
        durationMs: Long,
        excludeId: String?,
    ): SpotifyTrack? {
        val target = TrackMatcher.Target(
            title = title,
            artist = artist,
            durationSec = (durationMs / 1000L).toInt().takeIf { it > 0 },
        )
        val queries = TrackMatcher.queries(target).ifEmpty {
            listOf(listOf(title, artist).filter { it.isNotBlank() }.joinToString(" "))
        }
        for (query in queries) {
            val hits = try {
                SpotifyLibrary.searchTracks(query, limit = 6)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return null
            }.filterNot { it.id == excludeId }
            if (hits.isEmpty()) continue

            val byId = hits.associateBy { it.id }
            val candidates = hits.map { it.toMatchSong() }
            val ranked = TrackMatcher.ranked(candidates, target)
            if (ranked.isEmpty()) continue
            val durationMatch = if (durationMs > 0L) {
                ranked.firstNotNullOfOrNull { song ->
                    byId[song.videoId]?.takeIf { hit ->
                        hit.durationMs > 0L && abs(hit.durationMs - durationMs) <= DURATION_TOLERANCE_MS
                    }
                }
            } else {
                null
            }
            return durationMatch ?: byId[ranked.first().videoId]
        }
        return null
    }

    private fun SpotifyTrack.toMatchSong(): Song {
        val sec = durationMs / 1000
        val durationText = if (sec > 0) "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}" else null
        return Song(
            videoId = id,
            title = title,
            artist = artist,
            thumbnailUrl = imageUrl,
            durationText = durationText,
            albumName = album,
        )
    }

    /**
     * Estimates a constant time offset (`anchorTimeMs - candidateTimeMs`) between a
     * studio lyric track ([candidate]) and timed lyrics/captions from the actual
     * playing video ([anchor]), shifting [candidate] when at least two matched lines
     * agree consistently within [ALIGN_CONSISTENCY_MS].
     *
     * Returns `null` if no reliable offset can be established.
     */
    internal fun alignLyricsToAnchor(
        candidate: List<LyricLine>,
        anchor: List<LyricLine>,
    ): List<LyricLine>? {
        val candSung = candidate.filter { !it.isGap && it.text.isNotBlank() }
        val anchorSung = anchor.filter { !it.isGap && it.text.isNotBlank() && it.timeMs > 0L }
        if (candSung.size < 2 || anchorSung.size < 2) return null

        val candNormalized = candSung.map { it to normalizeLyricForMatch(it.text) }
            .filter { it.second.isNotEmpty() }
        val anchorNormalized = anchorSung.map { it to normalizeLyricForMatch(it.text) }
            .filter { it.second.isNotEmpty() }
        if (candNormalized.size < 2 || anchorNormalized.size < 2) return null

        val candCounts = candNormalized.groupingBy { it.second }.eachCount()
        val anchorCounts = anchorNormalized.groupingBy { it.second }.eachCount()
        val uniqueAnchorByText = anchorNormalized
            .filter { anchorCounts[it.second] == 1 }
            .associate { it.second to it.first.timeMs }
        val anchorTokenSets = anchorNormalized.map { (line, norm) ->
            Triple(line.timeMs, norm, norm.split(' ').filter { it.isNotEmpty() }.toSet())
        }

        val deltas = mutableListOf<Long>()
        for ((line, norm) in candNormalized) {
            // Skip repeated chorus lines so duplicate occurrences don't pair across verses.
            if (candCounts[norm] != 1) continue
            val exactAnchorMs = uniqueAnchorByText[norm]
            if (exactAnchorMs != null) {
                deltas += exactAnchorMs - line.timeMs
                continue
            }
            val candTokens = norm.split(' ').filter { it.isNotEmpty() }.toSet()
            if (candTokens.size < 3) continue
            var bestScore = 0.0
            var secondScore = 0.0
            var bestAnchorMs = -1L
            for ((anchorMs, _, anchorTokens) in anchorTokenSets) {
                if (anchorTokens.size < 3) continue
                val intersection = candTokens.count { it in anchorTokens }
                if (intersection == 0) continue
                val union = candTokens.size + anchorTokens.size - intersection
                val score = intersection.toDouble() / union.toDouble()
                if (score > bestScore) {
                    secondScore = bestScore
                    bestScore = score
                    bestAnchorMs = anchorMs
                } else if (score > secondScore) {
                    secondScore = score
                }
            }
            if (bestAnchorMs >= 0L && bestScore >= 0.70 && (bestScore - secondScore) >= 0.10) {
                deltas += bestAnchorMs - line.timeMs
            }
        }

        if (deltas.size < 2) return null
        deltas.sort()
        val median = deltas[deltas.size / 2]
        if (abs(median) > MAX_ALIGN_SHIFT_MS) return null
        val consistent = deltas.count { abs(it - median) <= ALIGN_CONSISTENCY_MS }
        if (consistent < 2 || consistent * 2 < deltas.size) return null

        return candidate.shiftLyricsBy(median)
    }

    private val NON_WORD_REGEX = Regex("""[^\p{L}\p{N}\s]+""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    private fun normalizeLyricForMatch(text: String): String =
        text.lowercase(Locale.ROOT)
            .replace(NON_WORD_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
}

internal fun List<LyricLine>.shiftLyricsBy(deltaMs: Long): List<LyricLine> {
    if (deltaMs == 0L || isEmpty()) return this
    val body = dropWhile { it.isGap && it.timeMs == 0L }
    val shifted = body.map { it.shiftBy(deltaMs) }
    if (shifted.isEmpty()) return shifted
    val first = shifted.first()
    return if (!first.isGap && first.timeMs >= MIN_GAP_MS) {
        listOf(LyricLine(0L, "")) + shifted
    } else {
        shifted
    }
}

private fun LyricLine.shiftBy(deltaMs: Long): LyricLine {
    val newTimeMs = (timeMs + deltaMs).coerceAtLeast(0L)
    val newSungUntilMs = sungUntilMs?.let { (it + deltaMs).coerceAtLeast(newTimeMs) }
    val newWords = words.map { word ->
        val wStart = (word.startMs + deltaMs).coerceAtLeast(0L)
        val wEnd = (word.endMs + deltaMs).coerceAtLeast(wStart)
        val newSyllables = word.syllables.map { syl ->
            val sStart = (syl.startMs + deltaMs).coerceAtLeast(0L)
            val sEnd = (syl.endMs + deltaMs).coerceAtLeast(sStart)
            syl.copy(startMs = sStart, endMs = sEnd)
        }
        word.copy(startMs = wStart, endMs = wEnd, syllables = newSyllables)
    }
    return copy(
        timeMs = newTimeMs,
        words = newWords,
        sungUntilMs = newSungUntilMs,
        background = background?.shiftBy(deltaMs),
    )
}

/**
 * Parses a Spotify `color-lyrics/v2` JSON payload into BitChord [LyricLine] entries.
 *
 * Supports:
 * - `SYLLABLE_SYNCED`: converts Spotify `syllables` (`startTimeMs`, `numChars`) into timed [LyricWord]s
 * - `LINE_SYNCED`: preserves `startTimeMs`, optional `endTimeMs`, and `"♪"` instrumental breaks
 * - `UNSYNCED`: returns plain lines with `timeMs = 0L`
 */
internal fun parseSpotifyColorLyrics(root: JsonObject): List<LyricLine>? {
    val lyricsObj = root.obj("lyrics") ?: return null
    val syncType = lyricsObj.str("syncType").orEmpty()
    val rawLines = lyricsObj.arr("lines") ?: return null
    if (rawLines.isEmpty()) return null

    if (syncType.equals("UNSYNCED", ignoreCase = true)) {
        val plain = rawLines.mapNotNull { el ->
            val obj = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
            val text = obj.str("words")?.trim().orEmpty()
            if (text.isEmpty() || text == "♪") return@mapNotNull null
            LyricLine(timeMs = 0L, text = text)
        }
        return plain.takeIf { it.isNotEmpty() }
    }

    data class RawEntry(
        val startMs: Long,
        val endMs: Long?,
        val rawWords: String,
        val syllables: JsonArray?,
    )

    val entries = rawLines.mapNotNull { el ->
        val obj = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
        val startMs = obj.long("startTimeMs") ?: return@mapNotNull null
        val endMs = obj.long("endTimeMs")?.takeIf { it > startMs }
        val rawWords = obj.str("words").orEmpty()
        RawEntry(
            startMs = startMs.coerceAtLeast(0L),
            endMs = endMs,
            rawWords = rawWords,
            syllables = obj.arr("syllables"),
        )
    }.sortedBy { it.startMs }

    if (entries.isEmpty()) return null

    val built = ArrayList<LyricLine>(entries.size)
    entries.forEachIndexed { index, entry ->
        val trimmed = entry.rawWords.trim()
        if (trimmed.isEmpty() || trimmed == "♪") {
            // Spotify marks instrumental stretches with "♪" or an empty words field.
            if (built.lastOrNull()?.isGap != true) {
                built += LyricLine(timeMs = entry.startMs, text = "")
            }
            return@forEachIndexed
        }
        val nextStartMs = entries.getOrNull(index + 1)?.startMs
        val words = if (syncType.equals("SYLLABLE_SYNCED", ignoreCase = true) && !entry.syllables.isNullOrEmpty()) {
            parseSpotifySyllables(
                rawText = entry.rawWords,
                syllables = entry.syllables,
                lineEndMs = entry.endMs ?: nextStartMs,
            )
        } else {
            emptyList()
        }
        val effectiveEndMs = entry.endMs ?: words.lastOrNull()?.endMs
        built += LyricLine(
            timeMs = entry.startMs,
            text = trimmed,
            words = words,
            sungUntilMs = effectiveEndMs?.takeIf { it > entry.startMs },
        )
    }

    // Drop trailing gaps and require at least one real sung line.
    while (built.isNotEmpty() && built.last().isGap) {
        built.removeAt(built.lastIndex)
    }
    if (built.none { !it.isGap }) return null

    // Add intro/interlude gaps where timestamps indicate instrumental breaks.
    return built.withInstrumentalGaps()
}

private fun parseSpotifySyllables(
    rawText: String,
    syllables: JsonArray,
    lineEndMs: Long?,
): List<LyricWord> {
    data class RawSyllable(val startMs: Long, val numChars: Int)

    val parsed = syllables.mapNotNull { el ->
        val obj = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
        val start = obj.long("startTimeMs") ?: return@mapNotNull null
        val count = obj.int("numChars")?.takeIf { it > 0 } ?: return@mapNotNull null
        RawSyllable(start, count)
    }
    if (parsed.isEmpty()) return emptyList()

    val words = mutableListOf<LyricWord>()
    val currentWord = StringBuilder()
    val currentSyllables = mutableListOf<LyricSyllable>()
    var cursor = 0

    fun flushWord() {
        val text = currentWord.toString().trim()
        if (text.isNotEmpty() && currentSyllables.isNotEmpty()) {
            val start = currentSyllables.first().startMs
            val end = currentSyllables.last().endMs.coerceAtLeast(start + 1L)
            words += LyricWord(
                startMs = start,
                endMs = end,
                text = text,
                syllables = LyricSyllable.normalized(currentSyllables, text.length),
            )
        }
        currentWord.clear()
        currentSyllables.clear()
    }

    parsed.forEachIndexed { idx, syl ->
        if (cursor >= rawText.length) return@forEachIndexed
        val endIdx = (cursor + syl.numChars).coerceAtMost(rawText.length)
        val piece = rawText.substring(cursor, endIdx)
        cursor = endIdx
        val endMs = parsed.getOrNull(idx + 1)?.startMs
            ?.takeIf { it > syl.startMs }
            ?: lineEndMs?.takeIf { it > syl.startMs }
            ?: (syl.startMs + 300L)

        // Split pieces that cross whitespace into separate words.
        var localPos = 0
        while (localPos < piece.length) {
            if (piece[localPos].isWhitespace()) {
                flushWord()
                while (localPos < piece.length && piece[localPos].isWhitespace()) localPos++
            } else {
                val wordStart = localPos
                while (localPos < piece.length && !piece[localPos].isWhitespace()) localPos++
                val token = piece.substring(wordStart, localPos)
                val startChar = currentWord.length
                currentWord.append(token)
                currentSyllables += LyricSyllable(
                    startMs = syl.startMs,
                    endMs = endMs,
                    startChar = startChar,
                    endChar = currentWord.length,
                )
            }
        }
        if (piece.endsWith(" ")) flushWord()
    }
    flushWord()
    return words
}

private fun JsonObject.obj(key: String): JsonObject? =
    this[key]?.takeIf { it !is JsonNull }?.let { runCatching { it.jsonObject }.getOrNull() }

private fun JsonObject.arr(key: String): JsonArray? =
    this[key]?.takeIf { it !is JsonNull }?.let { runCatching { it.jsonArray }.getOrNull() }

private fun JsonObject.str(key: String): String? =
    this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull

private fun JsonObject.long(key: String): Long? =
    this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }

private fun JsonObject.int(key: String): Int? =
    this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
