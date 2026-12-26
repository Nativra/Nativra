package io.github.nativra.sample.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForwardIos
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.zIndex
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.nativra.sample.navigation.Screen
import io.github.nativra.sample.navigation.ScreenCategory
import io.github.nativra.ui.ExperimentalNativraUiApi
import io.github.nativra.ui.search.AdaptiveSearchBar

@OptIn(ExperimentalNativraUiApi::class)
@Composable
fun HomeScreen(
    navigate: (String) -> Unit,
    onReset: () -> Unit = {},
) {
    var query by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val isScrolled by remember {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 4 }
    }
    val headerShadowAlpha by animateFloatAsState(
        targetValue = if (isScrolled) 1f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "homeHeaderScrollShadow",
    )

    val visibleScreens = remember(query) {
        Screen.entries
            .filter { it != Screen.Home && it != Screen.Showcase }
            .filter { screen ->
                query.isBlank() ||
                    screen.title.contains(query, ignoreCase = true) ||
                    screen.description.contains(query, ignoreCase = true) ||
                    screen.name.contains(query, ignoreCase = true) ||
                    screen.category.title.contains(query, ignoreCase = true)
            }
    }
    val screensByCategory = remember(visibleScreens) { visibleScreens.groupBy { it.category } }

    val colorScheme = MaterialTheme.colorScheme
    val bottomSafePadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.background)
            .imePadding()
            .testTag("screen.home"),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .zIndex(1f)
                .background(colorScheme.background)
                .statusBarsPadding()
                .drawBehind {
                    if (headerShadowAlpha > 0.005f) {
                        val shadowHeight = 14.dp.toPx()
                        drawRect(
                            brush = Brush.verticalGradient(
                                0.0f to Color.Black.copy(alpha = 0.22f * headerShadowAlpha),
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
            Text(
                text = "Nativra",
                style = MaterialTheme.typography.displayMedium.copy(
                    fontWeight = FontWeight.Bold
                ),
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 4.dp, start = 16.dp, end = 16.dp)
            )

            Text(
                text = "Native components for Compose Multiplatform",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier
                    .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
            )

            AdaptiveSearchBar(
                query = query,
                onQueryChange = { query = it },
                placeholder = "Search components",
                textFieldTestTag = "home.search",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${visibleScreens.size} component screens",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onReset,
                    modifier = Modifier.testTag("home.reset"),
                ) {
                    Text("Reset state")
                }
            }
        }

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = 4.dp, bottom = bottomSafePadding + 16.dp),
            modifier = Modifier
                .fillMaxSize(),
        ) {
            item(key = "showcase") {
                ShowcaseBanner(
                    onClick = { navigate(Screen.Showcase.name) },
                    modifier = Modifier.testTag("home.banner.showcase"),
                )
            }

            if (query.isBlank() || screensByCategory.containsKey(ScreenCategory.PhysicalDeviceVerification)) {
                item(key = "physical-verification-intro") {
                    Text(
                        "Physical Device Verification · Four guided hardware test screens with exportable evidence. No hardware result is pre-verified.",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(16.dp).testTag("home.physical-verification"),
                    )
                }
            }

            ScreenCategory.entries.forEach { category ->
                val screens = screensByCategory[category] ?: return@forEach

                item(key = category.name) {
                    SectionHeader(title = category.title)
                }

                items(
                    items = screens,
                    key = { it.name },
                ) { screen ->
                    FeatureListItem(
                        onClick = { navigate(screen.name) },
                        title = screen.title,
                        description = screen.description,
                        icon = screen.icon,
                        modifier = Modifier.testTag("home.entry.${screen.name}"),
                    )
                }

                item(key = "${category.name}-spacer") {
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            if (visibleScreens.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = "No components match \"$query\".",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
    )
}

@Composable
private fun ShowcaseBanner(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        modifier = modifier
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .padding(horizontal = 20.dp, vertical = 16.dp)
        ) {
            Icon(
                imageVector = Screen.Showcase.icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(28.dp),
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = Screen.Showcase.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Text(
                    text = Screen.Showcase.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                Icons.AutoMirrored.Outlined.ArrowForwardIos,
                contentDescription = "Navigate",
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun FeatureListItem(
    onClick: () -> Unit,
    title: String,
    description: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (description.isNotEmpty()) {
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                Icons.AutoMirrored.Outlined.ArrowForwardIos,
                contentDescription = "Navigate",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
