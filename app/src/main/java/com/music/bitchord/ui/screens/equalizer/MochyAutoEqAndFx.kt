package com.music.bitchord.ui.screens.equalizer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.playback.mochy.AutoEqIndexState
import com.music.bitchord.playback.mochy.MochyAudioFxSettings
import com.music.bitchord.playback.mochy.MochyAudioLabStore
import com.music.bitchord.playback.mochy.MochyAutoEqCorrection
import com.music.bitchord.playback.mochy.MochyAutoEqEntry
import com.music.bitchord.playback.mochy.MochyAutoEqFitter
import com.music.bitchord.playback.mochy.MochyAutoEqMeasurement
import com.music.bitchord.playback.mochy.MochyAutoEqModel
import com.music.bitchord.playback.mochy.MochyAutoEqRepository
import com.music.bitchord.playback.mochy.MochyAutoEqTuning
import com.music.bitchord.playback.mochy.MochyEightDSettings
import com.music.bitchord.playback.mochy.MochyEqSettings
import com.music.bitchord.playback.mochy.MochyFxVibes
import com.music.bitchord.playback.mochy.MochyHeadphoneForm
import com.music.bitchord.playback.mochy.MochyResponseCurve
import com.music.bitchord.playback.mochy.MochyReverbPresets
import com.music.bitchord.playback.mochy.MochyReverbSettings
import com.music.bitchord.playback.mochy.MochySpatialStagePresets
import com.music.bitchord.playback.mochy.MochySpatialStageSettings
import com.music.bitchord.ui.components.IosSwitch
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

private val OriginalCurveColor = Color(0xFF6B9BF2)
private val CorrectedCurveColor = Color(0xFFF28BA8)
private val TargetCurveColor = Color(0xFF9A9AA4)

/**
 * AutoEQ Headphone Correction tab + Audio FX (Freeverb Reverb, 8D Audio, Spatial Audio)
 * ported from Mochy Music (TrongTan2010/Mochy-Music-1 / realidkroo/Mochy-Music).
 */
@Composable
internal fun MochyAutoEqTab(
    eq: MochyEqSettings,
    enabled: Boolean,
) {
    LaunchedEffect(Unit) { MochyAudioLabStore.openAutoEq() }
    val indexState by MochyAudioLabStore.autoEqIndex.collectAsStateWithLifecycle()
    val measurement by MochyAudioLabStore.autoEqMeasurement.collectAsStateWithLifecycle()
    val busy by MochyAudioLabStore.autoEqBusy.collectAsStateWithLifecycle()
    val error by MochyAudioLabStore.autoEqError.collectAsStateWithLifecycle()
    val correction = eq.correction

    MochySectionHeader(stringResource(R.string.mochy_eq_hp_correction))
    MochyLabCard(padding = 12.dp) {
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
            CurveLegend(OriginalCurveColor, stringResource(R.string.mochy_eq_legend_original))
            Spacer(Modifier.width(8.dp))
            CurveLegend(TargetCurveColor, stringResource(R.string.mochy_eq_legend_target))
            Spacer(Modifier.width(8.dp))
            CurveLegend(CorrectedCurveColor, stringResource(R.string.mochy_eq_legend_corrected))
        }
        Spacer(Modifier.height(8.dp))
        AutoEqResponseChart(
            measurement = measurement?.takeIf { correction != null && it.entry.path == correction.path },
            correction = correction,
        )
    }

    if (correction != null) {
        Spacer(Modifier.height(12.dp))
        SelectedHeadphoneCard(
            correction = correction,
            correctionEnabled = eq.correctionEnabled,
            fitting = busy == "fit",
            canTune = enabled && measurement?.entry?.path == correction.path,
            enabled = enabled,
        )
    }

    AnimatedVisibility(
        visible = error != null,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        Text(
            text = error.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = 8.dp, start = 6.dp),
        )
    }

    Spacer(Modifier.height(14.dp))
    AutoEqDatabaseCard(
        indexState = indexState,
        selectedPath = correction?.path,
        loadingPath = busy,
        onRefresh = { MochyAudioLabStore.loadAutoEqIndex(refresh = true) },
        onPick = { MochyAudioLabStore.selectAutoEqEntry(it) },
    )
}

