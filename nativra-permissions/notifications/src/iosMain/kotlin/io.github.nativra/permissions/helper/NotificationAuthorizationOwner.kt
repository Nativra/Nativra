@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.PermissionRequestOutcome
import io.github.nativra.permissions.PermissionRequestability
import io.github.nativra.permissions.isGranted
import kotlin.coroutines.cancellation.CancellationException

internal val SystemNotificationAuthorizationOwner =
    NotificationAuthorizationOwner(SystemRemoteNotificationCenter, ::runOnPermissionMainThread)

/** One settings check and native prompt for overlapping local and remote requests. */
internal class NotificationAuthorizationOwner(
    private val center: RemoteNotificationCenter,
    private val onMainThread: (() -> Unit) -> Unit,
) {
    private class Request(
        val isActive: () -> Boolean,
        val complete: (Boolean, PermissionRequestOutcome?) -> Unit,
    )

    private var requests: MutableList<Request>? = null

    fun launch(isActive: () -> Boolean, complete: (Boolean, PermissionRequestOutcome?) -> Unit) {
        onMainThread launch@ {
            if (!isActive()) return@launch
            val request = Request(isActive, complete)
            requests?.let {
                it += request
                return@launch
            }
            val pending = mutableListOf(request)
            requests = pending
            var checkedSettings = false
            start(pending) {
                center.authorizationStatus { authorization ->
                    onMainThread settings@ {
                        if (requests !== pending || checkedSettings) return@settings
                        checkedSettings = true
                        if (pending.none { it.isActive() }) {
                            requests = null
                            return@settings
                        }
                        val snapshot = notificationSnapshot(authorization)
                        if (snapshot.details.requestability == PermissionRequestability.Requestable) {
                            try {
                                center.requestAuthorization { granted, failed ->
                                    onMainThread {
                                        val outcome = when {
                                            failed -> PermissionRequestOutcome.Failed
                                            granted -> PermissionRequestOutcome.Granted
                                            else -> PermissionRequestOutcome.Denied
                                        }
                                        finish(pending, granted && !failed, outcome)
                                    }
                                }
                            } catch (failure: CancellationException) {
                                if (requests === pending) requests = null
                                throw failure
                            } catch (failure: Exception) {
                                // A synchronous completion can throw after retiring this request.
                                if (requests !== pending) throw failure
                                finish(pending, false, PermissionRequestOutcome.Failed)
                            }
                        } else finish(pending, snapshot.status.isGranted, null)
                    }
                }
            }
        }
    }

    private inline fun start(pending: List<Request>, block: () -> Unit) {
        try {
            block()
        } catch (failure: Throwable) {
            if (requests === pending) requests = null
            throw failure
        }
    }

    private fun finish(pending: List<Request>, granted: Boolean, outcome: PermissionRequestOutcome?) {
        if (requests !== pending) return
        requests = null
        var firstFailure: Throwable? = null
        for (request in pending) {
            try {
                if (request.isActive()) request.complete(granted, outcome)
            } catch (failure: Throwable) {
                val first = firstFailure
                if (first == null) firstFailure = failure else first.addSuppressed(failure)
            }
        }
        firstFailure?.let { throw it }
    }
}
