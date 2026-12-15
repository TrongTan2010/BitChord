package com.music.bitchord.playback.mochy

import com.music.bitchord.playback.audio.AudioBlock
import com.music.bitchord.playback.audio.FloatAudioProcessor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Float32 Parametric EQ + AutoEQ processor for BitChord's [com.music.bitchord.playback.audio.DspChain],
 * ported from Mochy Music's CustomEqualizerAudioProcessor.
 *
 * Self-bypasses with zero sample modifications when disabled/flat so Bit-Perfect USB DAC
 * output remains bit-exact. Preserves dynamic headroom above 1.0f for the end-of-chain limiter.
 */
class MochyParametricEqProcessor : FloatAudioProcessor {

    private var sampleRate = 0
    private var channels = 0

    @Volatile private var design: MochyParametricEq? = null
    @Volatile private var targetBalance: Float = 0f
    @Volatile private var designVersion = 0
    private var builtVersion = -1

    private var bank: FilterBank? = null
    private var fadingFrom: FilterBank? = null
    private var fading = false
    private var fadePos = 0
    private var fadeLength = 0
    private var snapNextDesign = true

    private var currentBalance = 0f

    private var work = DoubleArray(0)
    private var fadeWork = DoubleArray(0)
    private val tapId = System.identityHashCode(this)

    var isShaping: Boolean = false
        private set

    val isEnabled: Boolean
        get() = design != null || abs(targetBalance) >= SETTLED_BALANCE

    fun applyTuning(eq: MochyParametricEq?, balance: Float = 0f) {
        design = eq
        targetBalance = balance.coerceIn(-1f, 1f)
        designVersion++
    }

    fun disable() {
        design = null
        targetBalance = 0f
        designVersion++
    }

    override fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channels = channelCount
        bank = null
        fadingFrom = null
        fading = false
        builtVersion = -1
        snapNextDesign = true
        currentBalance = targetBalance
        isShaping = false
    }

    override fun process(block: AudioBlock) {
        val frames = block.frameCount
        if (frames <= 0 || channels <= 0 || sampleRate <= 0) return

        syncDesign()

        val bal = targetBalance
        val balanceInactive = abs(bal) < SETTLED_BALANCE && abs(currentBalance) < SETTLED_BALANCE
        if (bank == null && !fading && balanceInactive) {
            currentBalance = 0f
            isShaping = false
            if (MochyAudioTap.wanted) {
                MochyAudioTap.writeFloat(tapId, block.samples, frames, channels, sampleRate)
            }
            return
        }

        isShaping = true
        val count = frames * channels
        ensureWork(count)
        for (i in 0 until count) {
            work[i] = block.samples[i].toDouble()
        }

        if (fading) {
            System.arraycopy(work, 0, fadeWork, 0, count)
            fadingFrom?.process(fadeWork, frames)
        }
        bank?.process(work, frames)
        if (fading) {
            mixFade(frames)
        }

        // Smooth stereo balance trim when applicable
        if (channels == 2 && (abs(bal) >= SETTLED_BALANCE || abs(currentBalance) >= SETTLED_BALANCE)) {
            val step = (bal - currentBalance) / frames
            var idx = 0
            for (f in 0 until frames) {
                currentBalance += step
                val gL = min(1f, 1f - currentBalance).toDouble()
                val gR = min(1f, 1f + currentBalance).toDouble()
                work[idx] *= gL
                work[idx + 1] *= gR
                idx += 2
            }
            currentBalance = bal
        } else {
            currentBalance = bal
        }

        for (i in 0 until count) {
            block.samples[i] = work[i].toFloat()
        }

        if (MochyAudioTap.wanted) {
            MochyAudioTap.writeFloat(tapId, block.samples, frames, channels, sampleRate)
        }
    }

    override fun flush() {
        bank?.reset()
        fading = false
        fadingFrom = null
        currentBalance = targetBalance
        if (bank == null) snapNextDesign = true
    }

    override fun reset() {
        flush()
        sampleRate = 0
        channels = 0
        bank = null
        builtVersion = -1
        snapNextDesign = true
        isShaping = false
    }

    private fun ensureWork(count: Int) {
        if (work.size >= count) return
        work = DoubleArray(count)
        fadeWork = DoubleArray(count)
    }

    private fun mixFade(frames: Int) {
        var i = 0
        val length = fadeLength.toDouble()
        for (f in 0 until frames) {
            val g = if (fadePos >= fadeLength) 1.0 else fadePos / length
            for (c in 0 until channels) {
                work[i] = fadeWork[i] + (work[i] - fadeWork[i]) * g
                i++
            }
            if (fadePos < fadeLength) fadePos++
        }
        if (fadePos >= fadeLength) {
            fading = false
            fadingFrom = null
        }
    }

    private fun syncDesign() {
        val version = designVersion
        if (version == builtVersion) return
        builtVersion = version
        val next = design?.let { FilterBank.build(it, sampleRate, channels) }
        next?.adoptState(bank)
        if (snapNextDesign) {
            snapNextDesign = false
            bank = next
            fading = false
            fadingFrom = null
            return
        }
        if (bank == null && next == null) return
        fadingFrom = bank
        fading = true
        fadePos = 0
        fadeLength = (sampleRate * FADE_SECONDS).toInt().coerceAtLeast(1)
        bank = next
    }

    private class FilterBank(
        private val count: Int,
        private val channels: Int,
        private val coefficients: DoubleArray,
        private val gain: Double,
    ) {
        private val state = DoubleArray(count * channels * 4)

        fun process(buffer: DoubleArray, frames: Int) {
            for (k in 0 until count) {
                val o = k * MochyBiquad.STRIDE
                val b0 = coefficients[o]
                val b1 = coefficients[o + 1]
                val b2 = coefficients[o + 2]
                val a1 = coefficients[o + 3]
                val a2 = coefficients[o + 4]
                for (c in 0 until channels) {
                    val s = (k * channels + c) * 4
                    var x1 = state[s]
                    var x2 = state[s + 1]
                    var y1 = state[s + 2]
                    var y2 = state[s + 3]
                    var i = c
                    for (f in 0 until frames) {
                        val x = buffer[i]
                        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
                        x2 = x1
                        x1 = x
                        y2 = y1
                        y1 = y
                        buffer[i] = y
                        i += channels
                    }
                    // Denormal protection
                    state[s] = if (abs(x1) < 1e-18) 0.0 else x1
                    state[s + 1] = if (abs(x2) < 1e-18) 0.0 else x2
                    state[s + 2] = if (abs(y1) < 1e-18) 0.0 else y1
                    state[s + 3] = if (abs(y2) < 1e-18) 0.0 else y2
                }
            }
            if (gain != 1.0) {
                for (i in 0 until frames * channels) buffer[i] *= gain
            }
        }

        fun adoptState(previous: FilterBank?) {
            if (previous == null || previous.channels != channels) return
            val shared = minOf(count, previous.count) * channels * 4
            System.arraycopy(previous.state, 0, state, 0, shared)
        }

        fun reset() = state.fill(0.0)

        companion object {
            fun build(eq: MochyParametricEq, sampleRate: Int, channels: Int): FilterBank? {
                if (sampleRate <= 0 || channels <= 0) return null
                val bands = eq.bands.filter { MochyBiquad.isAudible(it) && it.frequency < sampleRate / 2.0 }
                val gain = 10.0.pow(eq.preamp / 20.0)
                if (bands.isEmpty() && abs(eq.preamp) < 0.01) return null
                val coefficients = DoubleArray(bands.size * MochyBiquad.STRIDE)
                bands.forEachIndexed { index, band ->
                    MochyBiquad.coefficients(band, sampleRate, coefficients, index * MochyBiquad.STRIDE)
                }
                return FilterBank(bands.size, channels, coefficients, gain)
            }
        }
    }

    companion object {
        private const val FADE_SECONDS = 0.03
        private const val SETTLED_BALANCE = 0.0005f
    }
}

