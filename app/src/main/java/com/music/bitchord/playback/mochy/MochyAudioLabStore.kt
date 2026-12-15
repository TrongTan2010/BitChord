package com.music.bitchord.playback.mochy

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.EqualizerMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.max

sealed interface AutoEqIndexState {
    data object Idle : AutoEqIndexState
    data object Loading : AutoEqIndexState
    data class Ready(val models: List<MochyAutoEqModel>) : AutoEqIndexState
    data class Failed(val message: String) : AutoEqIndexState
}

/**
 * Central persisted store for Mochy Music's Sound Tuner (Parametric EQ, 10-band Sweep,
 * AutoEQ headphone correction, Custom Presets, Freeverb Reverb, and 8D Audio).
 */
object MochyAudioLabStore {
    private const val TAG = "MochyAudioLab"
    const val MAX_NODES = 15

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var prefs: SharedPreferences? = null
    private var autoEqRepo: MochyAutoEqRepository? = null
    private var saveJob: Job? = null
    private var fitJob: Job? = null

    private val headroomCurve = MochyResponseCurve(MochyResponseCurve.logSpaced(160))
    private val boostRoom = headroomCurve.frequencies.map(MochyBiquad::boostRoomDb).toDoubleArray()

    private val _eq = MutableStateFlow(MochyEqSettings())
    val eq: StateFlow<MochyEqSettings> = _eq.asStateFlow()

    private val _presets = MutableStateFlow<List<MochyEqPreset>>(emptyList())
    val presets: StateFlow<List<MochyEqPreset>> = _presets.asStateFlow()

    private val _reverb = MutableStateFlow(MochyReverbSettings())
    val reverb: StateFlow<MochyReverbSettings> = _reverb.asStateFlow()

    private val _eightD = MutableStateFlow(MochyEightDSettings())
    val eightD: StateFlow<MochyEightDSettings> = _eightD.asStateFlow()

    private val _audioFx = MutableStateFlow(MochyAudioFxSettings())
    val audioFx: StateFlow<MochyAudioFxSettings> = _audioFx.asStateFlow()

    private val _spatialStage = MutableStateFlow(MochySpatialStageSettings())
    val spatialStage: StateFlow<MochySpatialStageSettings> = _spatialStage.asStateFlow()

    // AutoEQ browser & measurement state
    private val _autoEqIndex = MutableStateFlow<AutoEqIndexState>(AutoEqIndexState.Idle)
    val autoEqIndex: StateFlow<AutoEqIndexState> = _autoEqIndex.asStateFlow()

    private val _autoEqMeasurement = MutableStateFlow<MochyAutoEqMeasurement?>(null)
    val autoEqMeasurement: StateFlow<MochyAutoEqMeasurement?> = _autoEqMeasurement.asStateFlow()

    private val _autoEqBusy = MutableStateFlow<String?>(null)
    val autoEqBusy: StateFlow<String?> = _autoEqBusy.asStateFlow()

    private val _autoEqError = MutableStateFlow<String?>(null)
    val autoEqError: StateFlow<String?> = _autoEqError.asStateFlow()

    fun init(context: Context) {
        val appContext = context.applicationContext
        val p = appContext.getSharedPreferences("mochy_audio_lab", Context.MODE_PRIVATE)
        prefs = p
        autoEqRepo = MochyAutoEqRepository(appContext)

        val loadedEq = load<MochyEqSettings>(p, "eq") ?: MochyEqSettings(enabled = AppSettings.equalizerEnabled.value)
        _eq.value = loadedEq.copy(enabled = AppSettings.equalizerEnabled.value)
        _presets.value = load<List<MochyEqPreset>>(p, "presets") ?: emptyList()
        _reverb.value = load<MochyReverbSettings>(p, "reverb") ?: MochyReverbSettings()
        _eightD.value = (load<MochyEightDSettings>(p, "eight_d") ?: MochyEightDSettings()).normalized()
        _audioFx.value = (load<MochyAudioFxSettings>(p, "audio_fx") ?: MochyAudioFxSettings()).normalized()
        _spatialStage.value = (load<MochySpatialStageSettings>(p, "spatial_stage") ?: MochySpatialStageSettings()).normalized()
    }

    fun setEqualizerEnabled(enabled: Boolean) {
        _eq.update { it.copy(enabled = enabled) }
        AppSettings.setEqualizerEnabled(enabled)
        scheduleSave()
    }

