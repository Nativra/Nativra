// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.button

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastCoerceAtMost
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangularShape
import io.github.nativra.ui.ExperimentalNativraUiApi
import io.github.nativra.ui.utils.InteractiveHighlight
import io.github.nativra.ui.utils.LocalBackdrop
import io.github.nativra.ui.utils.LocalInteractiveHighlightConstructionObserver
import io.github.nativra.ui.utils.contrastingGlassContent
import io.github.nativra.ui.utils.opaqueGlassColor
import io.github.nativra.ui.utils.rememberLiquidGlassEffectsPolicy
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tanh

/**
 * A Liquid Glass button that uses the Backdrop library for real glass effects
 *
 * @param onClick Called when the button is clicked
 * @param modifier The modifier to apply to the button
 * @param enabled Whether the button is enabled
 * @param colors The colors for the button
 * @param shape The shape of the button (Capsule by default, matching reference)
 * @param contentPadding The padding applied to the content
 * @param interactionSource The interaction source for this button
 * @param content The content of the button
 */
@ExperimentalNativraUiApi
@Composable
fun LiquidGlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: LiquidGlassButtonColors = LiquidGlassButtonDefaults.filledButtonColors(
        contentColor = MaterialTheme.colorScheme.onSurface,
        disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
    ),
    shape: Shape = LiquidGlassButtonDefaults.Shape,
    contentPadding: PaddingValues = LiquidGlassButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    content: @Composable RowScope.() -> Unit,
) = LiquidGlassButtonImpl(
    onClick, modifier, enabled, colors, shape, contentPadding, interactionSource,
    LiquidGlassButtonDefaults.DisabledAlpha, content,
)

