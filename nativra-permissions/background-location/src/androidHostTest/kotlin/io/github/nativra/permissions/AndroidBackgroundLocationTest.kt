@file:OptIn(ExperimentalPermissionsApi::class)

package io.github.nativra.permissions

import android.Manifest.permission.ACCESS_BACKGROUND_LOCATION
import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.app.Activity
import android.os.Build
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 28, 29, 30, 31, 33, 34], manifest = Config.NONE)
class AndroidBackgroundLocationTest {
    @Test
    fun foregroundResultDeterminesWhetherBackgroundCanBeRequested() = withBatch { state, registry, activity, _, results, _ ->
        val sdk = Build.VERSION.SDK_INT
        val background = state.permissions.first()
        val fine = state.permissions.last()
        val foreground = if (sdk >= 31) listOf(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION)
            else listOf(ACCESS_FINE_LOCATION)
        assertEquals(
            if (sdk >= 29) PermissionRequestability.PrerequisiteRequired else PermissionRequestability.NotRequired,
            background.details.requestability,
        )

        state.launchMultiplePermissionRequest()
        assertEquals(listOf(foreground), registry.requests)
        registry.respond()
        assertEquals(listOf(mapOf(Permission.BackgroundLocation to (sdk < 29), Permission.FineLocation to false)), results)
        assertEquals(listOf(foreground), registry.requests)

        state.launchMultiplePermissionRequest()
        val grant = if (sdk >= 31) ACCESS_COARSE_LOCATION else ACCESS_FINE_LOCATION
        shadowOf(activity.application).grantPermissions(grant)
        registry.respond(grant)

        if (sdk == 29) {
            assertEquals(listOf(foreground, foreground, listOf(ACCESS_BACKGROUND_LOCATION)), registry.requests)
            assertEquals(1, results.size)
            shadowOf(activity.application).grantPermissions(ACCESS_BACKGROUND_LOCATION)
            registry.respond(ACCESS_BACKGROUND_LOCATION)
        } else {
            assertEquals(listOf(foreground, foreground), registry.requests)
        }
        assertEquals(
            mapOf(Permission.BackgroundLocation to (sdk <= 29), Permission.FineLocation to (sdk < 31)),
            results.last(),
        )
        assertEquals(2, results.size)
        assertEquals(if (sdk >= 31) PermissionAccess.Approximate else PermissionAccess.Full, fine.details.access)
        if (sdk >= 30) {
            assertEquals(PermissionRequestability.SettingsOnly, background.details.requestability)
            assertEquals(PermissionRequestOutcome.RequiresSettings, background.details.lastRequest)
        }

        if (sdk >= 31) {
            state.launchMultiplePermissionRequest()
            assertEquals(foreground, registry.requests.last())
            shadowOf(activity.application).grantPermissions(ACCESS_FINE_LOCATION)
            registry.respond(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION)
            assertEquals(3, results.size)
            assertEquals(true, results.last().getValue(Permission.FineLocation))
            assertEquals(PermissionAccess.Full, fine.details.access)
        }
    }

    @Test
    fun resumeRefreshesRevocationAndDisposedOwnerIgnoresPendingResult() =
        withBatch { state, registry, activity, lifecycle, results, dispose ->
            val application = shadowOf(activity.application)
            application.grantPermissions(ACCESS_FINE_LOCATION)
            lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            val fine = state.permissions.last()
            assertTrue(fine.status.isGranted)

            lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            application.denyPermissions(ACCESS_FINE_LOCATION)
            assertTrue(fine.status.isGranted)
            lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            assertFalse(fine.status.isGranted)
            assertTrue(results.isEmpty())

            state.launchMultiplePermissionRequest()
            assertEquals(1, registry.requests.size)
            assertTrue(lifecycle.observerCount > 0)
            dispose()
            assertEquals(0, lifecycle.observerCount)
            application.grantPermissions(ACCESS_FINE_LOCATION)
            registry.respond(ACCESS_FINE_LOCATION)
            assertTrue(results.isEmpty())
            assertFalse(fine.status.isGranted)
            state.launchMultiplePermissionRequest()
            assertEquals(1, registry.requests.size)
        }

