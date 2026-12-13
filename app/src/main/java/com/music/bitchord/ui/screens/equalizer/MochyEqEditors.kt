package com.music.bitchord.ui.screens.equalizer

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.R
import com.music.bitchord.playback.mochy.MochyAudioLabStore
import com.music.bitchord.playback.mochy.MochyAudioTap
import com.music.bitchord.playback.mochy.MochyEqBand
import com.music.bitchord.playback.mochy.MochyEqPreset
import com.music.bitchord.playback.mochy.MochyEqPresets
import com.music.bitchord.playback.mochy.MochyEqSettings
import com.music.bitchord.playback.mochy.MochyFilterType
import com.music.bitchord.playback.mochy.MochyResponseCurve
import com.music.bitchord.playback.mochy.MochySpectrumAnalyzer
import com.music.bitchord.ui.components.IosSwitch
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Interactive Parametric EQ Graph, 10-Band Sweep Sliders, Presets bar, and
 * Preamp / Auto-Preamp controls ported from Mochy Music (TrongTan2010/Mochy-Music-1).
 */
internal object MochyLabPalette {
    val Stage = Color(0xFF0E0E12)
    val StageLine = Color.White.copy(alpha = 0.08f)
    val CardBg = Color(0xFF1A1A20)
    val ChipBg = Color(0xFF25252C)
    val Secondary = Color(0xFF9A9AA4)
    val Faint = Color(0xFF666670)

    val Nodes = listOf(
        Color(0xFFF28BA8), Color(0xFFF2A46B), Color(0xFFF2D46B), Color(0xFF8FD98B),
        Color(0xFF6BD9C4), Color(0xFF6BBAF2), Color(0xFF8C9EF2), Color(0xFFB98CF2),
        Color(0xFFE08CF2), Color(0xFFF26B6B),
    )

    fun node(index: Int): Color = Nodes[index.mod(Nodes.size)]
}

internal const val MOCHY_GRAPH_RANGE_DB = 12.0
private const val MIN_LOG_HZ = 1.30103 // log10(20)
private const val MAX_LOG_HZ = 4.30103 // log10(20000)
internal val MochyGraphFrequencies: DoubleArray = MochyResponseCurve.logSpaced(200)
private val MochySpectrumBands = MochyResponseCurve.logSpaced(48, 24.0, 18_000.0)
private val GridFrequencies = listOf(20.0, 50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0, 10_000.0, 20_000.0)
private val GridLabels = listOf("20", "50", "100", "200", "500", "1k", "2k", "5k", "10k", "20k")

internal class EqPlot(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val rangeDb: Double = MOCHY_GRAPH_RANGE_DB,
) {
    fun x(f: Double): Float = left + ((log10(f.coerceIn(20.0, 20_000.0)) - MIN_LOG_HZ) / (MAX_LOG_HZ - MIN_LOG_HZ)).toFloat() * (right - left)
    fun frequencyAt(x: Float): Double = 10.0.pow(MIN_LOG_HZ + ((x - left) / (right - left)).coerceIn(0f, 1f) * (MAX_LOG_HZ - MIN_LOG_HZ))
    fun y(db: Double): Float = top + ((rangeDb - db) / (2.0 * rangeDb)).toFloat() * (bottom - top)
    fun gainAt(y: Float): Double = rangeDb - ((y - top) / (bottom - top)).coerceIn(0f, 1f) * 2.0 * rangeDb
}

internal fun mochyFrequencyLabel(hz: Double): String = when {
    hz >= 10_000.0 -> "${(hz / 1000.0).roundToInt()}kHz"
    hz >= 1000.0 -> {
        val k = hz / 1000.0
        if (abs(k - k.roundToInt()) < 0.05) "${k.roundToInt()}kHz"
        else String.format(Locale.US, "%.1fkHz", k)
    }
    else -> "${hz.roundToInt()}Hz"
}

internal fun mochyGainLabel(db: Double): String = when {
    abs(db) < 0.05 -> "0.0 dB"
    db > 0 -> String.format(Locale.US, "+%.1f dB", db)
    else -> String.format(Locale.US, "%.1f dB", db)
}

private fun MochyEqBand.nodeGain(): Double = when (filterType) {
    MochyFilterType.LPQ, MochyFilterType.HPQ -> 0.0
    else -> gain
}

