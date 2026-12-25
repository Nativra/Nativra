package io.github.nativra.sample.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.nativra.sample.components.SampleScreenScaffold
import io.github.nativra.ui.cupertino.CupertinoActivityIndicator
import io.github.nativra.ui.progress.AdaptiveCircularProgressIndicator
import kotlin.math.roundToInt

@Composable
fun ProgressBarScreen(
    navigateBack: () -> Unit
) {
    var determinateProgress by remember { mutableFloatStateOf(0.65f) }
    SampleScreenScaffold(
        title = "Adaptive Progress Bar",
        navigateBack = navigateBack,
    ) { padding ->
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(16.dp)
        ) {
            Text(
                text = "Indeterminate and determinate circular progress indicators with Cupertino style on iOS and Material style on other platforms.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(24.dp))

            Text(
                text = "Determinate Progress (${(determinateProgress * 100).roundToInt()}%)",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("progress.determinate.label"),
            )
            Spacer(modifier = Modifier.height(12.dp))
            AdaptiveCircularProgressIndicator(
                progress = { determinateProgress },
                modifier = Modifier.size(64.dp).testTag("progress.determinate"),
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = { determinateProgress = (determinateProgress - 0.25f).coerceIn(0f, 1f) },
                    modifier = Modifier.testTag("progress.decrease"),
                ) {
                    Text("-25%")
                }
                OutlinedButton(
                    onClick = { determinateProgress = (determinateProgress + 0.25f).coerceIn(0f, 1f) },
                    modifier = Modifier.testTag("progress.increase"),
                ) {
                    Text("+25%")
                }
            }

            Spacer(modifier = Modifier.height(28.dp))

            Text(
                text = "Indeterminate Sizes",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(12.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(modifier = Modifier.size(90.dp), contentAlignment = Alignment.Center) {
                        AdaptiveCircularProgressIndicator()
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Default",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(modifier = Modifier.size(90.dp), contentAlignment = Alignment.Center) {
                        AdaptiveCircularProgressIndicator(modifier = Modifier.size(60.dp))
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "60dp",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(modifier = Modifier.size(90.dp), contentAlignment = Alignment.Center) {
                        AdaptiveCircularProgressIndicator(modifier = Modifier.size(90.dp))
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "90dp",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(modifier = Modifier.height(32.dp))

            Text(
                text = "Cupertino Activity Indicator",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(12.dp))
            CupertinoActivityIndicator()
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Shared eight-spoke spinner",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}