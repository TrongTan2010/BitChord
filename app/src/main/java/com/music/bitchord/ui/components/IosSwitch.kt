package com.music.bitchord.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics

/**
 * The iOS 26 switch: a wide green capsule and a white pill of a thumb, which
 * stretches a little toward where it is going while pressed.
 *
 * Plain drawing only — a track, a thumb, a shadow. Every settings page has a
 * column of these, and anything heavier per switch is paid that many times
 * over on every scroll frame.
 *
 * It takes Material3's `Switch` call shape so a settings row adopts it by name
 * alone. [thumbContent] and [colors] are accepted and ignored: on is iOS green
 * whatever the theme's accent — the one place the platform keeps its own
 * colour, and the reason it reads as a switch.
 *
 * A null [onCheckedChange] makes it a read-out, the way M3's does: the row
 * around it owns the tap.
 *
 * Interactive, it takes up M3's 48dp touch target around the drawn capsule, as
 * M3's does. The settings rows were spaced around that height — a sub-row has
 * no top padding of its own — and without it they close up on each other.
 *
 * It buzzes when [checked] flips rather than when it is tapped: most rows also
 * toggle from their own `onClick`, which never passes through here, and the
 * value changing is the one thing every path has in common.
 */
@Composable
fun IosSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    @Suppress("UNUSED_PARAMETER") thumbContent: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    @Suppress("UNUSED_PARAMETER") colors: SwitchColors? = null,
) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val position by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 700f),
        label = "iosSwitchThumb",
    )
    val stretch by animateFloatAsState(
        targetValue = if (pressed) 1.24f else 1f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = 820f),
        label = "iosSwitchStretch",
    )
    val pressLiftY by animateFloatAsState(
        targetValue = if (pressed) 1.12f else 1f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = 820f),
        label = "iosSwitchLiftY",
    )
    // iOS 26/27 Liquid Glass switch thumb: turns into a translucent refractive glass
    // droplet while held/pressed, then snaps back to luminous porcelain white.
    val thumbOpacity by animateFloatAsState(
        targetValue = if (pressed) 0.36f else 1f,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 650f),
        label = "iosSwitchGlassAlpha",
    )
    val track by animateColorAsState(
        targetValue = when {
            checked && dark -> Color(0xFF32D75B)
            checked -> Color(0xFF34C759)
            else -> Color(0xFF8E8E93).copy(alpha = if (dark) 0.34f else 0.20f)
        },
        label = "iosSwitchTrack",
    )
    val ltr = LocalLayoutDirection.current == LayoutDirection.Ltr

    val haptics = rememberHaptics()
    // Skips the first run, so a switch scrolling into view stays quiet.
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(checked) {
        if (settled) haptics.play(if (checked) Haptic.ToggleOn else Haptic.ToggleOff)
        settled = true
    }

    val trackSheen = remember(dark, checked) {
        Brush.verticalGradient(
            colors = if (checked) {
                listOf(Color.White.copy(alpha = 0.20f), Color.Transparent, Color.Black.copy(alpha = 0.08f))
            } else if (dark) {
                listOf(Color.Black.copy(alpha = 0.14f), Color.Transparent, Color.White.copy(alpha = 0.07f))
            } else {
                listOf(Color.Black.copy(alpha = 0.08f), Color.Transparent, Color.White.copy(alpha = 0.25f))
            },
        )
    }
    val trackRim = remember(dark, checked) {
        Brush.linearGradient(
            colors = if (checked) {
                listOf(Color.White.copy(alpha = 0.36f), Color.White.copy(alpha = 0.12f))
            } else if (dark) {
                listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.07f))
            } else {
                listOf(Color.Black.copy(alpha = 0.10f), Color.White.copy(alpha = 0.45f))
            },
        )
    }
    val thumbGloss = remember {
        Brush.verticalGradient(
            colors = listOf(Color.White.copy(alpha = 0.65f), Color.Transparent),
        )
    }
    val thumbRim = remember {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.95f),
                Color.White.copy(alpha = 0.35f),
                Color.White.copy(alpha = 0.80f),
            ),
        )
    }

    Box(
        modifier = modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .then(
                if (onCheckedChange != null) {
                    Modifier.minimumInteractiveComponentSize().toggleable(
                        value = checked,
                        enabled = enabled,
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Switch,
                        onValueChange = onCheckedChange,
                    )
                } else {
                    Modifier
                },
            )
            .size(TrackWidth, TrackHeight)
            .clip(CircleShape)
            .background(track)
            .background(trackSheen)
            .border(0.75.dp, trackRim, CircleShape),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .graphicsLayer {
                    val travel = (TrackWidth - ThumbWidth - ThumbPadding * 2).toPx()
                    val x = ThumbPadding.toPx() + travel * position
                    translationX = if (ltr) x else -x
                    // Grows from the edge it is leaving, so the stretch reads
                    // as reaching toward the other side.
                    transformOrigin = TransformOrigin(if (checked == ltr) 1f else 0f, 0.5f)
                    scaleX = stretch
                    scaleY = pressLiftY
                }
                .size(ThumbWidth, ThumbHeight)
                .shadow(if (pressed) 4.dp else 2.5.dp, CircleShape)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = thumbOpacity), CircleShape)
                .background(thumbGloss, CircleShape)
                .border(if (pressed) 1.15.dp else 0.75.dp, thumbRim, CircleShape),
        )
    }
}

private val TrackWidth = 64.dp
private val TrackHeight = 28.dp
private val ThumbWidth = 40.dp
private val ThumbHeight = 24.dp
private val ThumbPadding = 2.dp