@Composable
internal fun LiquidGlassButtonImpl(
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    colors: LiquidGlassButtonColors,
    shape: Shape,
    contentPadding: PaddingValues,
    interactionSource: MutableInteractionSource,
    disabledAlpha: Float,
    content: @Composable RowScope.() -> Unit,
) {
    val policy = rememberLiquidGlassEffectsPolicy()
    val animationScope = rememberCoroutineScope()
    val constructionObserver = LocalInteractiveHighlightConstructionObserver.current
    val interactiveHighlight = remember(animationScope, policy) {
        InteractiveHighlight(animationScope, { _, offset -> offset }, policy)
            .also { constructionObserver?.invoke(it) }
    }
    DisposableEffect(interactiveHighlight) { onDispose { interactiveHighlight.dispose() } }
    LaunchedEffect(enabled, interactiveHighlight) { if (!enabled) interactiveHighlight.cancelGesture() }

    val isDarkSurface = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val isTransparentSurface =
        colors.surfaceColor.isSpecified && colors.surfaceColor.alpha == 0f &&
            (!colors.tintColor.isSpecified || colors.tintColor.alpha == 0f)
    val rawRequestedContentColor = if (enabled) colors.contentColor else colors.disabledContentColor
    val requestedContentColor = if (
        isTransparentSurface && isDarkSurface &&
        rawRequestedContentColor.isSpecified &&
        rawRequestedContentColor.copy(alpha = 1f) == LiquidGlassButtonDefaults.AccessibleBlue
    ) {
        LiquidGlassButtonDefaults.DarkAccessibleBlue.copy(alpha = rawRequestedContentColor.alpha)
    } else {
        rawRequestedContentColor
    }
    val deformsOnPress = enabled && !isTransparentSurface && policy.usesBackdrop && policy.animatesDeformation
    val flatPressed = if (enabled && !deformsOnPress) {
        val pressed by interactionSource.collectIsPressedAsState()
        pressed
    } else {
        false
    }
    val solidSurface = if (isTransparentSurface || policy.usesBackdrop) {
        Color.Transparent
    } else {
        val scheme = MaterialTheme.colorScheme
        val base = if (enabled) scheme.surface else scheme.surfaceVariant
        val preferred = if (colors.surfaceColor.isSpecified) colors.surfaceColor else colors.tintColor
        val tint = if (enabled || !preferred.isSpecified) preferred else preferred.copy(alpha = preferred.alpha * .55f)
        val surface = tint.opaqueGlassColor(base)
        if (flatPressed) {
            surface.contrastingGlassContent(requestedContentColor).copy(alpha = .12f).opaqueGlassColor(surface)
        } else {
            surface
        }
    }
    val hasOpaqueCallerSurface =
        (colors.surfaceColor.isSpecified && colors.surfaceColor.alpha >= 0.99f) ||
            (colors.tintColor.isSpecified && colors.tintColor.alpha >= 0.99f)
    val contentColor = if (isTransparentSurface || policy.usesBackdrop) {
        requestedContentColor
    } else {
        val contrasted = solidSurface.contrastingGlassContent(requestedContentColor)
        if (enabled) {
            contrasted
        } else {
            val disabledContentAlpha = if (requestedContentColor.isSpecified && requestedContentColor.alpha < 0.99f) {
                requestedContentColor.alpha.coerceIn(0.45f, 0.72f)
            } else {
                disabledAlpha.coerceIn(0.45f, 0.72f)
            }
            contrasted.copy(alpha = disabledContentAlpha).opaqueGlassColor(solidSurface)
        }
    }
    val surfaceModifier = when {
        isTransparentSurface -> {
            // Plain / transparent icon & text buttons must never draw a frosted backdrop lens
            // or an opaque white disc over colored containers. Use native iOS plain press feedback.
            val pressScale = if (flatPressed && policy.animatesDeformation) 0.94f else 1f
            val effectiveAlpha = when {
                !enabled -> if (requestedContentColor.alpha < 0.99f) 1f else disabledAlpha
                flatPressed -> 0.45f
                else -> 1f
            }
            Modifier.clip(shape).graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
                alpha = effectiveAlpha
            }
        }
        policy.usesBackdrop -> {
            val backdrop = LocalBackdrop.current ?: rememberLayerBackdrop()
            val surfaceAlphaScale = if (enabled) 1f else disabledAlpha
            Modifier.drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                effects = {
                    vibrancy()
                    blur(2.dp.toPx())
                    // The public Shape contract is wider than Backdrop's
                    // rounded-rectangle lens shader. Keep caller clipping,
                    // blur and surface colors for every other outline; do
                    // not crash or replace it with a different shape.
                    if (shape is RoundedRectangularShape || shape is CornerBasedShape) {
                        lens(12.dp.toPx(), 24.dp.toPx())
                    }
                },
                layerBlock = if (deformsOnPress) ({
                    val progress = if (size.width > 0f && size.height > 0f) interactiveHighlight.pressProgress else 0f
                    val width = size.width.coerceAtLeast(1f)
                    val height = size.height.coerceAtLeast(1f)
                    val scale = lerp(1f, 1f + 4.dp.toPx() / height, progress)

                    val maxOffset = size.minDimension.coerceAtLeast(1f)
                    val initialDerivative = 0.05f
                    val offset = interactiveHighlight.offset
                    translationX =
                        maxOffset * tanh(initialDerivative * offset.x / maxOffset)
                    translationY =
                        maxOffset * tanh(initialDerivative * offset.y / maxOffset)

                    val maxDragScale = 4.dp.toPx() / height
                    val offsetAngle = atan2(offset.y, offset.x)
                    scaleX =
                        scale +
                                maxDragScale * abs(cos(offsetAngle) * offset.x / size.maxDimension.coerceAtLeast(1f)) *
                                (width / height).fastCoerceAtMost(1f)
                    scaleY =
                        scale +
                                maxDragScale * abs(sin(offsetAngle) * offset.y / size.maxDimension.coerceAtLeast(1f)) *
                                (height / width).fastCoerceAtMost(1f)
                }) else null,
                onDrawSurface = {
                    val tint = colors.tintColor
                    if (tint.isSpecified) {
                        drawRect(tint.copy(alpha = tint.alpha * surfaceAlphaScale), blendMode = BlendMode.Hue)
                        drawRect(tint.copy(alpha = tint.alpha * 0.75f * surfaceAlphaScale))
                    }
                    val surface = colors.surfaceColor
                    if (surface.isSpecified) {
                        drawRect(surface.copy(alpha = surface.alpha * surfaceAlphaScale))
                    }
                    if (flatPressed) {
                        val feedback = if (requestedContentColor.isSpecified) requestedContentColor else Color.White
                        drawRect(feedback.copy(alpha = .12f))
                    }
                },
            )
        }
        else -> if (hasOpaqueCallerSurface) {
            Modifier.clip(shape).background(solidSurface)
        } else {
            val borderColor = if (solidSurface.luminance() >= 0.5f) {
                Color.Black.copy(alpha = if (enabled) 0.12f else 0.08f)
            } else {
                Color.White.copy(alpha = if (enabled) 0.18f else 0.10f)
            }
            Modifier
                .shadow(
                    elevation = if (enabled) 2.dp else 0.dp,
                    shape = shape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = 0.12f),
                    spotColor = Color.Black.copy(alpha = 0.18f),
                )
                .clip(shape)
                .background(solidSurface)
                .border(0.5.dp, borderColor, shape)
        }
    }

    ProvideTextStyle(
        value = TextStyle(
            fontSize = 17.sp,
            fontWeight = FontWeight.Medium,
        ),
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            Row(
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
                content = content,
                modifier = modifier
                    .then(surfaceModifier)
                    .then(if (deformsOnPress) interactiveHighlight.gestureModifier else Modifier)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onClick,
                    )
                    .heightIn(min = LiquidGlassButtonDefaults.Height)
                    .padding(contentPadding),
            )
        }
    }
}