@Composable
private fun CurveLegend(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AutoEqResponseChart(
    measurement: MochyAutoEqMeasurement?,
    correction: MochyAutoEqCorrection?,
) {
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val style = TextStyle(fontSize = 10.sp, color = MochyLabPalette.Faint)
    val appear by animateFloatAsState(if (measurement != null) 1f else 0f, tween(500), label = "autoEqAppear")

    val curves = remember(measurement, correction) {
        if (measurement == null || correction == null) return@remember null
        val f = measurement.frequencies
        val response = MochyResponseCurve(f).response(correction.filters)
        val target = MochyAutoEqFitter.tunedTarget(measurement, correction.tuning)
        val corrected = DoubleArray(f.size) { measurement.raw[it] + response[it] }
        fun mid(a: DoubleArray) = f.indices.filter { f[it] in 300.0..3000.0 }.map { a[it] }.average()
        val offRaw = mid(target) - mid(measurement.raw)
        val offCorrected = mid(target) - mid(corrected)
        val raw = DoubleArray(f.size) { measurement.raw[it] + offRaw }
        val cor = DoubleArray(f.size) { corrected[it] + offCorrected }
        val all = raw + target + cor
        val lo = floor((all.minOrNull() ?: -10.0) / 5.0) * 5.0 - 5.0
        val hi = ceil((all.maxOrNull() ?: 10.0) / 5.0) * 5.0 + 5.0
        Triple(Triple(raw, target, cor), lo, hi)
    }

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(210.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(MochyLabPalette.Stage)
            .border(1.dp, MochyLabPalette.StageLine, RoundedCornerShape(18.dp)),
    ) {
        val data = curves
        val lo = data?.second ?: -15.0
        val hi = data?.third ?: 15.0
        val range = (hi - lo) / 2.0
        val centre = (hi + lo) / 2.0
        val plot = EqPlot(
            left = 30.dp.toPx(),
            top = 10.dp.toPx(),
            right = size.width - 10.dp.toPx(),
            bottom = size.height - 24.dp.toPx(),
            rangeDb = range,
        )
        val step = if (range > 20.0) 10.0 else 5.0
        val labels = generateSequence(ceil(lo / step) * step) { it + step }
            .takeWhile { it <= hi }
            .map { (it - centre) to it.toInt().toString() }
            .toList()
        drawEqGrid(plot, measurer, style, labels)
        if (data == null || measurement == null) return@Canvas
        val (raw, target, cor) = data.first
        val f = measurement.frequencies
        fun shifted(a: DoubleArray) = DoubleArray(a.size) { a[it] - centre }
        clipRect(plot.left, plot.top, plot.left + (plot.right - plot.left) * appear, plot.bottom) {
            drawPath(
                eqCurvePath(plot, shifted(target), f),
                TargetCurveColor,
                style = Stroke(1.6.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))),
            )
            drawPath(eqCurvePath(plot, shifted(raw), f), OriginalCurveColor, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round))
            drawPath(eqCurvePath(plot, shifted(cor), f), CorrectedCurveColor, style = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round))
        }
    }

    if (measurement == null) {
        Text(
            text = if (correction == null) {
                stringResource(R.string.mochy_eq_pick_headphones)
            } else {
                stringResource(R.string.mochy_eq_loading_model, correction.model)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp, start = 4.dp),
        )
    }
}

@Composable
private fun SelectedHeadphoneCard(
    correction: MochyAutoEqCorrection,
    correctionEnabled: Boolean,
    fitting: Boolean,
    canTune: Boolean,
    enabled: Boolean,
) {
    MochyLabCard(padding = 16.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Headphones,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(20.dp),
                )
                if (correction.form != MochyHeadphoneForm.OverEar) {
                    Text(
                        text = if (correction.form == MochyHeadphoneForm.InEar) "IEM" else "BUD",
                        fontWeight = FontWeight.Bold,
                        fontSize = 7.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 2.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = correction.model,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = listOfNotNull(
                        stringResource(R.string.mochy_eq_by_source, correction.source),
                        correction.rig,
                        stringResource(R.string.mochy_eq_filters_count, correction.filters.size),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (fitting) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.mochy_eq_apply_correction),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            IosSwitch(
                checked = correctionEnabled,
                onCheckedChange = { if (enabled) MochyAudioLabStore.setCorrectionEnabled(it) },
            )
        }
        Spacer(Modifier.height(10.dp))

        val tuning = correction.tuning
        Column(Modifier.graphicsLayer { alpha = if (canTune) 1f else 0.45f }) {
            MochySectionHeader(stringResource(R.string.mochy_eq_filter_bands))
            MochyChipBar(
                chips = MochyAutoEqTuning.BandChoices.map { Triple(it.toString(), stringResource(R.string.mochy_eq_bands_count, it), null) },
                selectedKey = tuning.bands.toString(),
                enabled = canTune,
                onSelect = { key -> MochyAudioLabStore.tuneAutoEq { it.copy(bands = key.toInt()) } },
            )
            Spacer(Modifier.height(10.dp))
            MochySectionHeader(stringResource(R.string.mochy_eq_correct_up_to))
            MochyChipBar(
                chips = MochyAutoEqTuning.MaxHzChoices.map { Triple(it.toString(), "${it / 1000} kHz", null) },
                selectedKey = tuning.maxHz.toString(),
                enabled = canTune,
                onSelect = { key -> MochyAudioLabStore.tuneAutoEq { it.copy(maxHz = key.toInt()) } },
            )
            Spacer(Modifier.height(10.dp))
            MochyLabeledSlider(
                label = stringResource(R.string.mochy_eq_bass),
                valueText = (if (tuning.bassDb > 0) "+" else "") + String.format(Locale.US, "%.0f dB", tuning.bassDb),
                value = tuning.bassDb.toFloat(),
                valueRange = -6f..6f,
                enabled = canTune,
                onValueChange = { v -> MochyAudioLabStore.tuneAutoEq { it.copy(bassDb = v.roundToInt().toDouble()) } },
            )
            MochyLabeledSlider(
                label = stringResource(R.string.mochy_eq_tilt),
                valueText = (if (tuning.tiltDbPerOctave > 0) "+" else "") + String.format(Locale.US, "%.1f dB/oct", tuning.tiltDbPerOctave),
                value = tuning.tiltDbPerOctave.toFloat(),
                valueRange = -1f..1f,
                enabled = canTune,
                onValueChange = { v -> MochyAudioLabStore.tuneAutoEq { it.copy(tiltDbPerOctave = (v * 10f).roundToInt() / 10.0) } },
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!tuning.isDefault) {
                MochyCompactAction(
                    label = stringResource(R.string.mochy_eq_use_autoeq_fit),
                    icon = Icons.Rounded.Refresh,
                    enabled = canTune,
                    onClick = { MochyAudioLabStore.tuneAutoEq { MochyAutoEqTuning() } },
                )
            }
            Spacer(Modifier.weight(1f))
            MochyCompactAction(
                label = stringResource(R.string.mochy_eq_remove),
                icon = Icons.Rounded.Close,
                onClick = { MochyAudioLabStore.clearCorrection() },
            )
        }
    }
}

