// Modified for nativra (2026-10-24): permission safety, capability and request-lifecycle fixes.
@file:OptIn(ExperimentalPermissionsApi::class)

package io.github.nativra.permissions

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@Composable
internal actual fun rememberMutablePermissionState(
    permission: Permission,
    onPermissionResult: (Boolean) -> Unit,
): MutablePermissionState {
    val context = LocalContext.current
    val activity = context.findActivity()
    val scope = rememberCoroutineScope()
    val callback = rememberUpdatedState(onPermissionResult)
    val state = remember(permission, context, activity, scope) {
        MutablePermissionStateImpl(
            permission = permission,
            context = context,
            activity = activity,
            scope = scope,
            onPermissionResult = { callback.value(it) },
        )
    }
    BindPermissionState(state)
    return state
}

@Composable
internal fun BindPermissionState(state: MutablePermissionStateImpl) {
    PermissionLifecycleCheckerEffect(state)
    key(state) {
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            state.onNativeResult(it)
        }
        DisposableEffect(state, launcher) {
            state.launcher = launcher
            onDispose { state.launcher = null }
        }
    }
    DisposableEffect(state) { onDispose { state.dispose() } }
}

@Stable
internal class MutablePermissionStateImpl(
    override val permission: Permission,
    private val context: Context,
    private val activity: Activity,
    scope: CoroutineScope,
    private val observation: AndroidPermissionObservation = AndroidPermissionObservation(context),
    private val onPermissionResult: (Boolean) -> Unit,
) : MutablePermissionState, PermissionDetailsProvider {
    private val operationJob = SupervisorJob(scope.coroutineContext[Job])
    private val operationScope = CoroutineScope(scope.coroutineContext + operationJob)
    private val permissionList = listOf(permission)
    private var disposed = false
    private var deferredLaunchPending = false

    private fun planCached() = observation.planCached(permissionList)
    private fun snapshotCached() = planCached().snapshot(permission, context::checkPermission, activity::shouldShowRationale)
    private val initial = snapshotCached()
    override var status: PermissionStatus by mutableStateOf(initial.status)
    override var permissionDetails: PermissionDetails by mutableStateOf(initial.details)
        private set
    internal var launcher: ActivityResultLauncher<Array<String>>? = null
    private val runner = AndroidPermissionRequestRunner(
        plan = ::planCached,
        granted = context::checkPermission,
        launchNative = { launcher?.launch(it) ?: error("ActivityResultLauncher cannot be null") },
        beforeResult = ::applyCachedSnapshot,
        recordNativeResult = observation::record,
    )

    init {
        if (observation.needsLocationObservation(permissionList) && !observation.hasLoadedLocationObservation) {
            scheduleLocationObservationRefresh(forceLocationRefresh = false)
        }
    }

    override fun launchPermissionRequest() {
        if (disposed) return
        if (observation.needsLocationObservation(permissionList) && !observation.hasLoadedLocationObservation) {
            if (deferredLaunchPending) return
            deferredLaunchPending = true
            operationScope.launch {
                try {
                    observation.loadLocationObservation(forceLocationRefresh = false)
                } finally {
                    deferredLaunchPending = false
                }
                if (disposed) return@launch
                applyCachedSnapshot()
                launchWithRunner()
            }
            return
        }
        launchWithRunner()
    }

    private fun launchWithRunner() {
        if (disposed) return
        runner.launch { result ->
            val granted = result.getValue(permission)
            recordRequest(granted)
            onPermissionResult(granted)
        }
    }

    internal fun onNativeResult(result: Map<String, Boolean>) = runner.onNativeResult(result)

    internal fun dispose() {
        if (disposed) return
        disposed = true
        deferredLaunchPending = false
        try {
            runner.dispose()
        } finally {
            operationJob.cancel()
        }
    }

    internal fun recordRequest(granted: Boolean) {
        permissionDetails = permissionDetails.copy(lastRequest = when {
            permissionDetails.availability == PermissionAvailability.NotRequired -> PermissionRequestOutcome.NotRequired
            permissionDetails.availability == PermissionAvailability.Unsupported -> PermissionRequestOutcome.Unsupported
            permissionDetails.requestability == PermissionRequestability.ConfigurationError -> PermissionRequestOutcome.ConfigurationError
            granted -> PermissionRequestOutcome.Granted
            permissionDetails.requestability == PermissionRequestability.PrerequisiteRequired -> PermissionRequestOutcome.RequiresForeground
            permissionDetails.requestability == PermissionRequestability.SettingsOnly -> PermissionRequestOutcome.RequiresSettings
            else -> PermissionRequestOutcome.Denied
        })
    }

    override fun openAppSettings() {
        val detailsIntent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (permission.name == "Notification" && Build.VERSION.SDK_INT >= 26) {
            val notificationIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(notificationIntent)
                return
            } catch (_: ActivityNotFoundException) {
                // Fall back to application details on devices without notification settings UI.
            }
        }
        try {
            context.startActivity(detailsIntent)
        } catch (_: ActivityNotFoundException) {
            // No settings activity available on this device profile.
        }
    }

    internal fun applyCachedSnapshot() {
        if (disposed) return
        val snapshot = snapshotCached()
        status = snapshot.status
        permissionDetails = snapshot.details.copy(lastRequest = permissionDetails.lastRequest)
    }

    override fun refreshPermissionStatus() {
        if (disposed) return
        applyCachedSnapshot()
        if (observation.needsLocationObservation(permissionList)) {
            scheduleLocationObservationRefresh(forceLocationRefresh = true)
        }
    }

    private fun scheduleLocationObservationRefresh(forceLocationRefresh: Boolean) {
        operationScope.launch {
            observation.loadLocationObservation(forceLocationRefresh = forceLocationRefresh)
            if (!disposed) applyCachedSnapshot()
        }
    }
}