@StringRes
internal fun mochyFilterTypeRes(type: MochyFilterType): Int = when (type) {
    MochyFilterType.PK -> R.string.mochy_eq_filter_peak
    MochyFilterType.LSC -> R.string.mochy_eq_filter_low_shelf
    MochyFilterType.HSC -> R.string.mochy_eq_filter_high_shelf
    MochyFilterType.LPQ -> R.string.mochy_eq_filter_low_pass
    MochyFilterType.HPQ -> R.string.mochy_eq_filter_high_pass
}

@StringRes
internal fun mochyBuiltInPresetRes(id: String): Int? = when (id) {
    "flat" -> R.string.eq_preset_flat
    "acoustic" -> R.string.eq_preset_acoustic
    "bass_boost" -> R.string.eq_preset_bass_boost
    "bass_cut" -> R.string.eq_preset_bass_cut
    "classical" -> R.string.eq_preset_classical
    "dance" -> R.string.mochy_eq_preset_dance
    "deep" -> R.string.mochy_eq_preset_deep
    "electronic" -> R.string.eq_preset_electronic
    "hiphop" -> R.string.eq_preset_hip_hop
    "jazz" -> R.string.eq_preset_jazz
    "loudness" -> R.string.eq_preset_loudness
    "lounge" -> R.string.mochy_eq_preset_lounge
    "piano" -> R.string.mochy_eq_preset_piano
    "pop" -> R.string.mochy_eq_preset_pop
    "rnb" -> R.string.mochy_eq_preset_rnb
    "rock" -> R.string.eq_preset_rock
    "small_speakers" -> R.string.eq_preset_small_speakers
    "spoken" -> R.string.eq_preset_spoken_word
    "treble_boost" -> R.string.eq_preset_treble_boost
    "treble_cut" -> R.string.eq_preset_treble_cut
    "vocal" -> R.string.eq_preset_vocal
    else -> null
}

@Composable
internal fun mochyBuiltInPresetLabel(preset: MochyEqPresets.Preset): String =
    mochyBuiltInPresetRes(preset.id)?.let { stringResource(it) } ?: preset.name

@Composable
internal fun MochyLabCard(
    modifier: Modifier = Modifier,
    padding: androidx.compose.ui.unit.Dp = 14.dp,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    val bg = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.78f)
    val border = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .border(1.dp, border, shape)
            .padding(padding),
        content = content,
    )
}

@Composable
internal fun MochySectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title.uppercase(Locale.getDefault()),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = actions,
        )
    }
}

@Composable
internal fun MochyCompactAction(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.85f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MochyChipBar(
    chips: List<Triple<String, String, Color?>>,
    selectedKey: String,
    enabled: Boolean = true,
    onSelect: (String) -> Unit,
    onLongPress: ((String) -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val haptics = rememberHaptics()
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(chips, key = { it.first }) { (key, label, dot) ->
            val selected = key == selectedKey
            val bg by animateColorAsState(
                targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.85f),
                animationSpec = tween(160),
                label = "mochyChipBg",
            )
            val fg by animateColorAsState(
                targetValue = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                animationSpec = tween(160),
                label = "mochyChipFg",
            )
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(bg)
                    .combinedClickable(
                        enabled = enabled,
                        onClick = {
                            haptics.play(Haptic.Select)
                            onSelect(key)
                        },
                        onLongClick = if (onLongPress != null) {
                            {
                                haptics.play(Haptic.Tick)
                                onLongPress(key)
                            }
                        } else null,
                    )
                    .padding(horizontal = 13.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (dot != null) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (selected) fg else dot),
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = fg,
                    maxLines = 1,
                )
            }
        }
        if (trailing != null) {
            item(key = "__trailing__") { trailing() }
        }
    }
}

@Composable
internal fun MochyLabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean = true,
    onValueChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            ),
        )
    }
}

// ---- Presets Bar + Save / Edit Dialog --------------------------------------

