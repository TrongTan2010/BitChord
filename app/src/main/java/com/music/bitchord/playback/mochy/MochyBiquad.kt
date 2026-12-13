package com.music.bitchord.playback.mochy

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * RBJ cookbook biquad filter coefficients, frequency-response curve evaluator,
 * Auto-Preamp headroom calculator, and EqualizerAPO ParametricEQ parser
 * ported from Mochy Music (TrongTan2010/Mochy-Music-1 / realidkroo/Mochy-Music).
 */
object MochyBiquad {
    const val STRIDE = 5
    const val MAX_GAIN_DB = 12.0

    fun coefficients(band: MochyEqBand, sampleRate: Int, out: DoubleArray, offset: Int = 0) =
        coefficients(band.filterType, band.frequency, band.gain, band.q, sampleRate, out, offset)

    fun coefficients(
        type: MochyFilterType,
        frequency: Double,
        gainDb: Double,
        quality: Double,
        sampleRate: Int,
        out: DoubleArray,
        offset: Int = 0,
    ) {
        val nyquistSafe = frequency.coerceIn(10.0, sampleRate * 0.49)
        val omega = 2.0 * PI * nyquistSafe / sampleRate
        val sinW = sin(omega)
        val cosW = cos(omega)
        val q = quality.coerceIn(0.05, 30.0)
        val alpha = sinW / (2.0 * q)
        val a = 10.0.pow(gainDb / 40.0)

        val b0: Double
        val b1: Double
        val b2: Double
        val a0: Double
        val a1: Double
        val a2: Double
        when (type) {
            MochyFilterType.PK -> {
                b0 = 1.0 + alpha * a
                b1 = -2.0 * cosW
                b2 = 1.0 - alpha * a
                a0 = 1.0 + alpha / a
                a1 = -2.0 * cosW
                a2 = 1.0 - alpha / a
            }
            MochyFilterType.LSC -> {
                val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                b0 = a * ((a + 1) - (a - 1) * cosW + twoSqrtAAlpha)
                b1 = 2.0 * a * ((a - 1) - (a + 1) * cosW)
                b2 = a * ((a + 1) - (a - 1) * cosW - twoSqrtAAlpha)
                a0 = (a + 1) + (a - 1) * cosW + twoSqrtAAlpha
                a1 = -2.0 * ((a - 1) + (a + 1) * cosW)
                a2 = (a + 1) + (a - 1) * cosW - twoSqrtAAlpha
            }
            MochyFilterType.HSC -> {
                val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                b0 = a * ((a + 1) + (a - 1) * cosW + twoSqrtAAlpha)
                b1 = -2.0 * a * ((a - 1) + (a + 1) * cosW)
                b2 = a * ((a + 1) + (a - 1) * cosW - twoSqrtAAlpha)
                a0 = (a + 1) - (a - 1) * cosW + twoSqrtAAlpha
                a1 = 2.0 * ((a - 1) - (a + 1) * cosW)
                a2 = (a + 1) - (a - 1) * cosW - twoSqrtAAlpha
            }
            MochyFilterType.LPQ -> {
                b0 = (1.0 - cosW) / 2.0
                b1 = 1.0 - cosW
                b2 = (1.0 - cosW) / 2.0
                a0 = 1.0 + alpha
                a1 = -2.0 * cosW
                a2 = 1.0 - alpha
            }
            MochyFilterType.HPQ -> {
                b0 = (1.0 + cosW) / 2.0
                b1 = -(1.0 + cosW)
                b2 = (1.0 + cosW) / 2.0
                a0 = 1.0 + alpha
                a1 = -2.0 * cosW
                a2 = 1.0 - alpha
            }
        }
        out[offset] = b0 / a0
        out[offset + 1] = b1 / a0
        out[offset + 2] = b2 / a0
        out[offset + 3] = a1 / a0
        out[offset + 4] = a2 / a0
    }

    fun magnitudeDb(c: DoubleArray, offset: Int, frequency: Double, sampleRate: Int): Double {
        val w = 2.0 * PI * frequency / sampleRate
        return magnitudeDb(c, offset, cos(w), cos(2.0 * w))
    }

    fun magnitudeDb(c: DoubleArray, offset: Int, cos1: Double, cos2: Double): Double {
        val b0 = c[offset]
        val b1 = c[offset + 1]
        val b2 = c[offset + 2]
        val a1 = c[offset + 3]
        val a2 = c[offset + 4]
        val num = b0 * b0 + b1 * b1 + b2 * b2 + 2.0 * (b0 * b1 + b1 * b2) * cos1 + 2.0 * b0 * b2 * cos2
        val den = 1.0 + a1 * a1 + a2 * a2 + 2.0 * (a1 + a1 * a2) * cos1 + 2.0 * a2 * cos2
        return 10.0 * log10(max(num, 1e-20) / max(den, 1e-20))
    }

