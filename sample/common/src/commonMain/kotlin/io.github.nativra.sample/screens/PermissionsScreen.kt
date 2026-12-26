// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.sample.screens

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import io.github.nativra.ui.button.AdaptiveButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.nativra.sample.components.SampleScreenScaffold
import io.github.nativra.permissions.BackgroundLocation
import io.github.nativra.permissions.BluetoothAdvertise
import io.github.nativra.permissions.BluetoothConnect
import io.github.nativra.permissions.BluetoothLe
import io.github.nativra.permissions.BluetoothScan
import io.github.nativra.permissions.Camera
import io.github.nativra.permissions.CoarseLocation
import io.github.nativra.permissions.ExperimentalPermissionsApi
import io.github.nativra.permissions.FineLocation
import io.github.nativra.permissions.Gallery
import io.github.nativra.permissions.Notification
import io.github.nativra.permissions.Permission
import io.github.nativra.permissions.PermissionStatus
import io.github.nativra.permissions.ReadAudio
import io.github.nativra.permissions.ReadCalendar
import io.github.nativra.permissions.ReadContacts
import io.github.nativra.permissions.ReadImage
import io.github.nativra.permissions.ReadStorage
import io.github.nativra.permissions.ReadVideo
import io.github.nativra.permissions.RecordAudio
import io.github.nativra.permissions.RemoteNotification
import io.github.nativra.permissions.WifiAccessState
import io.github.nativra.permissions.WifiChangeState
import io.github.nativra.permissions.WifiNearbyDevices
import io.github.nativra.permissions.WriteCalendar
import io.github.nativra.permissions.WriteContacts
import io.github.nativra.permissions.WriteStorage
import io.github.nativra.permissions.isGranted
import io.github.nativra.permissions.rememberMultiplePermissionsState
import io.github.nativra.permissions.rememberPermissionState
import io.github.nativra.permissions.shouldShowRationale

@Composable
fun PermissionScreen(navigateBack: () -> Unit) {
    val permissions = remember {
        listOf(
            Permission.Camera,
            Permission.Gallery,
            Permission.ReadStorage,
            Permission.WriteStorage,
            Permission.ReadImage,
            Permission.ReadVideo,
            Permission.ReadAudio,
            Permission.FineLocation,
            Permission.CoarseLocation,
            Permission.BackgroundLocation,
            Permission.Notification,
            Permission.RemoteNotification,
            Permission.RecordAudio,
            Permission.BluetoothLe,
            Permission.BluetoothScan,
            Permission.BluetoothConnect,
            Permission.BluetoothAdvertise,
            Permission.ReadContacts,
            Permission.WriteContacts,
            Permission.ReadCalendar,
            Permission.WriteCalendar,
            Permission.WifiAccessState,
            Permission.WifiChangeState,
            Permission.WifiNearbyDevices,
        )
    }

    SampleScreenScaffold(
        title = "Permissions",
        navigateBack = navigateBack,
    ) { padding ->
        LazyColumn(
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 16.dp,
                start = 16.dp,
                end = 16.dp,
            ),
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Text(
                    text = "Permission API demonstrations. Availability and prerequisites vary by platform; a successful no-op is not native permission support.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }

            item {
                MultiplePermissionsItem(
                    permissions = listOf(Permission.Camera, Permission.RecordAudio),
                )
            }

            items(permissions) { permission ->
                PermissionItem(permission = permission)
            }
        }
    }
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
private fun MultiplePermissionsItem(permissions: List<Permission>) {
    val multiplePermissionsState = rememberMultiplePermissionsState(permissions = permissions)

    Spacer(modifier = Modifier.height(16.dp))

    Text(
        text = "Multiple: ${permissions.joinToString { formatPermissionLabel(it) }}",
    )

    Text(
        text = "All permissions granted: ${multiplePermissionsState.allPermissionsGranted}",
    )

    Text(
        text = "Should show rationale: ${multiplePermissionsState.shouldShowRationale}",
    )

    Text(
        text = "Revoked permissions: ${multiplePermissionsState.revokedPermissions.joinToString { formatPermissionLabel(it.permission) }}",
    )

    Spacer(modifier = Modifier.height(10.dp))

    AdaptiveButton(
        onClick = {
            multiplePermissionsState.launchMultiplePermissionRequest()
        },
    ) {
        Text(
            text = "Request permissions",
        )
    }

    Spacer(modifier = Modifier.height(16.dp))

    HorizontalDivider()
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
private fun PermissionItem(permission: Permission) {
    val permissionState = rememberPermissionState(permission = permission)

    Spacer(modifier = Modifier.height(16.dp))

    Text(
        text = formatPermissionLabel(permission),
    )

    Text(
        text = "Is permission granted: ${permissionState.status.isGranted}",
    )

    Text(
        text = "Status: ${formatPermissionStatus(permissionState.status)}",
    )

    LaunchedEffect(permissionState.status) {
        println("${permission.name}: ${permissionState.status}")
        if (!permissionState.status.isGranted && permissionState.status.shouldShowRationale) {
            println("${permission.name}: Show Rationale")
        }
    }

    Spacer(modifier = Modifier.height(10.dp))

    AdaptiveButton(
        onClick = {
            permissionState.launchPermissionRequest()
        },
    ) {
        Text(
            text = "Request permission",
        )
    }

    Spacer(modifier = Modifier.height(8.dp))

    AdaptiveButton(
        onClick = {
            permissionState.openAppSettings()
        },
    ) {
        Text(
            text = "Open app settings",
        )
    }

    Spacer(modifier = Modifier.height(16.dp))

    if (permission.name == Permission.Notification.name) {
        AdaptiveButton(
            onClick = {
                permissionState.openAppSettings()
            },
        ) {
            Text(
                text = "Open Notification Settings",
            )
        }

        Spacer(modifier = Modifier.height(16.dp))
    }


    HorizontalDivider()
}

internal fun formatPermissionLabel(permission: Permission): String = when (permission.name) {
    "Camera" -> "Camera"
    "Gallery" -> "Gallery"
    "ReadStorage" -> "Read Storage"
    "WriteStorage" -> "Write Storage"
    "ReadImage" -> "Read Images"
    "ReadVideo" -> "Read Videos"
    "ReadAudio" -> "Read Audio"
    "FineLocation" -> "Fine Location"
    "CoarseLocation" -> "Coarse Location"
    "BackgroundLocation" -> "Background Location"
    "Notification" -> "Notifications"
    "RemoteNotification" -> "Remote Notifications"
    "RecordAudio" -> "Record Audio"
    "BluetoothLe" -> "Bluetooth LE"
    "BluetoothScan" -> "Bluetooth Scan"
    "BluetoothConnect" -> "Bluetooth Connect"
    "BluetoothAdvertise" -> "Bluetooth Advertise"
    "ReadContacts" -> "Read Contacts"
    "WriteContacts" -> "Write Contacts"
    "ReadCalendar" -> "Read Calendar"
    "WriteCalendar" -> "Write Calendar"
    "WifiAccessState" -> "Wi-Fi Access State"
    "WifiChangeState" -> "Wi-Fi Change State"
    "WifiNearbyDevices" -> "Wi-Fi Nearby Devices"
    else -> permission.name.replace(Regex("([a-z])([A-Z])"), "$1 $2")
}

@OptIn(ExperimentalPermissionsApi::class)
internal fun formatPermissionStatus(status: PermissionStatus): String = when (status) {
    PermissionStatus.Granted -> "Granted"
    is PermissionStatus.Denied -> if (status.shouldShowRationale) {
        "Denied (rationale recommended)"
    } else {
        "Not granted"
    }
}
