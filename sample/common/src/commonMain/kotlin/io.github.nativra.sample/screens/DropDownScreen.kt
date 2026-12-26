package io.github.nativra.sample.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import io.github.nativra.ui.button.AdaptiveIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.nativra.sample.components.SampleScreenScaffold
import io.github.nativra.ui.ExperimentalNativraUiApi
import io.github.nativra.ui.dropdown.AdaptiveDropDown
import io.github.nativra.ui.dropdown.AdaptiveDropDownItem
import io.github.nativra.ui.dropdown.AdaptiveDropDownSection
import io.github.nativra.ui.dropdown.AdaptiveMenuButton
import io.github.nativra.ui.navigation.UIKitUIBarButtonItem
import io.github.nativra.ui.uikit.UIKitImage
import io.github.nativra.sf.symbols.SFSymbol

@OptIn(ExperimentalNativraUiApi::class)
@Composable
fun DropDownScreen(
    navigateBack: () -> Unit,
) {
    var selectedAction by remember { mutableStateOf("Tap a button to open a drop-down") }

    var topBarMenuExpanded by remember { mutableStateOf(false) }

    val topBarMenuItems = listOf(
        AdaptiveDropDownItem(
            title = "Edit",
            iosIcon = UIKitImage.SystemName(SFSymbol.pencil),
            onClick = { selectedAction = "Editing!" },
        ),
        AdaptiveDropDownItem(
            title = "Duplicate",
            iosIcon = UIKitImage.SystemName(SFSymbol.documentOnDocument),
            onClick = { selectedAction = "Duplicated!" },
        ),
        AdaptiveDropDownItem(
            title = "Delete",
            iosIcon = UIKitImage.SystemName(SFSymbol.trash),
            isDestructive = true,
            onClick = { selectedAction = "Deleted!" },
        ),
    )

    SampleScreenScaffold(
        title = "Adaptive Drop Down",
        navigateBack = navigateBack,
        actions = {
            Box {
                AdaptiveIconButton(onClick = { topBarMenuExpanded = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "Top bar menu")
                }
                DropdownMenu(
                    expanded = topBarMenuExpanded,
                    onDismissRequest = { topBarMenuExpanded = false },
                ) {
                    topBarMenuItems.forEach { item ->
                        DropdownMenuItem(
                            text = { Text(item.title) },
                            onClick = {
                                topBarMenuExpanded = false
                                item.onClick()
                            },
                        )
                    }
                }
            }
        },
        iosTrailingItems = listOf(
            UIKitUIBarButtonItem(
                image = UIKitImage.SystemName(SFSymbol.ellipsisCircle),
                menuItems = topBarMenuItems,
                accessibilityLabel = "More options",
            ),
        ),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(bottom = 16.dp)
        ) {
            Text(
                text = "Context menus using iOS UIMenu and Material3 DropdownMenu.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )

            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = selectedAction,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = when (selectedAction) {
                            "Copied!" -> "Rendered new content cleanly after Copy selection."
                            "Shared!" -> "Rendered new content cleanly after Share selection."
                            "Deleted!" -> "Rendered new content cleanly after Delete selection."
                            "Duplicated!" -> "Rendered new content cleanly after Duplicate selection."
                            "Editing!" -> "Rendered new content cleanly after Edit selection."
                            "Opened!" -> "Rendered new content cleanly after Open selection."
                            "Archived!" -> "Rendered new content cleanly after Archive selection."
                            else -> "Select any item to verify immediate Compose redraw after UIMenu dismissal."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Simple drop-down
            var simpleExpanded by remember { mutableStateOf(false) }

            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Simple Drop Down",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = "Tap the button to see Copy, Share, Delete options",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Box {
                        AdaptiveIconButton(onClick = { simpleExpanded = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "Simple drop down menu")
                        }

                        val items = listOf(
                            AdaptiveDropDownItem(
                                title = "Copy",
                                onClick = { selectedAction = "Copied!" },
                            ),
                            AdaptiveDropDownItem(
                                title = "Share",
                                onClick = { selectedAction = "Shared!" },
                            ),
                            AdaptiveDropDownItem(
                                title = "Delete",
                                isDestructive = true,
                                onClick = { selectedAction = "Deleted!" },
                            ),
                            AdaptiveDropDownItem(
                                title = "Archive (disabled)",
                                isDisabled = true,
                                onClick = { selectedAction = "Archived!" },
                            ),
                        )

                        AdaptiveDropDown(
                            expanded = simpleExpanded,
                            onDismissRequest = { simpleExpanded = false },
                            iosItems = items,
                        ) {
                            items.forEach { item ->
                                DropdownMenuItem(
                                    text = { Text(item.title) },
                                    enabled = !item.isDisabled,
                                    onClick = {
                                        simpleExpanded = false
                                        item.onClick()
                                    },
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Drop-down with sections
            var sectionedExpanded by remember { mutableStateOf(false) }

            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Sectioned Drop Down",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = "Tap the button to see grouped menu with sections",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Box {
                        AdaptiveIconButton(onClick = { sectionedExpanded = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "Sectioned drop down menu")
                        }

                        val items = listOf(
                            AdaptiveDropDownItem(
                                title = "Open",
                                onClick = { selectedAction = "Opened!" },
                            ),
                            AdaptiveDropDownItem(
                                title = "Edit",
                                onClick = { selectedAction = "Editing!" },
                            ),
                        )

                        val sections = listOf(
                            AdaptiveDropDownSection(
                                title = "Danger Zone",
                                items = listOf(
                                    AdaptiveDropDownItem(
                                        title = "Archive",
                                        onClick = { selectedAction = "Archived!" },
                                    ),
                                    AdaptiveDropDownItem(
                                        title = "Delete",
                                        isDestructive = true,
                                        onClick = { selectedAction = "Deleted!" },
                                    ),
                                ),
                            ),
                        )

                        AdaptiveDropDown(
                            expanded = sectionedExpanded,
                            onDismissRequest = { sectionedExpanded = false },
                            iosItems = items,
                            iosSections = sections,
                        ) {
                            items.forEach { item ->
                                DropdownMenuItem(
                                    text = { Text(item.title) },
                                    enabled = !item.isDisabled,
                                    onClick = {
                                        sectionedExpanded = false
                                        item.onClick()
                                    },
                                )
                            }

                            sections.forEach { section ->
                                HorizontalDivider()
                                section.items.forEach { item ->
                                    DropdownMenuItem(
                                        text = { Text(item.title) },
                                        enabled = !item.isDisabled,
                                        onClick = {
                                            sectionedExpanded = false
                                            item.onClick()
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Single-tap AdaptiveMenuButton (no manual expanded state)
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Single-Tap Menu Button",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = "AdaptiveMenuButton wraps a native UIMenu without manual expanded state",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    AdaptiveMenuButton(
                        items = listOf(
                            AdaptiveDropDownItem(
                                title = "Copy",
                                iosIcon = UIKitImage.SystemName(SFSymbol.documentOnDocument),
                                onClick = { selectedAction = "Copied!" },
                            ),
                            AdaptiveDropDownItem(
                                title = "Share",
                                iosIcon = UIKitImage.SystemName(SFSymbol.squareAndArrowUp),
                                onClick = { selectedAction = "Shared!" },
                            ),
                        ),
                        sections = listOf(
                            AdaptiveDropDownSection(
                                title = "Manage",
                                items = listOf(
                                    AdaptiveDropDownItem(
                                        title = "Delete",
                                        iosIcon = UIKitImage.SystemName(SFSymbol.trash),
                                        isDestructive = true,
                                        onClick = { selectedAction = "Deleted!" },
                                    ),
                                ),
                            ),
                        ),
                        contentDescription = "Single-tap menu button",
                    ) {
                        Icon(Icons.Filled.MoreVert, contentDescription = null)
                    }
                }
            }
        }
    }
}