    @Test
    fun targetSdkControlsBackgroundPromptAndSettingsReturn() {
        for (target in listOf(28, 29, 31, 33, 34)) withBatch(targetSdk = target) { state, registry, activity, lifecycle, results, _ ->
            val sdk = Build.VERSION.SDK_INT
            val app = shadowOf(activity.application)
            state.launchMultiplePermissionRequest()
            app.grantPermissions(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION)
            registry.respond(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION)
            val hasBackgroundPrompt = sdk >= 29 && target >= 29 && !(sdk >= 30 && target >= 30)
            assertEquals(if (hasBackgroundPrompt) 2 else 1, registry.requests.size, "sdk=$sdk target=$target")
            if (hasBackgroundPrompt) registry.respond() // A background denial preserves foreground.
            assertEquals(1, results.size)
            assertEquals(mapOf(Permission.BackgroundLocation to (sdk < 29), Permission.FineLocation to true), results.single())
            val background = state.permissions.first()
            val fine = state.permissions.last()
            if (sdk >= 29) {
                assertFalse(background.status.isGranted, "sdk=$sdk target=$target must not fabricate background grant")
                assertEquals(PermissionRequestability.SettingsOnly, background.details.requestability)
                lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                app.grantPermissions(ACCESS_BACKGROUND_LOCATION)
                lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
                assertTrue(background.status.isGranted)
                assertEquals(PermissionAccess.Full, background.details.access)
                assertEquals(1, results.size) // Settings refresh is never another explicit request result.
                // Downgrading to foreground-only in Settings revokes background while retaining foreground.
                lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                app.denyPermissions(ACCESS_BACKGROUND_LOCATION)
                lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
                assertFalse(background.status.isGranted, "sdk=$sdk target=$target must observe Settings foreground-only downgrade")
                assertEquals(PermissionRequestability.SettingsOnly, background.details.requestability)
                assertTrue(fine.status.isGranted)
                assertEquals(1, results.size)
            }
        }
    }

    @Test
    fun fineCoarseAndCombinedRequestsAcrossTargetSdks() {
        for (target in listOf(28, 29, 31, 33, 34)) {
            for (permissions in listOf(listOf(Permission.FineLocation), listOf(Permission.CoarseLocation),
                listOf(Permission.FineLocation, Permission.CoarseLocation))) {
                withBatch(targetSdk = target, permissions = permissions) { state, registry, activity, lifecycle, results, _ ->
                    state.launchMultiplePermissionRequest()
                    val expected = if (Permission.FineLocation in permissions && Build.VERSION.SDK_INT >= 31)
                        listOf(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION)
                    else permissions.map { if (it == Permission.FineLocation) ACCESS_FINE_LOCATION else ACCESS_COARSE_LOCATION }
                    assertEquals(expected, registry.requests.single(), "sdk=${Build.VERSION.SDK_INT} target=$target")
                    shadowOf(activity.application).grantPermissions(ACCESS_COARSE_LOCATION)
                    registry.respond(ACCESS_COARSE_LOCATION)
                    assertEquals(permissions.associateWith { it == Permission.CoarseLocation }, results.single())
                    state.permissions.forEach { assertEquals(PermissionAccess.Approximate, it.details.access) }
                    lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                    shadowOf(activity.application).grantPermissions(ACCESS_FINE_LOCATION)
                    lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
                    state.permissions.forEach { assertEquals(PermissionAccess.Full, it.details.access) }
                }
            }
        }
    }

    @Test
    fun missingDeclarationsAreConfigurationErrorsAndNeverRuntimeDenials() {
        for (target in listOf(28, 29, 31, 33, 34)) {
            withBatch(targetSdk = target, declared = emptyArray()) { state, registry, _, _, results, _ ->
                val fine = state.permissions.last()
                assertEquals(if (Build.VERSION.SDK_INT >= 31) listOf(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION)
                    else listOf(ACCESS_FINE_LOCATION), fine.details.missingManifestPermissions)
                assertEquals(PermissionRequestability.ConfigurationError, fine.details.requestability)
                state.launchMultiplePermissionRequest()
                assertTrue(registry.requests.isEmpty())
                assertEquals(1, results.size)
                assertEquals(PermissionRequestOutcome.ConfigurationError, fine.details.lastRequest)
                assertEquals(PermissionRequestHistory.Unknown, fine.details.requestHistory)
            }
        }
    }

