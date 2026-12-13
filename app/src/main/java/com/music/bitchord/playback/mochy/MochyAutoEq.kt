package com.music.bitchord.playback.mochy

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sqrt

/**
 * AutoEQ headphone database repository & Adam parametric filter fitter,
 * ported from Mochy Music (TrongTan2010/Mochy-Music-1 / realidkroo/Mochy-Music).
 */
data class MochyAutoEqEntry(
    val name: String,
    val source: String,
    val rig: String?,
    val path: String,
    val form: MochyHeadphoneForm,
) {
    val sourceLabel: String get() = if (rig != null) "$source · $rig" else source
}

data class MochyAutoEqModel(
    val name: String,
    val entries: List<MochyAutoEqEntry>,
) {
    internal val searchKey: String = normalizeAutoEqQuery(name)
    internal val compactKey: String = searchKey.replace(" ", "")
    val form: MochyHeadphoneForm get() = entries.first().form
}

class MochyAutoEqMeasurement(
    val entry: MochyAutoEqEntry,
    val frequencies: DoubleArray,
    val raw: DoubleArray,
    val target: DoubleArray,
    val preset: MochyParametricEq,
)

class MochyAutoEqRepository(private val cacheDirProvider: () -> File) {
    constructor(context: Context) : this({ File(context.filesDir, "autoeq").apply { mkdirs() } })

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private val indexMutex = Mutex()

    @Volatile private var cachedModels: List<MochyAutoEqModel>? = null

    suspend fun models(refresh: Boolean = false): List<MochyAutoEqModel> = indexMutex.withLock {
        if (!refresh) cachedModels?.let { return it }
        withContext(Dispatchers.IO) {
            val dir = cacheDirProvider().apply { mkdirs() }
            val file = File(dir, "INDEX.md")
            val stale = !file.exists() || System.currentTimeMillis() - file.lastModified() > INDEX_MAX_AGE_MS
            val text = if (refresh || stale) {
                runCatching { download("$RESULTS_BASE/INDEX.md") }
                    .onSuccess { file.writeText(it) }
                    .onFailure { Log.w(TAG, "AutoEq index fetch failed", it) }
                    .getOrNull() ?: file.takeIf { it.exists() }?.readText()
                    ?: throw IOException("Couldn't reach the AutoEq database")
            } else {
                file.readText()
            }
            parseIndex(text).also { cachedModels = it }
        }
    }

    suspend fun measurement(entry: MochyAutoEqEntry): MochyAutoEqMeasurement = withContext(Dispatchers.IO) {
        val dir = cacheDirProvider().apply { mkdirs() }
        val folder = entry.path.substringAfterLast('/')
        val base = "$RESULTS_BASE/" + entry.path.split('/').joinToString("/") { Uri.encode(it) }
        val cacheKey = entry.path.hashCode().toUInt().toString(16)
        val csv = cached(dir, "$cacheKey.csv") { download("$base/${Uri.encode("$folder.csv")}") }
        val txt = cached(dir, "$cacheKey.txt") { download("$base/${Uri.encode("$folder ParametricEQ.txt")}") }
        parseMeasurement(entry, csv, txt)
    }

    private inline fun cached(dir: File, name: String, fetch: () -> String): String {
        val file = File(dir, name)
        if (file.exists() && file.length() > 0) return file.readText()
        return fetch().also { file.writeText(it) }
    }

