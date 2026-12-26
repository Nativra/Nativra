package io.github.nativra.ui.dropdown

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.MenuDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import io.github.nativra.ui.ExperimentalNativraUiApi

/**
 * A single-tap adaptive menu button that pairs an explicit [trigger] composable with a native
 * pull-down menu without requiring callers to manage an `expanded` state manually.
 *
 * On iOS, this mounts a genuine UIKit `UIButton` configured with `showsMenuAsPrimaryAction = true`
 * and an attached `UIMenu`, delivering native iOS single-tap menu presentation and Liquid Glass
 * styling. On Android, Desktop, and Web, this manages a Material 3 [AdaptiveDropDown] internally
 * and renders [items] and [sections] automatically (or [materialContent] if supplied).
 */
@ExperimentalNativraUiApi
@Composable
expect fun AdaptiveMenuButton(
    items: List<AdaptiveDropDownItem>,
    modifier: Modifier = Modifier,
    sections: List<AdaptiveDropDownSection> = emptyList(),
    enabled: Boolean = true,
    contentDescription: String? = null,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    properties: PopupProperties = DefaultMenuProperties,
    shape: Shape = MenuDefaults.shape,
    containerColor: Color = MenuDefaults.containerColor,
    tonalElevation: Dp = MenuDefaults.TonalElevation,
    shadowElevation: Dp = MenuDefaults.ShadowElevation,
    border: BorderStroke? = null,
    materialContent: (@Composable ColumnScope.(dismiss: () -> Unit) -> Unit)? = null,
    trigger: @Composable BoxScope.() -> Unit,
)
