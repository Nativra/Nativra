package io.github.nativra.sample.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.nativra.sample.components.SampleScreenScaffold
import io.github.nativra.cupertino.icons.CupertinoIcon
import io.github.nativra.ui.ExperimentalNativraUiApi
import io.github.nativra.ui.search.AdaptiveSearchBar
import io.github.nativra.ui.tabs.AdaptiveScrollableTabRow
import io.github.nativra.ui.tabs.AdaptiveTabItem

private const val TAB_ALL = "All"

@OptIn(ExperimentalNativraUiApi::class)
@Composable
fun CupertinoIconsCatalogScreen(
    navigateBack: () -> Unit,
) {
    val tabs = remember { listOf(TAB_ALL) + IconCategories }
    val tabItems = remember(tabs) { tabs.map { AdaptiveTabItem(label = it) } }
    var selectedTabIndex by remember { mutableIntStateOf(0) }
    val selectedTab = tabs[selectedTabIndex.coerceIn(0, tabs.lastIndex)]
    var searchQuery by remember { mutableStateOf("") }
    var selectedIcon by remember { mutableStateOf<IconEntry?>(null) }

    val displayedIcons by remember(searchQuery, selectedTab) {
        derivedStateOf {
            val base = if (selectedTab == TAB_ALL) AllCupertinoIcons
            else AllCupertinoIcons.filter { it.category == selectedTab }

            if (searchQuery.isBlank()) base
            else base.filter { it.name.contains(searchQuery, ignoreCase = true) }
        }
    }

    val gridState = rememberLazyGridState()
    val isGridScrolled by remember {
        derivedStateOf { gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 4 }
    }
    val headerShadowAlpha by animateFloatAsState(
        targetValue = if (isGridScrolled) 1f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "iconsHeaderScrollShadow",
    )

    SampleScreenScaffold(
        title = "Cupertino Icons",
        navigateBack = navigateBack,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        if (headerShadowAlpha > 0.005f) {
                            val shadowHeight = 12.dp.toPx()
                            drawRect(
                                brush = Brush.verticalGradient(
                                    0.0f to Color.Black.copy(alpha = 0.20f * headerShadowAlpha),
                                    1.0f to Color.Transparent,
                                    startY = size.height,
                                    endY = size.height + shadowHeight,
                                ),
                                topLeft = Offset(0f, size.height),
                                size = Size(size.width, shadowHeight),
                            )
                        }
                    },
            ) {
                // Native adaptive search bar
                AdaptiveSearchBar(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    placeholder = "Search icons...",
                    textFieldTestTag = "icons.search",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            top = padding.calculateTopPadding() + 8.dp,
                            start = 16.dp,
                            end = 16.dp,
                            bottom = 8.dp,
                        ),
                )

                // Scrollable segmented pill category tabs
                AdaptiveScrollableTabRow(
                    selectedTabIndex = selectedTabIndex,
                    tabs = tabItems,
                    onTabSelected = { selectedTabIndex = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                )

                // Icon count
                Text(
                    text = "${displayedIcons.size} icons",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            // Selected icon detail
            AnimatedVisibility(visible = selectedIcon != null) {
                selectedIcon?.let { icon ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.secondaryContainer)
                            .clickable { selectedIcon = null }
                            .padding(12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            CupertinoIcon(
                                iconCode = icon.codepoint,
                                size = 36.dp,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = icon.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                                Text(
                                    text = icon.category,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.7f),
                                )
                            }
                        }
                    }
                }
            }

            // Icon grid — full edge-to-edge to bottom with safe inset as contentPadding
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Adaptive(minSize = 72.dp),
                contentPadding = PaddingValues(
                    start = 12.dp,
                    end = 12.dp,
                    top = 8.dp,
                    bottom = padding.calculateBottomPadding() + 16.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(
                    items = displayedIcons,
                    key = { it.name },
                ) { icon ->
                    IconGridItem(
                        icon = icon,
                        isSelected = selectedIcon == icon,
                        onClick = {
                            selectedIcon = if (selectedIcon == icon) null else icon
                        },
                    )
                }

                if (displayedIcons.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            text = if (searchQuery.isNotEmpty())
                                "No icons found for \"$searchQuery\""
                            else
                                "No icons in this category",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(32.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun IconGridItem(
    icon: IconEntry,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val backgroundColor = if (isSelected)
        MaterialTheme.colorScheme.primaryContainer
    else
        MaterialTheme.colorScheme.surfaceContainerHigh
    val iconTint = if (isSelected)
        MaterialTheme.colorScheme.onPrimaryContainer
    else
        MaterialTheme.colorScheme.onSurface

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(backgroundColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
    ) {
        CupertinoIcon(
            iconCode = icon.codepoint,
            size = 24.dp,
            tint = iconTint,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = icon.name,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