    private fun download(url: String): String {
        val request = Request.Builder().url(url).header("User-Agent", "BitChord-MochyEQ").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("AutoEq HTTP ${response.code} for $url")
            return response.body?.string() ?: throw IOException("Empty AutoEq response")
        }
    }

    companion object {
        private const val TAG = "MochyAutoEq"
        private const val RESULTS_BASE = "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results"
        private const val INDEX_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

        fun search(all: List<MochyAutoEqModel>, query: String): List<MochyAutoEqModel> {
            val q = normalizeAutoEqQuery(query)
            if (q.isBlank()) return all
            val words = q.split(' ').filter { it.isNotEmpty() }
            val compact = q.replace(" ", "")
            return all.filter { model ->
                words.all { model.searchKey.contains(it) } || model.compactKey.contains(compact)
            }.sortedBy { if (it.searchKey.startsWith(q) || it.compactKey.startsWith(compact)) 0 else 1 }
        }

        internal fun parseIndex(text: String): List<MochyAutoEqModel> {
            val entries = ArrayList<MochyAutoEqEntry>(9000)
            text.lineSequence().forEach { line ->
                if (!line.startsWith("- [")) return@forEach
                val nameEnd = line.indexOf("](./")
                if (nameEnd < 0) return@forEach
                val pathEnd = line.indexOf(") by ", nameEnd)
                if (pathEnd < 0) return@forEach
                val name = line.substring(3, nameEnd)
                val path = percentDecodeAutoEq(line.substring(nameEnd + 4, pathEnd))
                val by = line.substring(pathEnd + 5).trim()
                val on = by.indexOf(" on ")
                val source = if (on >= 0) by.substring(0, on) else by
                val rig = if (on >= 0) by.substring(on + 4) else null
                val rigFolder = path.split('/').getOrNull(1).orEmpty().lowercase()
                val form = when {
                    "earbud" in rigFolder -> MochyHeadphoneForm.Earbud
                    "in-ear" in rigFolder -> MochyHeadphoneForm.InEar
                    else -> MochyHeadphoneForm.OverEar
                }
                entries += MochyAutoEqEntry(name, source, rig, path, form)
            }
            return entries
                .groupBy { it.name }
                .map { (name, list) -> MochyAutoEqModel(name, list) }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        }

        internal fun parseMeasurement(entry: MochyAutoEqEntry, csv: String, txt: String): MochyAutoEqMeasurement {
            val lines = csv.lineSequence().filter { it.isNotBlank() }.toList()
            val header = lines.first().split(',').map { it.trim().lowercase() }
            val fi = header.indexOf("frequency")
            val ri = header.indexOf("raw")
            val ti = header.indexOf("target")
            if (fi < 0 || ri < 0) throw IOException("Unreadable AutoEq measurement")
            val rows = lines.drop(1).mapNotNull { row ->
                val cells = row.split(',')
                val f = cells.getOrNull(fi)?.toDoubleOrNull() ?: return@mapNotNull null
                val r = cells.getOrNull(ri)?.toDoubleOrNull() ?: return@mapNotNull null
                val t = if (ti >= 0) cells.getOrNull(ti)?.toDoubleOrNull() ?: 0.0 else 0.0
                Triple(f, r, t)
            }
            return MochyAutoEqMeasurement(
                entry = entry,
                frequencies = DoubleArray(rows.size) { rows[it].first },
                raw = DoubleArray(rows.size) { rows[it].second },
                target = DoubleArray(rows.size) { rows[it].third },
                preset = MochyParametricEqParser.parseText(txt),
            )
        }
    }
}

object MochyAutoEqFitter {
    private const val SAMPLE_RATE = 48_000
    private const val MAX_BOOST_DB = 8.0
    private const val MAX_CUT_DB = 12.0

    fun correction(measurement: MochyAutoEqMeasurement, tuning: MochyAutoEqTuning): MochyParametricEq {
        if (tuning.isDefault && measurement.preset.bands.isNotEmpty()) return measurement.preset
        return fit(
            frequencies = measurement.frequencies,
            raw = measurement.raw,
            target = tunedTarget(measurement, tuning),
            bands = tuning.bands,
            maxHz = tuning.maxHz.toDouble(),
        )
    }

    fun tunedTarget(measurement: MochyAutoEqMeasurement, tuning: MochyAutoEqTuning): DoubleArray {
        val f = measurement.frequencies
        val out = measurement.target.copyOf()
        if (tuning.bassDb != 0.0) {
            val c = DoubleArray(MochyBiquad.STRIDE)
            MochyBiquad.coefficients(MochyFilterType.LSC, 105.0, tuning.bassDb, 0.7, SAMPLE_RATE, c)
            for (i in f.indices) out[i] += MochyBiquad.magnitudeDb(c, 0, f[i], SAMPLE_RATE)
        }
        if (tuning.tiltDbPerOctave != 0.0) {
            for (i in f.indices) out[i] += tuning.tiltDbPerOctave * log2(f[i] / 1000.0)
        }
        return out
    }

