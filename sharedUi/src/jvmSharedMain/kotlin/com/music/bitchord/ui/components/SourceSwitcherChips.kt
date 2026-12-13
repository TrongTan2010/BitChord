package com.music.bitchord.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.bitchord.data.model.CatalogSource

/**
 * Quick 3-source switcher chips (**YT Music**, **SoundCloud**, **Spotify**) for Home.
 */
@Composable
fun SourceSwitcherChips(
    selected: CatalogSource,
    onSelect: (CatalogSource) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = PAGE_GUTTER, vertical = 6.dp),
) {
    val options = CatalogSource.entries.map { source ->
        when (source) {
            CatalogSource.YOUTUBE_MUSIC -> "YT Music"
            CatalogSource.SOUNDCLOUD -> "SoundCloud"
            CatalogSource.SPOTIFY -> "Spotify"
        }
    }
    CompactSourceSwitcherChips(
        options = options,
        selectedIndex = selected.ordinal,
        onSelect = { idx -> onSelect(CatalogSource.entries[idx]) },
        modifier = modifier,
        contentPadding = contentPadding,
    )
}

/**
 * Compact, horizontally scrollable capsule chips used by Home and Search source switchers.
 */
@Composable
fun CompactSourceSwitcherChips(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = PAGE_GUTTER, vertical = 4.dp),
) {
    if (options.isEmpty()) return
    val haptics = LocalHapticFeedback.current
    val scrollState = rememberScrollState()
    val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f

    LaunchedEffect(selectedIndex) {
        if (selectedIndex == 0 && scrollState.value > 0) {
            scrollState.animateScrollTo(0)
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(scrollState)
            .padding(contentPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEachIndexed { index, label ->
            val active = index == selectedIndex
            val bgColor by animateColorAsState(
                targetValue = when {
                    active -> MaterialTheme.colorScheme.primary.copy(alpha = if (light) 0.16f else 0.24f)
                    light -> Color.Black.copy(alpha = 0.05f)
                    else -> Color.White.copy(alpha = 0.08f)
                },
                animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium),
                label = "sourceChipBg",
            )
            val borderColor by animateColorAsState(
                targetValue = when {
                    active -> MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                    light -> Color.Black.copy(alpha = 0.08f)
                    else -> Color.White.copy(alpha = 0.12f)
                },
                animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium),
                label = "sourceChipBorder",
            )
            val textColor = if (active) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }

            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(bgColor)
                    .border(0.75.dp, borderColor, CircleShape)
                    .clickable(role = Role.Tab) {
                        if (!active) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(index)
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