    fun syncEnabledFromAppSettings(enabled: Boolean) {
        if (_eq.value.enabled != enabled) {
            _eq.update { it.copy(enabled = enabled) }
            scheduleSave()
        }
    }

    fun applyPreset(id: String) {
        val custom = _presets.value.firstOrNull { it.id == id }
        val builtIn = MochyEqPresets.BuiltIn.firstOrNull { it.id == id }
        val nodes = custom?.nodes ?: builtIn?.nodes ?: return
        val preamp = custom?.preamp ?: 0.0
        AppSettings.setEqualizerMode(EqualizerMode.MANUAL)
        _eq.update { it.copy(nodes = nodes, preamp = preamp, presetId = id) }
        scheduleSave()
    }

    fun resetCurve() {
        AppSettings.setEqualizerMode(EqualizerMode.MANUAL)
        _eq.update { it.copy(nodes = MochyEqPresets.flatNodes(), preamp = 0.0, presetId = MochyEqPresets.FLAT_ID) }
        scheduleSave()
    }

    fun updateNode(index: Int, transform: (MochyEqBand) -> MochyEqBand) {
        AppSettings.setEqualizerMode(EqualizerMode.MANUAL)
        editCurve { s ->
            if (index !in s.nodes.indices) return@editCurve s
            val updated = s.nodes.toMutableList()
            val next = transform(updated[index]).let { b ->
                b.copy(
                    frequency = b.frequency.coerceIn(20.0, 20_000.0),
                    gain = b.gain.coerceIn(-MochyBiquad.MAX_GAIN_DB, MochyBiquad.MAX_GAIN_DB),
                    q = b.q.coerceIn(0.1, 10.0),
                )
            }
            updated[index] = next
            s.copy(nodes = updated)
        }
    }

    fun addNode(frequency: Double, gain: Double): Int {
        AppSettings.setEqualizerMode(EqualizerMode.MANUAL)
        val current = _eq.value
        if (current.nodes.size >= MAX_NODES) return -1
        val band = MochyEqBand(
            frequency = frequency.coerceIn(20.0, 20_000.0),
            gain = gain.coerceIn(-MochyBiquad.MAX_GAIN_DB, MochyBiquad.MAX_GAIN_DB),
            q = 1.41,
            filterType = MochyFilterType.PK,
            enabled = true,
        )
        val nextIndex = current.nodes.size
        editCurve { s -> s.copy(nodes = s.nodes + band) }
        return nextIndex
    }

    fun removeNode(index: Int) {
        AppSettings.setEqualizerMode(EqualizerMode.MANUAL)
        editCurve { s ->
            if (s.nodes.size <= 1 || index !in s.nodes.indices) s
            else s.copy(nodes = s.nodes.filterIndexed { i, _ -> i != index })
        }
    }

    fun setPreamp(db: Double) {
        val clamped = db.coerceIn(-12.0, 6.0)
        _eq.update { it.copy(preamp = clamped) }
        saveIntoSelectedPreset()
        scheduleSave()
    }

    fun setAutoPreamp(enabled: Boolean) {
        _eq.update { it.copy(autoPreamp = enabled) }
        scheduleSave()
    }

    fun savePreset(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val current = _eq.value
        val preset = MochyEqPreset(
            id = "user_${System.currentTimeMillis()}",
            name = trimmed,
            nodes = current.nodes,
            preamp = current.preamp,
        )
        _presets.update { it + preset }
        _eq.update { it.copy(presetId = preset.id) }
        scheduleSave()
    }

    fun renamePreset(id: String, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        _presets.update { list -> list.map { if (it.id == id) it.copy(name = trimmed) else it } }
        scheduleSave()
    }

    fun deletePreset(id: String) {
        _presets.update { list -> list.filterNot { it.id == id } }
        if (_eq.value.presetId == id) {
            _eq.update { it.copy(presetId = null) }
        }
        scheduleSave()
    }

    // ---- AutoEQ ------------------------------------------------------------

    fun openAutoEq() {
        if (_autoEqIndex.value is AutoEqIndexState.Idle) {
            loadAutoEqIndex(refresh = false)
        }
        val active = _eq.value.correction
        if (active != null && _autoEqMeasurement.value?.entry?.path != active.path) {
            val entry = MochyAutoEqEntry(
                name = active.model,
                source = active.source,
                rig = active.rig,
                path = active.path,
                form = active.form,
            )
            scope.launch {
                val repo = autoEqRepo ?: return@launch
                runCatching { repo.measurement(entry) }
                    .onSuccess { _autoEqMeasurement.value = it }
            }
        }
    }

