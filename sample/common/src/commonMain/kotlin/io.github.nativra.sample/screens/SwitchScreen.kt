package io.github.nativra.sample.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import io.github.nativra.ui.toggle.AdaptiveSwitch
import io.github.nativra.ui.toggle.CupertinoSwitch

@Composable
fun SwitchScreen(
    navigateBack: () -> Unit
) {
    SampleScreenScaffold(
        title = "Adaptive Switch",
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
                text = "Toggle switches using native iOS UISwitch on iOS and Material3 Switch on other platforms.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(24.dp))

            var wifiEnabled by remember { mutableStateOf(false) }
            var notificationsEnabled by remember { mutableStateOf(true) }
            var darkModeEnabled by remember { mutableStateOf(false) }

            SwitchSettingItem(
                title = "Wi-Fi",
                description = "Enable wireless networking",
                checked = wifiEnabled,
                onCheckedChange = { wifiEnabled = it },
            )
            SwitchSettingItem(
                title = "Notifications",
                description = "Allow push notifications",
                checked = notificationsEnabled,
                onCheckedChange = { notificationsEnabled = it },
            )
            SwitchSettingItem(
                title = "Dark Mode",
                description = "Use dark appearance",
                checked = darkModeEnabled,
                onCheckedChange = { darkModeEnabled = it },
            )
            SwitchSettingItem(
                title = "Face ID Lock",
                description = "Disabled while checked",
                checked = true,
                onCheckedChange = {},
                enabled = false,
            )
            SwitchSettingItem(
                title = "Biometric Unlock",
                description = "Disabled while unchecked",
                checked = false,
                onCheckedChange = {},
                enabled = false,
            )

            Spacer(modifier = Modifier.height(16.dp))

            var parityEnabled by remember { mutableStateOf(true) }

            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Cupertino Switch (parity control)",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Enabled",
                            modifier = Modifier.weight(1f),
                        )
                        CupertinoSwitch(
                            checked = parityEnabled,
                            onCheckedChange = { parityEnabled = it },
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Disabled",
                            modifier = Modifier.weight(1f),
                        )
                        CupertinoSwitch(
                            checked = true,
                            onCheckedChange = null,
                            enabled = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SwitchSettingItem(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        shape = MaterialTheme.shapes.medium,
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "$title: ${if (checked) "on" else "off"}",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            AdaptiveSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
            )
        }
    }
}