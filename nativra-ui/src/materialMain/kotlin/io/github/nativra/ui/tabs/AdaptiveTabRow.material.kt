package io.github.nativra.ui.tabs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import io.github.nativra.ui.ExperimentalNativraUiApi

@ExperimentalNativraUiApi
@Composable
actual fun AdaptiveTabRow(
    selectedTabIndex: Int,
    tabs: List<AdaptiveTabItem>,
    onTabSelected: (Int) -> Unit,
    modifier: Modifier,
    scrollable: Boolean,
    equalWidth: Boolean,
    containerColor: Color,
    indicatorColor: Color,
    selectedContentColor: Color,
    unselectedContentColor: Color,
    contentPadding: PaddingValues,
) {
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.surface.luminance() < 0.5f
    val resolvedTrackColor = if (containerColor.isSpecified) {
        containerColor
    } else if (isDark) {
        scheme.surfaceContainerHigh
    } else {
        Color(0xFFE5E9F0)
    }
    val resolvedIndicatorColor = if (indicatorColor.isSpecified) {
        indicatorColor
    } else if (isDark) {
        Color(0xFF3A3C45)
    } else {
        Color.White
    }
    val resolvedSelectedColor = if (selectedContentColor.isSpecified) {
        selectedContentColor
    } else {
        scheme.onSurface
    }
    val resolvedUnselectedColor = if (unselectedContentColor.isSpecified) {
        unselectedContentColor
    } else {
        scheme.onSurfaceVariant
    }

    SegmentedPillTabRow(
        selectedTabIndex = selectedTabIndex,
        tabs = tabs,
        onTabSelected = onTabSelected,
        modifier = modifier,
        scrollable = scrollable,
        equalWidth = equalWidth,
        trackColor = resolvedTrackColor,
        trackBorder = if (isDark) {
            BorderStroke(0.5.dp, scheme.outline.copy(alpha = 0.25f))
        } else {
            BorderStroke(0.5.dp, Color.Black.copy(alpha = 0.05f))
        },
        indicatorColor = resolvedIndicatorColor,
        indicatorBorder = if (isDark) {
            BorderStroke(0.5.dp, Color.White.copy(alpha = 0.12f))
        } else {
            BorderStroke(0.5.dp, Color.Black.copy(alpha = 0.04f))
        },
        indicatorShadowElevation = if (isDark) 2.dp else 3.dp,
        indicatorAmbientColor = Color.Black.copy(alpha = if (isDark) 0.22f else 0.08f),
        indicatorSpotColor = Color.Black.copy(alpha = if (isDark) 0.30f else 0.14f),
        selectedContentColor = resolvedSelectedColor,
        unselectedContentColor = resolvedUnselectedColor,
        contentPadding = contentPadding,
        tabIndication = ripple(bounded = true),
    )
}
