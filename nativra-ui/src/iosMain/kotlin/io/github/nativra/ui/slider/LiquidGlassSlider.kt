// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.slider

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule
import io.github.nativra.ui.ExperimentalNativraUiApi
import io.github.nativra.ui.utils.LocalBackdrop
import io.github.nativra.ui.utils.isDark
import io.github.nativra.ui.utils.opaqueGlassColor
import io.github.nativra.ui.utils.rememberLiquidGlassEffectsPolicy

/**
 * Controlled Liquid Glass slider. Values must be finite; out-of-range values are clamped.
 * A constant range is inert. Pointer cancellation never calls [onValueChangeFinished].
 * The full track supports touch, keyboard focus and adjustable accessibility semantics.
 */
@ExperimentalNativraUiApi
@Composable
fun LiquidGlassSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    onValueChangeFinished: (() -> Unit)? = null,
    colors: LiquidGlassSliderColors = LiquidGlassSliderDefaults.colors(),
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) = LiquidGlassSliderImpl(
    value, onValueChange, modifier, enabled, valueRange, 0, onValueChangeFinished, colors, interactionSource,
)

/** Keeps the existing public signature while the adaptive API forwards its existing steps argument. */
@Composable
internal fun LiquidGlassSliderImpl(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChangeFinished: (() -> Unit)?,
    colors: LiquidGlassSliderColors,
    interactionSource: MutableInteractionSource,
    disabledAlpha: Float = LiquidGlassSliderDefaults.DisabledAlpha,
    activeTickColor: Color = colors.thumbColor,
    inactiveTickColor: Color = colors.thumbColor,
) {
    val policy = rememberLiquidGlassEffectsPolicy()
    val trackBackdrop = if (policy.usesBackdrop) rememberLayerBackdrop() else null
    val domain = remember(valueRange, steps) { SliderValueDomain(valueRange, steps) }
    val fraction = domain.fraction(value)
    val ticks = remember(steps) { sliderTickFractions(steps) }
    val animatesGlass = policy.usesBackdrop && policy.animatesDeformation
    val active = if (animatesGlass) {
        val pressed by interactionSource.collectIsPressedAsState()
        val dragged by interactionSource.collectIsDraggedAsState()
        enabled && (pressed || dragged)
    } else {
        false
    }
    val pressProgress = if (animatesGlass) {
        animateFloatAsState(if (active) 1f else 0f, spring(1f, 1_000f)).value
    } else {
        0f
    }
    val thumbScale = if (animatesGlass) {
        animateFloatAsState(if (active) LiquidGlassSliderDefaults.PressedScale else 1f, spring(.7f, 250f)).value
    } else {
        1f
    }
    val controlAlpha = if (enabled) 1f else disabledAlpha
    val solidBase = MaterialTheme.colorScheme.surface
    val darkSurface = isDark(solidBase)
    val trackCompositeBase = if (darkSurface) solidBase else Color(0xFFE5E5EA)
    fun displayedColor(color: Color): Color = when {
        policy.usesBackdrop -> color
        !color.isSpecified -> Color.Unspecified.opaqueGlassColor(trackCompositeBase)
        else -> color.copy(alpha = color.alpha * controlAlpha).opaqueGlassColor(trackCompositeBase)
    }
    val trackColor = if (policy.usesBackdrop) {
        if (enabled || disabledAlpha >= 0.99f) colors.trackColor
        else colors.trackColor.copy(alpha = colors.trackColor.alpha * 0.65f)
    } else {
        displayedColor(colors.trackColor)
    }
    val activeTrackColor = if (policy.usesBackdrop) {
        if (enabled || disabledAlpha >= 0.99f) colors.activeTrackColor
        else colors.activeTrackColor.copy(alpha = colors.activeTrackColor.alpha * controlAlpha)
    } else {
        displayedColor(colors.activeTrackColor)
    }
    val activeMark = if (policy.usesBackdrop) activeTickColor else activeTickColor.opaqueGlassColor(activeTrackColor)
    val inactiveMark = if (policy.usesBackdrop) inactiveTickColor else inactiveTickColor.opaqueGlassColor(trackColor)
    val resolvedThumbColor = if (!enabled && disabledAlpha < 0.99f && colors.thumbColor == Color.White) {
        Color.White.copy(alpha = 0.65f).compositeOver(if (darkSurface) solidBase else Color(0xFFE5E5EA))
    } else if (!policy.usesBackdrop) {
        if (!enabled && disabledAlpha < 0.99f && colors.thumbColor.isSpecified) {
            colors.thumbColor.copy(alpha = colors.thumbColor.alpha * 0.65f)
                .compositeOver(if (darkSurface) solidBase else Color(0xFFE5E5EA))
        } else {
            colors.thumbColor.opaqueGlassColor(solidBase)
        }
    } else {
        colors.thumbColor
    }

    SliderLayout(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        valueRange = valueRange,
        steps = steps,
        onValueChangeFinished = onValueChangeFinished,
        interactionSource = interactionSource,
        track = {
            val trackLayer = if (trackBackdrop != null) Modifier.layerBackdrop(trackBackdrop) else Modifier
            Canvas(trackLayer.clip(Capsule()).fillMaxWidth().height(LiquidGlassSliderDefaults.TrackHeight)) {
                val corner = CornerRadius(size.height / 2f)
                drawRoundRect(trackColor, cornerRadius = corner)
                val activeWidth = size.width * fraction
                if (activeWidth > 0f) {
                    drawRoundRect(
                        activeTrackColor,
                        topLeft = Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - activeWidth else 0f, 0f),
                        size = Size(activeWidth, size.height), cornerRadius = corner,
                    )
                }
                for (tick in ticks) {
                    val x = size.width * if (layoutDirection == LayoutDirection.Rtl) 1f - tick else tick
                    drawCircle(
                        if (tick <= fraction) activeMark else inactiveMark,
                        radius = 1.dp.toPx(), center = Offset(x, center.y),
                    )
                }
            }
        },
        thumb = {
            val thumbModifier = if (trackBackdrop == null) {
                val thumb = resolvedThumbColor
                val thumbBorder = if (thumb.luminance() >= 0.5f) {
                    Color.Black.copy(alpha = if (enabled) 0.08f else 0.06f)
                } else {
                    Color.White.copy(alpha = if (enabled) 0.14f else 0.10f)
                }
                Modifier
                    .shadow(
                        elevation = if (enabled) 2.dp else 1.dp,
                        shape = Capsule(),
                        clip = false,
                        ambientColor = Color.Black.copy(alpha = if (enabled) 0.14f else 0.08f),
                        spotColor = Color.Black.copy(alpha = if (enabled) 0.20f else 0.12f),
                    )
                    .background(thumb, Capsule())
                    .border(0.5.dp, thumbBorder, Capsule())
            } else {
                val backdrop = LocalBackdrop.current ?: rememberLayerBackdrop()
                Modifier.drawBackdrop(
                    backdrop = rememberCombinedBackdrop(
                        backdrop,
                        rememberBackdrop(trackBackdrop) { drawBackdrop ->
                            scale(lerp(2f / 3f, 1f, pressProgress), pressProgress) { drawBackdrop() }
                        }
                    ),
                    shape = { Capsule() },
                    effects = {
                        blur(8.dp.toPx() * (1f - pressProgress))
                        lens(10.dp.toPx() * pressProgress, 14.dp.toPx() * pressProgress, chromaticAberration = true)
                    },
                    highlight = {
                        Highlight.Ambient.copy(
                            width = Highlight.Ambient.width / 1.5f,
                            blurRadius = Highlight.Ambient.blurRadius / 1.5f,
                            alpha = pressProgress,
                        )
                    },
                    shadow = { Shadow(radius = 4.dp, color = Color.Black.copy(alpha = if (enabled) .05f else .03f)) },
                    innerShadow = { InnerShadow(radius = 4.dp * pressProgress, alpha = pressProgress) },
                    layerBlock = { scaleX = thumbScale; scaleY = thumbScale },
                    onDrawSurface = { drawRect(resolvedThumbColor.copy(alpha = resolvedThumbColor.alpha * (1f - pressProgress))) },
                )
            }
            Box(thumbModifier.size(LiquidGlassSliderDefaults.ThumbWidth, LiquidGlassSliderDefaults.ThumbHeight))
        },
    )
}