/**
 * Float32 Freeverb room processor (8 damped combs + 4 allpasses per side, pre-delay, low-cut),
 * ported from Mochy Music's ReverbAudioProcessor for BitChord's [com.music.bitchord.playback.audio.DspChain].
 */
class MochyReverbProcessor : FloatAudioProcessor {

    @Volatile var settings: MochyReverbSettings = MochyReverbSettings()

    private var sampleRate = 0
    private var channels = 0

    private var combsL: Array<Comb> = emptyArray()
    private var combsR: Array<Comb> = emptyArray()
    private var allpassL: Array<Allpass> = emptyArray()
    private var allpassR: Array<Allpass> = emptyArray()
    private var preDelay = FloatArray(1)
    private var preDelayIndex = 0
    private var lowCutState = 0f
    private var lowCutInput = 0f

    private var amount = 0f
    private var wet1 = 0f
    private var wet2 = 0f
    private var dryGain = 1f
    private var mix = 0f
    private var roomEmpty = true

    var isShaping: Boolean = false
        private set

    override fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channels = channelCount
        if (sampleRate > 0 && channelCount in 1..2) {
            build(sampleRate)
        } else {
            combsL = emptyArray()
            combsR = emptyArray()
            allpassL = emptyArray()
            allpassR = emptyArray()
        }
        syncSnapped()
    }

    override fun process(block: AudioBlock) {
        val frames = block.frameCount
        if (frames <= 0 || sampleRate <= 0 || channels !in 1..2 || combsL.isEmpty()) {
            isShaping = false
            return
        }
        val params = settings
        val target = if (params.enabled) 1f else 0f
        if (target == 0f && amount == 0f) {
            if (!roomEmpty) clearRoom()
            isShaping = false
            return
        }
        isShaping = true
        roomEmpty = false

        val feedback = params.roomSize.coerceIn(0f, 1f) * SCALE_ROOM + OFFSET_ROOM
        val damp = params.damping.coerceIn(0f, 1f) * SCALE_DAMP
        for (c in combsL) c.set(feedback, damp)
        for (c in combsR) c.set(feedback, damp)
        val delayFrames = (params.preDelayMs.coerceIn(0f, MAX_PRE_DELAY_MS) / 1000f * sampleRate)
            .roundToInt()
            .coerceIn(0, preDelay.size - 1)
        val lowCut = exp(-2.0 * PI * params.lowCutHz.coerceIn(10f, 2000f) / sampleRate).toFloat()

        val width = params.width.coerceIn(0f, 1f)
        val wetLevel = params.wet.coerceIn(0f, 1f) * SCALE_WET
        val targetWet1 = wetLevel * (width / 2f + 0.5f)
        val targetWet2 = wetLevel * ((1f - width) / 2f)
        val targetDry = params.dry.coerceIn(0f, 1f)
        val targetMix = params.mix.coerceIn(0f, 1f)

        val step = 1f / frames
        val toggleStep = 1f / (sampleRate * TOGGLE_SECONDS).coerceAtLeast(1f)
        val dWet1 = (targetWet1 - wet1) * step
        val dWet2 = (targetWet2 - wet2) * step
        val dDry = (targetDry - dryGain) * step
        val dMix = (targetMix - mix) * step

        val samples = block.samples
        var idx = 0
        for (f in 0 until frames) {
            val inL = samples[idx]
            val inR = if (channels == 2) samples[idx + 1] else inL

            amount = if (target > amount) minOf(target, amount + toggleStep) else maxOf(target, amount - toggleStep)
            wet1 += dWet1
            wet2 += dWet2
            dryGain += dDry
            mix += dMix

            val send = (inL + inR) * FIXED_GAIN
            preDelay[preDelayIndex] = send
            var read = preDelayIndex - delayFrames
            if (read < 0) read += preDelay.size
            preDelayIndex = if (preDelayIndex + 1 == preDelay.size) 0 else preDelayIndex + 1
            val delayed = preDelay[read]
            lowCutState = lowCut * (lowCutState + delayed - lowCutInput)
            lowCutInput = delayed
            val input = lowCutState + ANTI_DENORMAL

            var accL = 0f
            var accR = 0f
            for (c in combsL) accL += c.process(input)
            for (a in allpassL) accL = a.process(accL)
            if (channels == 2) {
                for (c in combsR) accR += c.process(input)
                for (a in allpassR) accR = a.process(accR)
            }

            val g = amount * mix
            if (channels == 2) {
                val roomL = accL * wet1 + accR * wet2 + inL * dryGain
                val roomR = accR * wet1 + accL * wet2 + inR * dryGain
                samples[idx] = inL + (roomL - inL) * g
                samples[idx + 1] = inR + (roomR - inR) * g
                idx += 2
            } else {
                val room = accL * (wet1 + wet2) + inL * dryGain
                samples[idx] = inL + (room - inL) * g
                idx++
            }
        }
        wet1 = targetWet1
        wet2 = targetWet2
        dryGain = targetDry
        mix = targetMix
    }

    override fun flush() {
        clearRoom()
        syncSnapped()
    }

    override fun reset() {
        clearRoom()
        sampleRate = 0
        channels = 0
        isShaping = false
    }

    private fun syncSnapped() {
        val params = settings
        amount = if (params.enabled) 1f else 0f
        val width = params.width.coerceIn(0f, 1f)
        val wetLevel = params.wet.coerceIn(0f, 1f) * SCALE_WET
        wet1 = wetLevel * (width / 2f + 0.5f)
        wet2 = wetLevel * ((1f - width) / 2f)
        dryGain = params.dry.coerceIn(0f, 1f)
        mix = params.mix.coerceIn(0f, 1f)
        isShaping = params.enabled
    }

    private fun clearRoom() {
        combsL.forEach { it.clear() }
        combsR.forEach { it.clear() }
        allpassL.forEach { it.clear() }
        allpassR.forEach { it.clear() }
        preDelay.fill(0f)
        lowCutState = 0f
        lowCutInput = 0f
        roomEmpty = true
    }

    private fun build(rate: Int) {
        val k = rate / 44_100f
        combsL = Array(COMB_TUNING.size) { Comb((COMB_TUNING[it] * k).roundToInt()) }
        combsR = Array(COMB_TUNING.size) { Comb(((COMB_TUNING[it] + STEREO_SPREAD) * k).roundToInt()) }
        allpassL = Array(ALLPASS_TUNING.size) { Allpass((ALLPASS_TUNING[it] * k).roundToInt()) }
        allpassR = Array(ALLPASS_TUNING.size) { Allpass(((ALLPASS_TUNING[it] + STEREO_SPREAD) * k).roundToInt()) }
        preDelay = FloatArray((rate * MAX_PRE_DELAY_MS / 1000f).roundToInt() + 2)
        preDelayIndex = 0
        roomEmpty = false
        clearRoom()
    }

    private class Comb(size: Int) {
        private val line = FloatArray(size.coerceAtLeast(1))
        private var index = 0
        private var store = 0f
        private var feedback = 0.84f
        private var damp1 = 0.2f
        private var damp2 = 0.8f

        fun set(feedback: Float, damp: Float) {
            this.feedback = feedback
            damp1 = damp
            damp2 = 1f - damp
        }

        fun process(input: Float): Float {
            val output = line[index]
            store = output * damp2 + store * damp1
            line[index] = input + store * feedback
            index = if (index + 1 == line.size) 0 else index + 1
            return output
        }

        fun clear() {
            line.fill(0f)
            store = 0f
        }
    }

    private class Allpass(size: Int) {
        private val line = FloatArray(size.coerceAtLeast(1))
        private var index = 0

        fun process(input: Float): Float {
            val buffered = line[index]
            line[index] = input + buffered * 0.5f
            index = if (index + 1 == line.size) 0 else index + 1
            return buffered - input
        }

        fun clear() = line.fill(0f)
    }

    private companion object {
        val COMB_TUNING = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
        val ALLPASS_TUNING = intArrayOf(556, 441, 341, 225)
        const val STEREO_SPREAD = 23
        const val FIXED_GAIN = 0.015f
        const val SCALE_WET = 3f
        const val SCALE_DAMP = 0.4f
        const val SCALE_ROOM = 0.28f
        const val OFFSET_ROOM = 0.7f
        const val MAX_PRE_DELAY_MS = 150f
        const val TOGGLE_SECONDS = 0.15f
        const val ANTI_DENORMAL = 1e-18f
    }
}

