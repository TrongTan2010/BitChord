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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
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
import com.music.bitchord.playback.mochy.MochyHeadphoneForm
import com.music.bitchord.playback.mochy.MochyResponseCurve
import com.music.bitchord.playback.mochy.MochyReverbPresets
import com.music.bitchord.playback.mochy.MochyReverbSettings
import com.music.bitchord.ui.components.IosSwitch
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import kotlinx.coroutines.launch
import java.util.Locale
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

// ---- Audio FX Tab (Reverb, 8D Audio, Spatial Audio) ------------------------

@Composable
internal fun MochyAudioFxSection(
    reverb: MochyReverbSettings,
    eightD: MochyEightDSettings,
    spatialAudio: Boolean,
    onSpatialChange: (Boolean) -> Unit,
) {
    val haptics = rememberHaptics()

    // 1. Freeverb Room Reverb Card
    MochySectionHeader(stringResource(R.string.mochy_fx_reverb_title))
    MochyLabCard(padding = 16.dp) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.mochy_fx_reverb_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = if (reverb.enabled) {
                        MochyReverbPresets.All.firstOrNull { it.id == reverb.presetId }?.let { reverbPresetLabel(it.id) }
                            ?: stringResource(R.string.eq_preset_custom)
                    } else {
                        stringResource(R.string.off)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IosSwitch(
                checked = reverb.enabled,
                onCheckedChange = { on ->
                    haptics.play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
                    MochyAudioLabStore.updateReverb { it.copy(enabled = on) }
                },
            )
        }
        val revAlpha by animateFloatAsState(if (reverb.enabled) 1f else 0.4f, tween(200), label = "revAlpha")
        Column(Modifier.graphicsLayer { alpha = revAlpha }) {
            Spacer(Modifier.height(12.dp))
            MochyChipBar(
                chips = MochyReverbPresets.All.map { Triple(it.id, reverbPresetLabel(it.id), null) },
                selectedKey = reverb.presetId ?: "",
                enabled = reverb.enabled,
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
                enabled = reverb.enabled,
                onValueChange = { v -> MochyAudioLabStore.updateReverb { it.copy(mix = v, presetId = null) } },
            )
            MochyLabeledSlider(
                label = stringResource(R.string.mochy_fx_room_size),
                valueText = "${(reverb.roomSize * 100f).roundToInt()}%",
                value = reverb.roomSize,
                valueRange = 0f..1f,
                enabled = reverb.enabled,
                onValueChange = { v -> MochyAudioLabStore.updateReverb { it.copy(roomSize = v, presetId = null) } },
            )
            MochyLabeledSlider(
                label = stringResource(R.string.mochy_fx_damping),
                valueText = "${(reverb.damping * 100f).roundToInt()}%",
                value = reverb.damping,
                valueRange = 0f..1f,
                enabled = reverb.enabled,
                onValueChange = { v -> MochyAudioLabStore.updateReverb { it.copy(damping = v, presetId = null) } },
            )
            MochyLabeledSlider(
                label = stringResource(R.string.mochy_fx_width),
                valueText = "${(reverb.width * 100f).roundToInt()}%",
                value = reverb.width,
                valueRange = 0f..1f,
                enabled = reverb.enabled,
                onValueChange = { v -> MochyAudioLabStore.updateReverb { it.copy(width = v, presetId = null) } },
            )
            MochyLabeledSlider(
                label = stringResource(R.string.mochy_fx_pre_delay),
                valueText = "${reverb.preDelayMs.roundToInt()} ms",
                value = reverb.preDelayMs,
                valueRange = 0f..150f,
                enabled = reverb.enabled,
                onValueChange = { v -> MochyAudioLabStore.updateReverb { it.copy(preDelayMs = v, presetId = null) } },
            )
            MochyLabeledSlider(
                label = stringResource(R.string.mochy_fx_low_cut),
                valueText = "${reverb.lowCutHz.roundToInt()} Hz",
                value = reverb.lowCutHz,
                valueRange = 20f..1000f,
                enabled = reverb.enabled,
                onValueChange = { v -> MochyAudioLabStore.updateReverb { it.copy(lowCutHz = v, presetId = null) } },
            )
        }
    }

    Spacer(Modifier.height(14.dp))

    // 2. 8D Audio Card
    MochySectionHeader(stringResource(R.string.mochy_fx_8d_title))
    MochyLabCard(padding = 16.dp) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.mochy_fx_8d_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(R.string.mochy_fx_8d_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IosSwitch(
                checked = eightD.enabled,
                onCheckedChange = { on ->
                    haptics.play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
                    MochyAudioLabStore.updateEightD { it.copy(enabled = on) }
                },
            )
        }
        val eightDAlpha by animateFloatAsState(if (eightD.enabled) 1f else 0.4f, tween(200), label = "8dAlpha")
        Column(Modifier.graphicsLayer { alpha = eightDAlpha }) {
            Spacer(Modifier.height(10.dp))
            MochyLabeledSlider(
                label = stringResource(R.string.mochy_fx_8d_speed),
                valueText = String.format(Locale.US, "%.2f Hz", eightD.rotationSpeedHz),
                value = eightD.rotationSpeedHz,
                valueRange = 0.05f..0.5f,
                enabled = eightD.enabled,
                onValueChange = { v -> MochyAudioLabStore.updateEightD { it.copy(rotationSpeedHz = v) } },
            )
            MochyLabeledSlider(
                label = stringResource(R.string.mochy_fx_8d_depth),
                valueText = "${(eightD.depth * 100f).roundToInt()}%",
                value = eightD.depth,
                valueRange = 0f..1f,
                enabled = eightD.enabled,
                onValueChange = { v -> MochyAudioLabStore.updateEightD { it.copy(depth = v) } },
            )
        }
    }

    Spacer(Modifier.height(14.dp))

    // 3. Spatial Audio quick switch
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
