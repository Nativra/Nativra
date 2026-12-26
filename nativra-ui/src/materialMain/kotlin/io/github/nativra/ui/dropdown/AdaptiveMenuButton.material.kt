package io.github.nativra.ui.dropdown

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import io.github.nativra.ui.ExperimentalNativraUiApi

@ExperimentalNativraUiApi
@Composable
actual fun AdaptiveMenuButton(
    items: List<AdaptiveDropDownItem>,
    modifier: Modifier,
    sections: List<AdaptiveDropDownSection>,
    enabled: Boolean,
    contentDescription: String?,
    offset: DpOffset,
    properties: PopupProperties,
    shape: Shape,
    containerColor: Color,
    tonalElevation: Dp,
    shadowElevation: Dp,
    border: BorderStroke?,
    materialContent: (@Composable ColumnScope.(dismiss: () -> Unit) -> Unit)?,
    trigger: @Composable BoxScope.() -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val hasContent = materialContent != null || items.isNotEmpty() || sections.any { it.items.isNotEmpty() }
    val interactive = enabled && hasContent
    LaunchedEffect(interactive) {
        if (!interactive) expanded = false
    }

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .let { base ->
                if (contentDescription != null) {
                    base.semantics { this.contentDescription = contentDescription }
                } else {
                    base
                }
            }
            .clickable(
                enabled = interactive,
                role = Role.Button,
                onClick = { expanded = true },
            ),
        contentAlignment = Alignment.Center,
    ) {
        trigger()
        AdaptiveDropDown(
            expanded = expanded && interactive,
            onDismissRequest = { expanded = false },
            iosItems = items,
            iosSections = sections,
            offset = offset,
            properties = properties,
            shape = shape,
            containerColor = containerColor,
            tonalElevation = tonalElevation,
            shadowElevation = shadowElevation,
            border = border,
        ) {
            if (materialContent != null) {
                materialContent { expanded = false }
            } else {
                DefaultMaterialMenuButtonContent(
                    items = items,
                    sections = sections,
                    onDismiss = { expanded = false },
                )
            }
        }
    }
}

@ExperimentalNativraUiApi
@Composable
private fun ColumnScope.DefaultMaterialMenuButtonContent(
    items: List<AdaptiveDropDownItem>,
    sections: List<AdaptiveDropDownSection>,
    onDismiss: () -> Unit,
) {
    items.forEach { item ->
        MaterialMenuItemRow(item = item, onDismiss = onDismiss)
    }
    var needsDivider = items.isNotEmpty()
    sections.forEach { section ->
        if (section.items.isEmpty()) return@forEach
        if (needsDivider) HorizontalDivider()
        if (section.title.isNotBlank()) {
            Text(
                text = section.title,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        section.items.forEach { item ->
            MaterialMenuItemRow(item = item, onDismiss = onDismiss)
        }
        needsDivider = true
    }
}

@ExperimentalNativraUiApi
@Composable
private fun MaterialMenuItemRow(
    item: AdaptiveDropDownItem,
    onDismiss: () -> Unit,
) {
    val textColor = when {
        item.isDisabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        item.isDestructive -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }
    DropdownMenuItem(
        text = { Text(text = item.title, color = textColor) },
        enabled = !item.isDisabled,
        colors = MenuDefaults.itemColors(textColor = textColor),
        onClick = {
            onDismiss()
            item.onClick()
        },
    )
}
