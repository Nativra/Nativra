@file:OptIn(ExperimentalPermissionsApi::class)

package io.github.nativra.permissions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** Callback APIs may answer on any queue; this owner serializes observations on its dispatcher. */
internal interface PermissionBackend {
    fun query(callback: (PermissionSnapshot) -> Unit)
    fun request(callback: (Boolean) -> Unit)
    fun onRefresh() = Unit
    fun openSettings() = Unit
    fun dispose() = Unit
}

/** Production iOS state controller, injectable for deterministic library-level ownership tests. */
internal class CallbackPermissionState(
    override val permission: Permission,
    private val onResult: (Boolean) -> Unit,
    scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val backendFactory: () -> PermissionBackend,
) : MutablePermissionState, PermissionDetailsProvider {
    // Composition cancellation still cancels our work. A user callback failure,
    // however, must surface through its inherited exception handler without
    // cancelling the remembered composition scope or all subsequent requests.
    private val operationJob = SupervisorJob(scope.coroutineContext[Job])
    private val operationScope = CoroutineScope(scope.coroutineContext + operationJob)
    override var status: PermissionStatus by mutableStateOf(PermissionStatus.Denied(false))
    override var permissionDetails: PermissionDetails by mutableStateOf(PermissionDetails())
        private set
    private var backend: PermissionBackend? = null
    private fun backend() = backend ?: backendFactory().also { backend = it }
    private var disposed = false
    internal var requestAuthorization: (((Result<Boolean>) -> Unit) -> Unit)? = null
    private val owner = PermissionOperationOwner(
        dispatch = { action -> operationScope.launch(dispatcher) { action() } },
        request = { callback ->
            val authorize = requestAuthorization
            if (authorize == null) backend().request { callback(Result.success(it)) }
            else authorize(callback)
        },
        query = { backend().query(it) },
        publish = ::apply,
        isGranted = { it.status.isGranted },
        retire = {
            val owned = backend
            backend = null
            owned?.dispose()
        },
        refreshQuery = {
            backend().onRefresh()
            backend().query(it)
        },
        publishRequest = ::publishRequest,
        onRefreshFailure = { failure ->
            if (failure is CancellationException) throw failure
            if (failure is Exception) recordFailure() else throw failure
        },
        onOperationFailure = { failure ->
            if (failure is Exception && failure !is CancellationException) recordFailure()
        },
        refreshPendingRequest = { backend().onRefresh() },
    )

    init { refreshPermissionStatus() }

    override fun refreshPermissionStatus() = owner.refresh()

    override fun launchPermissionRequest() = owner.launch { deliver(it, onResult) }

    // Shared authorization uses the representative's backend directly and
    // resolves each logical permission through its own state owner afterward.
    internal fun requestNative(callback: (Boolean) -> Unit) {
        owner.invalidateObservation()
        backend().request { granted -> operationScope.launch(dispatcher) { callback(granted) } }
    }

    internal fun failAuthorization() {
        owner.invalidateObservation()
        recordFailure()
    }

    internal fun resolveAuthorization(granted: Boolean, callback: (Boolean) -> Unit) {
        owner.resolve(granted) { deliver(it, callback) }
    }

    private fun deliver(result: Result<Boolean>, callback: (Boolean) -> Unit) {
        if (disposed) return
        result.fold(callback) { failure ->
            if (failure is CancellationException) return
            if (failure !is Exception) throw failure
            callback(false)
        }
    }

    private fun publishRequest(granted: Boolean, snapshot: PermissionSnapshot): Boolean {
        val success = granted && snapshot.status.isGranted
        apply(snapshot.copy(details = snapshot.details.copy(
            lastRequest = snapshot.details.lastRequest ?: when {
                snapshot.details.availability == PermissionAvailability.NotRequired -> PermissionRequestOutcome.NotRequired
                snapshot.details.availability == PermissionAvailability.Unsupported -> PermissionRequestOutcome.Unsupported
                success -> PermissionRequestOutcome.Granted
                snapshot.details.requestability == PermissionRequestability.Restricted -> PermissionRequestOutcome.Restricted
                snapshot.details.requestability == PermissionRequestability.SettingsOnly -> PermissionRequestOutcome.RequiresSettings
                snapshot.details.requestability == PermissionRequestability.PrerequisiteRequired -> PermissionRequestOutcome.RequiresForeground
                snapshot.details.requestability == PermissionRequestability.ConfigurationError -> PermissionRequestOutcome.ConfigurationError
                else -> PermissionRequestOutcome.Denied
            },
        )))
        return success
    }

    private fun recordFailure() {
        status = PermissionStatus.Denied(false)
        permissionDetails = PermissionDetails(lastRequest = PermissionRequestOutcome.Failed)
    }

    override fun openAppSettings() {
        operationScope.launch(dispatcher) { if (!disposed) backend().openSettings() }
    }

    private fun apply(snapshot: PermissionSnapshot) {
        status = snapshot.status
        val preservePrevious = snapshot.details.capability != "local-network-probe"
        val resolvedLastRequest = snapshot.details.lastRequest
            ?: if (preservePrevious) permissionDetails.lastRequest else null
        permissionDetails = snapshot.details.copy(lastRequest = resolvedLastRequest)
    }

    /** Called by composition disposal on the owning/main thread, even if its scope is cancelled. */
    internal fun dispose() {
        if (disposed) return
        disposed = true
        requestAuthorization = null
        try { owner.disposeNow() } finally { operationJob.cancel() }
    }
}