    fun isAudible(band: MochyEqBand): Boolean = band.enabled && when (band.filterType) {
        MochyFilterType.LPQ, MochyFilterType.HPQ -> true
        else -> abs(band.gain) >= 0.05
    }

    /**
     * How much boost at [frequency] BitChord's end-of-chain peak limiter absorbs cleanly
     * without squashing the mix (4 dB baseline + 3 dB/octave above 1 kHz).
     */
    fun boostRoomDb(frequency: Double): Double =
        4.0 + 3.0 * max(0.0, log2(frequency / 1000.0))
}

class MochyResponseCurve(val frequencies: DoubleArray, private val sampleRate: Int = 48_000) {
    private val cos1 = DoubleArray(frequencies.size) { cos(2.0 * PI * frequencies[it] / sampleRate) }
    private val cos2 = DoubleArray(frequencies.size) { cos(4.0 * PI * frequencies[it] / sampleRate) }
    private val scratch = DoubleArray(MochyBiquad.STRIDE)

    fun accumulate(band: MochyEqBand, into: DoubleArray) {
        if (!MochyBiquad.isAudible(band)) return
        MochyBiquad.coefficients(band, sampleRate, scratch)
        for (i in frequencies.indices) into[i] += MochyBiquad.magnitudeDb(scratch, 0, cos1[i], cos2[i])
    }

    fun response(bands: List<MochyEqBand>, into: DoubleArray = DoubleArray(frequencies.size)): DoubleArray {
        into.fill(0.0)
        bands.forEach { accumulate(it, into) }
        return into
    }

    companion object {
        fun logSpaced(count: Int, from: Double = 20.0, to: Double = 20_000.0): DoubleArray {
            val lo = log10(from)
            val hi = log10(to)
            return DoubleArray(count) { 10.0.pow(lo + (hi - lo) * it / (count - 1)) }
        }
    }
}

object MochyParametricEqParser {
    private val preampRegex = Regex("""Preamp:\s*([-+]?\d+\.?\d*)\s*dB""", RegexOption.IGNORE_CASE)

    fun parseText(content: String): MochyParametricEq {
        var preamp = 0.0
        val bands = mutableListOf<MochyEqBand>()
        val metadata = mutableMapOf<String, String>()

        for (line in content.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            when {
                trimmed.startsWith("Preamp:", ignoreCase = true) -> {
                    preamp = preampRegex.find(trimmed)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
                }
                trimmed.startsWith("Filter", ignoreCase = true) -> {
                    parseFilterLine(trimmed)?.let { bands.add(it) }
                }
                else -> {
                    val parts = trimmed.split(":", limit = 2)
                    if (parts.size == 2) {
                        metadata[parts[0].trim()] = parts[1].trim()
                    }
                }
            }
        }
        return MochyParametricEq(preamp = preamp, bands = bands, metadata = metadata)
    }

    private fun parseFilterLine(line: String): MochyEqBand? {
        if (!line.contains("ON", ignoreCase = true)) return null
        val filterType = when {
            line.contains("LSC", ignoreCase = true) -> MochyFilterType.LSC
            line.contains("HSC", ignoreCase = true) -> MochyFilterType.HSC
            line.contains("PK", ignoreCase = true) -> MochyFilterType.PK
            line.contains("LPQ", ignoreCase = true) -> MochyFilterType.LPQ
            line.contains("HPQ", ignoreCase = true) -> MochyFilterType.HPQ
            else -> return null
        }
        val frequency = parseValue(line, "Fc", "Hz") ?: return null
        val gain = parseValue(line, "Gain", "dB") ?: 0.0
        val q = parseValue(line, "Q", null) ?: 0.707
        return MochyEqBand(
            filterType = filterType,
            frequency = frequency,
            gain = gain,
            q = q,
        )
    }

    private fun parseValue(line: String, keyword: String, unit: String?): Double? {
        val unitPattern = if (unit != null) "\\s*$unit" else ""
        val regex = Regex("""$keyword\s+([-+]?\d+\.?\d*)$unitPattern""", RegexOption.IGNORE_CASE)
        return regex.find(line)?.groupValues?.get(1)?.toDoubleOrNull()
    }
}
