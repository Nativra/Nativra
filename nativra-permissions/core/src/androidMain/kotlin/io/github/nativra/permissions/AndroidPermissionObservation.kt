@file:OptIn(ExperimentalPermissionsApi::class)

package io.github.nativra.permissions

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.provider.Settings
import java.util.WeakHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Process-scoped cache keyed by [Context.getApplicationContext] so manifest permission
 * declarations (`PackageManager.getPackageInfo`) are read at most once per process lifetime
 * across all permission states and screens, while keeping isolated Robolectric `Application`
 * instances independent across tests.
 */
internal class AndroidObservationCache {
    private val loadMutex = Mutex()
    private val refreshLock = Any()
    private var inFlightRefresh: CompletableDeferred<Unit>? = null

    @Volatile
    var declarationsLoaded: Boolean = false
        private set

    @Volatile
    var cachedDeclarations: Set<String>? = null
        private set

    @Volatile
    var locationEnabledLoaded: Boolean = false
        private set

    @Volatile
    var cachedLocationEnabled: Boolean? = null
        private set

    fun ensureLoadedSync(
        loadDeclarations: () -> Set<String>?,
        loadLocationEnabled: () -> Boolean?,
    ) {
        if (!declarationsLoaded) {
            cachedDeclarations = loadDeclarations()
            declarationsLoaded = true
        }
        cachedLocationEnabled = loadLocationEnabled()
        locationEnabledLoaded = true
    }

    suspend fun loadOffMain(
        ioDispatcher: CoroutineDispatcher,
        forceLocationRefresh: Boolean,
        loadDeclarations: () -> Set<String>?,
        loadLocationEnabled: () -> Boolean?,
    ) {
        if (!forceLocationRefresh && declarationsLoaded && locationEnabledLoaded) return
        if (forceLocationRefresh) {
            while (true) {
                val existing = synchronized(refreshLock) { inFlightRefresh }
                if (existing != null) {
                    try {
                        existing.await()
                        return
                    } catch (cancelled: CancellationException) {
                        // Only rethrow if THIS waiter's coroutine was cancelled; if the leader
                        // was disposed/cancelled, loop and elect a new leader for live waiters.
                        if (!currentCoroutineContext().isActive) throw cancelled
                        continue
                    }
                }
                val current = CompletableDeferred<Unit>()
                val leader = synchronized(refreshLock) {
                    val raced = inFlightRefresh
                    if (raced != null) {
                        raced
                    } else {
                        inFlightRefresh = current
                        null
                    }
                }
                if (leader != null) {
                    try {
                        leader.await()
                        return
                    } catch (cancelled: CancellationException) {
                        if (!currentCoroutineContext().isActive) throw cancelled
                        continue
                    }
                }
                try {
                    performLoad(ioDispatcher, forceLocationRefresh = true, loadDeclarations, loadLocationEnabled)
                    synchronized(refreshLock) {
                        if (inFlightRefresh === current) inFlightRefresh = null
                    }
                    current.complete(Unit)
                } catch (failure: Throwable) {
                    synchronized(refreshLock) {
                        if (inFlightRefresh === current) inFlightRefresh = null
                    }
                    current.completeExceptionally(failure)
                    throw failure
                } finally {
                    synchronized(refreshLock) {
                        if (inFlightRefresh === current) inFlightRefresh = null
                    }
                }
                return
            }
        }
        performLoad(ioDispatcher, forceLocationRefresh = false, loadDeclarations, loadLocationEnabled)
    }

    private suspend fun performLoad(
        ioDispatcher: CoroutineDispatcher,
        forceLocationRefresh: Boolean,
        loadDeclarations: () -> Set<String>?,
        loadLocationEnabled: () -> Boolean?,
    ) {
        loadMutex.withLock {
            val needDeclarations = !declarationsLoaded
            val needLocationEnabled = forceLocationRefresh || !locationEnabledLoaded
            if (!needDeclarations && !needLocationEnabled) return
            val (loadedDecl, loadedLoc) = withContext(ioDispatcher) {
                val decl = if (needDeclarations) loadDeclarations() else cachedDeclarations
                val loc = if (needLocationEnabled) loadLocationEnabled() else cachedLocationEnabled
                decl to loc
            }
            if (needDeclarations) {
                cachedDeclarations = loadedDecl
                declarationsLoaded = true
            }
            if (needLocationEnabled) {
                cachedLocationEnabled = loadedLoc
                locationEnabledLoaded = true
            }
        }
    }
}

