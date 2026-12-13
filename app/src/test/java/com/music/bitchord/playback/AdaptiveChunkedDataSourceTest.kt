package com.music.bitchord.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import org.junit.Assert.assertEquals
import org.junit.Test

class AdaptiveChunkedDataSourceTest {

    private class RecordingBackend(
        private val totalBytes: Long,
        private val passthroughBytes: Long = 65_536L,
    ) : ChunkedDataSource.ChunkBackend {
        data class OpenCall(val uri: String?, val position: Long, val length: Long)

        val opens = mutableListOf<OpenCall>()
        private var currentRemaining = 0L

        override fun open(uriString: String?, dataSpec: DataSpec?, position: Long, length: Long): Long {
            opens += OpenCall(uriString, position, length)
            currentRemaining = if (length == C.LENGTH_UNSET.toLong()) {
                (passthroughBytes - position).coerceAtLeast(0L)
            } else {
                minOf(length, (totalBytes - position).coerceAtLeast(0L))
            }
            return currentRemaining
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (currentRemaining <= 0L) return C.RESULT_END_OF_INPUT
            val toRead = minOf(length.toLong(), currentRemaining).toInt()
            for (i in 0 until toRead) {
                buffer[offset + i] = 0x5A.toByte()
            }
            currentRemaining -= toRead
            return toRead
        }

        override fun close() {
            currentRemaining = 0L
        }

        override val uri: Uri? = null
        override val responseHeaders: Map<String, List<String>> = emptyMap()
    }

    @Test
    fun adaptiveChunkSizes_startAt1MbAndEscalateTo2Mb() {
        val total = 4L * 1024 * 1024 // 4 MB
        val backend = RecordingBackend(totalBytes = total)
        val ds = ChunkedDataSource(
            backend = backend,
            initialChunkBytes = ChunkedDataSource.DEFAULT_INITIAL_CHUNK_BYTES,
            steadyChunkBytes = ChunkedDataSource.DEFAULT_STEADY_CHUNK_BYTES,
        )

        val uri = "https://cdn.example.com/stream.flac?clen=$total"
        val declared = ds.openUri(uri)
        assertEquals(total, declared)

        val buf = ByteArray(256 * 1024)
        var totalRead = 0L
        while (true) {
            val n = ds.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            totalRead += n
        }
        ds.close()

        assertEquals(total, totalRead)
        assertEquals(3, backend.opens.size)
        // First chunk: 1 MB
        assertEquals(0L, backend.opens[0].position)
        assertEquals(1L * 1024 * 1024, backend.opens[0].length)
        // Second chunk: escalates to 2 MB
        assertEquals(1L * 1024 * 1024, backend.opens[1].position)
        assertEquals(2L * 1024 * 1024, backend.opens[1].length)
        // Final remainder: 1 MB
        assertEquals(3L * 1024 * 1024, backend.opens[2].position)
        assertEquals(1L * 1024 * 1024, backend.opens[2].length)
    }

    @Test
    fun adaptiveChunkSizes_respectsPlayerClientCapWhenSmaller() {
        val total = 1_500_000L
        val backend = RecordingBackend(totalBytes = total)
        val ds = ChunkedDataSource(
            backend = backend,
            initialChunkBytes = ChunkedDataSource.DEFAULT_INITIAL_CHUNK_BYTES,
            steadyChunkBytes = ChunkedDataSource.DEFAULT_STEADY_CHUNK_BYTES,
        )

        // ANDROID_VR is capped at 512 KB in PlayerClient.rangeBytesFor
        val uri = "https://rr1.googlevideo.com/videoplayback?c=ANDROID_VR&cver=1.65.10&clen=$total"
        ds.openUri(uri)
        val buf = ByteArray(256 * 1024)
        var totalRead = 0L
        while (true) {
            val n = ds.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            totalRead += n
        }
        ds.close()

        assertEquals(total, totalRead)
        assertEquals(3, backend.opens.size)
        assertEquals(512L * 1024, backend.opens[0].length)
        assertEquals(512L * 1024, backend.opens[1].length)
        assertEquals(total - 1024L * 1024, backend.opens[2].length)
    }

    @Test
    fun hlsOrNonClenStreams_passThroughUntouched() {
        val backend = RecordingBackend(totalBytes = 0L, passthroughBytes = 10_000L)
        val ds = ChunkedDataSource(backend = backend)

        val uri = "https://cf-hls-media.sndcdn.com/playlist/track.m3u8"
        val opened = ds.openUri(uri)
        assertEquals(10_000L, opened)
        assertEquals(1, backend.opens.size)
        assertEquals(C.LENGTH_UNSET.toLong(), backend.opens[0].length)
        ds.close()
    }
}
