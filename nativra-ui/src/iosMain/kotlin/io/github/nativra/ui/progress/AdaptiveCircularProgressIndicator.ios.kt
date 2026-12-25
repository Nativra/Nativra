package io.github.nativra.ui.progress

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.nativra.ui.cupertino.CupertinoActivityIndicator

@Composable
actual fun AdaptiveCircularProgressIndicator(
    modifier: Modifier,
    color: Color,
    strokeWidth: Dp,
    trackColor: Color,
    strokeCap: StrokeCap,
    gapSize: Dp,
) {
    CupertinoActivityIndicator(
        modifier = modifier,
        color = color,
    )
}

@Composable
actual fun AdaptiveCircularProgressIndicator(
    progress: () -> Float,
    modifier: Modifier,
    color: Color,
    strokeWidth: Dp,
    trackColor: Color,
    strokeCap: StrokeCap,
    gapSize: Dp,
) {
    val effectiveTrack = if (trackColor == Color.Transparent) {
        color.copy(alpha = 0.18f)
    } else {
        trackColor
    }
    Canvas(
        modifier = modifier
            .semantics(mergeDescendants = true) {
                progressBarRangeInfo = ProgressBarRangeInfo(sanitizeProgressFraction(progress()), 0f..1f)
            }
            .size(40.dp),
    ) {
        val clamped = sanitizeProgressFraction(progress())
        val strokePx = strokeWidth.toPx().coerceAtLeast(1f)
        val diameter = (minOf(size.width, size.height) - strokePx).coerceAtLeast(0f)
        val topLeft = Offset(
            x = (size.width - diameter) / 2f,
            y = (size.height - diameter) / 2f,
        )
        val arcSize = Size(diameter, diameter)
        val stroke = Stroke(width = strokePx, cap = strokeCap)
        drawArc(
            color = effectiveTrack,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke,
        )
        if (clamped > 0f) {
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = clamped * 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = stroke,
            )
        }
    }
}
