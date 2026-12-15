package com.music.bitchord.playback.mochy

import kotlinx.serialization.Serializable

/**
 * Parametric EQ, AutoEQ, Reverb, and 8D Audio models ported from Mochy Music
 * (TrongTan2010/Mochy-Music-1 / realidkroo/Mochy-Music) for BitChord's Float32 DSP chain.
 */
@Serializable
enum class MochyFilterType {
    PK,
    LSC,
    HSC,
    LPQ,
    HPQ,
}

@Serializable
data class MochyEqBand(
    val frequency: Double,
    val gain: Double,
    val q: Double = 1.41,
    val filterType: MochyFilterType = MochyFilterType.PK,
    val enabled: Boolean = true,
)

@Serializable
data class MochyParametricEq(
    val preamp: Double,
    val bands: List<MochyEqBand>,
    val metadata: Map<String, String> = emptyMap(),
) {
    companion object {
        const val MAX_BANDS = 32
    }
}

@Serializable
enum class MochyHeadphoneForm {
    OverEar,
    InEar,
    Earbud,
}

@Serializable
data class MochyAutoEqTuning(
    val bands: Int = 10,
    val maxHz: Int = 16_000,
    val bassDb: Double = 0.0,
    val tiltDbPerOctave: Double = 0.0,
) {
    val isDefault: Boolean
        get() = bands == 10 && maxHz == 16_000 && bassDb == 0.0 && tiltDbPerOctave == 0.0

    companion object {
        val BandChoices = listOf(5, 8, 10, 15)
        val MaxHzChoices = listOf(10_000, 16_000, 20_000)
    }
}

@Serializable
data class MochyAutoEqCorrection(
    val model: String,
    val source: String,
    val rig: String? = null,
    val path: String,
    val form: MochyHeadphoneForm = MochyHeadphoneForm.OverEar,
    val tuning: MochyAutoEqTuning = MochyAutoEqTuning(),
    val filters: List<MochyEqBand>,
    val preamp: Double,
)

@Serializable
data class MochyEqPreset(
    val id: String,
    val name: String,
    val nodes: List<MochyEqBand>,
    val preamp: Double = 0.0,
)

@Serializable
data class MochyEqSettings(
    val enabled: Boolean = false,
    val nodes: List<MochyEqBand> = MochyEqPresets.flatNodes(),
    val preamp: Double = 0.0,
    val autoPreamp: Boolean = true,
    val presetId: String? = MochyEqPresets.FLAT_ID,
    val correction: MochyAutoEqCorrection? = null,
    val correctionEnabled: Boolean = true,
) {
    fun isFlat(): Boolean {
        val hasBands = nodes.any { MochyBiquad.isAudible(it) }
        val hasCorrection = correctionEnabled && correction != null && correction.filters.any { MochyBiquad.isAudible(it) }
        return !hasBands && !hasCorrection && kotlin.math.abs(preamp) < 0.05
    }
}

@Serializable
data class MochyReverbSettings(
    val enabled: Boolean = false,
    val mix: Float = 0.5f,
    val roomSize: Float = 0.55f,
    val damping: Float = 0.45f,
    val wet: Float = 0.6f,
    val dry: Float = 1f,
    val width: Float = 1f,
    val preDelayMs: Float = 12f,
    val lowCutHz: Float = 180f,
    val presetId: String? = MochyReverbPresets.Default.id,
) {
    fun withPreset(preset: MochyReverbPresets.Preset): MochyReverbSettings = copy(
        mix = preset.mix,
        roomSize = preset.roomSize,
        damping = preset.damping,
        wet = preset.wet,
        dry = 1f,
        width = preset.width,
        preDelayMs = preset.preDelayMs,
        lowCutHz = preset.lowCutHz,
        presetId = preset.id,
    )
}

object MochyReverbPresets {
    data class Preset(
        val id: String,
        val name: String,
        val mix: Float,
        val roomSize: Float,
        val damping: Float,
        val wet: Float,
        val width: Float,
        val preDelayMs: Float,
        val lowCutHz: Float,
    )