    fun fit(
        frequencies: DoubleArray,
        raw: DoubleArray,
        target: DoubleArray,
        bands: Int,
        maxHz: Double,
    ): MochyParametricEq {
        val n = frequencies.size
        if (n < 8) return MochyParametricEq(0.0, emptyList())
        val octave = DoubleArray(n) { log2(frequencies[it]) }
        val cos1 = DoubleArray(n) { cos(2.0 * PI * frequencies[it] / SAMPLE_RATE) }
        val cos2 = DoubleArray(n) { cos(4.0 * PI * frequencies[it] / SAMPLE_RATE) }

        val wanted = DoubleArray(n) { target[it] - raw[it] }
        val midMean = frequencies.indices.filter { frequencies[it] in 250.0..2500.0 }
            .map { wanted[it] }.average().takeIf { !it.isNaN() } ?: 0.0
        for (i in 0 until n) wanted[i] -= midMean
        val e = smooth(wanted, octave) { f -> if (f < 6000.0) 1.0 / 24 else 1.0 / 6 }
        for (i in 0 until n) e[i] = e[i].coerceIn(-MAX_CUT_DB, MAX_BOOST_DB)

        val weight = DoubleArray(n) {
            val over = log2(frequencies[it] / maxHz)
            when {
                over <= 0.0 -> 1.0
                over >= 0.25 -> 0.0
                else -> 0.5 + 0.5 * cos(PI * over / 0.25)
            }
        }

        val filters = ArrayList<Filter>()
        filters += Filter(MochyFilterType.LSC, 105.0, meanOver(e, frequencies, 20.0, 90.0), 0.7)
        if (maxHz >= 12_000) filters += Filter(MochyFilterType.HSC, 10_000.0, meanOver(e, frequencies, 10_000.0, maxHz), 0.7)
        filters.forEach { it.gain = it.gain.coerceIn(-MAX_CUT_DB, MAX_BOOST_DB) }

        val total = DoubleArray(n)
        val scratch = DoubleArray(MochyBiquad.STRIDE)
        fun responseOf(type: MochyFilterType, f: Double, g: Double, q: Double, into: DoubleArray) {
            MochyBiquad.coefficients(type, f, g, q, SAMPLE_RATE, scratch)
            for (i in 0 until n) into[i] = MochyBiquad.magnitudeDb(scratch, 0, cos1[i], cos2[i])
        }
        filters.forEach { responseOf(it.type, it.frequency, it.gain, it.q, it.response(n)) }
        fun recomputeTotal() {
            total.fill(0.0)
            filters.forEach { flt -> for (i in 0 until n) total[i] += flt.response(n)[i] }
        }
        recomputeTotal()

        val residual = DoubleArray(n)
        val peaks = (bands - filters.size).coerceAtLeast(0)
        repeat(peaks) {
            for (i in 0 until n) residual[i] = e[i] - total[i]
            val r = smooth(residual, octave) { 1.0 / 6 }
            var best = -1
            var bestValue = 0.0
            for (i in 0 until n) {
                val f = frequencies[i]
                if (f < 20.0 || f > maxHz) continue
                val v = abs(r[i]) * weight[i]
                if (v > bestValue) {
                    bestValue = v
                    best = i
                }
            }
            if (best < 0 || bestValue < 0.2) return@repeat
            val gain = r[best].coerceIn(-MAX_CUT_DB, MAX_BOOST_DB)
            var lo = best
            var hi = best
            while (lo > 0 && r[lo - 1] * gain > 0 && abs(r[lo - 1]) > abs(gain) / 2) lo--
            while (hi < n - 1 && r[hi + 1] * gain > 0 && abs(r[hi + 1]) > abs(gain) / 2) hi++
            val bw = (octave[hi] - octave[lo]).coerceIn(0.15, 4.0)
            val q = (sqrt(2.0.pow(bw)) / (2.0.pow(bw) - 1.0)).coerceIn(0.3, 6.0)
            val flt = Filter(MochyFilterType.PK, frequencies[best], gain, q)
            responseOf(flt.type, flt.frequency, flt.gain, flt.q, flt.response(n))
            filters += flt
            for (i in 0 until n) total[i] += flt.response(n)[i]
        }

        optimize(filters, total, e, weight, n, frequencies, ::responseOf)

        val maxBoost = (0 until n).maxOf { total[it] }
        val bandsOut = filters.map {
            MochyEqBand(
                frequency = round(it.frequency),
                gain = round(it.gain * 10) / 10,
                q = round(it.q * 100) / 100,
                filterType = it.type,
            )
        }
        return MochyParametricEq(preamp = round(-max(0.0, maxBoost) * 10) / 10, bands = bandsOut)
    }