@Composable
private fun AutoEqDatabaseCard(
    indexState: AutoEqIndexState,
    selectedPath: String?,
    loadingPath: String?,
    onRefresh: () -> Unit,
    onPick: (MochyAutoEqEntry) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val readyModels = (indexState as? AutoEqIndexState.Ready)?.models.orEmpty()
    val results = remember(readyModels, query) {
        MochyAutoEqRepository.search(readyModels, query)
    }

    MochyLabCard(padding = 14.dp) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.mochy_eq_database),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(R.string.mochy_eq_database_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (indexState is AutoEqIndexState.Ready) {
                Text(
                    text = stringResource(R.string.mochy_eq_models_count, String.format(Locale.US, "%,d", readyModels.size)),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(
                        text = stringResource(R.string.mochy_eq_search_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        scope.launch { listState.scrollToItem(0) }
                    },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.clear),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .clickable { query = "" },
                )
            }
        }
        Spacer(Modifier.height(10.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(340.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MochyLabPalette.Stage)
                .border(1.dp, MochyLabPalette.StageLine, RoundedCornerShape(16.dp)),
        ) {
            when (indexState) {
                AutoEqIndexState.Idle, AutoEqIndexState.Loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(strokeWidth = 2.5.dp)
                    }
                }
                is AutoEqIndexState.Failed -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = indexState.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MochyLabPalette.Secondary,
                        )
                        Spacer(Modifier.height(12.dp))
                        MochyCompactAction(
                            label = stringResource(R.string.mochy_eq_try_again),
                            icon = Icons.Rounded.Refresh,
                            onClick = onRefresh,
                        )
                    }
                }
                is AutoEqIndexState.Ready -> {
                    if (results.isEmpty()) {
                        Text(
                            text = stringResource(R.string.mochy_eq_no_match, query),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MochyLabPalette.Secondary,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    } else {
                        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                            items(results, key = { it.name }) { model ->
                                AutoEqModelRow(
                                    model = model,
                                    expanded = expanded == model.name,
                                    selectedPath = selectedPath,
                                    loadingPath = loadingPath,
                                    onClick = {
                                        if (model.entries.size == 1) onPick(model.entries.first())
                                        else expanded = if (expanded == model.name) null else model.name
                                    },
                                    onPick = onPick,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AutoEqModelRow(
    model: MochyAutoEqModel,
    expanded: Boolean,
    selectedPath: String?,
    loadingPath: String?,
    onClick: () -> Unit,
    onPick: (MochyAutoEqEntry) -> Unit,
) {
    val picked = model.entries.any { it.path == selectedPath }
    val loadingSingle = model.entries.size == 1 && model.entries.first().path == loadingPath
    Column(Modifier.fillMaxWidth().animateContentSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Headphones,
                contentDescription = null,
                tint = if (picked) MaterialTheme.colorScheme.primary else MochyLabPalette.Secondary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = model.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (picked) FontWeight.Bold else FontWeight.Medium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (model.entries.size == 1) {
                        model.entries.first().sourceLabel
                    } else {
                        stringResource(R.string.mochy_eq_profiles_count, model.entries.size)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MochyLabPalette.Secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            when {
                loadingSingle -> CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp), color = Color.White)
                model.entries.size > 1 -> Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = MochyLabPalette.Secondary,
                    modifier = Modifier.size(18.dp),
                )
                picked -> Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        if (expanded && model.entries.size > 1) {
            model.entries.forEach { entry ->
                val isSelected = entry.path == selectedPath
                val isLoading = entry.path == loadingPath
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.White.copy(alpha = 0.04f))
                        .clickable { onPick(entry) }
                        .padding(start = 44.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = entry.sourceLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isSelected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isLoading) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp), color = Color.White)
                    } else if (isSelected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = Color.White.copy(alpha = 0.05f), thickness = 0.5.dp)
    }
}

// ---- Audio FX Tab (Quick Vibes, Bass, Vocal, Stereo, Crossfeed, Tube, Dynamics, Reverb, Echo, 8D, Spatial) ----

@Composable
internal fun MochyAudioFxSection(
    audioFx: MochyAudioFxSettings,
    reverb: MochyReverbSettings,
    eightD: MochyEightDSettings,
    spatialStage: MochySpatialStageSettings,
    spatialAudio: Boolean,
    onSpatialChange: (Boolean) -> Unit,
) {
    val haptics = rememberHaptics()
    val totalActive = audioFx.activeCount() +
        (if (reverb.enabled) 1 else 0) +
        (if (eightD.enabled) 1 else 0) +
        (if (spatialStage.enabled) 1 else 0) +
        (if (spatialAudio) 1 else 0)

    val matchedVibeId = remember(audioFx, reverb, eightD, spatialStage) {
        MochyFxVibes.All.firstOrNull { v ->
            v.fx == audioFx && v.reverb.enabled == reverb.enabled && v.eightD == eightD &&
                v.spatialStage.enabled == spatialStage.enabled &&
                (!v.reverb.enabled || v.reverb.presetId == reverb.presetId)
        }?.id.orEmpty()
    }

    // 0. Quick FX Vibes & Master Reset
    MochySectionHeader(stringResource(R.string.mochy_fx_vibes_title))
    MochyLabCard(padding = 14.dp) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (totalActive > 0) {
                    stringResource(R.string.mochy_fx_active_count, totalActive)
                } else {
                    stringResource(R.string.off)
                },
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = if (totalActive > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (totalActive > 0) {
                MochyCompactAction(
                    label = stringResource(R.string.mochy_fx_vibes_reset),
                    icon = Icons.Rounded.Refresh,
                    onClick = {
                        haptics.play(Haptic.Select)
                        MochyAudioLabStore.resetAllFx()
                        if (spatialAudio) onSpatialChange(false)
                    },
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        MochyChipBar(
            chips = MochyFxVibes.All.map { Triple(it.id, fxVibeLabel(it.id), null) },
            selectedKey = matchedVibeId,
            enabled = true,
            onSelect = { id ->
                haptics.play(Haptic.Select)
                MochyAudioLabStore.applyFxVibe(id)
                if (id == "off" && spatialAudio) onSpatialChange(false)
            },
        )
    }

    Spacer(Modifier.height(14.dp))

    // 1. Bass Boost & Sub-Bass Exciter
    FxExpandableCard(
        title = stringResource(R.string.mochy_fx_bass_title),
        subtitle = if (audioFx.bassBoostEnabled) {
            String.format(Locale.US, "+%.1f dB · %d Hz", audioFx.bassBoostDb, audioFx.bassBoostFreqHz.roundToInt())
        } else {
            stringResource(R.string.mochy_fx_bass_subtitle)
        },
        enabled = audioFx.bassBoostEnabled,
        onToggle = { on ->
            haptics.play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
            MochyAudioLabStore.updateAudioFx { it.copy(bassBoostEnabled = on) }
        },
    ) {
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_bass_gain),
            valueText = String.format(Locale.US, "+%.1f dB", audioFx.bassBoostDb),
            value = audioFx.bassBoostDb,
            valueRange = 0f..12f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateAudioFx { it.copy(bassBoostDb = v) } },
        )
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_bass_cutoff),
            valueText = "${audioFx.bassBoostFreqHz.roundToInt()} Hz",
            value = audioFx.bassBoostFreqHz,
            valueRange = 40f..150f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateAudioFx { it.copy(bassBoostFreqHz = v) } },
        )
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_bass_punch),
            valueText = "${(audioFx.bassPunch * 100f).roundToInt()}%",
            value = audioFx.bassPunch,
            valueRange = 0f..1f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateAudioFx { it.copy(bassPunch = v) } },
        )
    }

    Spacer(Modifier.height(12.dp))

    // 2. Vocal Clarity & Air
    FxExpandableCard(
        title = stringResource(R.string.mochy_fx_vocal_title),
        subtitle = if (audioFx.vocalClarityEnabled) {
            "${(audioFx.vocalFocus * 100f).roundToInt()}% · Air ${(audioFx.vocalAir * 100f).roundToInt()}%"
        } else {
            stringResource(R.string.mochy_fx_vocal_subtitle)
        },
        enabled = audioFx.vocalClarityEnabled,
        onToggle = { on ->
            haptics.play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
            MochyAudioLabStore.updateAudioFx { it.copy(vocalClarityEnabled = on) }
        },
    ) {
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_vocal_focus),
            valueText = "${(audioFx.vocalFocus * 100f).roundToInt()}%",
            value = audioFx.vocalFocus,
            valueRange = 0f..1f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateAudioFx { it.copy(vocalFocus = v) } },
        )
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_vocal_air),
            valueText = "${(audioFx.vocalAir * 100f).roundToInt()}%",
            value = audioFx.vocalAir,
            valueRange = 0f..1f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateAudioFx { it.copy(vocalAir = v) } },
        )
    }

    Spacer(Modifier.height(12.dp))

    // 3. Stereo Soundstage / Widener & Mono Output
    FxExpandableCard(
        title = stringResource(R.string.mochy_fx_stereo_title),
        subtitle = when {
            audioFx.monoOutput -> stringResource(R.string.mochy_fx_mono_output)
            audioFx.stereoWidthEnabled -> "${(audioFx.stereoWidth * 100f).roundToInt()}%"
            else -> stringResource(R.string.mochy_fx_stereo_subtitle)
        },
        enabled = audioFx.stereoWidthEnabled || audioFx.monoOutput,
        onToggle = { on ->
            haptics.play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
            MochyAudioLabStore.updateAudioFx {
                if (on) it.copy(stereoWidthEnabled = true)
                else it.copy(stereoWidthEnabled = false, monoOutput = false)
            }
        },
    ) {
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_stereo_width),
            valueText = "${(audioFx.stereoWidth * 100f).roundToInt()}%",
            value = audioFx.stereoWidth,
            valueRange = 0f..2f,
            enabled = !audioFx.monoOutput,
            onValueChange = { v -> MochyAudioLabStore.updateAudioFx { it.copy(stereoWidth = v, stereoWidthEnabled = true) } },
        )
        FxInlineToggleRow(
            label = stringResource(R.string.mochy_fx_bass_mono_lock),
            checked = audioFx.bassMonoLock,
            enabled = !audioFx.monoOutput,
            onCheckedChange = { on ->
                haptics.play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
                MochyAudioLabStore.updateAudioFx { it.copy(bassMonoLock = on) }
            },
        )
        FxInlineToggleRow(
            label = stringResource(R.string.mochy_fx_mono_output),
            checked = audioFx.monoOutput,
            enabled = true,
            onCheckedChange = { on ->
                haptics.play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
                MochyAudioLabStore.updateAudioFx { it.copy(monoOutput = on) }
            },
        )
    }

    Spacer(Modifier.height(12.dp))

    // 4. Headphone Crossfeed (BS2B style)
    FxExpandableCard(
        title = stringResource(R.string.mochy_fx_crossfeed_title),
        subtitle = if (audioFx.crossfeedEnabled) {
            "${crossfeedPresetLabel(audioFx.crossfeedPreset)} · ${(audioFx.crossfeedStrength * 100f).roundToInt()}%"
        } else {
            stringResource(R.string.mochy_fx_crossfeed_subtitle)
        },
        enabled = audioFx.crossfeedEnabled,
        onToggle = { on ->
            haptics.play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
            MochyAudioLabStore.updateAudioFx { it.copy(crossfeedEnabled = on) }
        },
    ) {
        MochyChipBar(
            chips = listOf(
                Triple("natural", stringResource(R.string.mochy_fx_crossfeed_natural), null),
                Triple("studio", stringResource(R.string.mochy_fx_crossfeed_studio), null),
                Triple("warm", stringResource(R.string.mochy_fx_crossfeed_warm), null),
            ),
            selectedKey = audioFx.crossfeedPreset,
            enabled = true,
            onSelect = { p -> MochyAudioLabStore.updateAudioFx { it.copy(crossfeedPreset = p) } },
        )
        Spacer(Modifier.height(10.dp))
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_strength),
            valueText = "${(audioFx.crossfeedStrength * 100f).roundToInt()}%",
            value = audioFx.crossfeedStrength,
            valueRange = 0f..1f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateAudioFx { it.copy(crossfeedStrength = v) } },
        )
    }

    Spacer(Modifier.height(12.dp))

    // 5. Tube / Analog Warmth
    FxExpandableCard(
        title = stringResource(R.string.mochy_fx_tube_title),
        subtitle = if (audioFx.tubeWarmthEnabled) {
            "${(audioFx.tubeDrive * 100f).roundToInt()}% · Mix ${(audioFx.tubeMix * 100f).roundToInt()}%"
        } else {
            stringResource(R.string.mochy_fx_tube_subtitle)
        },
        enabled = audioFx.tubeWarmthEnabled,
        onToggle = { on ->
            haptics.play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
            MochyAudioLabStore.updateAudioFx { it.copy(tubeWarmthEnabled = on) }
        },
    ) {
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_tube_drive),
            valueText = "${(audioFx.tubeDrive * 100f).roundToInt()}%",
            value = audioFx.tubeDrive,
            valueRange = 0f..1f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateAudioFx { it.copy(tubeDrive = v) } },
        )
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_mix),
            valueText = "${(audioFx.tubeMix * 100f).roundToInt()}%",
            value = audioFx.tubeMix,
            valueRange = 0f..1f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateAudioFx { it.copy(tubeMix = v) } },
        )
    }

    Spacer(Modifier.height(12.dp))

    // 6. Dynamic Range Compressor / Night Mode
    FxExpandableCard(
        title = stringResource(R.string.mochy_fx_comp_title),
        subtitle = if (audioFx.compressorEnabled) {
            "${compressorPresetLabel(audioFx.compressorPreset)} · ${(audioFx.compressorAmount * 100f).roundToInt()}%"
        } else {
            stringResource(R.string.mochy_fx_comp_subtitle)
        },
        enabled = audioFx.compressorEnabled,
        onToggle = { on ->
            haptics.play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
            MochyAudioLabStore.updateAudioFx { it.copy(compressorEnabled = on) }
        },
    ) {
        MochyChipBar(
            chips = listOf(
                Triple("gentle", stringResource(R.string.mochy_fx_comp_gentle), null),
                Triple("night", stringResource(R.string.mochy_fx_comp_night), null),
                Triple("punchy", stringResource(R.string.mochy_fx_comp_punchy), null),
            ),
            selectedKey = audioFx.compressorPreset,
            enabled = true,
            onSelect = { p -> MochyAudioLabStore.updateAudioFx { it.copy(compressorPreset = p) } },
        )
        Spacer(Modifier.height(10.dp))
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_strength),
            valueText = "${(audioFx.compressorAmount * 100f).roundToInt()}%",
            value = audioFx.compressorAmount,
            valueRange = 0f..1f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateAudioFx { it.copy(compressorAmount = v) } },
        )
    }

    Spacer(Modifier.height(12.dp))

    // 7. Freeverb Room Reverb Card
    FxExpandableCard(
        title = stringResource(R.string.mochy_fx_reverb_title),
        subtitle = if (reverb.enabled) {
            MochyReverbPresets.All.firstOrNull { it.id == reverb.presetId }?.let { reverbPresetLabel(it.id) }
                ?: stringResource(R.string.eq_preset_custom)
        } else {
            stringResource(R.string.off)
        },
        enabled = reverb.enabled,
        onToggle = { on ->
            haptics.play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
            MochyAudioLabStore.updateReverb { it.copy(enabled = on) }
        },
    ) {
        MochyChipBar(
            chips = MochyReverbPresets.All.map { Triple(it.id, reverbPresetLabel(it.id), null) },
            selectedKey = reverb.presetId ?: "",
            enabled = true,
            onSelect = { id ->
                MochyReverbPresets.All.firstOrNull { it.id == id }?.let { preset ->
                    MochyAudioLabStore.updateReverb { it.withPreset(preset) }
                }
            },
        )
        Spacer(Modifier.height(12.dp))
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_mix),
            valueText = "${(reverb.mix * 100f).roundToInt()}%",
            value = reverb.mix,
            valueRange = 0f..1f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateReverb { it.copy(mix = v, presetId = null) } },
        )
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_room_size),
            valueText = "${(reverb.roomSize * 100f).roundToInt()}%",
            value = reverb.roomSize,
            valueRange = 0f..1f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateReverb { it.copy(roomSize = v, presetId = null) } },
        )
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_damping),
            valueText = "${(reverb.damping * 100f).roundToInt()}%",
            value = reverb.damping,
            valueRange = 0f..1f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateReverb { it.copy(damping = v, presetId = null) } },
        )
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_width),
            valueText = "${(reverb.width * 100f).roundToInt()}%",
            value = reverb.width,
            valueRange = 0f..1f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateReverb { it.copy(width = v, presetId = null) } },
        )
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_pre_delay),
            valueText = "${reverb.preDelayMs.roundToInt()} ms",
            value = reverb.preDelayMs,
            valueRange = 0f..150f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateReverb { it.copy(preDelayMs = v, presetId = null) } },
        )
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_low_cut),
            valueText = "${reverb.lowCutHz.roundToInt()} Hz",
            value = reverb.lowCutHz,
            valueRange = 20f..1000f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateReverb { it.copy(lowCutHz = v, presetId = null) } },
        )
    }

    Spacer(Modifier.height(12.dp))

    // 8. Stereo Echo / Ping-Pong Delay
    FxExpandableCard(
        title = stringResource(R.string.mochy_fx_echo_title),
        subtitle = if (audioFx.echoEnabled) {
            "${audioFx.echoDelayMs.roundToInt()} ms · ${(audioFx.echoMix * 100f).roundToInt()}%"
        } else {
            stringResource(R.string.mochy_fx_echo_subtitle)
        },
        enabled = audioFx.echoEnabled,
        onToggle = { on ->
            haptics.play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
            MochyAudioLabStore.updateAudioFx { it.copy(echoEnabled = on) }
        },
    ) {
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_echo_time),
            valueText = "${audioFx.echoDelayMs.roundToInt()} ms",
            value = audioFx.echoDelayMs,
            valueRange = 60f..600f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateAudioFx { it.copy(echoDelayMs = v) } },
        )
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_echo_feedback),
            valueText = "${(audioFx.echoFeedback * 100f).roundToInt()}%",
            value = audioFx.echoFeedback,
            valueRange = 0f..0.75f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateAudioFx { it.copy(echoFeedback = v) } },
        )
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_mix),
            valueText = "${(audioFx.echoMix * 100f).roundToInt()}%",
            value = audioFx.echoMix,
            valueRange = 0f..0.8f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateAudioFx { it.copy(echoMix = v) } },
        )
        FxInlineToggleRow(
            label = stringResource(R.string.mochy_fx_echo_pingpong),
            checked = audioFx.echoPingPong,
            enabled = true,
            onCheckedChange = { on ->
                haptics.play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
                MochyAudioLabStore.updateAudioFx { it.copy(echoPingPong = on) }
            },
        )
    }

    Spacer(Modifier.height(12.dp))

    // 9. 8D Audio Card
    FxExpandableCard(
        title = stringResource(R.string.mochy_fx_8d_title),
        subtitle = if (eightD.enabled) {
            String.format(Locale.US, "%.2f Hz · %d%%", eightD.rotationSpeedHz, (eightD.depth * 100f).roundToInt())
        } else {
            stringResource(R.string.mochy_fx_8d_subtitle)
        },
        enabled = eightD.enabled,
        onToggle = { on ->
            haptics.play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
            MochyAudioLabStore.updateEightD { it.copy(enabled = on) }
        },
    ) {
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_8d_speed),
            valueText = String.format(Locale.US, "%.2f Hz", eightD.rotationSpeedHz),
            value = eightD.rotationSpeedHz,
            valueRange = 0.05f..0.5f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateEightD { it.copy(rotationSpeedHz = v) } },
        )
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_8d_depth),
            valueText = "${(eightD.depth * 100f).roundToInt()}%",
            value = eightD.depth,
            valueRange = 0f..1f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateEightD { it.copy(depth = v) } },
        )
    }

    Spacer(Modifier.height(12.dp))

    // 10. 2D/3D Acoustic Room Spatial Stage (ported from Mochy 10.3.0 SeatPanAudioProcessor + RoomSpatialStage)
    FxExpandableCard(
        title = stringResource(R.string.mochy_fx_stage_title),
        subtitle = if (spatialStage.enabled) {
            spatialStageStatusLabel(spatialStage)
        } else {
            stringResource(R.string.mochy_fx_stage_subtitle)
        },
        enabled = spatialStage.enabled,
        onToggle = { on ->
            haptics.play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
            MochyAudioLabStore.updateSpatialStage { it.copy(enabled = on) }
        },
    ) {
        MochyChipBar(
            chips = MochySpatialStagePresets.All.map { Triple(it.id, spatialStagePresetLabel(it.id), null) },
            selectedKey = spatialStage.presetId.orEmpty(),
            enabled = true,
            onSelect = { id ->
                haptics.play(Haptic.Select)
                MochyAudioLabStore.applySpatialStagePreset(id)
            },
        )
        Spacer(Modifier.height(10.dp))
        SpatialStagePad(
            seatX = spatialStage.seatX,
            depth = spatialStage.depth,
            onMove = { newX, newDepth ->
                MochyAudioLabStore.updateSpatialStage {
                    it.copy(seatX = newX, depth = newDepth, presetId = null)
                }
            },
        )
        Spacer(Modifier.height(8.dp))
        MochyLabeledSlider(
            label = stringResource(R.string.mochy_fx_stage_head_shadow),
            valueText = "${(spatialStage.headShadow * 100f).roundToInt()}%",
            value = spatialStage.headShadow,
            valueRange = 0f..1f,
            enabled = true,
            onValueChange = { v -> MochyAudioLabStore.updateSpatialStage { it.copy(headShadow = v, presetId = null) } },
        )
    }

    Spacer(Modifier.height(12.dp))

    // 11. Spatial Audio quick switch
    MochyLabCard(padding = 16.dp) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.spatial_audio),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(R.string.mochy_fx_spatial_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IosSwitch(
                checked = spatialAudio,
                onCheckedChange = { on ->
                    haptics.play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
                    onSpatialChange(on)
                },
            )
        }
    }
}

