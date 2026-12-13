package com.music.bitchord.playback.mochy

import com.music.bitchord.playback.audio.AudioBlock
import com.music.bitchord.playback.audio.FloatAudioProcessor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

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