    fun loadAutoEqIndex(refresh: Boolean = false) {
        val repo = autoEqRepo ?: return
        scope.launch {
            _autoEqIndex.value = AutoEqIndexState.Loading
            runCatching { repo.models(refresh = refresh) }
                .onSuccess { _autoEqIndex.value = AutoEqIndexState.Ready(it) }
                .onFailure { e ->
                    _autoEqIndex.value = AutoEqIndexState.Failed(e.message ?: "Failed to load AutoEQ database")
                }
        }
    }

    fun selectAutoEqEntry(entry: MochyAutoEqEntry) {
        val repo = autoEqRepo ?: return
        scope.launch {
            _autoEqError.value = null
            _autoEqBusy.value = entry.path
            runCatching {
                val m = repo.measurement(entry)
                val tuning = MochyAutoEqTuning()
                val fitted = withContext(Dispatchers.Default) {
                    MochyAutoEqFitter.correction(m, tuning)
                }
                m to fitted
            }.onSuccess { (m, fitted) ->
                _autoEqMeasurement.value = m
                val correction = MochyAutoEqCorrection(
                    model = entry.name,
                    source = entry.source,
                    rig = entry.rig,
                    path = entry.path,
                    form = entry.form,
                    tuning = MochyAutoEqTuning(),
                    filters = fitted.bands,
                    preamp = fitted.preamp,
                )
                _eq.update { it.copy(correction = correction, correctionEnabled = true) }
                if (!AppSettings.equalizerEnabled.value) {
                    setEqualizerEnabled(true)
                } else {
                    scheduleSave()
                }
            }.onFailure { e ->
                _autoEqError.value = e.message ?: "Could not download headphone profile"
            }
            _autoEqBusy.value = null
        }
    }

    fun setCorrectionEnabled(enabled: Boolean) {
        _eq.update { it.copy(correctionEnabled = enabled) }
        scheduleSave()
    }

    fun clearCorrection() {
        _eq.update { it.copy(correction = null) }
        _autoEqMeasurement.value = null
        scheduleSave()
    }

    fun tuneAutoEq(transform: (MochyAutoEqTuning) -> MochyAutoEqTuning) {
        val current = _eq.value.correction ?: return
        val m = _autoEqMeasurement.value ?: return
        if (m.entry.path != current.path) return
        val nextTuning = transform(current.tuning)
        if (nextTuning == current.tuning) return
        _eq.update { it.copy(correction = current.copy(tuning = nextTuning)) }
        fitJob?.cancel()
        fitJob = scope.launch {
            delay(180)
            _autoEqBusy.value = "fit"
            runCatching {
                withContext(Dispatchers.Default) {
                    MochyAutoEqFitter.correction(m, nextTuning)
                }
            }.onSuccess { fitted ->
                _eq.update { s ->
                    val c = s.correction ?: return@update s
                    if (c.path != current.path) return@update s
                    s.copy(correction = c.copy(tuning = nextTuning, filters = fitted.bands, preamp = fitted.preamp))
                }
                scheduleSave()
            }.onFailure { e ->
                _autoEqError.value = e.message
            }
            if (_autoEqBusy.value == "fit") _autoEqBusy.value = null
        }
    }

    // ---- Audio FX (Studio FX Rack, Reverb & 8D) ---------------------------

    fun updateReverb(transform: (MochyReverbSettings) -> MochyReverbSettings) {
        _reverb.update(transform)
        scheduleSave()
    }

    fun updateEightD(transform: (MochyEightDSettings) -> MochyEightDSettings) {
        _eightD.update { transform(it).normalized() }
        scheduleSave()
    }

    fun updateAudioFx(transform: (MochyAudioFxSettings) -> MochyAudioFxSettings) {
        _audioFx.update { transform(it).normalized() }
        scheduleSave()
    }

    fun updateSpatialStage(transform: (MochySpatialStageSettings) -> MochySpatialStageSettings) {
        _spatialStage.update { transform(it).normalized() }
        scheduleSave()
    }

    fun applySpatialStagePreset(presetId: String) {
        val preset = MochySpatialStagePresets.All.firstOrNull { it.id == presetId } ?: return
        _spatialStage.update { it.withPreset(preset).copy(enabled = true).normalized() }
        scheduleSave()
    }