@Composable
private fun FxExpandableCard(
    title: String,
    subtitle: String,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    MochyLabCard(padding = 16.dp) {
        Column(Modifier.fillMaxWidth().animateContentSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggle(!enabled) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IosSwitch(
                    checked = enabled,
                    onCheckedChange = onToggle,
                )
            }
            AnimatedVisibility(
                visible = enabled,
                enter = expandVertically(tween(220)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(120)),
            ) {
                Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                        thickness = 0.5.dp,
                    )
                    Spacer(Modifier.height(10.dp))
                    content()
                }
            }
        }
    }
}

@Composable
private fun FxInlineToggleRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val rowAlpha by animateFloatAsState(if (enabled) 1f else 0.45f, tween(180), label = "fxToggleAlpha")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = rowAlpha }
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        IosSwitch(
            checked = checked,
            onCheckedChange = { if (enabled) onCheckedChange(it) },
        )
    }
}

@Composable
private fun fxVibeLabel(id: String): String = when (id) {
    "off" -> stringResource(R.string.mochy_fx_vibe_off)
    "club_bass" -> stringResource(R.string.mochy_fx_vibe_club_bass)
    "concert" -> stringResource(R.string.mochy_fx_vibe_concert)
    "warm_vinyl" -> stringResource(R.string.mochy_fx_vibe_warm_vinyl)
    "vocal_studio" -> stringResource(R.string.mochy_fx_vibe_vocal_studio)
    "night" -> stringResource(R.string.mochy_fx_vibe_night)
    "dream_8d" -> stringResource(R.string.mochy_fx_vibe_dream_8d)
    else -> id
}

