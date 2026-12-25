package io.github.nativra.ui.search

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.nativra.ui.ExperimentalNativraUiApi

@ExperimentalNativraUiApi
@Composable
actual fun AdaptiveSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier,
    placeholder: String,
    onSearch: (String) -> Unit,
    enabled: Boolean,
    showCancelButton: Boolean,
    onCancel: (() -> Unit)?,
    textFieldTestTag: String?,
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var isFocused by remember { mutableStateOf(false) }

    val capsuleFill = if (isDark) {
        Color(0xFF767680).copy(alpha = 0.26f)
    } else {
        Color(0xFF767680).copy(alpha = 0.12f)
    }
    val capsuleBorder = if (isDark) {
        BorderStroke(0.5.dp, Color.White.copy(alpha = if (isFocused) 0.22f else 0.11f))
    } else {
        BorderStroke(0.5.dp, Color.Black.copy(alpha = if (isFocused) 0.10f else 0.04f))
    }
    val textColor = if (isDark) Color.White else Color(0xFF111318)
    val secondaryColor = if (isDark) Color(0xFFA8A8B0) else Color(0xFF5A5A5F)
    val iosBlue = if (isDark) Color(0xFF0A84FF) else Color(0xFF007AFF)
    val clearCircleColor = if (isDark) Color(0xFF8E8E93).copy(alpha = 0.65f) else Color(0xFF8E8E93).copy(alpha = 0.55f)
    val clearCrossColor = if (isDark) Color(0xFF1C1C1E) else Color.White

    Row(
        modifier = modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.45f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 44.dp)
                .clip(CircleShape)
                .background(capsuleFill, CircleShape)
                .border(capsuleBorder, CircleShape)
                .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SearchMagnifyingGlassGlyph(
                color = secondaryColor,
                modifier = Modifier.size(16.dp),
                strokeWidthFactor = 0.13f,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = placeholder,
                        color = secondaryColor,
                        fontSize = 16.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    enabled = enabled,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = textColor,
                        fontSize = 16.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                    cursorBrush = SolidColor(iosBlue),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            onSearch(query)
                            keyboardController?.hide()
                        },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            if (query.isEmpty() && placeholder.isNotEmpty()) {
                                contentDescription = placeholder
                            }
                        }
                        .onFocusChanged { isFocused = it.isFocused }
                        .let { base ->
                            if (!textFieldTestTag.isNullOrBlank()) base.testTag(textFieldTestTag) else base
                        },
                )
            }
            AnimatedVisibility(
                visible = query.isNotEmpty() && enabled,
                enter = fadeIn() + scaleIn(initialScale = 0.8f),
                exit = fadeOut() + scaleOut(targetScale = 0.8f),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .semantics {
                            role = Role.Button
                            contentDescription = "Clear"
                        }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onQueryChange("") },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    IosClearCircleGlyph(
                        circleColor = clearCircleColor,
                        crossColor = clearCrossColor,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = showCancelButton && (isFocused || query.isNotEmpty()),
            enter = fadeIn() + expandHorizontally(expandFrom = Alignment.Start),
            exit = fadeOut() + shrinkHorizontally(shrinkTowards = Alignment.Start),
        ) {
            Box(
                modifier = Modifier
                    .padding(start = 8.dp)
                    .heightIn(min = 44.dp)
                    .clip(CircleShape)
                    .semantics { role = Role.Button }
                    .clickable(
                        enabled = enabled,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {
                            onQueryChange("")
                            focusManager.clearFocus()
                            keyboardController?.hide()
                            onCancel?.invoke()
                        },
                    )
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Cancel",
                    color = iosBlue,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}
