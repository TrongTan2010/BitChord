package com.music.bitchord.playback.mochy

import com.music.bitchord.playback.PeakLimiter
import com.music.bitchord.playback.audio.AudioBlock
import com.music.bitchord.playback.audio.DspChain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class MochyAudioLabDspTest {

    private val sampleRate = 48_000

    @Test
    fun `parametric eq bypasses bit-exactly when disabled`() {
        val eq = MochyParametricEqProcessor()
        eq.configure(sampleRate, 2)
        eq.disable()

        val frames = 128
        val block = AudioBlock(channelCount = 2, capacityFrames = frames)
        for (i in 0 until frames * 2) block.samples[i] = (i + 1) * 0.003125f
        block.reset(frames)

        eq.process(block)

        assertFalse("Disabled parametric EQ must not report shaping", eq.isShaping)
        for (i in 0 until frames * 2) {
            assertEquals("Sample $i must be untouched", (i + 1) * 0.003125f, block.samples[i], 0f)
        }
    }

    @Test
    fun `parametric eq lifts 1 kHz peak band by expected decibels`() {
        val eq = MochyParametricEqProcessor()
        eq.configure(sampleRate, 2)
        eq.applyTuning(
            MochyParametricEq(
                preamp = 0.0,
                bands = listOf(MochyEqBand(frequency = 1000.0, gain = 6.0, q = 1.41, filterType = MochyFilterType.PK)),
            ),
        )
        eq.flush()

        val frames = 4096
        val block = AudioBlock(channelCount = 2, capacityFrames = frames)
        val inputAmp = 0.25f
        for (f in 0 until frames) {
            val s = (inputAmp * sin(2.0 * PI * 1000.0 * f / sampleRate)).toFloat()
            block.samples[f * 2] = s
            block.samples[f * 2 + 1] = s
        }
        block.reset(frames)

        eq.process(block)
        assertTrue("Active parametric EQ must report shaping", eq.isShaping)

        var peak = 0f
        for (f in 2048 until frames) peak = maxOf(peak, abs(block.samples[f * 2]))
        val expected = inputAmp * 1.995f // +6 dB
        assertEquals("1 kHz peak must be lifted by +6 dB", expected, peak, 0.06f)
    }

    @Test
    fun `reverb produces audible tail when enabled and bypasses bit-exactly when off`() {
        val reverb = MochyReverbProcessor()
        reverb.configure(sampleRate, 2)
        reverb.settings = MochyReverbSettings(enabled = false)
        reverb.flush()

        val frames = 256
        val bypassBlock = AudioBlock(channelCount = 2, capacityFrames = frames)
        for (i in 0 until frames * 2) bypassBlock.samples[i] = (i % 19) * 0.02f
        bypassBlock.reset(frames)
        reverb.process(bypassBlock)
        assertFalse(reverb.isShaping)
        for (i in 0 until frames * 2) {
            assertEquals((i % 19) * 0.02f, bypassBlock.samples[i], 0f)
        }

        // Now enable room reverb and send an impulse
        reverb.settings = MochyReverbSettings(enabled = true, mix = 0.8f, roomSize = 0.8f, wet = 0.8f, preDelayMs = 0f)
        reverb.flush()
        val impulseFrames = 4096
        val impulseBlock = AudioBlock(channelCount = 2, capacityFrames = impulseFrames)
        impulseBlock.samples[0] = 0.9f
        impulseBlock.samples[1] = 0.9f
        impulseBlock.reset(impulseFrames)
        reverb.process(impulseBlock)
        assertTrue(reverb.isShaping)

        var tailEnergy = 0.0
        for (f in 1200 until impulseFrames) {
            tailEnergy += abs(impulseBlock.samples[f * 2].toDouble())
        }
        assertTrue("Enabled reverb must produce non-zero decay tail (got $tailEnergy)", tailEnergy > 0.1)
    }

    @Test
    fun `8d processor pans stereo signal when enabled and bypasses when off`() {
        val eightD = MochyEightDProcessor()
        eightD.configure(sampleRate, 2)
        eightD.settings = MochyEightDSettings(enabled = false)
        eightD.flush()

        val frames = 128
        val bypass = AudioBlock(channelCount = 2, capacityFrames = frames)
        for (i in 0 until frames * 2) bypass.samples[i] = 0.25f
        bypass.reset(frames)
        eightD.process(bypass)
        assertFalse(eightD.isShaping)
        for (i in 0 until frames * 2) assertEquals(0.25f, bypass.samples[i], 0f)

        eightD.settings = MochyEightDSettings(enabled = true, rotationSpeedHz = 0.5f, depth = 1.0f)
        eightD.flush()
        val panFrames = sampleRate / 2 // 0.5 seconds = 1/4 cycle of 0.5 Hz orbit -> full pan shift
        val panBlock = AudioBlock(channelCount = 2, capacityFrames = panFrames)
        for (f in 0 until panFrames) {
            panBlock.samples[f * 2] = 0.5f
            panBlock.samples[f * 2 + 1] = 0.5f
        }
        panBlock.reset(panFrames)
        eightD.process(panBlock)
        assertTrue(eightD.isShaping)

        var maxChannelDiff = 0f
        for (f in 0 until panFrames) {
            val diff = abs(panBlock.samples[f * 2] - panBlock.samples[f * 2 + 1])
            if (diff > maxChannelDiff) maxChannelDiff = diff
        }
        assertTrue("8D panning must create L/R separation (max diff $maxChannelDiff)", maxChannelDiff > 0.2f)
    }

    @Test
    fun `dsp chain limits heavy mochy parametric boost and stays bit-exact when all off`() {
        val chain = DspChain()
        chain.configure(sampleRate, 2)
        chain.transition.open()
        chain.parametricEq.applyTuning(
            MochyParametricEq(
                preamp = 6.0,
                bands = listOf(MochyEqBand(frequency = 100.0, gain = 12.0, q = 1.0, filterType = MochyFilterType.PK)),
            ),
        )
        chain.flush()

        val frames = 1024
        val block = AudioBlock(channelCount = 2, capacityFrames = frames)
        for (f in 0 until frames) {
            val s = 0.8f * sin(2.0 * PI * 100.0 * f / sampleRate).toFloat()
            block.samples[f * 2] = s
            block.samples[f * 2 + 1] = s
        }
        block.reset(frames)
        chain.process(block)

        var peak = 0f
        for (i in 0 until frames * 2) peak = maxOf(peak, abs(block.samples[i]))
        assertTrue("DspChain limiter must catch heavy Mochy EQ boost (got $peak)", peak <= PeakLimiter.CEILING + 1e-4f)

        // When everything is off, DspChain must pass samples through bit-identically
        val cleanChain = DspChain()
        cleanChain.configure(sampleRate, 2)
        cleanChain.transition.open()
        cleanChain.flush()

        val source = FloatArray(frames * 2) { ((it % 31) - 15) * 0.05f }
        source.copyInto(block.samples)
        block.reset(frames)
        cleanChain.process(block)
        for (i in 0 until frames * 2) {
            assertEquals("Idle DspChain must be bit-exact at sample $i", source[i], block.samples[i], 0f)
        }
    }

    @Test
    fun `autoeq parser, index search, and parametric parser work cleanly`() {
        val eqText = """
            Preamp: -6.4 dB
            Filter 1: ON LSC Fc 105 Hz Gain 2.5 dB Q 0.70
            Filter 2: ON PK Fc 250 Hz Gain -3.2 dB Q 1.40
            Filter 3: OFF PK Fc 1000 Hz Gain 4.0 dB Q 1.00
        """.trimIndent()
        val parsed = MochyParametricEqParser.parseText(eqText)
        assertEquals(-6.4, parsed.preamp, 1e-6)
        assertEquals(2, parsed.bands.size)
        assertEquals(MochyFilterType.LSC, parsed.bands[0].filterType)
        assertEquals(250.0, parsed.bands[1].frequency, 1e-6)

        val indexSample = """
            - [Sony WH-1000XM5](./oratory1990/over-ear/Sony%20WH-1000XM5) by oratory1990 on GRAS 45BC-10
            - [Apple AirPods Pro 2](./crinacle/in-ear/Apple%20AirPods%20Pro%202) by crinacle on 711
        """.trimIndent()
        val models = MochyAutoEqRepository.parseIndex(indexSample)
        assertEquals(2, models.size)
        val hits = MochyAutoEqRepository.search(models, "wh1000")
        assertEquals(1, hits.size)
        assertEquals("Sony WH-1000XM5", hits.first().name)
        assertEquals(MochyHeadphoneForm.OverEar, hits.first().form)
        val iemHits = MochyAutoEqRepository.search(models, "airpods")
        assertEquals(MochyHeadphoneForm.InEar, iemHits.first().form)
    }
}