    val Default = Preset("room", "Room", 0.5f, 0.55f, 0.45f, 0.6f, 1f, 12f, 180f)

    val All = listOf(
        Default,
        Preset("studio", "Studio", 0.4f, 0.3f, 0.65f, 0.45f, 0.8f, 5f, 250f),
        Preset("bathroom", "Bathroom", 0.5f, 0.42f, 0.05f, 0.7f, 0.6f, 2f, 120f),
        Preset("plate", "Plate", 0.45f, 0.65f, 0.1f, 0.55f, 1f, 0f, 300f),
        Preset("hall", "Hall", 0.5f, 0.78f, 0.35f, 0.6f, 1f, 25f, 150f),
        Preset("cathedral", "Cathedral", 0.55f, 0.95f, 0.2f, 0.7f, 1f, 40f, 120f),
        Preset("stadium", "Stadium", 0.6f, 0.9f, 0.5f, 0.65f, 1f, 60f, 200f),
        Preset("dream", "Dreamy", 0.7f, 0.93f, 0.6f, 0.85f, 1f, 30f, 300f),
    )
}

@Serializable
data class MochyEightDSettings(
    val enabled: Boolean = false,
    val rotationSpeedHz: Float = 0.15f,
    val depth: Float = 0.85f,
) {
    fun normalized(): MochyEightDSettings = copy(
        rotationSpeedHz = rotationSpeedHz.coerceIn(0.05f, 0.5f),
        depth = depth.coerceIn(0f, 1f),
    )
}

/**
 * Interactive 2D/3D acoustic room stage positioning ported from Mochy Music 10.3.0's
 * `SeatPanAudioProcessor` + `RoomSpatialStage`.
 *
 * - [seatX]: listener seat from far left (`-1f`) to far right (`+1f`) facing the stage speakers
 * - [depth]: listener distance from back of room (`-1f`) to front row (`+1f`)
 * - [headShadow]: intensity (`0f..1f`) of the far-ear acoustic head-shadow low-pass filter
 */
@Serializable
data class MochySpatialStageSettings(
    val enabled: Boolean = false,
    val seatX: Float = 0f,
    val depth: Float = 0.25f,
    val headShadow: Float = 0.8f,
    val presetId: String? = MochySpatialStagePresets.Default.id,
) {
    fun normalized(): MochySpatialStageSettings = copy(
        seatX = seatX.coerceIn(-1f, 1f),
        depth = depth.coerceIn(-1f, 1f),
        headShadow = headShadow.coerceIn(0f, 1f),
    )

    fun withPreset(preset: MochySpatialStagePresets.Preset): MochySpatialStageSettings = copy(
        seatX = preset.seatX,
        depth = preset.depth,
        headShadow = preset.headShadow,
        presetId = preset.id,
    )
}

object MochySpatialStagePresets {
    data class Preset(
        val id: String,
        val name: String,
        val seatX: Float,
        val depth: Float,
        val headShadow: Float,
    )

    val Default = Preset("center", "Center", 0f, 0.25f, 0.8f)

    val All = listOf(
        Default,
        Preset("front_row", "Front Row", 0f, 0.92f, 0.65f),
        Preset("studio_desk", "Studio Desk", 0f, 0.55f, 0.50f),
        Preset("back_hall", "Back Hall", 0f, -0.82f, 0.95f),
        Preset("left_balcony", "Left Wing", -0.68f, -0.25f, 0.85f),
        Preset("right_balcony", "Right Wing", 0.68f, -0.25f, 0.85f),
    )
}