    private fun optimize(
        filters: List<Filter>,
        total: DoubleArray,
        e: DoubleArray,
        w: DoubleArray,
        n: Int,
        frequencies: DoubleArray,
        responseOf: (MochyFilterType, Double, Double, Double, DoubleArray) -> Unit,
    ) {
        val weightSum = w.sum().coerceAtLeast(1e-9)
        val probe = DoubleArray(n)
        fun lossWith(k: Filter, replacement: DoubleArray): Double {
            var sum = 0.0
            val old = k.response(n)
            for (i in 0 until n) {
                if (w[i] == 0.0) continue
                val d = total[i] - old[i] + replacement[i] - e[i]
                sum += w[i] * d * d
            }
            return sum / weightSum
        }

        val params = filters.size * 3
        val m = DoubleArray(params)
        val v = DoubleArray(params)
        val grad = DoubleArray(params)
        val lr = doubleArrayOf(0.03, 0.18, 0.04)
        val step = doubleArrayOf(0.005, 0.02, 0.005)
        val maxF = frequencies.last()
        val iterations = 160
        for (t in 1..iterations) {
            filters.forEachIndexed { k, flt ->
                val tunable = if (flt.type == MochyFilterType.PK) 0..2 else 1..1
                for (j in 0..2) grad[k * 3 + j] = 0.0
                for (j in tunable) {
                    val h = step[j]
                    val plus = flt.nudged(j, h)
                    responseOf(flt.type, plus.frequency, plus.gain, plus.q, probe)
                    val lp = lossWith(flt, probe)
                    val minus = flt.nudged(j, -h)
                    responseOf(flt.type, minus.frequency, minus.gain, minus.q, probe)
                    val lm = lossWith(flt, probe)
                    grad[k * 3 + j] = (lp - lm) / (2 * h) + if (j == 1) 2e-4 * flt.gain else 0.0
                }
            }
            val decay = 1.0 - 0.6 * t / iterations
            filters.forEachIndexed { k, flt ->
                for (j in 0..2) {
                    val i = k * 3 + j
                    if (grad[i] == 0.0) continue
                    m[i] = 0.9 * m[i] + 0.1 * grad[i]
                    v[i] = 0.999 * v[i] + 0.001 * grad[i] * grad[i]
                    val mh = m[i] / (1 - 0.9.pow(t))
                    val vh = v[i] / (1 - 0.999.pow(t))
                    val delta = -lr[j] * decay * mh / (sqrt(vh) + 1e-8)
                    flt.shift(j, delta, maxF)
                }
                responseOf(flt.type, flt.frequency, flt.gain, flt.q, flt.response(n))
            }
            total.fill(0.0)
            filters.forEach { flt -> val r = flt.response(n); for (i in 0 until n) total[i] += r[i] }
        }
    }

    private class Filter(val type: MochyFilterType, var frequency: Double, var gain: Double, var q: Double) {
        private var curve: DoubleArray? = null
        fun response(n: Int): DoubleArray = curve ?: DoubleArray(n).also { curve = it }

        fun nudged(j: Int, h: Double): Filter = when (j) {
            0 -> Filter(type, frequency * 2.0.pow(h), gain, q)
            1 -> Filter(type, frequency, gain + h, q)
            else -> Filter(type, frequency, gain, q * exp(h))
        }

        fun shift(j: Int, delta: Double, maxF: Double) {
            when (j) {
                0 -> frequency = (frequency * 2.0.pow(delta)).coerceIn(20.0, maxF)
                1 -> gain = (gain + delta).coerceIn(-MAX_CUT_DB, MAX_BOOST_DB)
                else -> q = (q * exp(delta)).coerceIn(0.18, 6.0)
            }
        }
    }

    private fun meanOver(values: DoubleArray, f: DoubleArray, from: Double, to: Double): Double {
        var sum = 0.0
        var count = 0
        for (i in f.indices) if (f[i] in from..to) {
            sum += values[i]
            count++
        }
        return if (count == 0) 0.0 else sum / count
    }

    private inline fun smooth(values: DoubleArray, octave: DoubleArray, halfWidth: (Double) -> Double): DoubleArray {
        val n = values.size
        val out = DoubleArray(n)
        for (i in 0 until n) {
            val hw = halfWidth(2.0.pow(octave[i]))
            var sum = values[i]
            var count = 1
            var j = i - 1
            while (j >= 0 && octave[i] - octave[j] <= hw) {
                sum += values[j]
                count++
                j--
            }
            j = i + 1
            while (j < n && octave[j] - octave[i] <= hw) {
                sum += values[j]
                count++
                j++
            }
            out[i] = sum / count
        }
        return out
    }
}

internal fun percentDecodeAutoEq(text: String): String {
    if ('%' !in text) return text
    val bytes = ByteArrayOutputStream(text.length)
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        if (ch == '%' && i + 2 <= text.lastIndex) {
            val hex = text.substring(i + 1, i + 3).toIntOrNull(16)
            if (hex != null) {
                bytes.write(hex)
                i += 3
                continue
            }
        }
        bytes.write(ch.toString().toByteArray(Charsets.UTF_8))
        i++
    }
    return bytes.toString(Charsets.UTF_8.name())
}

internal fun normalizeAutoEqQuery(text: String): String {
    val out = StringBuilder(text.length)
    var space = true
    for (ch in text) {
        if (ch.isLetterOrDigit()) {
            out.append(ch.lowercaseChar())
            space = false
        } else if (!space) {
            out.append(' ')
            space = true
        }
    }
    return out.trimEnd().toString()
}
