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
        parseSpotifyColorLyrics(payload)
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
            val exact = TrackMatcher.best(candidates, target)
            if (exact != null) return byId[exact.videoId]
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
