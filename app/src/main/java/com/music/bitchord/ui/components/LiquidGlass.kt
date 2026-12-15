/*
 * The glass rendering itself is Kyant0/backdrop (Apache-2.0), vendored at
 * [com.music.bitchord.ui.components.backdrop] — see that package for the
 * upstream attribution. This file is the integration glue, adapted from
 * EchoMusicApp/Echo-Music's GlassEffectConfig/Modifier.liquidGlass
 * (GPL-3.0), cut down from Echo's full per-component/vibrancy-slider config
 * to the single on/off switch BitChord exposes in Settings. It is used by the
 * floating nav bar and, while enabled, the app-wide floating top controls.
 */
package com.music.bitchord.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.components.backdrop.Backdrop
import com.music.bitchord.ui.components.backdrop.backdrops.LayerBackdrop
import com.music.bitchord.ui.components.backdrop.drawBackdrop
import com.music.bitchord.ui.components.backdrop.effects.blur
import com.music.bitchord.ui.components.backdrop.effects.colorControls
import com.music.bitchord.ui.components.backdrop.effects.lens
import com.music.bitchord.ui.components.backdrop.highlight.Highlight
import com.music.bitchord.ui.components.backdrop.highlight.HighlightElement
import com.music.bitchord.ui.components.backdrop.internal.ShapeProvider
import com.music.bitchord.ui.components.backdrop.shadow.Shadow
import androidx.compose.ui.unit.dp

/** Whether the liquid glass nav bar is turned on — see [AppSettings.liquidGlass]. */
val LocalLiquidGlassEnabled = staticCompositionLocalOf { false }

/** The backdrop content (app UI) that a liquid glass surface samples from. */
val LocalAppBackdrop = staticCompositionLocalOf<Backdrop> { error("No AppBackdrop provided") }

/**
 * Where a [liquidGlass] surface composed under it also records the glass it
 * draws — the sampled, blurred and tinted backdrop, without its rim or shadow —
 * so a lens above it can refract that surface rather than the page behind it.
 * The tab bar's travelling selection pill is the one reader; see
 * [com.music.bitchord.ui.components.floatingtabbar.GlassSelectionPill].
 */
internal val LocalGlassExport = compositionLocalOf<LayerBackdrop?> { null }

/**
 * The backdrop blur pipeline requires [android.graphics.RenderEffect] on a
 * [android.graphics.RenderNode], available from Android 12 (API 31).
 */
