package io.github.nativra.ui.button

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle

/**
 * iOS-style Cupertino button implemented in pure Compose.
 *
 * Uses opacity press feedback instead of ripple, matching native iOS button behavior.
 *
 * @param onClick Called when the button is clicked
 * @param modifier The modifier to apply to the button
 * @param enabled Whether the button is enabled
 * @param colors The colors for the button
 * @param shape The shape of the button
 * @param contentPadding The padding applied to the content
 * @param interactionSource The interaction source for this button
 * @param content The content of the button
 */
@Composable
fun CupertinoButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: CupertinoButtonColors = CupertinoButtonDefaults.filledButtonColors(),
    shape: Shape = CupertinoButtonDefaults.Shape,
    contentPadding: PaddingValues = CupertinoButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    content: @Composable RowScope.() -> Unit,
) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val rawContainer = if (enabled) colors.containerColor else colors.disabledContainerColor
    val rawContent = if (enabled) colors.contentColor else colors.disabledContentColor
    // Adapt CupertinoButtonDefaults' default light-mode accessible blue for Dark Mode surfaces
    // without breaking non-@Composable default factory signatures or explicit caller overrides.
    val containerColor = if (dark && rawContainer == CupertinoButtonDefaults.DefaultBorderedContainer) {
        CupertinoButtonDefaults.DarkAccessibleBlue.copy(alpha = 0.20f)
    } else {
        rawContainer
    }
    val contentColor = if (dark && rawContent == CupertinoButtonDefaults.AccessibleBlue) {
        CupertinoButtonDefaults.DarkAccessibleBlue
    } else {
        rawContent
    }

    ProvideTextStyle(
        value = TextStyle(
            fontSize = 17.sp,
            fontWeight = FontWeight.Medium,
        ),
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            Row(
                modifier = modifier
                    .semantics { role = Role.Button }
                    .clip(shape)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = DefaultCupertinoIndication,
                        enabled = enabled,
                        onClick = onClick,
                    )
                    .background(color = containerColor, shape = shape)
                    .defaultMinSize(
                        minWidth = CupertinoButtonDefaults.MinWidth,
                        minHeight = CupertinoButtonDefaults.MinHeight,
                    )
                    .padding(contentPadding),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

/**
 * Color configuration for [CupertinoButton].
 */
@Immutable
data class CupertinoButtonColors(
    val containerColor: Color,
    val contentColor: Color,
    val disabledContainerColor: Color,
    val disabledContentColor: Color,
)

/**
 * Defaults for [CupertinoButton].
 */
object CupertinoButtonDefaults {

    /** iOS system blue */
    val SystemBlue = Color(0xFF007AFF)

    /** High-contrast accessible iOS blue for Light Mode (>= 4.5:1 WCAG AA) */
    internal val AccessibleBlue = Color(0xFF0055D4)

    /** High-contrast accessible iOS blue for Dark Mode (>= 4.5:1 WCAG AA on dark cards) */
    internal val DarkAccessibleBlue = Color(0xFF5CA9FF)

    internal val DefaultBorderedContainer = AccessibleBlue.copy(alpha = 0.14f)

    /** Capsule shape (fully rounded corners) */
    val Shape: Shape = RoundedCornerShape(50)

    /** Default content padding for filled/bordered buttons */
    val ContentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)

    /** Default content padding for plain (text) buttons */
    val PlainContentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)

    /** Minimum width for buttons */
    val MinWidth = 44.dp

    /** Minimum height for buttons */
    val MinHeight = 44.dp

    /** Icon button size */
    val IconSize = 44.dp

    /** Opacity when pressed */
    const val PressedAlpha = 0.33f

    /** Opacity when disabled */
    const val DisabledAlpha = 0.4f

    /**
     * Filled button colors (borderedProminent style).
     * Solid blue background with white text.
     */
    fun filledButtonColors(
        containerColor: Color = AccessibleBlue,
        contentColor: Color = Color.White,
        disabledContainerColor: Color = AccessibleBlue.copy(alpha = 0.42f),
        disabledContentColor: Color = Color.White.copy(alpha = 0.90f),
    ): CupertinoButtonColors = CupertinoButtonColors(
        containerColor = containerColor,
        contentColor = contentColor,
        disabledContainerColor = disabledContainerColor,
        disabledContentColor = disabledContentColor,
    )

    /**
     * Bordered/tinted button colors (bordered style).
     * Tinted background with tinted text.
     */
    fun borderedButtonColors(
        containerColor: Color = DefaultBorderedContainer,
        contentColor: Color = AccessibleBlue,
        disabledContainerColor: Color = Color.Gray.copy(alpha = 0.14f),
        disabledContentColor: Color = Color.Gray.copy(alpha = 0.65f),
    ): CupertinoButtonColors = CupertinoButtonColors(
        containerColor = containerColor,
        contentColor = contentColor,
        disabledContainerColor = disabledContainerColor,
        disabledContentColor = disabledContentColor,
    )

    /**
     * Plain/borderless button colors (plain style).
     * No background, tinted text, opacity changes on press.
     */
    fun plainButtonColors(
        containerColor: Color = Color.Transparent,
        contentColor: Color = AccessibleBlue,
        disabledContainerColor: Color = Color.Transparent,
        disabledContentColor: Color = Color.Gray.copy(alpha = 0.55f),
    ): CupertinoButtonColors = CupertinoButtonColors(
        containerColor = containerColor,
        contentColor = contentColor,
        disabledContainerColor = disabledContainerColor,
        disabledContentColor = disabledContentColor,
    )
}
