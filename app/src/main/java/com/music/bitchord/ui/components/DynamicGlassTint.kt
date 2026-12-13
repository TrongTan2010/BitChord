package com.music.bitchord.ui.components

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.toBitmap
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * State holder for the dynamic iOS 26 Liquid Glass tint color.
 * Provided as [State] so color animation ticks only invalidate readers instead of
 * recomposing the root [BitChordApp] at 90Hz/120Hz.
 */
val LocalDynamicGlassTint = compositionLocalOf<State<Color?>> { mutableStateOf(null) }

data class GlassAccentPreset(
    val name: String,
    val argb: Int,
)

val GLASS_ACCENT_PRESETS = listOf(
    GlassAccentPreset("Auto", 0),
    GlassAccentPreset("Ocean", 0xFF0A84FF.toInt()),
    GlassAccentPreset("Indigo", 0xFF5E5CE6.toInt()),
    GlassAccentPreset("Emerald", 0xFF30D158.toInt()),
    GlassAccentPreset("Coral", 0xFFFF375F.toInt()),
    GlassAccentPreset("Gold", 0xFFFF9F0A.toInt()),
)

/**
 * Asynchronously samples the playing track's cover art at thumbnail size off the main thread
 * and smoothly animates the resulting Liquid Glass tint color using a gentle spring curve.
 */
@Composable
fun rememberDynamicGlassTintState(song: Song?): State<Color?> {
    val liquidGlassEnabled by AppSettings.liquidGlass.collectAsStateWithLifecycle()
    val dynamicEnabled by AppSettings.liquidGlassDynamicTint.collectAsStateWithLifecycle()
    val accentArgb by AppSettings.liquidGlassAccentColor.collectAsStateWithLifecycle()

    val artUrl = song?.artworkAt(128)
    val context = LocalContext.current
    var extracted by remember(artUrl) { mutableStateOf<Color?>(null) }

    LaunchedEffect(artUrl, liquidGlassEnabled, dynamicEnabled) {
        if (!liquidGlassEnabled || !dynamicEnabled || artUrl.isNullOrBlank()) {
            extracted = null
            return@LaunchedEffect
        }
        val sampled = withContext(Dispatchers.IO) {
            runCatching {
                val request = ImageRequest.Builder(context)
                    .data(artUrl)
                    .size(40, 40)
                    .precision(Precision.INEXACT)
                    .allowHardware(false)
                    .build()
                val result = SingletonImageLoader.get(context).execute(request)
                val bitmap = (result as? SuccessResult)?.image?.toBitmap() ?: return@runCatching null
                withContext(Dispatchers.Default) {
                    extractDominantAccent(bitmap)
                }
            }.getOrNull()
        }
        extracted = sampled
    }

    val rawTarget: Color? = when {
        !liquidGlassEnabled -> null
        accentArgb != 0 && dynamicEnabled && extracted != null ->
            lerp(Color(accentArgb), extracted!!, 0.25f)
        accentArgb != 0 -> Color(accentArgb)
        dynamicEnabled -> extracted
        else -> null
    }

    val animatedState = animateColorAsState(
        targetValue = rawTarget ?: Color.Transparent,
        animationSpec = spring(
            dampingRatio = 0.85f,
            stiffness = 220f,
        ),
        label = "liquidGlassDynamicTint",
    )
    val hasTarget = rawTarget != null
    return remember(hasTarget, animatedState) {
        derivedStateOf {
            val value = animatedState.value
            if (!hasTarget && value.alpha <= 0.01f) null else value
        }
    }
}

@Composable
fun rememberLiquidGlassPillShape(): CornerBasedShape {
    val radiusDp by AppSettings.liquidGlassCornerRadiusDp.collectAsStateWithLifecycle()
    return remember(radiusDp) {
        if (radiusDp >= 30) RoundedCornerShape(percent = 50) else RoundedCornerShape(radiusDp.dp)
    }
}

internal fun extractDominantAccent(bitmap: Bitmap): Color? {
    val w = bitmap.width
    val h = bitmap.height
    if (w <= 0 || h <= 0) return null

    var rSum = 0L
    var gSum = 0L
    var bSum = 0L
    var weightSum = 0.0
    val hsv = FloatArray(3)

    val stepX = (w / 16).coerceAtLeast(1)
    val stepY = (h / 16).coerceAtLeast(1)
    var y = 0
    while (y < h) {
        var x = 0
        while (x < w) {
            val px = bitmap.getPixel(x, y)
            val alpha = AndroidColor.alpha(px)
            if (alpha >= 128) {
                AndroidColor.colorToHSV(px, hsv)
                val sat = hsv[1]
                val value = hsv[2]
                if (value in 0.14f..0.94f) {
                    val weight = 0.2 + (sat * sat * 2.5)
                    rSum += (AndroidColor.red(px) * weight).toLong()
                    gSum += (AndroidColor.green(px) * weight).toLong()
                    bSum += (AndroidColor.blue(px) * weight).toLong()
                    weightSum += weight
                }
            }
            x += stepX
        }
        y += stepY
    }

    if (weightSum <= 0.0) return null
    val r = (rSum / weightSum).toInt().coerceIn(0, 255)
    val g = (gSum / weightSum).toInt().coerceIn(0, 255)
    val b = (bSum / weightSum).toInt().coerceIn(0, 255)

    AndroidColor.RGBToHSV(r, g, b, hsv)
    hsv[1] = hsv[1].coerceAtLeast(0.35f).coerceAtMost(0.88f)
    hsv[2] = hsv[2].coerceIn(0.42f, 0.85f)
    return Color(AndroidColor.HSVToColor(hsv))
}
