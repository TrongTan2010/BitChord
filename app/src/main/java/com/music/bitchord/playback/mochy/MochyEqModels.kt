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