/**
 * Float32 8D Audio stereo panner ported from Mochy Music's EightDAudioProcessor.
 */
class MochyEightDProcessor : FloatAudioProcessor {

    @Volatile var settings: MochyEightDSettings = MochyEightDSettings()

    private var sampleRate = 0
    private var channels = 0
    private var phase = 0.0
    private var smoothedEnabled = 0f
    private var smoothedDepth = 0f

    var isShaping: Boolean = false
        private set

    override fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channels = channelCount
        flush()
    }

    override fun process(block: AudioBlock) {
        val frames = block.frameCount
        if (frames <= 0 || sampleRate <= 0 || channels != 2) {
            isShaping = false
            return
        }
        val params = settings
        val targetEnabled = if (params.enabled) 1f else 0f
        if (targetEnabled == 0f && smoothedEnabled == 0f) {
            isShaping = false
            return
        }
        isShaping = true

        val targetDepth = params.depth.coerceIn(0f, 1f)
        val speed = params.rotationSpeedHz.coerceIn(0.05f, 0.5f).toDouble()
        val smoothingStep = 1f / (sampleRate * SMOOTHING_SECONDS).coerceAtLeast(1f)
        val phaseStep = TWO_PI * speed / sampleRate
        val samples = block.samples

        var idx = 0
        var frame = 0
        while (frame < frames) {
            val sub = min(TRIG_BLOCK_FRAMES, frames - frame)
            val pan = sin(phase) * smoothedDepth
            val theta = (pan + 1.0) * PI / 4.0
            val gainLeft = cos(theta).toFloat()
            val gainRight = sin(theta).toFloat()
            for (b in 0 until sub) {
                smoothedEnabled = approach(smoothedEnabled, targetEnabled, smoothingStep)
                smoothedDepth = approach(smoothedDepth, targetDepth, smoothingStep)
                val left = samples[idx]
                val right = samples[idx + 1]
                samples[idx] = left + (left * gainLeft - left) * smoothedEnabled
                samples[idx + 1] = right + (right * gainRight - right) * smoothedEnabled
                idx += 2
            }
            phase = (phase + phaseStep * sub) % TWO_PI
            frame += sub
        }
    }

    override fun flush() {
        phase = 0.0
        smoothedEnabled = if (settings.enabled) 1f else 0f
        smoothedDepth = settings.depth.coerceIn(0f, 1f)
        isShaping = settings.enabled
    }

    override fun reset() {
        sampleRate = 0
        channels = 0
        phase = 0.0
        smoothedEnabled = 0f
        smoothedDepth = 0f
        isShaping = false
    }

    private fun approach(current: Float, target: Float, step: Float): Float = when {
        current < target -> min(target, current + step)
        current > target -> max(target, current - step)
        else -> current
    }

    private companion object {
        const val TRIG_BLOCK_FRAMES = 16
        const val SMOOTHING_SECONDS = 0.01f
        const val TWO_PI = 2.0 * PI
    }
}