fun isGlassSupported(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt >= Build.VERSION_CODES.S

/** Apple-matched defaults (Echo's GlassEffectConfig()), fixed rather than user sliders. */
private const val VIBRANCY = 1f
private const val BLUR_RADIUS_DP = 8f
private const val LENS_HEIGHT = 0.5f
private const val LENS_AMOUNT = 0.5f
private const val LENS_MAX_DP = 48f
private const val SURFACE_OPACITY = 0.4f

/**
 * Resolution fraction the glass surface records and processes its backdrop at.
 *
 * A third, which is what Echo's `glassResolutionScale` comes to at this blur
 * radius. It was briefly raised to a half while the sharp-text bug was being
 * chased — wrongly, as it turned out: the cause was a transparent backdrop, not
 * the resample (see MainActivity's `paintBackdrop`). A third is nine times fewer
 * pixels than full resolution through the colour matrix, the blur and the lens
 * shader, on as many as six surfaces at once in the middle of a fold, and the
 * blur is what hides the upscale.
 */
private const val GLASS_RESOLUTION_SCALE = 0.33f

/**
 * The blur and resolution under [AppSettings.glassPerformance]. With no lens to
 * bend what is behind it, the frost alone has to break up a page's text, so it
 * is twice the radius — and that wider blur hides a smaller recording, which
 * takes the surface from about 11% of its pixels to about 6%.
 */
private const val FROST_BLUR_RADIUS_DP = 16f
private const val FROST_RESOLUTION_SCALE = 0.25f

/**
 * The hairline along a bar's edge, and what stands in for the glass rim
 * wherever the glass itself is not drawn.
 *
 * A surface filled with the theme's own `surface` colour has no edge of its own
 * against a dark page — it is the same near-black the page is. The glass gets
 * its edge from [Highlight], and this is that edge for everything that does not.
 */
internal val GLASS_EDGE_WIDTH = 0.75.dp
internal val GLASS_EDGE_COLOR = Color.White.copy(alpha = 0.16f)

/**
 * Diagonal directional specular rim matching Apple's iOS 26/27 Liquid Glass:
 * bright crystalline light catch at top-left, whispering across the midsection,
 * with a soft luminous bounce at bottom-right. Stays crisp even over OLED black.
 */
@Composable
fun ios27SpecularRimBrush(
    isLight: Boolean = MaterialTheme.colorScheme.surface.luminance() > 0.5f,
    strength: Float = 1f,
): Brush {
    val s = strength.coerceIn(0.3f, 1.5f)
    return if (isLight) {
        Brush.linearGradient(
            colorStops = arrayOf(
                0.0f to Color.White.copy(alpha = (0.92f * s).coerceAtMost(1f)),
                0.35f to Color.Black.copy(alpha = (0.06f * s).coerceAtMost(0.18f)),
                0.70f to Color.Black.copy(alpha = (0.04f * s).coerceAtMost(0.14f)),
                1.0f to Color.White.copy(alpha = (0.58f * s).coerceAtMost(0.85f)),
            ),
        )
    } else {
        Brush.linearGradient(
            colorStops = arrayOf(
                0.0f to Color.White.copy(alpha = (0.34f * s).coerceAtMost(0.55f)),
                0.35f to Color.White.copy(alpha = (0.08f * s).coerceAtMost(0.18f)),
                0.70f to Color.White.copy(alpha = (0.04f * s).coerceAtMost(0.12f)),
                1.0f to Color.White.copy(alpha = (0.20f * s).coerceAtMost(0.36f)),
            ),
        )
    }
}

/** Subtle top-to-bottom internal glass sheen so curved surfaces hold depth on OLED black. */
@Composable
fun ios27InnerSheenBrush(
    isLight: Boolean = MaterialTheme.colorScheme.surface.luminance() > 0.5f,
    strength: Float = 1f,
): Brush {
    val s = strength.coerceIn(0.3f, 1.5f)
    return if (isLight) {
        Brush.verticalGradient(
            colorStops = arrayOf(
                0.0f to Color.White.copy(alpha = (0.48f * s).coerceAtMost(0.75f)),
                0.45f to Color.White.copy(alpha = (0.10f * s).coerceAtMost(0.25f)),
                1.0f to Color.Transparent,
            ),
        )
    } else {
        Brush.verticalGradient(
            colorStops = arrayOf(
                0.0f to Color.White.copy(alpha = (0.085f * s).coerceAtMost(0.16f)),
                0.42f to Color.White.copy(alpha = (0.02f * s).coerceAtMost(0.05f)),
                1.0f to Color.White.copy(alpha = (0.01f * s).coerceAtMost(0.03f)),
            ),
        )
    }
}

/**
 * Lightweight iOS 27 Liquid Glass grouped card surface (for Settings cards,
 * Sound Tuner cards, and popovers): zero backdrop-capture overhead, crisp
 * specular bevel rim, subtle top gloss sheen, and gentle artwork tint harmony
 * when Dynamic Glass Tint is active.
 */
@Composable
fun Modifier.ios27GlassCard(
    shape: Shape,
    fallbackColor: Color = MaterialTheme.colorScheme.surfaceVariant,
): Modifier {
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val dynamicTint = LocalDynamicGlassTint.current.value
    val baseFill = if (isLight) {
        Color.White.copy(alpha = 0.78f)
    } else {
        androidx.compose.ui.graphics.lerp(fallbackColor, Color(0xFF1C1C20), 0.35f).copy(alpha = 0.86f)
    }
    val tintedFill = if (dynamicTint != null) {
        androidx.compose.ui.graphics.lerp(baseFill, dynamicTint, if (isLight) 0.05f else 0.07f)
    } else {
        baseFill
    }
    return clip(shape)
        .background(tintedFill, shape)
        .background(ios27InnerSheenBrush(isLight = isLight, strength = 0.75f), shape)
        .border(0.85.dp, ios27SpecularRimBrush(isLight = isLight, strength = 0.85f), shape)
}

/**
 * Icon and label colour for content sitting on a glass surface.
 *
 * Glass shows whatever is behind it rather than the theme's surface colour, so
 * the usual onSurface greys have nothing dependable to sit against. Pure black
 * or white off the theme's luminance is the only tint that holds against
 * arbitrary artwork, and it is what Echo's own glass nav bar uses.
 */
@Composable
fun glassContentColor(): Color =
    if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) Color.Black else Color.White

/**
 * Selected-tab indicator colour for a glass surface: white in both themes.
 *
 * In light theme that is the inverse of [glassContentColor], a bright lift
 * behind a dark glyph. In dark theme it is a faint white lift over the bar's
 * dark glass rather than a black scrim pressed into it — the selected tab is
 * raised out of the bar, as on iOS, not sunk.
 */
@Composable
fun glassIndicatorColor(): Color {
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val dynamicTint = LocalDynamicGlassTint.current.value
    if (dynamicTint != null) {
        return dynamicTint.copy(alpha = if (isLight) 0.22f else 0.28f)
    }
    return if (isLight) {
        Color.White.copy(alpha = 0.5f)
    } else {
        Color.White.copy(alpha = DARK_INDICATOR_OPACITY)
    }
}

/** The selected tab's pill in dark theme, a step whiter than the bar. */
private const val DARK_INDICATOR_OPACITY = 0.19f

/**
 * A lightweight visual match for liquid glass over a stable background.
 *
 * This keeps the same translucent tint, directional highlight and hairline as
 * [liquidGlass], but intentionally performs no backdrop capture, blur, lens
 * refraction or shadow rendering. When Liquid Glass is disabled or unsupported,
 * [fallbackColor] preserves the control's existing filled appearance.
 */
