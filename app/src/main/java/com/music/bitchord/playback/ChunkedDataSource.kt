package com.music.bitchord.playback

import android.net.Uri
import android.util.Log
import com.music.bitchord.data.TrackLog
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.music.bitchord.data.innertube.PlayerClient
import com.music.bitchord.data.innertube.StreamResolver
import java.io.InterruptedIOException

/**
 * Fetches a stream as a run of bounded ranges instead of one open-ended read.
 *
 * googlevideo paces a continuous response down to roughly playback speed:
 * ask for a whole track in one request and it arrives at about 15kB/s, barely
 * ahead of the rate it is being consumed at. Ask for the same bytes as bounded
 * ranges and each one is served at line rate — measured on the same track,
 * over the same connection, seconds apart:
 *
 * ```
 *   GET (unbounded)               15.5 kB/s
 *   Range: bytes=0-2097151         5.7 MB/s
 * ```
 *
 * That is the difference between a player that can build a buffer and one that
 * can only just keep up, and it is why a stall never recovers into a cushion:
 * there is no spare bandwidth to catch up with.
 *
 * [AudioCache] already fetches this way — it is why read-ahead can put a whole
 * track on disk in the time between songs. This puts the player's own reads on
 * the same footing, which matters for the track being listened to right now:
 * read-ahead deliberately never touches it (Media3 locks a cache entry to one
 * writer), so without this it is the one track that always streams throttled.
 *
 * Transparent to everything above it. [CacheDataSource][androidx.media3.datasource.cache.CacheDataSource]
 * sees one continuous stream of the length it asked for. Bounded requests are
 * split too, so no caller can exceed [PlayerClient.rangeBytesFor].
 */