@Serializable
data class MochyAudioFxSettings(
    // Bass Boost & Sub-Bass Exciter
    val bassBoostEnabled: Boolean = false,
    val bassBoostDb: Float = 4.5f,
    val bassBoostFreqHz: Float = 85f,
    val bassPunch: Float = 0.25f,
    // Vocal Clarity & Air
    val vocalClarityEnabled: Boolean = false,
    val vocalFocus: Float = 0.5f,
    val vocalAir: Float = 0.35f,
    // Stereo Widener / Soundstage & Mono
    val stereoWidthEnabled: Boolean = false,
    val stereoWidth: Float = 1.35f,
    val bassMonoLock: Boolean = true,
    val monoOutput: Boolean = false,
    // Headphone Crossfeed (BS2B style)
    val crossfeedEnabled: Boolean = false,
    val crossfeedPreset: String = "natural",
    val crossfeedStrength: Float = 0.5f,
    // Tube / Analog Warmth
    val tubeWarmthEnabled: Boolean = false,
    val tubeDrive: Float = 0.4f,
    val tubeMix: Float = 0.65f,
    // Dynamic Range Compressor / Night Mode
    val compressorEnabled: Boolean = false,
    val compressorPreset: String = "night",
    val compressorAmount: Float = 0.55f,
    // Stereo Echo / Ping-Pong Delay
    val echoEnabled: Boolean = false,
    val echoDelayMs: Float = 260f,
    val echoFeedback: Float = 0.32f,
    val echoMix: Float = 0.25f,
    val echoPingPong: Boolean = true,
) {
    fun hasAnyEnabled(): Boolean =
        bassBoostEnabled ||
            vocalClarityEnabled ||
            stereoWidthEnabled ||
            monoOutput ||
            crossfeedEnabled ||
            tubeWarmthEnabled ||
            compressorEnabled ||
            echoEnabled

    fun activeCount(): Int {
        var n = 0
        if (bassBoostEnabled) n++
        if (vocalClarityEnabled) n++
        if (stereoWidthEnabled || monoOutput) n++
        if (crossfeedEnabled) n++
        if (tubeWarmthEnabled) n++
        if (compressorEnabled) n++
        if (echoEnabled) n++
        return n
    }

    fun normalized(): MochyAudioFxSettings = copy(
        bassBoostDb = bassBoostDb.coerceIn(0f, 12f),
        bassBoostFreqHz = bassBoostFreqHz.coerceIn(40f, 150f),
        bassPunch = bassPunch.coerceIn(0f, 1f),
        vocalFocus = vocalFocus.coerceIn(0f, 1f),
        vocalAir = vocalAir.coerceIn(0f, 1f),
        stereoWidth = stereoWidth.coerceIn(0f, 2f),
        crossfeedPreset = crossfeedPreset.takeIf { it in setOf("natural", "studio", "warm") } ?: "natural",
        crossfeedStrength = crossfeedStrength.coerceIn(0f, 1f),
        tubeDrive = tubeDrive.coerceIn(0f, 1f),
        tubeMix = tubeMix.coerceIn(0f, 1f),
        compressorPreset = compressorPreset.takeIf { it in setOf("gentle", "night", "punchy") } ?: "night",
        compressorAmount = compressorAmount.coerceIn(0f, 1f),
        echoDelayMs = echoDelayMs.coerceIn(60f, 600f),
        echoFeedback = echoFeedback.coerceIn(0f, 0.75f),
        echoMix = echoMix.coerceIn(0f, 0.8f),
    )
}

/** One-tap Audio FX scenes configuring the full FX suite cleanly. */
object MochyFxVibes {
    data class Vibe(
        val id: String,
        val fx: MochyAudioFxSettings,
        val reverb: MochyReverbSettings,
        val eightD: MochyEightDSettings,
        val spatialStage: MochySpatialStageSettings = MochySpatialStageSettings(),
    )