@Composable
internal fun MochyPresetsBar(
    eq: MochyEqSettings,
    customPresets: List<MochyEqPreset>,
    enabled: Boolean,
    onPick: (String) -> Unit,
    onReset: () -> Unit,
    onSave: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
) {
    var showSaveDialog by remember { mutableStateOf(false) }
    var editingPreset by remember { mutableStateOf<MochyEqPreset?>(null) }

    val ownPicked = eq.presetId?.let { id -> customPresets.firstOrNull { it.id == id } }
    MochySectionHeader(stringResource(R.string.mochy_eq_presets)) {
        MochyCompactAction(
            label = stringResource(R.string.equalizer_reset),
            icon = Icons.Rounded.Refresh,
            enabled = enabled,
            onClick = onReset,
        )
        if (ownPicked != null) {
            MochyCompactAction(
                label = stringResource(R.string.mochy_eq_edit),
                icon = Icons.Rounded.Edit,
                enabled = enabled,
                onClick = { editingPreset = ownPicked },
            )
        }
        MochyCompactAction(
            label = stringResource(R.string.mochy_eq_save),
            icon = Icons.Rounded.Add,
            enabled = enabled,
            onClick = { showSaveDialog = true },
        )
    }

    val customLabel = stringResource(R.string.eq_preset_custom)
    val builtInLabels = MochyEqPresets.BuiltIn.associate { it.id to mochyBuiltInPresetLabel(it) }
    val chips = buildList {
        if (eq.presetId == null) add(Triple("custom", customLabel, null))
        customPresets.forEach { add(Triple(it.id, it.name, Color(0xFF6BBAF2))) }
        MochyEqPresets.BuiltIn.forEach { add(Triple(it.id, builtInLabels.getValue(it.id), null)) }
    }

    MochyChipBar(
        chips = chips,
        selectedKey = eq.presetId ?: "custom",
        enabled = enabled,
        onSelect = { id -> if (id != "custom") onPick(id) },
        onLongPress = { id ->
            customPresets.firstOrNull { it.id == id }?.let { editingPreset = it }
        },
    )

    if (showSaveDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            title = { Text(stringResource(R.string.mochy_eq_save_preset_title)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.mochy_eq_preset_name_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = name.trim().isNotEmpty(),
                    onClick = {
                        onSave(name.trim())
                        showSaveDialog = false
                    },
                ) {
                    Text(stringResource(R.string.mochy_eq_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    val editTarget = editingPreset
    if (editTarget != null) {
        var name by remember(editTarget.id) { mutableStateOf(editTarget.name) }
        AlertDialog(
            onDismissRequest = { editingPreset = null },
            title = { Text(stringResource(R.string.mochy_eq_edit_preset_title)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = name.trim().isNotEmpty(),
                    onClick = {
                        onRename(editTarget.id, name.trim())
                        editingPreset = null
                    },
                ) {
                    Text(stringResource(R.string.mochy_eq_save))
                }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            onDelete(editTarget.id)
                            editingPreset = null
                        },
                    ) {
                        Text(
                            stringResource(R.string.mochy_eq_remove),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    TextButton(onClick = { editingPreset = null }) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            },
        )
    }
}

// ---- Parametric Graph Editor (Tab 0) ---------------------------------------

@Composable
internal fun MochyEqGraphSection(
    nodes: List<MochyEqBand>,
    selected: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
    onMove: (index: Int, frequency: Double, gain: Double) -> Unit,
    onAdd: (frequency: Double, gain: Double) -> Unit,
    onUpdate: (index: Int, transform: (MochyEqBand) -> MochyEqBand) -> Unit,
    onRemove: (Int) -> Unit,
    canAdd: Boolean,
) {
    val index = selected.coerceIn(0, (nodes.size - 1).coerceAtLeast(0))

    DisposableEffect(Unit) {
        MochyAudioTap.listen()
        onDispose { MochyAudioTap.stopListening() }
    }

    MochySectionHeader(stringResource(R.string.mochy_eq_graph_editor))
    MochyLabCard(padding = 12.dp) {
        val node = nodes.getOrNull(index)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.mochy_eq_freq_response).uppercase(Locale.getDefault()),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (node != null) {
                Text(
                    text = "${mochyFrequencyLabel(node.frequency)} · ${mochyGainLabel(node.nodeGain())}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MochyLabPalette.node(index),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        MochyEqGraphCanvas(
            nodes = nodes,
            selected = index,
            enabled = enabled,
            onSelect = onSelect,
            onMove = onMove,
            onAdd = onAdd,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.mochy_eq_graph_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }

    Spacer(Modifier.height(12.dp))

    val order = nodes.indices.sortedBy { nodes[it].frequency }
    MochyChipBar(
        chips = order.map { i ->
            Triple(i.toString(), mochyFrequencyLabel(nodes[i].frequency), MochyLabPalette.node(i))
        },
        selectedKey = index.toString(),
        enabled = enabled,
        onSelect = { onSelect(it.toInt()) },
        trailing = if (canAdd) {
            {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .clickable(enabled = enabled) { onAdd(freeFrequency(nodes), 0.0) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = stringResource(R.string.mochy_eq_add_band),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        } else null,
    )

    Spacer(Modifier.height(12.dp))

    val node = nodes.getOrNull(index) ?: return
    MochyNodeDetailCard(
        node = node,
        color = MochyLabPalette.node(index),
        enabled = enabled,
        canRemove = nodes.size > 1,
        onUpdate = { onUpdate(index, it) },
        onRemove = { onRemove(index) },
    )
}

@Composable
private fun MochyEqGraphCanvas(
    nodes: List<MochyEqBand>,
    selected: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
    onMove: (index: Int, frequency: Double, gain: Double) -> Unit,
    onAdd: (frequency: Double, gain: Double) -> Unit,
) {
    val haptics = rememberHaptics()
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val curve = remember { MochyResponseCurve(MochyGraphFrequencies) }
    val perNode = remember(nodes) {
        nodes.map { n ->
            DoubleArray(MochyGraphFrequencies.size).also { if (n.enabled) curve.accumulate(n, it) }
        }
    }
    val total = remember(perNode) {
        DoubleArray(MochyGraphFrequencies.size).also { sum ->
            perNode.forEach { r -> for (i in sum.indices) sum[i] += r[i] }
        }
    }

    val analyzer = remember { MochySpectrumAnalyzer(MochySpectrumBands) }
    var spectrumTick by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var lastTickNanos = 0L
        while (true) {
            withFrameNanos { now ->
                // Cap spectrum redraws to ~30 Hz for 90/120 Hz battery & thermal friendliness
                if (now - lastTickNanos >= 33_000_000L) {
                    val active = MochyAudioTap.isLive || analyzer.levels.any { it > -89f }
                    if (active) {
                        analyzer.update()
                        spectrumTick = (spectrumTick + 1f) % 10_000f
                    }
                    lastTickNanos = now
                }
            }
        }
    }

    val currentNodes by rememberUpdatedState(nodes)
    val currentOnMove by rememberUpdatedState(onMove)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val currentOnAdd by rememberUpdatedState(onAdd)
    var dragging by remember { mutableIntStateOf(-1) }
    val selectedPulse by animateFloatAsState(
        targetValue = if (dragging >= 0) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 500f),
        label = "nodePulse",
    )

    val labelStyle = TextStyle(fontSize = 10.sp, color = MochyLabPalette.Faint)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(260.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(MochyLabPalette.Stage)
            .border(1.dp, MochyLabPalette.StageLine, RoundedCornerShape(18.dp))
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onTap = { pos ->
                        val plot = EqPlot(30.dp.toPx(), 10.dp.toPx(), size.width - 10.dp.toPx(), size.height - 24.dp.toPx())
                        val hit = nearestNode(currentNodes, plot, pos, 44.dp.toPx())
                        if (hit >= 0) currentOnSelect(hit)
                    },
                    onDoubleTap = { pos ->
                        val plot = EqPlot(30.dp.toPx(), 10.dp.toPx(), size.width - 10.dp.toPx(), size.height - 24.dp.toPx())
                        if (nearestNode(currentNodes, plot, pos, 30.dp.toPx()) < 0) {
                            haptics.play(Haptic.Select)
                            currentOnAdd(plot.frequencyAt(pos.x).roundToInt().toDouble(), snapEqGain(plot.gainAt(pos.y)))
                        }
                    },
                )
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val plot = EqPlot(30.dp.toPx(), 10.dp.toPx(), size.width - 10.dp.toPx(), size.height - 24.dp.toPx())
                    val hit = nearestNode(currentNodes, plot, down.position, 32.dp.toPx())
                    if (hit < 0) return@awaitEachGesture
                    down.consume()
                    currentOnSelect(hit)
                    haptics.play(Haptic.Tick)
                    dragging = hit
                    val grabbed = currentNodes[hit]
                    val dx = down.position.x - plot.x(grabbed.frequency)
                    val dy = down.position.y - plot.y(grabbed.nodeGain())
                    var wasZero = abs(grabbed.nodeGain()) < 0.05
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            change.consume()
                            val f = plot.frequencyAt(change.position.x - dx).roundToInt().toDouble()
                            val g = snapEqGain(plot.gainAt(change.position.y - dy))
                            val isZero = g == 0.0
                            if (isZero && !wasZero) haptics.play(Haptic.Tick)
                            wasZero = isZero
                            currentOnMove(hit, f, g)
                        }
                    } finally {
                        dragging = -1
                    }
                }
            },
    ) {
        // Read spectrumTick inside DrawScope to trigger redraws without recomposing parents
        @Suppress("UNUSED_VARIABLE")
        val tick = spectrumTick
        val plot = EqPlot(30.dp.toPx(), 10.dp.toPx(), size.width - 10.dp.toPx(), size.height - 24.dp.toPx())
        drawEqGrid(plot, measurer, labelStyle)
        drawEqSpectrum(plot, analyzer.levels)

        clipRect(plot.left, plot.top, plot.right, plot.bottom) {
            val zero = plot.y(0.0)
            perNode.forEachIndexed { i, response ->
                if (!nodes[i].enabled) return@forEachIndexed
                val color = MochyLabPalette.node(i)
                val emphasis = if (i == selected) 1f else 0.5f
                val path = eqCurvePath(plot, response)
                val fill = Path().apply {
                    addPath(path)
                    lineTo(plot.right, zero)
                    lineTo(plot.left, zero)
                    close()
                }
                drawPath(fill, color.copy(alpha = 0.16f * emphasis))
                drawPath(path, color.copy(alpha = 0.72f * emphasis), style = Stroke(width = 1.2.dp.toPx()))
            }
            drawPath(
                eqCurvePath(plot, total),
                Color.White,
                style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }

        nodes.forEachIndexed { i, n ->
            val center = Offset(plot.x(n.frequency), plot.y(n.nodeGain().coerceIn(-MOCHY_GRAPH_RANGE_DB, MOCHY_GRAPH_RANGE_DB)))
            val color = if (n.enabled) MochyLabPalette.node(i) else MochyLabPalette.Faint
            val isSelected = i == selected
            val r = (if (isSelected) 8.5.dp else 6.dp).toPx() + if (isSelected) 2.5.dp.toPx() * selectedPulse else 0f
            if (isSelected) {
                drawCircle(color.copy(alpha = 0.2f + 0.1f * selectedPulse), r * 2.0f, center)
            }
            drawCircle(Color.Black, r + 2.dp.toPx(), center)
            drawCircle(color, r, center)
            if (isSelected) drawCircle(Color.White, r + 2.dp.toPx(), center, style = Stroke(1.5.dp.toPx()))
        }
    }
}

@Composable
private fun MochyNodeDetailCard(
    node: MochyEqBand,
    color: Color,
    enabled: Boolean,
    canRemove: Boolean,
    onUpdate: ((MochyEqBand) -> MochyEqBand) -> Unit,
    onRemove: () -> Unit,
) {
    MochyLabCard(padding = 16.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.mochy_eq_node_title, mochyFrequencyLabel(node.frequency)),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "${stringResource(mochyFilterTypeRes(node.filterType)).lowercase(Locale.getDefault())} · Q ${String.format(Locale.US, "%.2f", node.q)}" +
                        if (node.filterType == MochyFilterType.LPQ || node.filterType == MochyFilterType.HPQ) "" else " · ${mochyGainLabel(node.gain)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IosSwitch(
                checked = node.enabled,
                onCheckedChange = { on -> if (enabled) onUpdate { it.copy(enabled = on) } },
            )
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(MochyFilterType.LSC, MochyFilterType.PK, MochyFilterType.HSC).forEach { type ->
                val picked = node.filterType == type
                val bg by animateColorAsState(
                    if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                    tween(160),
                    label = "filterTypeBg",
                )
                val fg by animateColorAsState(
                    if (picked) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                    tween(160),
                    label = "filterTypeFg",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(bg)
                        .clickable(enabled = enabled) {
                            onUpdate {
                                it.copy(
                                    filterType = type,
                                    q = if (type == MochyFilterType.PK) it.q else 0.7,
                                )
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(mochyFilterTypeRes(type)),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = fg,
                    )
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_eq_gain),
            valueText = mochyGainLabel(node.gain),
            value = node.gain.toFloat(),
            valueRange = -MOCHY_GRAPH_RANGE_DB.toFloat()..MOCHY_GRAPH_RANGE_DB.toFloat(),
            enabled = enabled,
            onValueChange = { v -> onUpdate { it.copy(gain = snapEqGain(v.toDouble())) } },
        )
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_eq_frequency),
            valueText = if (node.frequency >= 1000.0) String.format(Locale.US, "%.2f kHz", node.frequency / 1000.0) else "${node.frequency.roundToInt()} Hz",
            value = log10(node.frequency.coerceIn(20.0, 20_000.0)).toFloat(),
            valueRange = MIN_LOG_HZ.toFloat()..MAX_LOG_HZ.toFloat(),
            enabled = enabled,
            onValueChange = { v -> onUpdate { it.copy(frequency = 10.0.pow(v.toDouble()).roundToInt().toDouble()) } },
        )
        MochyLabeledSlider(
            label = "Q",
            valueText = String.format(Locale.US, "%.2f", node.q),
            value = log10(node.q.coerceIn(0.1, 10.0)).toFloat(),
            valueRange = -1f..1f,
            enabled = enabled,
            onValueChange = { v -> onUpdate { it.copy(q = (10.0.pow(v.toDouble()) * 100.0).roundToInt() / 100.0) } },
        )
        if (canRemove) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f))
                    .clickable(enabled = enabled, onClick = onRemove),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.mochy_eq_remove_node),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

