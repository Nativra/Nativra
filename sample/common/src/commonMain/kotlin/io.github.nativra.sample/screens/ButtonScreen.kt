package io.github.nativra.sample.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.nativra.sample.components.SampleScreenScaffold
import io.github.nativra.sample.isLiquidGlassAvailable
import io.github.nativra.ui.button.AdaptiveButton
import io.github.nativra.ui.button.AdaptiveIconButton
import io.github.nativra.ui.button.CupertinoButton
import io.github.nativra.ui.button.CupertinoButtonDefaults
import io.github.nativra.ui.button.LiquidGlassButtonColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ButtonScreen(
    navigateBack: () -> Unit
) {
    var lastAction by remember { mutableStateOf("Tap any enabled button to test interaction") }
    SampleScreenScaffold(
        title = "Adaptive Buttons",
        navigateBack = navigateBack,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(16.dp)
        ) {
            Text(
                text = "Buttons rendered with Cupertino style on iOS and Material3 on other platforms.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = lastAction,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Filled Button
            SectionCard(title = "Filled Button") {
                var clickCount by remember { mutableIntStateOf(0) }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AdaptiveButton(
                        onClick = {
                            clickCount++
                            lastAction = "Clicked Filled Button ($clickCount)"
                        },
                    ) {
                        Text("Clicked $clickCount times")
                    }

                    AdaptiveButton(
                        onClick = {},
                        enabled = false,
                    ) {
                        Text("Disabled")
                    }
                }

                if (isLiquidGlassAvailable) {
                    val onSurface = MaterialTheme.colorScheme.onSurface

                    Spacer(modifier = Modifier.height(8.dp))

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AdaptiveButton(
                            onClick = { lastAction = "Clicked Filled Glass button" },
                            liquidGlassColors = LiquidGlassButtonColors(
                                tintColor = Color.Unspecified,
                                surfaceColor = Color.Unspecified,
                                contentColor = onSurface,
                                disabledContentColor = onSurface.copy(alpha = 0.55f),
                            ),
                        ) {
                            Text("Filled Glass")
                        }

                        AdaptiveButton(
                            onClick = {},
                            enabled = false,
                            liquidGlassColors = LiquidGlassButtonColors(
                                tintColor = Color.Unspecified,
                                surfaceColor = Color.Unspecified,
                                contentColor = onSurface,
                                disabledContentColor = onSurface.copy(alpha = 0.55f),
                            ),
                        ) {
                            Text("Filled Disabled")
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Icon Buttons
            SectionCard(title = "Icon Buttons") {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AdaptiveIconButton(
                        onClick = { lastAction = "Clicked Favorite icon" },
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Favorite,
                            contentDescription = "Favorite",
                        )
                    }

                    AdaptiveIconButton(
                        onClick = { lastAction = "Clicked Share icon" },
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Share,
                            contentDescription = "Share",
                        )
                    }

                    AdaptiveIconButton(
                        onClick = { lastAction = "Clicked Add icon" },
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = "Add",
                        )
                    }

                    AdaptiveIconButton(
                        onClick = {},
                        enabled = false,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Favorite,
                            contentDescription = "Disabled",
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Icon buttons on colored banners (#184 visual QA)
            SectionCard(title = "Icon Buttons on Colored Banners") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = "Primary banner",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            AdaptiveIconButton(
                                onClick = { lastAction = "Clicked Primary Banner Share" },
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Share,
                                    contentDescription = "Primary Banner Share",
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                )
                            }
                        }
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = "Alert banner",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            AdaptiveIconButton(
                                onClick = { lastAction = "Clicked Alert Banner Favorite" },
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Favorite,
                                    contentDescription = "Alert Banner Favorite",
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Buttons with icons
            SectionCard(title = "Buttons with Icons") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AdaptiveButton(
                        onClick = { lastAction = "Clicked Create New" },
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Create New")
                    }

                    AdaptiveButton(
                        onClick = { lastAction = "Clicked Share" },
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Share,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Share")
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            SectionCard(title = "Cupertino Buttons (all platforms)") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CupertinoButton(onClick = { lastAction = "Clicked Cupertino Filled" }) {
                        Text("Filled")
                    }
                    CupertinoButton(
                        onClick = { lastAction = "Clicked Cupertino Bordered" },
                        colors = CupertinoButtonDefaults.borderedButtonColors(),
                    ) {
                        Text("Bordered")
                    }
                    CupertinoButton(
                        onClick = { lastAction = "Clicked Cupertino Plain" },
                        colors = CupertinoButtonDefaults.plainButtonColors(),
                    ) {
                        Text("Plain")
                    }
                    CupertinoButton(
                        onClick = {},
                        enabled = false,
                    ) {
                        Text("Disabled")
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(12.dp))
            content()
        }
    }
}
