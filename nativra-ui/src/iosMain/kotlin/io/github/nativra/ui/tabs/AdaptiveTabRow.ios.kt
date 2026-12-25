package io.github.nativra.ui.tabs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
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
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val resolvedTrackColor = if (containerColor.isSpecified) {
        containerColor
    } else if (isDark) {
        Color(0xFF25262C)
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
    } else if (isDark) {
        Color.White
    } else {
        Color(0xFF111318)
    }
    val resolvedUnselectedColor = if (unselectedContentColor.isSpecified) {
        unselectedContentColor
    } else if (isDark) {
        Color(0xFFB4B7C2)
    } else {
        Color(0xFF3C3C43)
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
            BorderStroke(0.5.dp, Color.White.copy(alpha = 0.08f))
        } else {
            BorderStroke(0.5.dp, Color.Black.copy(alpha = 0.05f))
        },
        indicatorColor = resolvedIndicatorColor,
        indicatorBorder = if (isDark) {
            BorderStroke(0.5.dp, Color.White.copy(alpha = 0.14f))
        } else {
            BorderStroke(0.5.dp, Color.Black.copy(alpha = 0.04f))
        },
        indicatorShadowElevation = if (isDark) 2.dp else 3.dp,
        indicatorAmbientColor = Color.Black.copy(alpha = if (isDark) 0.24f else 0.08f),
        indicatorSpotColor = Color.Black.copy(alpha = if (isDark) 0.34f else 0.14f),
        selectedContentColor = resolvedSelectedColor,
        unselectedContentColor = resolvedUnselectedColor,
        contentPadding = contentPadding,
        tabIndication = null,
        trackShape = CircleShape,
        pillShape = CircleShape,
    )
}