@Composable
fun Modifier.lightweightLiquidGlass(
    shape: CornerBasedShape,
    fallbackColor: Color,
): Modifier {
    val useGlass = LocalLiquidGlassEnabled.current && isGlassSupported()
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val baseTint = if (isLight) Color(0xFFFAFAFA) else Color(0xFF121212)
    val dynamicTint = LocalDynamicGlassTint.current.value
    val glassTint = if (dynamicTint != null) {
        androidx.compose.ui.graphics.lerp(baseTint, dynamicTint, if (isLight) 0.14f else 0.22f)
    } else {
        baseTint
    }
    val shapeProvider = remember(shape) { ShapeProvider { shape } }

    return clip(shape)
        .background(
            color = if (useGlass) glassTint.copy(alpha = SURFACE_OPACITY) else fallbackColor,
            shape = shape,
        )
        .then(
            if (useGlass) {
                Modifier
                    .background(ios27InnerSheenBrush(isLight = isLight, strength = 0.9f), shape)
                    .then(
                        HighlightElement(
                            shapeProvider = shapeProvider,
                            highlight = { Highlight.Default },
                        ),
                    )
            } else {
                Modifier
            },
        )
        .border(0.85.dp, ios27SpecularRimBrush(isLight = isLight, strength = if (useGlass) 1.0f else 0.7f), shape)
}

/**
 * Just the rim of liquid glass — the directional [Highlight] that catches the
 * light along a glass edge — for a control that keeps its own fill.
 *
 * Over a flat, stable page the blur and lens of [liquidGlass] would sample a
 * single colour and change nothing a reader could see; the rim is the part
 * that reads as glass. No backdrop capture, so it costs a stroke. Nothing at
 * all while Liquid Glass is off or unsupported.
 */
@Composable
fun Modifier.liquidGlassRim(shape: CornerBasedShape): Modifier {
    if (!LocalLiquidGlassEnabled.current || !isGlassSupported()) return this
    val shapeProvider = remember(shape) { ShapeProvider { shape } }
    return then(
        HighlightElement(
            shapeProvider = shapeProvider,
            highlight = { Highlight.Default },
        ),
    )
}

/**
 * Renders this composable as a liquid glass surface sampling [LocalAppBackdrop]:
 * vibrancy, blur and lens refraction, then a theme-adaptive surface tint (light
 * glass on light theme, dark on dark). Returns the receiver unchanged on devices
 * without RenderEffect support — callers should still gate on [isGlassSupported]
 * to fall back to the regular Haze treatment there.
 */
@Composable
fun Modifier.liquidGlass(
    shape: CornerBasedShape,
    /** Drawn over the glass in place of the theme's default tint, when set. */
    surfaceTint: Color? = null,
): Modifier {
    if (!isGlassSupported()) return this
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    if (reduceDynamicBlur) {
        return background(MaterialTheme.colorScheme.surface, shape)
            .border(GLASS_EDGE_WIDTH, GLASS_EDGE_COLOR, shape)
    }
    val glassPerformance by AppSettings.glassPerformance.collectAsStateWithLifecycle()
    val blurIntensity by AppSettings.liquidGlassBlurIntensity.collectAsStateWithLifecycle()
    val dynamicTintState = LocalDynamicGlassTint.current
    val backdrop = LocalAppBackdrop.current
    val exportedBackdrop = LocalGlassExport.current
    val density = LocalDensity.current
    val resolutionScale = if (glassPerformance) FROST_RESOLUTION_SCALE else GLASS_RESOLUTION_SCALE
    val blurRadiusDp = (if (glassPerformance) FROST_BLUR_RADIUS_DP else BLUR_RADIUS_DP) *
        blurIntensity.coerceIn(0.5f, 1.5f)
    val blurPx = with(density) { blurRadiusDp.dp.toPx() } * resolutionScale
    val lensHeightPx = with(density) { (LENS_HEIGHT * LENS_MAX_DP).dp.toPx() } * resolutionScale
    val lensAmountPx = with(density) { (LENS_AMOUNT * LENS_MAX_DP).dp.toPx() } * resolutionScale
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val themeTint = if (isLight) {
        Color(0xFFFAFAFA)
    } else {
        Color(0xFF121212)
    }
    val blendFraction = if (isLight) 0.16f else 0.24f

    return drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            colorControls(saturation = 1f + 0.5f * VIBRANCY)
            blur(blurPx)
            if (!glassPerformance && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                lens(
                    refractionHeight = lensHeightPx,
                    refractionAmount = lensAmountPx,
                    depthEffect = true,
                    chromaticAberration = true,
                )
            }
        },
        highlight = { Highlight.Default },
        shadow = if (glassPerformance) null else ({ Shadow.Default }),
        onDrawSurface = {
            val resolvedTint = surfaceTint ?: dynamicTintState.value?.let { accent ->
                androidx.compose.ui.graphics.lerp(themeTint, accent, blendFraction)
                    .copy(alpha = SURFACE_OPACITY)
            } ?: themeTint.copy(alpha = SURFACE_OPACITY)
            drawRect(color = resolvedTint, size = size)
        },
        exportedBackdrop = exportedBackdrop,
        backdropScale = resolutionScale,
    )
}
