// Modified for nativra (2026-10-24): permission safety, capability and request-lifecycle fixes.
@file:OptIn(ExperimentalPermissionsApi::class)

package io.github.nativra.permissions

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@Composable
internal actual fun rememberMutableMultiplePermissionsState(
    permissions: List<Permission>,
    onPermissionsResult: (Map<Permission, Boolean>) -> Unit,
): MultiplePermissionsState {
    val requested = permissions.distinct()
    val context = LocalContext.current
    val activity = context.findActivity()
    val scope = rememberCoroutineScope()
    val observation = remember(context) { AndroidPermissionObservation(context) }
    val callback = rememberUpdatedState(onPermissionsResult)
    val states = remember(requested, context, activity, scope, observation) {
        val members = mutableListOf<MutablePermissionStateImpl>()
        requested.forEach { permission ->
            members += MutablePermissionStateImpl(
                permission = permission,
                context = context,
                activity = activity,
                scope = scope,
                observation = observation,
            ) { granted ->
                // A single native permission may back multiple logical states.
                members.forEach { it.applyCachedSnapshot() }
                callback.value(mapOf(permission to granted))
            }
        }
        members.toList()
    }
    for (state in states) key(state.permission) { BindPermissionState(state) }
    val group = remember(states) { MutableMultiplePermissionsState(states) }
    key(group) {
        // Keep the runner stable while launcher/callback references are updated.
        val launch = remember { arrayOfNulls<(Array<String>) -> Unit>(1) }
        val runner = remember(group) {
            AndroidPermissionRequestRunner(
                plan = { observation.planCached(requested) },
                granted = context::checkPermission,
                launchNative = { launch[0]?.invoke(it) ?: error("ActivityResultLauncher cannot be null") },
                beforeResult = { states.forEach { it.applyCachedSnapshot() } },
                recordNativeResult = observation::record,
            )
        }
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            runner.onNativeResult(it)
        }
        DisposableEffect(group, launcher) {
            val groupJob = SupervisorJob(scope.coroutineContext[Job])
            val groupScope = CoroutineScope(scope.coroutineContext + groupJob)
            var active = true
            var deferredLaunchPending = false
            launch[0] = { launcher.launch(it) }
            val runLaunch: () -> Unit = {
                if (active) {
                    runner.launch { result ->
                        states.forEach { it.recordRequest(result.getValue(it.permission)) }
                        callback.value(result)
                    }
                }
            }
            group.onLaunch = {
                if (active) {
                    if (observation.needsLocationObservation(requested) && !observation.hasLoadedLocationObservation) {
                        if (!deferredLaunchPending) {
                            deferredLaunchPending = true
                            groupScope.launch {
                                try {
                                    observation.loadLocationObservation(forceLocationRefresh = false)
                                } finally {
                                    deferredLaunchPending = false
                                }
                                if (!active) return@launch
                                states.forEach { it.applyCachedSnapshot() }
                                runLaunch()
                            }
                        }
                    } else {
                        runLaunch()
                    }
                }
            }
            onDispose {
                active = false
                deferredLaunchPending = false
                launch[0] = null
                group.onLaunch = {}
                groupJob.cancel()
            }
        }
        DisposableEffect(runner) { onDispose { runner.dispose() } }
    }
    return group
}