/**
 * Unified Float32 Audio FX Rack for BitChord's [com.music.bitchord.playback.audio.DspChain]:
 *   1. Bass Boost & Sub-Bass Exciter (RBJ Low-Shelf + sub-harmonic warmth)
 *   2. Vocal Clarity & Air (2.8 kHz presence bell + 10 kHz air shelf + Mid vocal focus)
 *   3. Tube / Analog Warmth (asymmetric triode saturation + unity small-signal norm + DC blocker)
 *   4. Dynamic Range Compressor / Night Mode (linked stereo soft-knee envelope compressor)
 *   5. Stereo Soundstage / Widener & Mono Output (M/S width with 120 Hz Bass Mono Lock)
 *   6. Headphone Crossfeed (BS2B-style micro-delayed low-pass crossfeed)
 *   7. Stereo Echo / Ping-Pong Delay (damped feedback stereo delay)
 *
 * Strictly self-bypasses without touching a single sample when all effects are off so
 * Bit-Perfect USB DAC playback remains bit-exact.
 */
class MochyAudioFxProcessor : FloatAudioProcessor {

    @Volatile var settings: MochyAudioFxSettings = MochyAudioFxSettings()

    private var sampleRate = 0
    private var channels = 0

    // Cached biquad designs to avoid recomputing trig per block
    private var lastBassDb = Float.NaN
    private var lastBassFreq = Float.NaN
    private var lastVocalFocus = Float.NaN
    private var lastVocalAir = Float.NaN

    private val bassShelf = StereoBiquad()
    private val vocalBell = StereoBiquad()
    private val vocalAirShelf = StereoBiquad()

    // Sub-bass exciter 1-pole LP state
    private var subLpL = 0f
    private var subLpR = 0f

    // Tube warmth DC blocker state
    private var dcPrevInL = 0f
    private var dcPrevOutL = 0f
    private var dcPrevInR = 0f
    private var dcPrevOutR = 0f

    // Compressor envelope state
    private var compEnv = 0f

    // Bass Mono Lock 1-pole crossover state
    private var bassLockL = 0f
    private var bassLockR = 0f

    // Crossfeed micro-delay & LP state
    private var cfBufL = FloatArray(1)
    private var cfBufR = FloatArray(1)
    private var cfIdx = 0
    private var cfLpL = 0f
    private var cfLpR = 0f

