@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.sample.screens

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.nativra.geo.LatLng
import io.github.nativra.geo.LocationStartResult
import io.github.nativra.geo.LocationTrackingCapability
import io.github.nativra.geo.LocationTrackingPhase
import io.github.nativra.geo.createLocationTracker
import io.github.nativra.permissions.FineLocation
import io.github.nativra.permissions.Permission
import io.github.nativra.permissions.isGranted
import io.github.nativra.permissions.rememberPermissionState
import io.github.nativra.sample.components.SampleScreenScaffold
import io.github.nativra.ui.button.AdaptiveButton
import kotlinx.coroutines.launch

@Composable
fun GeoMathScreen(navigateBack: () -> Unit) {
    val origin = LatLng(0.0, 0.0)
    val east = LatLng(0.0, 1.0)
    val north = LatLng(1.0, 0.0)

    val tracker = remember { createLocationTracker() }
    DisposableEffect(tracker) {
        onDispose { tracker.close() }
    }
    val snapshot = tracker.snapshotState.value
    val fix = tracker.fixState.value
    val scope = rememberCoroutineScope()
    var lastStartResult by remember { mutableStateOf("Not started") }
    val locationPermission = rememberPermissionState(
        permission = Permission.FineLocation,
        onPermissionResult = { granted ->
            if (granted && tracker.capability == LocationTrackingCapability.Foreground) {
                scope.launch {
                    lastStartResult = formatLocationStartResult(tracker.startTrackingWithResult())
                }
            }
        },
    )

    SampleScreenScaffold(
        title = "Geo Maths",
        navigateBack = navigateBack,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(16.dp)
                .testTag("geo.math"),
        ) {
            Text(
                text = "LatLng calculates distance and bearing from coordinates without requesting access to device location.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(16.dp))
            MetricCard(
                title = "Distance (0,0) to (0,1)",
                value = "${origin.distanceTo(east)} km",
                description = "Haversine distance with a 6371 km Earth radius",
            )
            MetricCard(
                title = "Bearing (0,0) to (0,1)",
                value = "${origin.getAngleTo(east)} degrees",
                description = "Rounded to the nearest 10 degrees",
            )
            MetricCard(
                title = "Bearing (0,0) to (1,0)",
                value = "${origin.getAngleTo(north)} degrees",
                description = "North cardinal bearing",
            )
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Foreground Location Tracking",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Capability: ${formatGeoEnum(tracker.capability.name)} • Phase: ${formatGeoEnum(snapshot.phase.name)} • Permission: ${formatPermissionStatus(locationPermission.status)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Start result: $lastStartResult",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (fix != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Fix: ${fix.coordinates.latitude}, ${fix.coordinates.longitude}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "Accuracy: ${fix.coordinatesAccuracyMeters ?: "n/a"} m • Altitude: ${fix.altitudeMeters ?: "n/a"} m • Precision: ${snapshot.permissionAccuracy?.let { formatGeoEnum(it.name) } ?: "n/a"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (snapshot.error != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Error: ${snapshot.error?.reason?.let { formatGeoEnum(it.name) } ?: "Unknown"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (tracker.capability == LocationTrackingCapability.Foreground) {
                                "Foreground tracking uses CoreLocation on iOS and FusedLocationProvider (with bound lifecycle) on Android."
                            } else {
                                "Desktop and web trackers explicitly report an unsupported state."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (tracker.capability == LocationTrackingCapability.Foreground) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AdaptiveButton(
                                onClick = {
                                    if (locationPermission.status.isGranted) {
                                        scope.launch {
                                            lastStartResult = formatLocationStartResult(tracker.startTrackingWithResult())
                                        }
                                    } else {
                                        locationPermission.launchPermissionRequest()
                                    }
                                },
                            ) {
                                Text(
                                    if (locationPermission.status.isGranted) "Start Tracking" else "Request & Track",
                                )
                            }
                            if (snapshot.phase == LocationTrackingPhase.Tracking || snapshot.phase == LocationTrackingPhase.Starting) {
                                OutlinedButton(onClick = { tracker.stopTracking() }) {
                                    Text("Stop Tracking")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricCard(title: String, value: String, description: String) {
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
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun formatGeoEnum(raw: String): String =
    raw.replace(Regex("([a-z])([A-Z])"), "$1 $2")

private fun formatLocationStartResult(result: LocationStartResult): String =
    formatGeoEnum(result.toString().substringAfterLast('.'))