    @Test
    fun missingBackgroundDeclarationDoesNotBlockADeclaredForegroundRequest() {
        for (target in listOf(28, 29, 31, 33, 34)) {
            withBatch(targetSdk = target, declared = arrayOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)) { state, registry, activity, _, results, _ ->
                state.launchMultiplePermissionRequest()
                shadowOf(activity.application).grantPermissions(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
                registry.respond(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
                assertEquals(1, registry.requests.size)
                assertEquals(1, results.size)
                assertTrue(state.permissions.last().status.isGranted)
                val background = state.permissions.first()
                if (Build.VERSION.SDK_INT >= 29 && target >= 29) {
                    assertEquals(listOf(ACCESS_BACKGROUND_LOCATION), background.details.missingManifestPermissions)
                    assertEquals(PermissionRequestability.ConfigurationError, background.details.requestability)
                    assertEquals(PermissionRequestOutcome.ConfigurationError, background.details.lastRequest)
                } else if (Build.VERSION.SDK_INT >= 29) {
                    assertEquals(emptyList(), background.details.missingManifestPermissions)
                    assertFalse(background.status.isGranted)
                    assertEquals(PermissionRequestability.SettingsOnly, background.details.requestability)
                } else assertTrue(background.status.isGranted)
            }
        }
    }

    @Test
    fun disabledLocationServicesAreIndependentOfGrantAndRefreshOnSettingsReturn() {
        for (target in listOf(28, 29, 31, 33, 34)) withBatch(targetSdk = target) { state, _, activity, lifecycle, results, _ ->
            Settings.Secure.putInt(activity.contentResolver, Settings.Secure.LOCATION_MODE, Settings.Secure.LOCATION_MODE_OFF)
            shadowOf(activity.application).grantPermissions(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION)
            lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            val fine = state.permissions.last()
            awaitCondition { fine.details.locationServicesEnabled == false }
            assertTrue(fine.status.isGranted)
            assertEquals(false, fine.details.locationServicesEnabled)
            assertEquals(emptyList(), fine.details.missingManifestPermissions)
            lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            Settings.Secure.putInt(activity.contentResolver, Settings.Secure.LOCATION_MODE, Settings.Secure.LOCATION_MODE_HIGH_ACCURACY)
            lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            awaitCondition { fine.details.locationServicesEnabled == true }
            assertEquals(true, fine.details.locationServicesEnabled)
            assertTrue(results.isEmpty())
        }
    }

    private suspend fun awaitCondition(maxAttempts: Int = 200, condition: () -> Boolean) {
        repeat(maxAttempts) {
            Snapshot.sendApplyNotifications()
            if (condition()) return
            delay(5)
        }
        Snapshot.sendApplyNotifications()
    }

    private fun withBatch(
        targetSdk: Int = 34,
        permissions: List<Permission> = listOf(Permission.BackgroundLocation, Permission.FineLocation),
        declared: Array<String> = arrayOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION, ACCESS_BACKGROUND_LOCATION),
        verify: suspend (
            MultiplePermissionsState, RecordingRegistry, Activity, LifecycleRegistry,
            MutableList<Map<Permission, Boolean>>, () -> Unit,
        ) -> Unit,
    ) = runBlocking {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        activity.applicationInfo.targetSdkVersion = targetSdk
        val info = activity.packageManager.getPackageInfo(activity.packageName, PackageManager.GET_PERMISSIONS)
        info.requestedPermissions = declared
        shadowOf(activity.packageManager).installPackage(info)
        activity.getSharedPreferences("nativra.permission.requests", Activity.MODE_PRIVATE).edit().clear().commit()
        shadowOf(activity.application).denyPermissions(
            ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION, ACCESS_BACKGROUND_LOCATION,
        )
        val registry = RecordingRegistry(activity)
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.STARTED }
        }
        val recomposer = Recomposer(coroutineContext)
        val composition = Composition(NoNodes(), recomposer)
        val results = mutableListOf<Map<Permission, Boolean>>()
        lateinit var state: MultiplePermissionsState
        try {
            composition.setContent {
                CompositionLocalProvider(
                    LocalContext provides activity,
                    LocalActivityResultRegistryOwner provides registry,
                    LocalLifecycleOwner provides owner,
                ) {
                    state = rememberMultiplePermissionsState(
                        permissions, results::add,
                    )
                }
            }
            // Allow the off-main PackageManager/LocationManager observation on Dispatchers.IO to finish.
            awaitCondition {
                state.permissions.all { it.details.locationServicesEnabled != null }
            }
            verify(state, registry, activity, owner.lifecycle, results, composition::dispose)
        } finally {
            composition.dispose()
            recomposer.close()
            owner.lifecycle.currentState = Lifecycle.State.DESTROYED
            controller.pause().stop().destroy()
        }
    }

    private class RecordingRegistry(private val activity: Activity) :
        ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry get() = this
        val requests = mutableListOf<List<String>>()
        private var latestRequestCode = 0

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            latestRequestCode = requestCode
            requests += checkNotNull(contract.createIntent(activity, input).getStringArrayExtra(
                ActivityResultContracts.RequestMultiplePermissions.EXTRA_PERMISSIONS,
            )).toList()
        }

        fun respond(vararg grants: String) {
            dispatchResult(latestRequestCode, requests.last().associateWith { it in grants })
        }
    }

    private class NoNodes : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = error("Unexpected UI node")
        override fun insertBottomUp(index: Int, instance: Unit) = error("Unexpected UI node")
        override fun move(from: Int, to: Int, count: Int) = error("Unexpected UI node")
        override fun remove(index: Int, count: Int) = error("Unexpected UI node")
        override fun onClear() = Unit
    }
}