@Composable
private fun crossfeedPresetLabel(id: String): String = when (id) {
    "studio" -> stringResource(R.string.mochy_fx_crossfeed_studio)
    "warm" -> stringResource(R.string.mochy_fx_crossfeed_warm)
    else -> stringResource(R.string.mochy_fx_crossfeed_natural)
}

@Composable
private fun compressorPresetLabel(id: String): String = when (id) {
    "gentle" -> stringResource(R.string.mochy_fx_comp_gentle)
    "punchy" -> stringResource(R.string.mochy_fx_comp_punchy)
    else -> stringResource(R.string.mochy_fx_comp_night)
}

@Composable
private fun SpatialStagePad(
    seatX: Float,
    depth: Float,
    onMove: (seatX: Float, depth: Float) -> Unit,
) {
    val haptics = rememberHaptics()
    val primary = MaterialTheme.colorScheme.primary
    val surfaceColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)
    val outlineColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    val onSurface = MaterialTheme.colorScheme.onSurface
    var snappedCenter by remember { mutableStateOf(abs(seatX) < 0.05f) }

    fun updateFromOffset(offset: Offset, size: Size) {
        val padX = size.width * 0.14f
        val topY = size.height * 0.22f
        val bottomY = size.height * 0.88f
        val rawX = (((offset.x - padX) / (size.width - padX * 2f)).coerceIn(0f, 1f) * 2f) - 1f
        val rawDepth = 1f - (((offset.y - topY) / (bottomY - topY)).coerceIn(0f, 1f) * 2f)
        val magneticX = if (abs(rawX) < 0.06f) 0f else rawX
        val nowCenter = magneticX == 0f
        if (nowCenter && !snappedCenter) {
            haptics.play(Haptic.Tick)
        }
        snappedCenter = nowCenter
        onMove(magneticX, rawDepth)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(188.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(surfaceColor)
            .border(0.75.dp, outlineColor, RoundedCornerShape(16.dp))
            .pointerInput(Unit) {
                detectTapGestures { pos ->
                    haptics.play(Haptic.Select)
                    updateFromOffset(pos, Size(size.width.toFloat(), size.height.toFloat()))
                }
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { pos ->
                        haptics.play(Haptic.Tick)
                        updateFromOffset(pos, Size(size.width.toFloat(), size.height.toFloat()))
                    },
                ) { change, _ ->
                    change.consume()
                    updateFromOffset(change.position, Size(size.width.toFloat(), size.height.toFloat()))
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val frontLeft = Offset(w * 0.20f, h * 0.17f)
            val frontRight = Offset(w * 0.80f, h * 0.17f)
            val backLeft = Offset(w * 0.07f, h * 0.90f)
            val backRight = Offset(w * 0.93f, h * 0.90f)

            // Perspective 3D acoustic room floor trapezoid
            val floorPath = Path().apply {
                moveTo(frontLeft.x, frontLeft.y)
                lineTo(frontRight.x, frontRight.y)
                lineTo(backRight.x, backRight.y)
                lineTo(backLeft.x, backLeft.y)
                close()
            }
            drawPath(
                path = floorPath,
                brush = Brush.verticalGradient(
                    colors = listOf(primary.copy(alpha = 0.14f), Color.Transparent),
                    startY = frontLeft.y,
                    endY = backLeft.y,
                ),
            )
            drawPath(path = floorPath, color = outlineColor, style = Stroke(width = 1.2.dp.toPx()))

            // Perspective depth rows + center axis
            for (row in 1..3) {
                val t = row / 4f
                val y = frontLeft.y + (backLeft.y - frontLeft.y) * t
                val lx = frontLeft.x + (backLeft.x - frontLeft.x) * t
                val rx = frontRight.x + (backRight.x - frontRight.x) * t
                drawLine(
                    color = outlineColor.copy(alpha = 0.45f),
                    start = Offset(lx, y),
                    end = Offset(rx, y),
                    strokeWidth = 0.8.dp.toPx(),
                )
            }
            drawLine(
                color = outlineColor.copy(alpha = 0.5f),
                start = Offset(w * 0.5f, frontLeft.y),
                end = Offset(w * 0.5f, backLeft.y),
                strokeWidth = 0.9.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)),
            )

            // Acoustic wavefront arcs radiating from front stage speakers
            val stageCenter = Offset(w * 0.5f, frontLeft.y)
            for (ring in 1..3) {
                val radius = w * (0.14f * ring)
                drawArc(
                    color = primary.copy(alpha = 0.24f - ring * 0.05f),
                    startAngle = 20f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(stageCenter.x - radius, stageCenter.y - radius * 0.45f),
                    size = Size(radius * 2f, radius * 1.45f),
                    style = Stroke(width = 1.2.dp.toPx(), cap = StrokeCap.Round),
                )
            }

            // Virtual Left & Right Speakers at the front of the room
            val speakerW = 22.dp.toPx()
            val speakerH = 10.dp.toPx()
            val leftSpeaker = Offset(w * 0.27f, h * 0.14f)
            val rightSpeaker = Offset(w * 0.73f, h * 0.14f)
            listOf(leftSpeaker, rightSpeaker).forEach { sp ->
                drawRoundRect(
                    color = primary.copy(alpha = 0.85f),
                    topLeft = Offset(sp.x - speakerW / 2f, sp.y - speakerH / 2f),
                    size = Size(speakerW, speakerH),
                    cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                )
            }

            // Compute listener seat position in perspective coordinates
            val depthFrac = ((1f - depth) * 0.5f).coerceIn(0f, 1f)
            val seatY = (h * 0.22f) + (h * 0.88f - h * 0.22f) * depthFrac
            val rowLeft = frontLeft.x + (backLeft.x - frontLeft.x) * depthFrac
            val rowRight = frontRight.x + (backRight.x - frontRight.x) * depthFrac
            val seatCenterX = (rowLeft + rowRight) * 0.5f + seatX * ((rowRight - rowLeft) * 0.42f)
            val seatPos = Offset(seatCenterX, seatY)

            // Acoustic sightlines from both speakers to the listener
            drawLine(
                color = primary.copy(alpha = 0.35f),
                start = leftSpeaker,
                end = seatPos,
                strokeWidth = 1.2.dp.toPx(),
            )
            drawLine(
                color = primary.copy(alpha = 0.35f),
                start = rightSpeaker,
                end = seatPos,
                strokeWidth = 1.2.dp.toPx(),
            )

            // Glowing listener avatar dot
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(primary.copy(alpha = 0.48f), Color.Transparent),
                    center = seatPos,
                    radius = 24.dp.toPx(),
                ),
                radius = 24.dp.toPx(),
                center = seatPos,
            )
            drawCircle(
                color = primary,
                radius = 10.dp.toPx(),
                center = seatPos,
            )
            drawCircle(
                color = onSurface,
                radius = 3.5.dp.toPx(),
                center = seatPos,
            )
        }

        // Front / Back room labels
        Text(
            text = "L · STAGE · R",
            style = MaterialTheme.typography.labelSmall,
            color = primary.copy(alpha = 0.85f),
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 6.dp),
        )
        Text(
            text = stringResource(R.string.mochy_fx_stage_drag_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 6.dp),
        )
    }
}