/**
 * Color configuration for [LiquidGlassSlider].
 */
@Immutable
class LiquidGlassSliderColors internal constructor(
    val thumbColor: Color,
    val activeTrackColor: Color,
    val trackColor: Color,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LiquidGlassSliderColors) return false
        if (thumbColor != other.thumbColor) return false
        if (activeTrackColor != other.activeTrackColor) return false
        if (trackColor != other.trackColor) return false
        return true
    }

    override fun hashCode(): Int {
        var result = thumbColor.hashCode()
        result = 31 * result + activeTrackColor.hashCode()
        result = 31 * result + trackColor.hashCode()
        return result
    }
}

/**
 * Defaults for [LiquidGlassSlider].
 *
 * Dimensions and colors match the reference LiquidSlider from AndroidLiquidGlass:
 * - 6dp track height
 * - 40x24dp capsule thumb
 * - Accent blue active track
 * - Translucent gray track background
 */
object LiquidGlassSliderDefaults {

    /** Track height, matching reference .height(6f.dp) */
    val TrackHeight = 6.dp

    /** Thumb width, matching reference .size(40f.dp, 24f.dp) */
    val ThumbWidth = 40.dp

    /** Thumb height, matching reference .size(40f.dp, 24f.dp) */
    val ThumbHeight = 24.dp

    /** Scale factor when thumb is pressed/dragged, matching reference pressedScale = 1.5f */
    const val PressedScale = 1.5f

    /** Opacity when disabled */
    const val DisabledAlpha = 0.4f

    /** iOS 26 accent blue for active track (light theme) */
    private val AccentColor = Color(0xFF0088FF)

    /** Translucent track background (light theme) */
    private val TrackColor = Color(0x33787878)

    /** Glass-like white thumb */
    private val ThumbColor = Color.White

    fun colors(
        thumbColor: Color = ThumbColor,
        activeTrackColor: Color = AccentColor,
        trackColor: Color = TrackColor,
    ): LiquidGlassSliderColors = LiquidGlassSliderColors(
        thumbColor = thumbColor,
        activeTrackColor = activeTrackColor,
        trackColor = trackColor,
    )
}