// ---- 10-Band Sweep Sliders (Tab 1) -----------------------------------------

@Composable
internal fun MochyEqBandsSection(
    nodes: List<MochyEqBand>,
    enabled: Boolean,
    onGain: (index: Int, gain: Double) -> Unit,
) {
    MochySectionHeader(stringResource(R.string.mochy_eq_tab_bands))
    MochyLabCard(padding = 12.dp) {
        MochySweepSlidersCanvas(nodes = nodes, enabled = enabled, onGain = onGain)
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.mochy_eq_bands_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun MochySweepSlidersCanvas(
    nodes: List<MochyEqBand>,
    enabled: Boolean,
    onGain: (Int, Double) -> Unit,
) {
    val haptics = rememberHaptics()
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val columns = remember(nodes) {
        nodes.indices
            .filter { nodes[it].filterType != MochyFilterType.LPQ && nodes[it].filterType != MochyFilterType.HPQ }
            .sortedBy { nodes[it].frequency }
    }
    val currentNodes by rememberUpdatedState(nodes)
    val currentColumns by rememberUpdatedState(columns)
    val currentOnGain by rememberUpdatedState(onGain)
    var active by remember { mutableIntStateOf(-1) }

    val valueStyle = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 10.sp, color = MochyLabPalette.Secondary)
    val freqStyle = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 10.sp, color = MochyLabPalette.Faint)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(270.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(MochyLabPalette.Stage)
            .border(1.dp, MochyLabPalette.StageLine, RoundedCornerShape(18.dp))
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    val top = 30.dp.toPx()
                    val bottom = size.height - 30.dp.toPx()
                    val cols = currentColumns
                    if (cols.isEmpty()) return@awaitEachGesture
                    val colWidth = size.width / cols.size
                    fun columnAt(x: Float) = (x / colWidth).toInt().coerceIn(0, cols.size - 1)
                    fun gainAt(y: Float): Double {
                        val g = MOCHY_GRAPH_RANGE_DB - ((y - top) / (bottom - top)).coerceIn(0f, 1f) * 2.0 * MOCHY_GRAPH_RANGE_DB
                        val r = (g * 2.0).roundToInt() / 2.0
                        return if (abs(r) < 0.5) 0.0 else r
                    }
                    var lastCol = columnAt(down.position.x)
                    var lastGain = gainAt(down.position.y)
                    active = lastCol
                    haptics.play(Haptic.Tick)
                    currentOnGain(cols[lastCol], lastGain)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            change.consume()
                            val col = columnAt(change.position.x)
                            val gain = gainAt(change.position.y)
                            if (col != lastCol) {
                                val dir = if (col > lastCol) 1 else -1
                                var c = lastCol + dir
                                while (c != col) {
                                    val t = (c - lastCol).toDouble() / (col - lastCol)
                                    currentOnGain(cols[c], ((lastGain + (gain - lastGain) * t) * 2.0).roundToInt() / 2.0)
                                    c += dir
                                }
                                haptics.play(Haptic.Tick)
                            }
                            if (currentNodes[cols[col]].gain != gain) currentOnGain(cols[col], gain)
                            lastCol = col
                            lastGain = gain
                            active = col
                        }
                    } finally {
                        active = -1
                    }
                }
            },
    ) {
        if (columns.isEmpty()) return@Canvas
        val top = 30.dp.toPx()
        val bottom = size.height - 30.dp.toPx()
        val colWidth = size.width / columns.size
        fun y(db: Double) = top + ((MOCHY_GRAPH_RANGE_DB - db) / (2.0 * MOCHY_GRAPH_RANGE_DB)).toFloat() * (bottom - top)
        val zero = y(0.0)

        drawLine(
            Color.White.copy(alpha = 0.16f),
            Offset(10.dp.toPx(), zero),
            Offset(size.width - 10.dp.toPx(), zero),
            1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 6.dp.toPx())),
        )

        val points = columns.mapIndexed { c, i -> Offset(colWidth * (c + 0.5f), y(nodes[i].gain)) }
        if (points.size > 1) {
            val path = Path().apply {
                moveTo(points[0].x, points[0].y)
                for (k in 0 until points.size - 1) {
                    val p0 = points[(k - 1).coerceAtLeast(0)]
                    val p1 = points[k]
                    val p2 = points[k + 1]
                    val p3 = points[(k + 2).coerceAtMost(points.size - 1)]
                    cubicTo(
                        p1.x + (p2.x - p0.x) / 6f, p1.y + (p2.y - p0.y) / 6f,
                        p2.x - (p3.x - p1.x) / 6f, p2.y - (p3.y - p1.y) / 6f,
                        p2.x, p2.y,
                    )
                }
            }
            drawPath(path, Color.White.copy(alpha = 0.3f), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
        }

        val trackWidth = 4.dp.toPx()
        columns.forEachIndexed { c, i ->
            val node = nodes[i]
            val cx = colWidth * (c + 0.5f)
            val isActive = c == active
            val color = if (node.enabled) MochyLabPalette.node(i) else MochyLabPalette.Faint
            drawRoundRect(
                Color.White.copy(alpha = 0.08f),
                Offset(cx - trackWidth / 2, top),
                Size(trackWidth, bottom - top),
                CornerRadius(trackWidth / 2),
            )
            val gy = y(node.gain)
            drawRoundRect(
                color.copy(alpha = if (node.enabled) 0.9f else 0.4f),
                Offset(cx - trackWidth / 2, minOf(gy, zero)),
                Size(trackWidth, abs(gy - zero)),
                CornerRadius(trackWidth / 2),
            )
            val thumbW = (if (isActive) 24.dp else 20.dp).toPx()
            val thumbH = (if (isActive) 13.dp else 11.dp).toPx()
            drawRoundRect(
                Color.White,
                Offset(cx - thumbW / 2, gy - thumbH / 2),
                Size(thumbW, thumbH),
                CornerRadius(thumbH / 2),
            )
            val valText = (if (node.gain > 0) "+" else "") + (
                if (abs(node.gain - node.gain.roundToInt()) < 0.05) node.gain.roundToInt().toString()
                else String.format(Locale.US, "%.1f", node.gain)
                )
            val valLayout = measurer.measure(valText, if (isActive) valueStyle.copy(color = Color.White) else valueStyle)
            drawText(valLayout, topLeft = Offset(cx - valLayout.size.width / 2f, top - valLayout.size.height - 6.dp.toPx()))
            val freqLayout = measurer.measure(mochyFrequencyLabel(node.frequency).removeSuffix("Hz"), freqStyle)
            drawText(freqLayout, topLeft = Offset(cx - freqLayout.size.width / 2f, bottom + 8.dp.toPx()))
        }
    }
}