    val All = listOf(
        Vibe(
            id = "off",
            fx = MochyAudioFxSettings(),
            reverb = MochyReverbSettings(enabled = false),
            eightD = MochyEightDSettings(enabled = false),
        ),
        Vibe(
            id = "club_bass",
            fx = MochyAudioFxSettings(
                bassBoostEnabled = true,
                bassBoostDb = 6.5f,
                bassBoostFreqHz = 80f,
                bassPunch = 0.45f,
                stereoWidthEnabled = true,
                stereoWidth = 1.25f,
                bassMonoLock = true,
                compressorEnabled = true,
                compressorPreset = "punchy",
                compressorAmount = 0.4f,
            ),
            reverb = MochyReverbSettings(enabled = false),
            eightD = MochyEightDSettings(enabled = false),
        ),
        Vibe(
            id = "concert",
            fx = MochyAudioFxSettings(
                stereoWidthEnabled = true,
                stereoWidth = 1.45f,
                bassMonoLock = true,
                vocalClarityEnabled = true,
                vocalFocus = 0.35f,
                vocalAir = 0.4f,
            ),
            reverb = MochyReverbSettings(enabled = true).withPreset(
                MochyReverbPresets.All.first { it.id == "hall" },
            ).copy(mix = 0.38f),
            eightD = MochyEightDSettings(enabled = false),
        ),
        Vibe(
            id = "warm_vinyl",
            fx = MochyAudioFxSettings(
                tubeWarmthEnabled = true,
                tubeDrive = 0.48f,
                tubeMix = 0.7f,
                crossfeedEnabled = true,
                crossfeedPreset = "warm",
                crossfeedStrength = 0.45f,
                bassBoostEnabled = true,
                bassBoostDb = 2.5f,
                bassBoostFreqHz = 95f,
                bassPunch = 0.2f,
            ),
            reverb = MochyReverbSettings(enabled = true).withPreset(
                MochyReverbPresets.All.first { it.id == "room" },
            ).copy(mix = 0.22f),
            eightD = MochyEightDSettings(enabled = false),
        ),
        Vibe(
            id = "vocal_studio",
            fx = MochyAudioFxSettings(
                vocalClarityEnabled = true,
                vocalFocus = 0.65f,
                vocalAir = 0.5f,
                crossfeedEnabled = true,
                crossfeedPreset = "studio",
                crossfeedStrength = 0.5f,
                compressorEnabled = true,
                compressorPreset = "gentle",
                compressorAmount = 0.35f,
            ),
            reverb = MochyReverbSettings(enabled = true).withPreset(
                MochyReverbPresets.All.first { it.id == "studio" },
            ).copy(mix = 0.2f),
            eightD = MochyEightDSettings(enabled = false),
        ),
        Vibe(
            id = "night",
            fx = MochyAudioFxSettings(
                compressorEnabled = true,
                compressorPreset = "night",
                compressorAmount = 0.72f,
                crossfeedEnabled = true,
                crossfeedPreset = "natural",
                crossfeedStrength = 0.55f,
                tubeWarmthEnabled = true,
                tubeDrive = 0.25f,
                tubeMix = 0.45f,
            ),
            reverb = MochyReverbSettings(enabled = false),
            eightD = MochyEightDSettings(enabled = false),
        ),
        Vibe(
            id = "dream_8d",
            fx = MochyAudioFxSettings(
                stereoWidthEnabled = true,
                stereoWidth = 1.5f,
                bassMonoLock = true,
                echoEnabled = true,
                echoDelayMs = 310f,
                echoFeedback = 0.28f,
                echoMix = 0.2f,
                echoPingPong = true,
            ),
            reverb = MochyReverbSettings(enabled = true).withPreset(
                MochyReverbPresets.All.first { it.id == "dream" },
            ).copy(mix = 0.42f),
            eightD = MochyEightDSettings(enabled = true, rotationSpeedHz = 0.14f, depth = 0.85f),
        ),
    )
}

/** Built-in 10-band curves from Mochy Music. */
object MochyEqPresets {
    const val FLAT_ID = "flat"