/**
 * Defaults for [LiquidGlassButton].
 *
 * Dimensions and behavior match the reference LiquidButton from AndroidLiquidGlass:
 * - Capsule shape
 * - 48dp height
 * - 16dp horizontal padding
 * - 8dp content spacing
 * - Scale-up press animation (~1.08x)
 * - drawBackdrop with vibrancy, blur(2dp), lens(12dp, 24dp) effects
 */
object LiquidGlassButtonDefaults {

    /** Capsule shape */
    val Shape: Shape = Capsule()

    /** Minimum height; caller padding/large text may require more space. */
    val Height = 48.dp

    /** Default content padding, matching reference .padding(horizontal = 16f.dp) */
    val ContentPadding = PaddingValues(horizontal = 16.dp)

    /** Default content padding for plain (text) buttons */
    val PlainContentPadding = PaddingValues(horizontal = 8.dp)

    /** Icon button size */
    val IconSize = 48.dp

    /**
     * Scale factor when pressed.
     * Reference: lerp(1f, 1f + 4dp/height, progress) ≈ 1.083 for a 48dp button.
     */
    const val PressedScale = 1.08f

    /** Opacity when disabled */
    const val DisabledAlpha = 0.4f

    /**
     * Filled liquid glass button colors.
     *
     * Pure glass with no tint — uses only vibrancy, blur, and lens effects.
     * Matching the default reference LiquidButton with no tint/surfaceColor.
     */
    fun filledButtonColors(
        tintColor: Color = Color.Unspecified,
        surfaceColor: Color = Color.Unspecified,
        contentColor: Color = Color.White,
        disabledContentColor: Color = Color.White.copy(alpha = 0.4f),
    ): LiquidGlassButtonColors = LiquidGlassButtonColors(
        tintColor = tintColor,
        surfaceColor = surfaceColor,
        contentColor = contentColor,
        disabledContentColor = disabledContentColor,
    )

    internal val AccessibleBlue = Color(0xFF0055D4)
    internal val DarkAccessibleBlue = Color(0xFF6AB2FF)

    /**
     * Bordered/tinted liquid glass button colors.
     *
     * Applies a tint using `BlendMode.Hue`, matching the reference's tinted icon button pattern:
     * `drawRect(tint, blendMode = BlendMode.Hue); drawRect(tint.copy(alpha = 0.75f))`
     */
    fun borderedButtonColors(
        tintColor: Color = AccessibleBlue,
        surfaceColor: Color = Color.Unspecified,
        contentColor: Color = Color.White,
        disabledContentColor: Color = Color.White.copy(alpha = 0.65f),
    ): LiquidGlassButtonColors = LiquidGlassButtonColors(
        tintColor = tintColor,
        surfaceColor = surfaceColor,
        contentColor = contentColor,
        disabledContentColor = disabledContentColor,
    )

    /**
     * Plain liquid glass button colors.
     * No glass background, content only, with subtle press feedback.
     */
    fun plainButtonColors(
        tintColor: Color = Color.Unspecified,
        surfaceColor: Color = Color.Transparent,
        contentColor: Color = AccessibleBlue,
        disabledContentColor: Color = AccessibleBlue.copy(alpha = 0.55f),
    ): LiquidGlassButtonColors = LiquidGlassButtonColors(
        tintColor = tintColor,
        surfaceColor = surfaceColor,
        contentColor = contentColor,
        disabledContentColor = disabledContentColor,
    )
}
