package io.github.nativra.sample.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.ViewColumn
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.nativra.sample.components.SampleScreenScaffold
import io.github.nativra.ui.ExperimentalNativraUiApi
import io.github.nativra.ui.search.AdaptiveSearchBar
import io.github.nativra.ui.tabs.AdaptiveScrollableTabRow
import io.github.nativra.ui.tabs.AdaptiveTabItem
import io.github.nativra.ui.tabs.AdaptiveTabRow

@OptIn(ExperimentalNativraUiApi::class)
@Composable
fun TabsScreen(
    navigateBack: () -> Unit,
) {
    var statusIndex by remember { mutableIntStateOf(0) }
    var sectionIndex by remember { mutableIntStateOf(0) }
    var themeIndex by remember { mutableIntStateOf(0) }
    var layoutIndex by remember { mutableIntStateOf(0) }
    var scrollableIndex by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }

    val statusTabs = remember {
        listOf(
            AdaptiveTabItem(label = "Pending"),
            AdaptiveTabItem(label = "In progress"),
            AdaptiveTabItem(label = "Completed"),
        )
    }
    val sectionTabs = remember {
        listOf(
            AdaptiveTabItem(label = "Overview", icon = Icons.Outlined.GridView),
            AdaptiveTabItem(label = "Activity", icon = Icons.Outlined.BarChart),
            AdaptiveTabItem(label = "Alerts", icon = Icons.Outlined.Notifications),
        )
    }
    val themeTabs = remember {
        listOf(
            AdaptiveTabItem(label = "Light", icon = Icons.Outlined.LightMode),
            AdaptiveTabItem(label = "Dark", icon = Icons.Outlined.DarkMode),
        )
    }
    val layoutTabs = remember {
        listOf(
            AdaptiveTabItem(icon = Icons.Outlined.GridView, contentDescription = "Grid"),
            AdaptiveTabItem(icon = Icons.Outlined.List, contentDescription = "List"),
            AdaptiveTabItem(icon = Icons.Outlined.ViewColumn, contentDescription = "Columns"),
        )
    }
    val scrollableTabs = remember {
        listOf(
            "All",
            "Featured",
            "Navigation",
            "Controls",
            "Pickers",
            "Overlays",
            "Media",
            "Permissions",
            "Networking",
            "Accessibility",
        ).map { AdaptiveTabItem(label = it) }
    }

    SampleScreenScaffold(
        title = "Adaptive Tabs & Search",
        navigateBack = navigateBack,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Segmented pill tabs (text, icon + label, toggle, icon-only), horizontally scrollable tabs with automatic centering, and native adaptive search.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            TabDemoCard(title = "Adaptive Search Bar") {
                AdaptiveSearchBar(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    placeholder = "Search tabs or items",
                    textFieldTestTag = "tabs.search",
                )
                if (searchQuery.isNotBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Query: \"$searchQuery\"",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            TabDemoCard(title = "Text Tabs") {
                AdaptiveTabRow(
                    selectedTabIndex = statusIndex,
                    tabs = statusTabs,
                    onTabSelected = { statusIndex = it },
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .testTag("tabs.status"),
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Selected: ${statusTabs[statusIndex].label}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            TabDemoCard(title = "Icon + Label Tabs") {
                AdaptiveTabRow(
                    selectedTabIndex = sectionIndex,
                    tabs = sectionTabs,
                    onTabSelected = { sectionIndex = it },
                    scrollable = false,
                    equalWidth = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tabs.section"),
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Selected: ${sectionTabs[sectionIndex].label}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            TabDemoCard(title = "Segmented Toggle & Icon Switcher") {
                AdaptiveTabRow(
                    selectedTabIndex = themeIndex,
                    tabs = themeTabs,
                    onTabSelected = { themeIndex = it },
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .testTag("tabs.theme"),
                )
                Spacer(modifier = Modifier.height(14.dp))
                AdaptiveTabRow(
                    selectedTabIndex = layoutIndex,
                    tabs = layoutTabs,
                    onTabSelected = { layoutIndex = it },
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .testTag("tabs.layout"),
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Mode: ${themeTabs[themeIndex].label} · Layout: ${layoutTabs[layoutIndex].contentDescription}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            TabDemoCard(title = "Scrollable Tabs (Auto-Centering)") {
                AdaptiveScrollableTabRow(
                    selectedTabIndex = scrollableIndex,
                    tabs = scrollableTabs,
                    onTabSelected = { scrollableIndex = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tabs.scrollable"),
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Active category (${scrollableIndex + 1}/${scrollableTabs.size}): ${scrollableTabs[scrollableIndex].label}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun TabDemoCard(
    title: String,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(12.dp))
            content()
        }
    }
}
