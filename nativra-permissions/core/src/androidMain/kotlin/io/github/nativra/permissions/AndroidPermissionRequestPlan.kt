@file:OptIn(ExperimentalPermissionsApi::class)

package io.github.nativra.permissions

import android.Manifest

/** Immutable, request-local identities and observations; SDK/target are explicit for host tests. */
internal class AndroidPermissionRequestPlan(
    permissions: List<Permission>,
    private val sdkInt: Int,
    private val targetSdk: Int = sdkInt,
    private val declaredPermissions: Set<String>? = null,
    private val locationServicesEnabled: Boolean? = null,
    private val history: (String) -> PermissionRequestHistory = { PermissionRequestHistory.Unknown },
    mapping: (Permission) -> AndroidPermissionMapping? = AndroidPermissionRegistry::getMapping,
) {
    private val entries = permissions.distinct().associateWith(mapping)
    private fun AndroidPermissionMapping.isNotRequired() =
        alwaysGranted || sdkInt !in minSdkVersion..maxSdkVersion
    private fun AndroidPermissionMapping.nativePermissions() = listOf(permissionString) + additionalPermissions
    private fun implicitBackground(native: String) = native == BACKGROUND && sdkInt >= 29 && targetSdk < 29
    // On API 29+, even legacy targetSdk < 29 apps can be downgraded to foreground-only
    // in Settings; always observe the effective platform grant rather than inferring it from COARSE/FINE.
    private fun allowed(native: String, granted: (String) -> Boolean) = granted(native)

    private fun requiredDeclarations(native: String): List<String> = when {
        implicitBackground(native) -> if (declaredPermissions?.contains(FINE) == true) listOf(FINE) else listOf(COARSE)
        native == FINE && sdkInt >= 31 -> listOf(COARSE, FINE)
        native in LOCATION -> listOf(native)
        else -> emptyList()
    }
    private fun missing(native: String) = declaredPermissions?.let { declared ->
        requiredDeclarations(native).filterNot { it in declared }
    }.orEmpty()

    fun foregroundPermissions(granted: (String) -> Boolean): List<String> {
        val requested = entries.values.filterNotNull().filterNot { it.isNotRequired() }
            .flatMap { it.nativePermissions() }.flatMap { native ->
                when {
                    native == BACKGROUND || allowed(native, granted) || missing(native).isNotEmpty() -> emptyList()
                    native == FINE && sdkInt >= 31 -> listOf(COARSE, FINE)
                    else -> listOf(native)
                }
            }.distinct()
        // Explicitly opting into Android 14's selected-media contract prevents the
        // session-only false READ_MEDIA_* grants produced by compatibility mode.
        return if (sdkInt >= 34 && requested.any { it in VISUAL_MEDIA })
            requested + SELECTED else requested
    }

    fun backgroundPermissions(granted: (String) -> Boolean): List<String> {
        // Target 29 retains the separate runtime prompt on Android 11+. Target 30+
        // requires the application's educational/settings flow, never an implicit launch.
        if (sdkInt < 29 || targetSdk < 29 || (sdkInt >= 30 && targetSdk >= 30) ||
            (!granted(COARSE) && !granted(FINE))) return emptyList()
        return entries.values.filterNotNull().filter {
            !it.isNotRequired() && it.permissionString == BACKGROUND && !granted(BACKGROUND) && missing(BACKGROUND).isEmpty()
        }.map { it.permissionString }.distinct()
    }

    fun results(granted: (String) -> Boolean): Map<Permission, Boolean> =
        entries.mapValues { (_, mapping) ->
            mapping != null && (mapping.isNotRequired() || mapping.nativePermissions().all { allowed(it, granted) })
        }

    fun snapshot(permission: Permission, granted: (String) -> Boolean, rationale: (String) -> Boolean): PermissionSnapshot {
        val mapping = entries[permission]
            ?: return PermissionSnapshot(PermissionStatus.Denied(false), PermissionDetails(
                availability = PermissionAvailability.Unsupported, access = PermissionAccess.None,
                requestability = PermissionRequestability.Unsupported,
            ))
        if (mapping.isNotRequired()) return PermissionSnapshot(PermissionStatus.Granted, PermissionDetails(
            availability = PermissionAvailability.NotRequired, access = PermissionAccess.Unknown,
            requestability = PermissionRequestability.NotRequired,
        ))
        val natives = mapping.nativePermissions()
        val native = mapping.permissionString
        val isAllowed = natives.all { allowed(it, granted) }
        val denied = natives.filterNot { allowed(it, granted) }
        val showRationale = denied.any(rationale)
        val missing = natives.flatMap(::missing).distinct()
        val limited = sdkInt >= 34 && natives.any { it in VISUAL_MEDIA } && granted(SELECTED)
        val approximate = (native == FINE || native == COARSE) && granted(COARSE) && !granted(FINE)
        val requestHistory = when {
            natives.any { history(it) == PermissionRequestHistory.Denied } -> PermissionRequestHistory.Denied
            natives.all { history(it) == PermissionRequestHistory.Granted } -> PermissionRequestHistory.Granted
            else -> PermissionRequestHistory.Unknown
        }
        val requestability = when {
            missing.isNotEmpty() -> PermissionRequestability.ConfigurationError
            isAllowed -> PermissionRequestability.NotRequired
            native == BACKGROUND && !granted(COARSE) && !granted(FINE) -> PermissionRequestability.PrerequisiteRequired
            native == BACKGROUND && ((sdkInt >= 30 && targetSdk >= 30) || (sdkInt >= 29 && targetSdk < 29)) -> PermissionRequestability.SettingsOnly
            showRationale || limited || approximate -> PermissionRequestability.Requestable
            denied.any { history(it) == PermissionRequestHistory.Denied } -> PermissionRequestability.SettingsOnly
            else -> PermissionRequestability.Unknown // false rationale alone cannot prove NeverAsked or permanent denial.
        }
        val isLocation = natives.any { it in LOCATION }
        return PermissionSnapshot(
            if (isAllowed) PermissionStatus.Granted else PermissionStatus.Denied(showRationale),
            PermissionDetails(
                availability = PermissionAvailability.Available,
                access = when {
                    approximate -> PermissionAccess.Approximate
                    isAllowed -> PermissionAccess.Full
                    limited || natives.any { allowed(it, granted) } -> PermissionAccess.Limited
                    else -> PermissionAccess.None
                },
                requestability = requestability,
                missingManifestPermissions = if (isLocation) declaredPermissions?.let { missing } else null,
                locationServicesEnabled = if (isLocation) locationServicesEnabled else null,
                requestHistory = requestHistory,
            ),
        )
    }

    companion object {
        const val FINE = Manifest.permission.ACCESS_FINE_LOCATION
        const val COARSE = Manifest.permission.ACCESS_COARSE_LOCATION
        const val BACKGROUND = Manifest.permission.ACCESS_BACKGROUND_LOCATION
        private const val SELECTED = Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        private val LOCATION = setOf(FINE, COARSE, BACKGROUND)
        private val VISUAL_MEDIA = setOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    }
}