// ---- Output / Preamp Card --------------------------------------------------

@Composable
internal fun MochyOutputPreampCard(
    eq: MochyEqSettings,
    headroomDb: Double,
    enabled: Boolean,
    onPreampChange: (Double) -> Unit,
    onAutoPreampChange: (Boolean) -> Unit,
) {
    MochySectionHeader(stringResource(R.string.mochy_eq_output))
    MochyLabCard(padding = 16.dp) {
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_eq_preamp),
            valueText = mochyGainLabel(eq.preamp),
            value = eq.preamp.toFloat(),
            valueRange = -12f..6f,
            enabled = enabled,
            onValueChange = { onPreampChange((it * 2f).roundToInt() / 2.0) },
        )
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.mochy_eq_auto_preamp),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = if (eq.autoPreamp) {
                        if (headroomDb < -0.05) {
                            stringResource(R.string.mochy_eq_auto_preamp_lowering, String.format(Locale.US, "%.1f", -headroomDb))
                        } else {
                            stringResource(R.string.mochy_eq_auto_preamp_nothing)
                        }
                    } else {
                        stringResource(R.string.mochy_eq_auto_preamp_off)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            IosSwitch(
                checked = eq.autoPreamp,
                onCheckedChange = { if (enabled) onAutoPreampChange(it) },
            )
        }
    }
}

