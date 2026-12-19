package io.github.nativra.ui.search

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import io.github.nativra.ui.ExperimentalNativraUiApi

/**
 * An adaptive search bar that renders an authentic Cupertino / Liquid Glass capsule search bar
 * (with SF-style magnifying glass, `xmark.circle.fill` clear button, and animated `"Cancel"`
 * button on focus) on iOS, and an idiomatic Material 3 pill search bar on Android, Desktop,
 * and Web.
 */
@ExperimentalNativraUiApi
@Composable
expect fun AdaptiveSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Search",
    onSearch: (String) -> Unit = {},
    enabled: Boolean = true,
    showCancelButton: Boolean = true,
    onCancel: (() -> Unit)? = null,
    textFieldTestTag: String? = null,
)

@Composable
internal fun SearchMagnifyingGlassGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    strokeWidthFactor: Float = 0.12f,
) {
    Canvas(modifier = modifier) {
        val stroke = size.minDimension * strokeWidthFactor
        val radius = size.minDimension * 0.32f
        val center = Offset(size.width * 0.43f, size.height * 0.43f)
        drawCircle(
            color = color,
            radius = radius,
            center = center,
            style = Stroke(width = stroke),
        )
        val diag = radius * 0.7071f
        val start = Offset(center.x + diag, center.y + diag)
        val end = Offset(size.width * 0.87f, size.height * 0.87f)
        drawLine(
            color = color,
            start = start,
            end = end,
            strokeWidth = stroke * 1.15f,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
internal fun IosClearCircleGlyph(
    circleColor: Color,
    crossColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val radius = size.minDimension * 0.48f
        drawCircle(color = circleColor, radius = radius, center = center)
        val arm = radius * 0.44f
        val stroke = size.minDimension * 0.11f
        drawLine(
            color = crossColor,
            start = Offset(center.x - arm, center.y - arm),
            end = Offset(center.x + arm, center.y + arm),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = crossColor,
            start = Offset(center.x + arm, center.y - arm),
            end = Offset(center.x - arm, center.y + arm),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
internal fun MaterialCloseGlyph(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val inset = size.minDimension * 0.24f
        val stroke = size.minDimension * 0.11f
        drawLine(
            color = color,
            start = Offset(inset, inset),
            end = Offset(size.width - inset, size.height - inset),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(size.width - inset, inset),
            end = Offset(inset, size.height - inset),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}