/** Persist only actual native responses, never a refresh, an empty/cancelled response or a skipped stage. */
internal class AndroidPermissionObservation(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val appContext: Context = context.applicationContext ?: context
    private val cache: AndroidObservationCache = cacheFor(appContext)
    private val preferences by lazy {
        appContext.getSharedPreferences("nativra.permission.requests", Context.MODE_PRIVATE)
    }

    val hasLoadedDeclarations: Boolean
        get() = cache.declarationsLoaded

    val hasLoadedLocationObservation: Boolean
        get() = cache.declarationsLoaded && cache.locationEnabledLoaded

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

    @Suppress("DEPRECATION")
    private fun queryDeclarations(): Set<String>? {
        testQueryObserver?.invoke("packageInfo")
        return try {
            appContext.packageManager.getPackageInfo(appContext.packageName, PackageManager.GET_PERMISSIONS)
                .requestedPermissions.orEmpty().toSet()
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun queryLocationEnabled(): Boolean? {
        testQueryObserver?.invoke("locationEnabled")
        return try {
            if (Build.VERSION.SDK_INT >= 28) {
                (appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager)?.isLocationEnabled
            } else {
                Settings.Secure.getInt(appContext.contentResolver, Settings.Secure.LOCATION_MODE) != Settings.Secure.LOCATION_MODE_OFF
            }
        } catch (_: Settings.SettingNotFoundException) {
            null
        }
    }

    fun needsLocationObservation(permissions: List<Permission>): Boolean = permissions.any { permission ->
        if (permission.name in LOCATION_PERMISSION_NAMES) return@any true
        val mapping = AndroidPermissionRegistry.getMapping(permission) ?: return@any false
        mapping.permissionString in LOCATION_NATIVE_PERMISSIONS ||
            mapping.additionalPermissions.any { it in LOCATION_NATIVE_PERMISSIONS }
    }

    /**
     * Builds a request plan without triggering synchronous Binder IPC on the caller thread.
     * Uses cached process-wide manifest declarations and location-service observations once loaded.
     */
    fun planCached(permissions: List<Permission>): AndroidPermissionRequestPlan {
        val observeLocation = needsLocationObservation(permissions)
        return AndroidPermissionRequestPlan(
            permissions,
            Build.VERSION.SDK_INT,
            appContext.applicationInfo.targetSdkVersion,
            if (observeLocation && cache.declarationsLoaded) cache.cachedDeclarations else null,
            if (observeLocation && cache.locationEnabledLoaded) cache.cachedLocationEnabled else null,
            ::history,
        )
    }

    /** Loads manifest declarations (once per process) and location-service state off the main thread. */
    suspend fun loadLocationObservation(forceLocationRefresh: Boolean = false) {
        cache.loadOffMain(
            ioDispatcher = ioDispatcher,
            forceLocationRefresh = forceLocationRefresh,
            loadDeclarations = ::queryDeclarations,
            loadLocationEnabled = ::queryLocationEnabled,
        )
    }

    /** Synchronous plan for off-main callers and instrumentation tests; populates the shared cache. */
    fun plan(permissions: List<Permission>): AndroidPermissionRequestPlan {
        val observeLocation = needsLocationObservation(permissions)
        if (observeLocation) {
            cache.ensureLoadedSync(::queryDeclarations, ::queryLocationEnabled)
        }
        return AndroidPermissionRequestPlan(
            permissions,
            Build.VERSION.SDK_INT,
            appContext.applicationInfo.targetSdkVersion,
            if (observeLocation) cache.cachedDeclarations else null,
            if (observeLocation) cache.cachedLocationEnabled else null,
            ::history,
        )
    }

    internal companion object {
        private val cacheLock = Any()
        private val caches = WeakHashMap<Context, AndroidObservationCache>()

        private val LOCATION_PERMISSION_NAMES = setOf("FineLocation", "CoarseLocation", "BackgroundLocation")
        private val LOCATION_NATIVE_PERMISSIONS = setOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        )

        private fun cacheFor(context: Context): AndroidObservationCache {
            val key = context.applicationContext ?: context
            return synchronized(cacheLock) {
                caches.getOrPut(key) { AndroidObservationCache() }
            }
        }

        @Volatile
        internal var testQueryObserver: ((String) -> Unit)? = null

        internal fun resetCacheForTesting() {
            synchronized(cacheLock) { caches.clear() }
        }
    }
}
