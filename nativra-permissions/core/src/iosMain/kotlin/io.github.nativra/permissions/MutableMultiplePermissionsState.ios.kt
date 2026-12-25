// Modified for nativra (2026-10-24): permission safety, capability and request-lifecycle fixes.
@file:OptIn(ExperimentalPermissionsApi::class)

package io.github.nativra.permissions

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import io.github.nativra.permissions.helper.PermissionDelegateRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

@Composable
internal actual fun rememberMutableMultiplePermissionsState(
    permissions: List<Permission>,
    onPermissionsResult: (Map<Permission, Boolean>) -> Unit,
): MultiplePermissionsState {
    val requested = permissions.distinct()
    val scope = rememberCoroutineScope()
    val callback = rememberUpdatedState(onPermissionsResult)
    val owner = remember(requested, scope) {
        IOSPermissionBatchOwner(requested, scope) { callback.value(it) }
    }
    val group = remember(owner) { MutableMultiplePermissionsState(owner.states) }
    PermissionsLifecycleCheckerEffect(owner.states)
    DisposableEffect(group, owner) {
        group.onLaunch = { owner.launch { callback.value(it) } }
        onDispose {
            group.onLaunch = {}
            owner.dispose()
        }
    }
    return group
}

internal class IOSPermissionBatchOwner(
    permissions: List<Permission>,
    scope: CoroutineScope,
    onDirectResult: (Map<Permission, Boolean>) -> Unit = {},
) {
    private val entries = permissions.distinct().associateWith(PermissionDelegateRegistry::batchEntry)
    private val plan = PermissionBatchPlan(entries.values.toList())
    private val operationJob = SupervisorJob(scope.coroutineContext[Job])
    private val operationScope = CoroutineScope(scope.coroutineContext + operationJob)
    val states = plan.permissions.map { permission ->
        createIOSPermissionState(permission, operationScope) { onDirectResult(mapOf(permission to it)) }
    }
    private val byPermission = states.associateBy { it.permission }
    private val stepsByPermission = plan.steps.flatMap { step -> step.permissions.map { it to step } }.toMap()
    private val authorizationOwners = plan.steps.associate { step ->
        step.representative to PermissionAuthorizationOwner(byPermission.getValue(step.representative)::requestNative)
    }

    init {
        for (state in states) {
            val step = stepsByPermission.getValue(state.permission)
            // A direct request for a lower-priority alias must not invoke the
            // representative's extra side effect (e.g. local notifications vs APNs).
            if (entries.getValue(state.permission).priority == entries.getValue(step.representative).priority) {
                state.requestAuthorization = { callback ->
                    authorizationOwners.getValue(step.representative).launch { result ->
                        callback(result.map { state.permission != step.representative || it })
                    }
                }
            }
        }
    }

    private val batch = PermissionBatchController(
        plan,
        request = { permission, callback -> authorizationOwners.getValue(permission).launch(callback) },
        resolve = { permission, authorization, callback ->
            val state = byPermission.getValue(permission)
            val representative = stepsByPermission.getValue(permission).representative
            when {
                authorization.isFailure -> {
                    state.failAuthorization()
                    callback(Result.success(false))
                }
                permission != representative -> state.resolveAuthorization(true) { callback(Result.success(it)) }
                else -> state.resolveAuthorization(authorization.getOrThrow()) { callback(Result.success(it)) }
            }
        },
        continueOnRequestFailure = { it is Exception && it !is CancellationException },
    )

    fun launch(callback: (Map<Permission, Boolean>) -> Unit) {
        operationScope.launch(Dispatchers.Main.immediate) { batch.launch(callback) }
    }

    fun dispose() {
        batch.dispose()
        try {
            retirePermissionOwners(
                // Dispose states BEFORE authorizationOwners so cancelling an in-flight
                // authorization cannot synchronously invoke callbacks on live states.
                states.map { it::dispose } + authorizationOwners.values.map { it::dispose },
            ) { it() }
        } finally {
            operationJob.cancel()
        }
    }
}