/** One launcher, at most two sequential OS requests, one full logical result. */
internal class AndroidPermissionRequestRunner(
    private val plan: () -> AndroidPermissionRequestPlan,
    private val granted: (String) -> Boolean,
    private val launchNative: (Array<String>) -> Unit,
    private val beforeResult: () -> Unit,
    private val recordNativeResult: (Map<String, Boolean>) -> Unit = {},
) {
    private class Pending(val token: Long, val plan: AndroidPermissionRequestPlan) {
        var stage = 0
        var cancelled = false
        var awaiting: Set<String>? = null
    }
    private val gate = PermissionRequestGate<Map<Permission, Boolean>>()
    private var pending: Pending? = null

    fun launch(onResult: (Map<Permission, Boolean>) -> Unit) {
        val token = gate.begin(onResult) ?: return
        val request = Pending(token, plan())
        pending = request
        advance(request)
    }

    fun onNativeResult(result: Map<String, Boolean>) {
        val request = pending ?: return
        val awaiting = request.awaiting ?: return
        // Ignore late results for another stage/identity. An empty map means cancelled.
        if (result.isNotEmpty() && result.keys.any { it !in awaiting }) return
        recordNativeResult(result)
        request.awaiting = null
        request.cancelled = result.isEmpty()
        advance(request)
    }

    private fun advance(request: Pending) {
        if (!gate.isCurrent(request.token)) return
        try {
            while (!request.cancelled && request.stage < 2) {
                val strings = if (request.stage++ == 0) request.plan.foregroundPermissions(granted)
                    else request.plan.backgroundPermissions(granted)
                if (strings.isNotEmpty()) {
                    request.awaiting = strings.toSet()
                    launchNative(strings.toTypedArray())
                    return
                }
            }
            val result = request.plan.results(granted)
            pending = null
            beforeResult()
            gate.complete(request.token, result)
        } catch (error: Throwable) {
            if (pending === request) pending = null
            gate.abort(request.token)
            throw error
        }
    }

    fun dispose() {
        pending = null
        gate.dispose()
    }
}