private fun spatialStageStatusLabel(stage: MochySpatialStageSettings): String {
    val lr = when {
        abs(stage.seatX) < 0.08f -> "Center"
        stage.seatX < 0f -> "L ${(-stage.seatX * 100f).roundToInt()}%"
        else -> "R ${(stage.seatX * 100f).roundToInt()}%"
    }
    val fb = when {
        stage.depth >= 0.45f -> "Front"
        stage.depth <= -0.45f -> "Back"
        else -> "Mid"
    }
    return "$lr · $fb"
}

@Composable
private fun spatialStagePresetLabel(id: String): String = when (id) {
    "front_row" -> stringResource(R.string.mochy_fx_stage_front_row)
    "studio_desk" -> stringResource(R.string.mochy_fx_stage_studio_desk)
    "back_hall" -> stringResource(R.string.mochy_fx_stage_back_hall)
    "left_balcony" -> stringResource(R.string.mochy_fx_stage_left_wing)
    "right_balcony" -> stringResource(R.string.mochy_fx_stage_right_wing)
    else -> stringResource(R.string.mochy_fx_stage_center)
}

@Composable
private fun reverbPresetLabel(id: String): String = when (id) {
    "room" -> stringResource(R.string.mochy_fx_reverb_room)
    "studio" -> stringResource(R.string.mochy_fx_reverb_studio)
    "bathroom" -> stringResource(R.string.mochy_fx_reverb_bathroom)
    "plate" -> "Plate"
    "hall" -> stringResource(R.string.mochy_fx_reverb_hall)
    "cathedral" -> stringResource(R.string.mochy_fx_reverb_cathedral)
    "stadium" -> stringResource(R.string.mochy_fx_reverb_stadium)
    "dream" -> stringResource(R.string.mochy_fx_reverb_dream)
    else -> id
}