    fun applyFxVibe(vibeId: String) {
        val vibe = MochyFxVibes.All.firstOrNull { it.id == vibeId } ?: return
        _audioFx.value = vibe.fx.normalized()
        _reverb.value = vibe.reverb
        _eightD.value = vibe.eightD.normalized()
        _spatialStage.value = vibe.spatialStage.normalized()
        scheduleSave()
    }

    fun resetAllFx() {
        applyFxVibe("off")
    }

    // ---- DSP Design Builder -----------------------------------------------

    fun autoHeadroom(settings: MochyEqSettings = _eq.value, includeUserCurve: Boolean = true): Double =
        synchronized(headroomCurve) {
            val bands = audibleBands(settings, includeUserCurve)
            if (bands.isEmpty()) return 0.0
            val response = headroomCurve.response(bands)
            var over = 0.0
            for (i in response.indices) over = max(over, response[i] - boostRoom[i])
            -over
        }

    /**
     * Builds the active parametric EQ + AutoEQ filter list for [MochyParametricEqProcessor].
     * When BitChord's Tone Pad ([EqualizerMode.DYNAMIC]) is active, only AutoEQ correction
     * runs here (user curve is driven by BitChord's SVF Tone Pad).
     */
    fun buildDesign(
        settings: MochyEqSettings = _eq.value,
        includeUserCurve: Boolean = true,
    ): MochyParametricEq? {
        if (!settings.enabled) return null
        val bands = audibleBands(settings, includeUserCurve)
        val correctionOn = settings.correctionEnabled && settings.correction != null
        val headroom = when {
            settings.autoPreamp -> autoHeadroom(settings, includeUserCurve)
            correctionOn -> settings.correction!!.preamp
            else -> 0.0
        }
        val manualPreamp = if (includeUserCurve) settings.preamp else 0.0
        val preamp = manualPreamp + headroom
        if (bands.isEmpty() && abs(preamp) < 0.01) return null
        return MochyParametricEq(preamp = preamp, bands = bands)
    }

    fun activeSummaryLabel(): String? {
        val s = _eq.value
        if (!s.enabled) return null
        val curveName = s.presetId?.let { id ->
            MochyEqPresets.BuiltIn.firstOrNull { it.id == id }?.name
                ?: _presets.value.firstOrNull { it.id == id }?.name
        } ?: "Custom"
        val hp = s.correction?.takeIf { s.correctionEnabled }?.model
        return when {
            hp != null && s.presetId == MochyEqPresets.FLAT_ID -> hp
            hp != null -> "$curveName + $hp"
            else -> curveName
        }
    }

    private fun audibleBands(settings: MochyEqSettings, includeUserCurve: Boolean): List<MochyEqBand> {
        val own = if (includeUserCurve) settings.nodes.filter(MochyBiquad::isAudible) else emptyList()
        val correction = if (settings.correctionEnabled) settings.correction?.filters.orEmpty() else emptyList()
        return own + correction.filter(MochyBiquad::isAudible)
    }

    private fun editCurve(transform: (MochyEqSettings) -> MochyEqSettings) {
        _eq.update { s ->
            val next = transform(s)
            if (next == s) s
            else next.copy(presetId = s.presetId?.takeIf { id -> _presets.value.any { it.id == id } })
        }
        saveIntoSelectedPreset()
        scheduleSave()
    }

    private fun saveIntoSelectedPreset() {
        val current = _eq.value
        val id = current.presetId ?: return
        _presets.update { list ->
            list.map { if (it.id == id) it.copy(nodes = current.nodes, preamp = current.preamp) else it }
        }
    }

    private fun scheduleSave() {
        val p = prefs ?: return
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(350)
            p.edit()
                .putString("eq", json.encodeToString(MochyEqSettings.serializer(), _eq.value))
                .putString("presets", json.encodeToString(ListSerializer(MochyEqPreset.serializer()), _presets.value))
                .putString("reverb", json.encodeToString(MochyReverbSettings.serializer(), _reverb.value))
                .putString("eight_d", json.encodeToString(MochyEightDSettings.serializer(), _eightD.value))
                .putString("audio_fx", json.encodeToString(MochyAudioFxSettings.serializer(), _audioFx.value))
                .putString("spatial_stage", json.encodeToString(MochySpatialStageSettings.serializer(), _spatialStage.value))
                .apply()
        }
    }

    private inline fun <reified T> load(p: SharedPreferences, key: String): T? =
        p.getString(key, null)?.let {
            runCatching { json.decodeFromString<T>(it) }
                .onFailure { e -> Log.w(TAG, "Couldn't read saved $key", e) }
                .getOrNull()
        }
}