// ---- Shared Canvas Drawing Helpers -----------------------------------------

private fun snapEqGain(db: Double): Double {
    val g = (db * 10.0).roundToInt() / 10.0
    return if (abs(g) < 0.35) 0.0 else g.coerceIn(-MOCHY_GRAPH_RANGE_DB, MOCHY_GRAPH_RANGE_DB)
}

private fun nearestNode(nodes: List<MochyEqBand>, plot: EqPlot, pos: Offset, radius: Float): Int {
    var best = -1
    var bestD = radius
    nodes.forEachIndexed { i, n ->
        val d = hypot(pos.x - plot.x(n.frequency), pos.y - plot.y(n.nodeGain().coerceIn(-MOCHY_GRAPH_RANGE_DB, MOCHY_GRAPH_RANGE_DB)))
        if (d < bestD) {
            bestD = d
            best = i
        }
    }
    return best
}

private fun freeFrequency(nodes: List<MochyEqBand>): Double {
    val logs = (nodes.map { log10(it.frequency.coerceIn(20.0, 20_000.0)) } + MIN_LOG_HZ + MAX_LOG_HZ).sorted()
    var best = 3.0
    var widest = -1.0
    for (i in 0 until logs.size - 1) {
        val gap = logs[i + 1] - logs[i]
        if (gap > widest) {
            widest = gap
            best = (logs[i] + logs[i + 1]) / 2.0
        }
    }
    return 10.0.pow(best).roundToInt().toDouble()
}