    // Stereo / Ping-Pong Echo delay buffers & feedback LP state
    private var echoBufL = FloatArray(1)
    private var echoBufR = FloatArray(1)
    private var echoIdx = 0
    private var echoDampL = 0f
    private var echoDampR = 0f

    private var statesClean = true

    var isShaping: Boolean = false
        private set

    override fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channels = channelCount
        if (sampleRate > 0 && channelCount in 1..2) {
            val cfSize = (sampleRate * 0.002f).roundToInt().coerceAtLeast(8)
            cfBufL = FloatArray(cfSize)
            cfBufR = FloatArray(cfSize)
            val echoSize = (sampleRate * (MAX_ECHO_DELAY_MS / 1000f)).roundToInt().coerceAtLeast(16)
            echoBufL = FloatArray(echoSize)
            echoBufR = FloatArray(echoSize)
        } else {
            cfBufL = FloatArray(1)
            cfBufR = FloatArray(1)
            echoBufL = FloatArray(1)
            echoBufR = FloatArray(1)
        }
        invalidateFilterCache()
        clearStates()
        isShaping = settings.hasAnyEnabled()
    }

    override fun process(block: AudioBlock) {
        val frames = block.frameCount
        if (frames <= 0 || sampleRate <= 0 || channels !in 1..2) {
            isShaping = false
            return
        }
        val params = settings
        if (!params.hasAnyEnabled()) {
            if (!statesClean) clearStates()
            isShaping = false
            return
        }
        isShaping = true
        statesClean = false

        val sr = sampleRate
        val stereo = channels == 2
        val samples = block.samples

        // Sync cached RBJ biquad coefficients when parameters change
        if (params.bassBoostEnabled &&
            (params.bassBoostDb != lastBassDb || params.bassBoostFreqHz != lastBassFreq)
        ) {
            lastBassDb = params.bassBoostDb
            lastBassFreq = params.bassBoostFreqHz
            bassShelf.configure(
                MochyEqBand(
                    frequency = params.bassBoostFreqHz.toDouble(),
                    gain = params.bassBoostDb.toDouble(),
                    q = 0.707,
                    filterType = MochyFilterType.LSC,
                ),
                sr,
            )
        }
        if (params.vocalClarityEnabled &&
            (params.vocalFocus != lastVocalFocus || params.vocalAir != lastVocalAir)
        ) {
            lastVocalFocus = params.vocalFocus
            lastVocalAir = params.vocalAir
            vocalBell.configure(
                MochyEqBand(
                    frequency = 2800.0,
                    gain = (params.vocalFocus * 5.0f).toDouble(),
                    q = 1.1,
                    filterType = MochyFilterType.PK,
                ),
                sr,
            )
            vocalAirShelf.configure(
                MochyEqBand(
                    frequency = 10_000.0,
                    gain = (params.vocalAir * 5.0f).toDouble(),
                    q = 0.707,
                    filterType = MochyFilterType.HSC,
                ),
                sr,
            )
        }

        // Precompute per-block stage constants (zero allocations)
        val bassOn = params.bassBoostEnabled && (params.bassBoostDb > 0.05f || params.bassPunch > 0.01f)
        val subLpCoeff = if (bassOn && params.bassPunch > 0.01f) {
            exp(-2.0 * PI * params.bassBoostFreqHz / sr).toFloat()
        } else {
            0f
        }
        val subPunchDrive = 1f + params.bassPunch * 3.2f
        val subPunchBlend = params.bassPunch * 0.14f

        val vocalOn = params.vocalClarityEnabled && (params.vocalFocus > 0.01f || params.vocalAir > 0.01f)
        val vocalMidGain = 1f + params.vocalFocus * 0.14f
        val vocalSideGain = 1f - params.vocalFocus * 0.10f

        val tubeOn = params.tubeWarmthEnabled && params.tubeDrive > 0.01f && params.tubeMix > 0.01f
        val tubeK = 1.0 + params.tubeDrive * 4.0
        val tubeBias = params.tubeDrive * 0.22
        val tubeTanhBias = tanh(tubeBias)
        val tubeNorm = 1.0 / (tubeK * (1.0 - tubeTanhBias * tubeTanhBias))
        val dcR = exp(-2.0 * PI * 10.0 / sr).toFloat()

        val compOn = params.compressorEnabled && params.compressorAmount > 0.01f
        val compAmt = params.compressorAmount
        val compThreshDb: Float
        val compRatio: Float
        val compAttackCoeff: Float
        val compReleaseCoeff: Float
        if (compOn) {
            val attackMs: Float
            val releaseMs: Float
            when (params.compressorPreset) {
                "gentle" -> {
                    compThreshDb = -10f - compAmt * 8f
                    compRatio = 1.4f + compAmt * 1.4f
                    attackMs = 15f
                    releaseMs = 140f
                }
                "punchy" -> {
                    compThreshDb = -12f - compAmt * 10f
                    compRatio = 1.6f + compAmt * 2.4f
                    attackMs = 25f
                    releaseMs = 90f
                }
                else -> { // "night"
                    compThreshDb = -16f - compAmt * 14f
                    compRatio = 2.0f + compAmt * 3.5f
                    attackMs = 8f
                    releaseMs = 200f
                }
            }
            compAttackCoeff = exp(-1.0 / (attackMs * 0.001 * sr)).toFloat()
            compReleaseCoeff = exp(-1.0 / (releaseMs * 0.001 * sr)).toFloat()
        } else {
            compThreshDb = 0f
            compRatio = 1f
            compAttackCoeff = 0f
            compReleaseCoeff = 0f
        }
        val compSlope = 1f - 1f / compRatio
        val compMakeupDb = if (compOn) (-compThreshDb * compSlope * 0.30f).coerceIn(0f, 8f) else 0f

        val monoOn = stereo && params.monoOutput
        val widenerOn = stereo && !monoOn && params.stereoWidthEnabled && abs(params.stereoWidth - 1f) > 0.005f
        val bassLockCoeff = if (widenerOn && params.bassMonoLock) {
            exp(-2.0 * PI * 120.0 / sr).toFloat()
        } else {
            0f
        }

        val cfOn = stereo && !monoOn && params.crossfeedEnabled && params.crossfeedStrength > 0.01f
        val cfDelayFrames: Int
        val cfLpCoeff: Float
        val cfFeed: Float
        val cfDirect: Float
        if (cfOn) {
            val delayMs: Float
            val cutHz: Double
            val maxFeed: Float
            when (params.crossfeedPreset) {
                "studio" -> {
                    delayMs = 0.22f
                    cutHz = 650.0
                    maxFeed = 0.30f
                }
                "warm" -> {
                    delayMs = 0.30f
                    cutHz = 900.0
                    maxFeed = 0.42f
                }
                else -> { // "natural"
                    delayMs = 0.26f
                    cutHz = 700.0
                    maxFeed = 0.36f
                }
            }
            cfDelayFrames = (delayMs * 0.001f * sr).roundToInt().coerceIn(1, cfBufL.size - 1)
            cfLpCoeff = exp(-2.0 * PI * cutHz / sr).toFloat()
            cfFeed = params.crossfeedStrength * maxFeed
            cfDirect = 1f / (1f + cfFeed * 0.5f)
        } else {
            cfDelayFrames = 1
            cfLpCoeff = 0f
            cfFeed = 0f
            cfDirect = 1f
        }

        val echoOn = params.echoEnabled && params.echoMix > 0.005f
        val echoDelayFrames = if (echoOn) {
            (params.echoDelayMs * 0.001f * sr).roundToInt().coerceIn(1, echoBufL.size - 1)
        } else {
            1
        }
        val echoDampCoeff = if (echoOn) exp(-2.0 * PI * 4500.0 / sr).toFloat() else 0f

        var idx = 0
        for (f in 0 until frames) {
            var l = samples[idx]
            var r = if (stereo) samples[idx + 1] else l

            // 1. Bass Boost & Sub-Bass Exciter
            if (bassOn) {
                if (params.bassBoostDb > 0.05f) {
                    l = bassShelf.processL(l)
                    if (stereo) r = bassShelf.processR(r)
                }
                if (params.bassPunch > 0.01f) {
                    subLpL = (1f - subLpCoeff) * l + subLpCoeff * subLpL + ANTI_DENORMAL
                    val excL = tanh((subLpL * subPunchDrive).toDouble()).toFloat() - subLpL
                    l += excL * subPunchBlend
                    if (stereo) {
                        subLpR = (1f - subLpCoeff) * r + subLpCoeff * subLpR + ANTI_DENORMAL
                        val excR = tanh((subLpR * subPunchDrive).toDouble()).toFloat() - subLpR
                        r += excR * subPunchBlend
                    }
                }
            }

            // 2. Vocal Clarity & Air
            if (vocalOn) {
                if (params.vocalFocus > 0.01f) {
                    l = vocalBell.processL(l)
                    if (stereo) r = vocalBell.processR(r)
                }
                if (params.vocalAir > 0.01f) {
                    l = vocalAirShelf.processL(l)
                    if (stereo) r = vocalAirShelf.processR(r)
                }
                if (stereo && params.vocalFocus > 0.01f) {
                    val mid = (l + r) * 0.5f
                    val side = (l - r) * 0.5f
                    l = mid * vocalMidGain + side * vocalSideGain
                    r = mid * vocalMidGain - side * vocalSideGain
                }
            }

            // 3. Tube / Analog Warmth
            if (tubeOn) {
                val satL = ((tanh(l.toDouble() * tubeK + tubeBias) - tubeTanhBias) * tubeNorm).toFloat()
                val dcL = satL - dcPrevInL + dcR * dcPrevOutL + ANTI_DENORMAL
                dcPrevInL = satL
                dcPrevOutL = dcL
                l += (dcL - l) * params.tubeMix
                if (stereo) {
                    val satR = ((tanh(r.toDouble() * tubeK + tubeBias) - tubeTanhBias) * tubeNorm).toFloat()
                    val dcRVal = satR - dcPrevInR + dcR * dcPrevOutR + ANTI_DENORMAL
                    dcPrevInR = satR
                    dcPrevOutR = dcRVal
                    r += (dcRVal - r) * params.tubeMix
                }
            }

            // 4. Dynamic Range Compressor / Night Mode
            if (compOn) {
                val peak = if (stereo) max(abs(l), abs(r)) else abs(l)
                val envCoeff = if (peak > compEnv) compAttackCoeff else compReleaseCoeff
                compEnv = peak + envCoeff * (compEnv - peak) + ANTI_DENORMAL
                val envDb = 20f * log10(max(compEnv, 1e-6f))
                val over = envDb - compThreshDb
                val grDb = when {
                    over <= -COMP_HALF_KNEE -> 0f
                    over >= COMP_HALF_KNEE -> over * compSlope
                    else -> {
                        val t = over + COMP_HALF_KNEE
                        compSlope * t * t / (2f * COMP_KNEE_DB)
                    }
                }
                val gain = 10f.pow((compMakeupDb - grDb) / 20f)
                l *= gain
                if (stereo) r *= gain
            }

            // 5. Stereo Soundstage / Widener & Mono Output
            if (monoOn) {
                val m = (l + r) * 0.5f
                l = m
                r = m
            } else if (widenerOn) {
                if (params.bassMonoLock) {
                    bassLockL = (1f - bassLockCoeff) * l + bassLockCoeff * bassLockL + ANTI_DENORMAL
                    bassLockR = (1f - bassLockCoeff) * r + bassLockCoeff * bassLockR + ANTI_DENORMAL
                    val lowM = (bassLockL + bassLockR) * 0.5f
                    val hiL = l - bassLockL
                    val hiR = r - bassLockR
                    val mid = (hiL + hiR) * 0.5f
                    val side = (hiL - hiR) * 0.5f * params.stereoWidth
                    l = lowM + mid + side
                    r = lowM + mid - side
                } else {
                    val mid = (l + r) * 0.5f
                    val side = (l - r) * 0.5f * params.stereoWidth
                    l = mid + side
                    r = mid - side
                }
            }

            // 6. Headphone Crossfeed (BS2B style)
            if (cfOn) {
                cfBufL[cfIdx] = l
                cfBufR[cfIdx] = r
                var readIdx = cfIdx - cfDelayFrames
                if (readIdx < 0) readIdx += cfBufL.size
                cfIdx = if (cfIdx + 1 == cfBufL.size) 0 else cfIdx + 1

                cfLpL = (1f - cfLpCoeff) * cfBufR[readIdx] + cfLpCoeff * cfLpL + ANTI_DENORMAL
                cfLpR = (1f - cfLpCoeff) * cfBufL[readIdx] + cfLpCoeff * cfLpR + ANTI_DENORMAL
                l = l * cfDirect + cfLpL * cfFeed
                r = r * cfDirect + cfLpR * cfFeed
            }

            // 7. Stereo Echo / Ping-Pong Delay
            if (echoOn) {
                var readIdx = echoIdx - echoDelayFrames
                if (readIdx < 0) readIdx += echoBufL.size
                val delayedL = echoBufL[readIdx]
                val delayedR = if (stereo) echoBufR[readIdx] else delayedL
                echoDampL = (1f - echoDampCoeff) * delayedL + echoDampCoeff * echoDampL + ANTI_DENORMAL
                echoDampR = (1f - echoDampCoeff) * delayedR + echoDampCoeff * echoDampR + ANTI_DENORMAL

                if (stereo && params.echoPingPong) {
                    val monoSend = (l + r) * 0.5f
                    echoBufL[echoIdx] = monoSend + echoDampR * params.echoFeedback
                    echoBufR[echoIdx] = echoDampL * params.echoFeedback
                } else {
                    echoBufL[echoIdx] = l + echoDampL * params.echoFeedback
                    if (stereo) echoBufR[echoIdx] = r + echoDampR * params.echoFeedback
                }
                echoIdx = if (echoIdx + 1 == echoBufL.size) 0 else echoIdx + 1

                l += delayedL * params.echoMix
                if (stereo) r += delayedR * params.echoMix
            }

            samples[idx] = l
            if (stereo) {
                samples[idx + 1] = r
                idx += 2
            } else {
                idx++
            }
        }
    }

    override fun flush() {
        clearStates()
        isShaping = settings.hasAnyEnabled()
    }

    override fun reset() {
        clearStates()
        invalidateFilterCache()
        sampleRate = 0
        channels = 0
        isShaping = false
    }

    private fun invalidateFilterCache() {
        lastBassDb = Float.NaN
        lastBassFreq = Float.NaN
        lastVocalFocus = Float.NaN
        lastVocalAir = Float.NaN
    }

    private fun clearStates() {
        bassShelf.reset()
        vocalBell.reset()
        vocalAirShelf.reset()
        subLpL = 0f
        subLpR = 0f
        dcPrevInL = 0f
        dcPrevOutL = 0f
        dcPrevInR = 0f
        dcPrevOutR = 0f
        compEnv = 0f
        bassLockL = 0f
        bassLockR = 0f
        cfBufL.fill(0f)
        cfBufR.fill(0f)
        cfIdx = 0
        cfLpL = 0f
        cfLpR = 0f
        echoBufL.fill(0f)
        echoBufR.fill(0f)
        echoIdx = 0
        echoDampL = 0f
        echoDampR = 0f
        statesClean = true
    }

    private class StereoBiquad {
        private val coeffs = DoubleArray(MochyBiquad.STRIDE)
        private var x1L = 0.0
        private var x2L = 0.0
        private var y1L = 0.0
        private var y2L = 0.0
        private var x1R = 0.0
        private var x2R = 0.0
        private var y1R = 0.0
        private var y2R = 0.0

        fun configure(band: MochyEqBand, sampleRate: Int) {
            MochyBiquad.coefficients(band, sampleRate, coeffs, 0)
        }

        fun processL(input: Float): Float {
            val x = input.toDouble()
            val y = coeffs[0] * x + coeffs[1] * x1L + coeffs[2] * x2L - coeffs[3] * y1L - coeffs[4] * y2L
            x2L = x1L
            x1L = x
            y2L = y1L
            y1L = if (abs(y) < 1e-18) 0.0 else y
            return y.toFloat()
        }

        fun processR(input: Float): Float {
            val x = input.toDouble()
            val y = coeffs[0] * x + coeffs[1] * x1R + coeffs[2] * x2R - coeffs[3] * y1R - coeffs[4] * y2R
            x2R = x1R
            x1R = x
            y2R = y1R
            y1R = if (abs(y) < 1e-18) 0.0 else y
            return y.toFloat()
        }

        fun reset() {
            x1L = 0.0
            x2L = 0.0
            y1L = 0.0
            y2L = 0.0
            x1R = 0.0
            x2R = 0.0
            y1R = 0.0
            y2R = 0.0
        }
    }

    private companion object {
        const val MAX_ECHO_DELAY_MS = 650f
        const val COMP_KNEE_DB = 6f
        const val COMP_HALF_KNEE = COMP_KNEE_DB * 0.5f
        const val ANTI_DENORMAL = 1e-18f
    }
}