    val Frequencies = doubleArrayOf(31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
    private const val OCTAVE_Q = 1.41

    class Preset(val id: String, val name: String, val gains: DoubleArray) {
        val nodes: List<MochyEqBand> get() = nodesFor(gains)
    }

    fun nodesFor(gains: DoubleArray): List<MochyEqBand> = Frequencies.mapIndexed { i, f ->
        MochyEqBand(frequency = f, gain = gains.getOrElse(i) { 0.0 }, q = OCTAVE_Q, filterType = MochyFilterType.PK)
    }

    fun flatNodes(): List<MochyEqBand> = nodesFor(DoubleArray(Frequencies.size))

    val BuiltIn = listOf(
        Preset(FLAT_ID, "Flat", doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)),
        Preset("acoustic", "Acoustic", doubleArrayOf(4.5, 4.5, 3.5, 1.0, 1.5, 1.5, 3.0, 3.5, 3.0, 1.5)),
        Preset("bass_boost", "Bass Booster", doubleArrayOf(5.5, 4.5, 3.5, 2.5, 1.2, 0.0, 0.0, 0.0, 0.0, 0.0)),
        Preset("bass_cut", "Bass Reducer", doubleArrayOf(-5.5, -4.5, -3.5, -2.5, -1.2, 0.0, 0.0, 0.0, 0.0, 0.0)),
        Preset("classical", "Classical", doubleArrayOf(4.5, 3.5, 3.0, 2.5, -1.5, -1.5, 0.0, 2.0, 3.0, 3.5)),
        Preset("dance", "Dance", doubleArrayOf(3.5, 6.5, 5.0, 0.0, 2.0, 3.5, 5.0, 4.5, 3.5, 0.0)),
        Preset("deep", "Deep", doubleArrayOf(5.0, 3.5, 1.5, 1.0, 3.0, 2.5, 1.5, -2.0, -3.5, -4.5)),
        Preset("electronic", "Electronic", doubleArrayOf(4.5, 4.0, 1.5, 0.0, -2.0, 2.0, 1.0, 1.5, 4.5, 5.0)),
        Preset("hiphop", "Hip-Hop", doubleArrayOf(5.0, 4.0, 1.5, 3.0, -1.0, -1.0, 1.5, -0.5, 2.0, 3.0)),
        Preset("jazz", "Jazz", doubleArrayOf(4.0, 3.0, 1.5, 2.0, -1.5, -1.5, 0.0, 1.5, 3.0, 3.5)),
        Preset("loudness", "Loudness", doubleArrayOf(6.0, 4.0, 0.0, 0.0, -2.0, 0.0, -1.0, -5.0, 5.0, 1.0)),
        Preset("lounge", "Lounge", doubleArrayOf(-3.0, -1.5, -0.5, 1.5, 4.0, 2.5, 0.0, -1.5, 2.0, 1.0)),
        Preset("piano", "Piano", doubleArrayOf(3.0, 2.0, 0.0, 2.5, 3.0, 1.5, 3.5, 4.5, 3.0, 3.5)),
        Preset("pop", "Pop", doubleArrayOf(-1.5, -1.0, 0.0, 2.0, 4.0, 4.0, 2.0, 0.0, -1.0, -1.5)),
        Preset("rnb", "R&B", doubleArrayOf(2.5, 7.0, 5.5, 1.5, -2.5, -1.5, 2.5, 3.0, 3.0, 3.5)),
        Preset("rock", "Rock", doubleArrayOf(5.0, 4.0, 3.0, 1.5, -0.5, -1.0, 0.5, 2.5, 3.5, 4.5)),
        Preset("small_speakers", "Small Speakers", doubleArrayOf(5.5, 4.0, 3.5, 2.5, 1.0, 0.0, -1.0, -2.0, -3.5, -4.0)),
        Preset("spoken", "Spoken Word", doubleArrayOf(-3.5, -0.5, 0.0, 0.5, 3.5, 4.5, 5.0, 4.0, 2.5, 0.0)),
        Preset("treble_boost", "Treble Booster", doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 2.5, 3.5, 4.5, 5.5)),
        Preset("treble_cut", "Treble Reducer", doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0, -1.0, -2.5, -3.5, -4.5, -5.5)),
        Preset("vocal", "Vocal Booster", doubleArrayOf(-1.5, -3.0, -3.0, 1.5, 3.5, 3.5, 3.0, 1.5, 0.0, -1.5)),
    )
}