@UnstableApi
class ChunkedDataSource(
    private val upstream: DataSource,
    private val initialChunkBytes: Long = DEFAULT_INITIAL_CHUNK_BYTES,
    private val steadyChunkBytes: Long = DEFAULT_STEADY_CHUNK_BYTES,
) : DataSource {

    constructor(upstream: DataSource, chunkBytes: Long) : this(
        upstream = upstream,
        initialChunkBytes = chunkBytes,
        steadyChunkBytes = chunkBytes,
    )

    internal interface ChunkBackend {
        fun open(uriString: String?, dataSpec: DataSpec?, position: Long, length: Long): Long
        fun read(buffer: ByteArray, offset: Int, length: Int): Int
        fun close()
        val uri: Uri?
        val responseHeaders: Map<String, List<String>>
    }

    private class DataSourceChunkBackend(
        private val upstream: DataSource,
    ) : ChunkBackend {
        override fun open(uriString: String?, dataSpec: DataSpec?, position: Long, length: Long): Long {
            val base = requireNotNull(dataSpec)
            val targetSpec = if (position == base.position && length == base.length) {
                base
            } else {
                base.buildUpon().setPosition(position).setLength(length).build()
            }
            return upstream.open(targetSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            upstream.read(buffer, offset, length)

        override fun close() = upstream.close()

        override val uri: Uri? get() = upstream.uri

        override val responseHeaders: Map<String, List<String>> get() = upstream.responseHeaders
    }

    internal constructor(
        backend: ChunkBackend,
        initialChunkBytes: Long = DEFAULT_INITIAL_CHUNK_BYTES,
        steadyChunkBytes: Long = DEFAULT_STEADY_CHUNK_BYTES,
    ) : this(
        upstream = NoopDataSource,
        initialChunkBytes = initialChunkBytes,
        steadyChunkBytes = steadyChunkBytes,
    ) {
        this.backend = backend
    }

    private var backend: ChunkBackend = DataSourceChunkBackend(upstream)
    private var baseSpec: DataSpec? = null
    private var baseUriString: String? = null
    private var position = 0L
    private var bytesRemaining = 0L
    private var chunkRemaining = 0L
    private var chunkOpen = false
    private var clientMaxRangeBytes = initialChunkBytes
    private var chunksOpenedInSession = 0

    /** Set when the request can't be improved on, and is simply forwarded. */
    private var passthrough = false

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    /**
     * The total size has to be known up front, or there is no way to say where
     * the last range ends. Every progressive googlevideo URL carries it as
     * `clen`, which costs nothing to read; anything else (HLS manifests, SMB,
     * SoundCloud progressive/HLS without `clen`, local files) passes through untouched.
     */
    override fun open(dataSpec: DataSpec): Long {
        baseSpec = dataSpec
        val uriString = dataSpec.uri.toString()
        val total = dataSpec.uri.getQueryParameter("clen")?.toLongOrNull()
        return openSession(
            uriString = uriString,
            total = total,
            requestPosition = dataSpec.position,
            requestLength = dataSpec.length,
            dataSpec = dataSpec,
        )
    }

    internal fun openUri(
        uriString: String,
        requestPosition: Long = 0L,
        requestLength: Long = C.LENGTH_UNSET.toLong(),
    ): Long {
        baseSpec = null
        val total = CLEN_PARAM_REGEX.find(uriString)?.groupValues?.getOrNull(1)?.toLongOrNull()
        return openSession(
            uriString = uriString,
            total = total,
            requestPosition = requestPosition,
            requestLength = requestLength,
            dataSpec = null,
        )
    }

    private fun openSession(
        uriString: String,
        total: Long?,
        requestPosition: Long,
        requestLength: Long,
        dataSpec: DataSpec?,
    ): Long {
        baseUriString = uriString
        position = requestPosition
        chunksOpenedInSession = 0

        if (total == null) {
            passthrough = true
            chunkOpen = true
            try {
                return backend.open(uriString, dataSpec, requestPosition, requestLength)
            } catch (e: Exception) {
                if (e !is InterruptedIOException) {
                    val host = runCatching { java.net.URI(uriString).host }.getOrNull()
                        ?: uriString.take(120)
                    TrackLog.w(TAG, "$host refused the stream: ${e.message}")
                    report(uriString, e)
                }
                throw e
            }
        }

        passthrough = false
        val end = if (requestLength == C.LENGTH_UNSET.toLong()) {
            total
        } else {
            minOf(total, position + requestLength)
        }
        bytesRemaining = (end - position).coerceAtLeast(0L)
        clientMaxRangeBytes = PlayerClient.rangeBytesFor(uriString)
        if (bytesRemaining > 0) openChunk()
        return bytesRemaining
    }

    internal fun nextChunkLength(): Long {
        val target = if (chunksOpenedInSession == 0) initialChunkBytes else steadyChunkBytes
        val capped = minOf(target.coerceAtLeast(1L), clientMaxRangeBytes.coerceAtLeast(1L))
        return minOf(capped, bytesRemaining)
    }

    private fun openChunk() {
        val length = nextChunkLength()
        val uriString = baseUriString
        try {
            backend.open(uriString, baseSpec, position, length)
        } catch (e: Exception) {
            if (e !is InterruptedIOException) {
                val clientParam = uriString?.let {
                    CLIENT_PARAM_REGEX.find(it)?.groupValues?.getOrNull(1)
                }
                TrackLog.w(
                    TAG,
                    "range $position-${position + length - 1} refused for $clientParam: ${e.message}",
                )
                if (uriString != null) report(uriString, e)
            }
            throw e
        }
        chunksOpenedInSession++
        chunkRemaining = length
        chunkOpen = true
    }

    private fun report(uriString: String, e: Exception) {
        if (e is HttpDataSource.InvalidResponseCodeException) {
            StreamResolver.onPlaybackRefused(uriString, e.responseCode)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (passthrough) return backend.read(buffer, offset, length)
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        repeat(MAX_EMPTY_RANGES) {
            if (chunkRemaining == 0L) {
                closeChunk()
                openChunk()
            }
            val read = backend.read(buffer, offset, minOf(length.toLong(), chunkRemaining).toInt())
            if (read != C.RESULT_END_OF_INPUT) {
                position += read
                chunkRemaining -= read
                bytesRemaining -= read
                return read
            }
            chunkRemaining = 0L
        }
        return C.RESULT_END_OF_INPUT
    }

    private fun closeChunk() {
        if (chunkOpen) {
            backend.close()
            chunkOpen = false
        }
    }

    override fun getUri(): Uri? = backend.uri ?: baseSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = backend.responseHeaders

    override fun close() {
        closeChunk()
        baseSpec = null
        baseUriString = null
        bytesRemaining = 0L
        chunkRemaining = 0L
        chunksOpenedInSession = 0
    }

    companion object {
        private const val TAG = "BitChord"
        const val DEFAULT_INITIAL_CHUNK_BYTES = 1L * 1024 * 1024
        const val DEFAULT_STEADY_CHUNK_BYTES = 2L * 1024 * 1024

        /** Enough to ride out a truncated range, not enough to hang on a dead one. */
        private const val MAX_EMPTY_RANGES = 3

        private val CLEN_PARAM_REGEX = Regex("""[?&]clen=(\d+)""")
        private val CLIENT_PARAM_REGEX = Regex("""[?&]c=([^&]+)""")

        private object NoopDataSource : DataSource {
            override fun addTransferListener(transferListener: TransferListener) = Unit
            override fun open(dataSpec: DataSpec): Long = C.LENGTH_UNSET.toLong()
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
            override fun getUri(): Uri? = null
            override fun close() = Unit
        }
    }

    /** Wraps [upstream]'s sources so everything opened through it uses adaptive chunk sizes. */
    class Factory(
        private val upstream: DataSource.Factory,
        private val initialChunkBytes: Long = DEFAULT_INITIAL_CHUNK_BYTES,
        private val steadyChunkBytes: Long = DEFAULT_STEADY_CHUNK_BYTES,
    ) : DataSource.Factory {
        constructor(upstream: DataSource.Factory, chunkBytes: Long) : this(
            upstream = upstream,
            initialChunkBytes = chunkBytes,
            steadyChunkBytes = chunkBytes,
        )

        override fun createDataSource(): DataSource =
            ChunkedDataSource(upstream.createDataSource(), initialChunkBytes, steadyChunkBytes)
    }
}
