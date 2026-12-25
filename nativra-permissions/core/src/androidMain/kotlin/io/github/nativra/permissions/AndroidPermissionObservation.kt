@file:OptIn(ExperimentalPermissionsApi::class)

package io.github.nativra.permissions

import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.provider.Settings

/** Persist only actual native responses, never a refresh, an empty/cancelled response or a skipped stage. */
internal class AndroidPermissionObservation(private val context: Context) {
    private val preferences = context.getSharedPreferences("nativra.permission.requests", Context.MODE_PRIVATE)

    fun record(result: Map<String, Boolean>) {
        if (result.isEmpty()) return
        preferences.edit().apply {
            result.forEach { (native, granted) -> putString(native, if (granted) "granted" else "denied") }
        }.apply()
    }

    private fun history(native: String) = when (preferences.getString(native, null)) {
        "granted" -> PermissionRequestHistory.Granted
        "denied" -> PermissionRequestHistory.Denied
        else -> PermissionRequestHistory.Unknown
    }

    @Volatile
    private var cachedDeclarations: Set<String>? = null
    @Volatile
    private var declarationsLoaded = false

    @Suppress("DEPRECATION")
    private fun declarations(): Set<String>? {
        if (declarationsLoaded) return cachedDeclarations
        val loaded = try {
            context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
                .requestedPermissions.orEmpty().toSet()
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        cachedDeclarations = loaded
        declarationsLoaded = true
        return loaded
    }

    @Suppress("DEPRECATION")
    private fun locationEnabled(): Boolean? = try {
        if (Build.VERSION.SDK_INT >= 28) {
            (context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager)?.isLocationEnabled
        } else {
            Settings.Secure.getInt(context.contentResolver, Settings.Secure.LOCATION_MODE) != Settings.Secure.LOCATION_MODE_OFF
        }
    } catch (_: Settings.SettingNotFoundException) {
        null
    }

    fun plan(permissions: List<Permission>): AndroidPermissionRequestPlan {
        val needsLocationObservation = permissions.any {
            it.name in LOCATION_PERMISSION_NAMES
        }
        return AndroidPermissionRequestPlan(
            permissions,
            Build.VERSION.SDK_INT,
            context.applicationInfo.targetSdkVersion,
            if (needsLocationObservation) declarations() else null,
            if (needsLocationObservation) locationEnabled() else null,
            ::history,
        )
    }

    private companion object {
        val LOCATION_PERMISSION_NAMES = setOf("FineLocation", "CoarseLocation", "BackgroundLocation")
    }
}
