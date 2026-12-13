package com.music.bitchord.ui.replay.year

import com.music.bitchord.data.lyrics.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BestPartDetectorTest {

    @Test
    fun peakWindow_findsHeatmapPeakSpan() {
        val intensity = FloatArray(180) { idx ->
            when {
                idx in 62..76 -> 0.96f
                idx in 58..61 || idx in 77..80 -> 0.55f
                else -> 0.12f
            }
        }.toList()
        val heat = Heatmap(segmentMs = 1000L, intensity = intensity)

        val window = BestPart.peakWindow(heat, durationMs = 180_000L)
        assertNotNull(window)
        val (startMs, endMs) = window!!
        assertTrue("Expected start near peak (~55s-75s), was $startMs", startMs in 50_000L..76_000L)
        assertTrue("Expected non-trivial window length, got $startMs..$endMs", endMs > startMs)
    }

    @Test
    fun chorusWindow_detectsRepeatedChorusLines() {
        val lines = listOf(
            LyricLine(timeMs = 12_000L, text = "Quiet verse opening line"),
            LyricLine(timeMs = 16_000L, text = "Walking down the empty street"),
            LyricLine(timeMs = 45_000L, text = "Shine bright into the midnight sky"),
            LyricLine(timeMs = 49_000L, text = "We never let the rhythm fade"),
            LyricLine(timeMs = 53_000L, text = "Dancing till the morning light"),
            LyricLine(timeMs = 75_000L, text = "Second verse different words here"),
            LyricLine(timeMs = 105_000L, text = "Shine bright into the midnight sky"),
            LyricLine(timeMs = 109_000L, text = "We never let the rhythm fade"),
            LyricLine(timeMs = 113_000L, text = "Dancing till the morning light"),
        )

        val window = BestPart.chorusWindow(lines, durationMs = 180_000L)
        assertNotNull(window)
        val (startMs, endMs) = window!!
        assertEquals(45_000L, startMs)
        assertTrue("Expected chorus window >= 49s, got $endMs", endMs >= 49_000L)
    }

    @Test
    fun pickWindow_prefersHeatmapAndFallsBackToLyrics() {
        val intensity = FloatArray(180) { idx -> if (idx in 90..104) 0.92f else 0.10f }.toList()
        val heat = Heatmap(segmentMs = 1000L, intensity = intensity)
        val lines = listOf(
            LyricLine(timeMs = 10_000L, text = "Intro line"),
            LyricLine(timeMs = 42_000L, text = "Chorus repeated hook line one"),
            LyricLine(timeMs = 46_000L, text = "Chorus repeated hook line two"),
            LyricLine(timeMs = 92_000L, text = "Instrumental drop here"),
            LyricLine(timeMs = 120_000L, text = "Chorus repeated hook line one"),
            LyricLine(timeMs = 124_000L, text = "Chorus repeated hook line two"),
        )

        val fromHeat = BestPart.pickWindow(heat, lines, durationMs = 180_000L)
        assertNotNull(fromHeat)
        assertTrue("Heatmap peak around 90s should win over 42s chorus, got ${fromHeat!!.first}", fromHeat.first >= 75_000L)

        val fromLyrics = BestPart.pickWindow(null, lines, durationMs = 180_000L)
        assertNotNull(fromLyrics)
        assertEquals(41_750L, fromLyrics!!.first)
    }

    @Test
    fun pickWindow_returnsNullWhenTrackTooShortOrNoChorus() {
        val shortLines = listOf(
            LyricLine(timeMs = 2_000L, text = "One unique line"),
            LyricLine(timeMs = 6_000L, text = "Two unique line"),
        )
        assertNull(BestPart.pickWindow(null, shortLines, durationMs = 30_000L))
    }

    @Test
    fun pickWindowWithFallback_returnsStructuralWindowForFullTrackWithoutHeatmapOrLyrics() {
        val result = BestPart.pickWindowWithFallback(heat = null, lines = emptyList(), durationMs = 210_000L)
        assertNotNull(result)
        val (window, source) = result!!
        assertEquals(BestPartStart.Source.FALLBACK, source)
        assertTrue("Fallback start should be >= 20s, was ${window.first}", window.first >= 20_000L)
        assertTrue("Fallback end should exceed start by >= 10s", window.second - window.first >= 10_000L)
        assertNull(BestPart.pickWindowWithFallback(heat = null, lines = emptyList(), durationMs = 45_000L))
    }

    @Test
    fun chorusWindow_detectsExplicitChorusSectionMarkerAndIgnoresAdlibs() {
        val lines = listOf(
            LyricLine(timeMs = 10_000L, text = "Intro line one"),
            LyricLine(timeMs = 15_000L, text = "Verse line two"),
            LyricLine(timeMs = 48_000L, text = "[Điệp khúc]"),
            LyricLine(timeMs = 50_000L, text = "Bay lên giữa bầu trời đêm (oh)"),
            LyricLine(timeMs = 56_000L, text = "Ánh sáng theo nhịp tim vang lên"),
        )
        val window = BestPart.chorusWindow(lines, durationMs = 200_000L)
        assertNotNull(window)
        assertEquals(50_000L, window!!.first)
    }
}