internal fun eqCurvePath(plot: EqPlot, response: DoubleArray, frequencies: DoubleArray = MochyGraphFrequencies): Path {
    val path = Path()
    for (i in frequencies.indices) {
        val x = plot.x(frequencies[i])
        val y = plot.y(response[i])
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    return path
}

internal fun DrawScope.drawEqGrid(
    plot: EqPlot,
    measurer: TextMeasurer,
    style: TextStyle,
    yLabels: List<Pair<Double, String>> = listOf(12.0 to "+12", 6.0 to "+6", 0.0 to "0", -6.0 to "-6", -12.0 to "-12"),
) {
    val line = Color.White.copy(alpha = 0.06f)
    yLabels.forEach { (db, label) ->
        val y = plot.y(db)
        drawLine(if (db == 0.0) Color.White.copy(alpha = 0.16f) else line, Offset(plot.left, y), Offset(plot.right, y), 1.dp.toPx())
        val layout = measurer.measure(label, style)
        drawText(layout, topLeft = Offset(plot.left - layout.size.width - 5.dp.toPx(), y - layout.size.height / 2f))
    }
    GridFrequencies.forEachIndexed { i, f ->
        val x = plot.x(f)
        drawLine(line, Offset(x, plot.top), Offset(x, plot.bottom), 1.dp.toPx())
        val layout = measurer.measure(GridLabels[i], style)
        val lx = (x - layout.size.width / 2f).coerceIn(plot.left - 4.dp.toPx(), plot.right - layout.size.width.toFloat())
        drawText(layout, topLeft = Offset(lx, plot.bottom + 6.dp.toPx()))
    }
}

private fun DrawScope.drawEqSpectrum(plot: EqPlot, levels: FloatArray) {
    val height = (plot.bottom - plot.top) * 0.55f
    val path = Path()
    var any = false
    for (i in levels.indices) {
        val v = ((levels[i] + 78f) / 66f).coerceIn(0f, 1f)
        if (v > 0.01f) any = true
        val x = plot.x(MochySpectrumBands[i])
        val y = plot.bottom - v * height
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    if (!any) return
    val stroke = Path().apply { addPath(path) }
    path.lineTo(plot.right, plot.bottom)
    path.lineTo(plot.left, plot.bottom)
    path.close()
    drawPath(
        path,
        Brush.verticalGradient(
            listOf(Color.White.copy(alpha = 0.10f), Color.White.copy(alpha = 0.01f)),
            startY = plot.bottom - height,
            endY = plot.bottom,
        ),
    )
    drawPath(stroke, Color.White.copy(alpha = 0.14f), style = Stroke(1.dp.toPx()))
}