/**
 * Float32 acoustic room seat-position spatializer ported from Mochy Music 10.3.0's
 * `SeatPanAudioProcessor`.
 *
 * Places the virtual speakers relative to the listener's seat `(seatX, depth)`:
 * - Equal-power stereo panning shifts the stage opposite your seat position
 * - Distance attenuation subtly softens presence toward the back of the hall
 * - Single-pole head-shadow low-pass filter (`3 kHz..18 kHz`) shades the far ear
 *   and rear-hall direct highs, gliding smoothly over `0.3s` when dragging seats.
 * - Self-bypasses cleanly with zero sample mutations when disabled and settled.
 */
class MochySeatStageProcessor : FloatAudioProcessor {

    @Volatile var settings: MochySpatialStageSettings = MochySpatialStageSettings()

    private var sampleRate = 0
    private var channels = 0

    private var pan = 0f
    private var depth = 0f
    private var shadowAmt = 0.8f
    private var mix = 0f
    private var lowLeft = 0f
    private var lowRight = 0f

    var isShaping: Boolean = false
        private set

    override fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channels = channelCount
        lowLeft = 0f
        lowRight = 0f
        isShaping = false
    }

    override fun process(block: AudioBlock) {
        val frames = block.frameCount
        if (frames <= 0 || channels != 2 || sampleRate <= 0) {
            isShaping = false
            return
        }
        val cfg = settings
        val targetMix = if (cfg.enabled) 1f else 0f
        if (targetMix == 0f && mix <= 1e-4f) {
            mix = 0f
            isShaping = false
            return
        }

        isShaping = true
        val samples = block.samples
        // Sitting on the left places the virtual stage to your right; moving back softens presence.
        val targetPan = (-cfg.seatX).coerceIn(-1f, 1f) * MAX_PAN
        val targetDepth = cfg.depth.coerceIn(-1f, 1f)
        val targetShadow = cfg.headShadow.coerceIn(0f, 1f)
        val step = 1f / (sampleRate * GLIDE_SECONDS)

        var idx = 0
        var frame = 0
        while (frame < frames) {
            val count = min(BLOCK_FRAMES, frames - frame)
            val theta = (pan + 1f) * PI / 4.0
            val distGain = 0.90f + 0.10f * depth
            val gainLeft = (min(1.0, cos(theta) / CENTER) * distGain).toFloat()
            val gainRight = (min(1.0, sin(theta) / CENTER) * distGain).toFloat()
            val shade = max(abs(pan) / MAX_PAN, max(0f, -depth) * 0.45f) * shadowAmt
            val cutoff = 18_000f - shade * (18_000f - 3_000f)
            val keep = exp(-2.0 * PI * cutoff / sampleRate).toFloat()

            for (b in 0 until count) {
                pan = approach(pan, targetPan, step)
                depth = approach(depth, targetDepth, step)
                shadowAmt = approach(shadowAmt, targetShadow, step)
                mix = approach(mix, targetMix, step)

                val left = samples[idx]
                val right = samples[idx + 1]
                lowLeft = left + (lowLeft - left) * keep
                lowRight = right + (lowRight - right) * keep
                if (abs(lowLeft) < 1e-18f) lowLeft = 0f
                if (abs(lowRight) < 1e-18f) lowRight = 0f

                val farLeft = if (pan > 0f) lowLeft else if (depth < 0f) (left + (lowLeft - left) * max(0f, -depth) * 0.35f) else left
                val farRight = if (pan < 0f) lowRight else if (depth < 0f) (right + (lowRight - right) * max(0f, -depth) * 0.35f) else right

                samples[idx] = left + (farLeft * gainLeft - left) * mix
                samples[idx + 1] = right + (farRight * gainRight - right) * mix
                idx += 2
            }
            frame += count
        }
    }

    override fun flush() {
        lowLeft = 0f
        lowRight = 0f
    }

    override fun reset() {
        sampleRate = 0
        channels = 0
        pan = 0f
        depth = 0f
        shadowAmt = 0.8f
        mix = 0f
        lowLeft = 0f
        lowRight = 0f
        isShaping = false
    }

    private fun approach(current: Float, target: Float, step: Float): Float = when {
        current < target -> min(target, current + step)
        current > target -> max(target, current - step)
        else -> current
    }

    private companion object {
        const val BLOCK_FRAMES = 32
        const val MAX_PAN = 0.7f
        const val GLIDE_SECONDS = 0.3f
        val CENTER = cos(PI / 4.0)
    }
}
