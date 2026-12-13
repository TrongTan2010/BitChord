package com.music.bitchord.playback.mochy

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Passive mono audio tap and 2048-point FFT spectrum analyzer for the live
 * Equalizer frequency-response graph (ported from Mochy Music).
 *
 * Only copies samples while a UI listener is attached ([wanted] == true), and
 * never mutates the audio block passing through [com.music.bitchord.playback.audio.DspChain].
 */
object MochyAudioTap {
    private const val RING_SIZE = 1 shl 15
    private const val MASK = RING_SIZE - 1
    private const val PLAYBACK_LAG_SECONDS = 0.2

    private val ring = FloatArray(RING_SIZE)

    @Volatile private var writeIndex = 0L
    @Volatile var sampleRate = 48_000
        private set
    @Volatile private var owner = 0
    @Volatile private var lastWriteNanos = 0L

    @Volatile var listeners = 0
        private set

    fun listen() {
        synchronized(this) { listeners++ }
    }

    fun stopListening() {
        synchronized(this) { listeners = max(0, listeners - 1) }
    }

    val wanted: Boolean get() = listeners > 0

    val isLive: Boolean get() = System.nanoTime() - lastWriteNanos < 400_000_000L

    fun writeFloat(writer: Int, samples: FloatArray, frames: Int, channels: Int, rate: Int) {
        if (frames <= 0 || channels <= 0 || rate <= 0) return
        val now = System.nanoTime()
        if (owner != writer) {
            if (now - lastWriteNanos < 300_000_000L) return
            owner = writer
        }
        lastWriteNanos = now
        sampleRate = rate
        var w = writeIndex
        var i = 0
        val inv = 1f / channels
        repeat(frames) {
            var sum = 0f
            for (c in 0 until channels) sum += samples[i + c]
            ring[(w and MASK.toLong()).toInt()] = sum * inv
            w++
            i += channels
        }
        writeIndex = w
    }

    fun read(into: FloatArray, count: Int = into.size): Boolean {
        if (!isLive) return false
        val lag = (sampleRate * PLAYBACK_LAG_SECONDS).toLong()
        val end = writeIndex - lag
        if (end < count) return false
        var r = end - count
        for (i in 0 until count) {
            into[i] = ring[(r and MASK.toLong()).toInt()]
            r++
        }
        return true
    }
}

class MochySpectrumAnalyzer(private val bands: DoubleArray) {
    private val size = 2048
    private val samples = FloatArray(size)
    private val re = DoubleArray(size)
    private val im = DoubleArray(size)
    private val window = DoubleArray(size) { 0.5 - 0.5 * cos(2.0 * PI * it / (size - 1)) }
    val levels = FloatArray(bands.size) { -90f }

    fun update(): Boolean {
        val live = MochyAudioTap.read(samples)
        if (!live) {
            for (i in levels.indices) levels[i] = max(-90f, levels[i] - 2.5f)
            return false
        }
        for (i in 0 until size) {
            re[i] = samples[i] * window[i]
            im[i] = 0.0
        }
        fft(re, im)
        val rate = MochyAudioTap.sampleRate.toDouble()
        val binHz = rate / size
        val norm = 2.0 / (size * 0.5)
        for (b in bands.indices) {
            val lo = if (b == 0) bands[0] / 1.12 else sqrt(bands[b - 1] * bands[b])
            val hi = if (b == bands.lastIndex) bands[b] * 1.12 else sqrt(bands[b] * bands[b + 1])
            var from = (lo / binHz).toInt().coerceIn(1, size / 2 - 1)
            val to = (hi / binHz).toInt().coerceIn(from, size / 2 - 1)
            var peak = 0.0
            while (from <= to) {
                val m = sqrt(re[from] * re[from] + im[from] * im[from]) * norm
                if (m > peak) peak = m
                from++
            }
            val db = (20.0 * log10(max(peak, 1e-6))).toFloat()
            levels[b] = if (db > levels[b]) levels[b] + (db - levels[b]) * 0.6f else max(db, levels[b] - 1.6f)
        }
        return true
    }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wr = cos(ang)
            val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0
                var ci = 0.0
                val half = len / 2
                for (k in 0 until half) {
                    val ur = re[i + k]
                    val ui = im[i + k]
                    val vr = re[i + k + half] * cr - im[i + k + half] * ci
                    val vi = re[i + k + half] * ci + im[i + k + half] * cr
                    re[i + k] = ur + vr
                    im[i + k] = ui + vi
                    re[i + k + half] = ur - vr
                    im[i + k + half] = ui - vi
                    val nr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
