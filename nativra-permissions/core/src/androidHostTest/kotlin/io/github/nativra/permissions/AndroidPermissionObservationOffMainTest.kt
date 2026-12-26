@file:OptIn(ExperimentalPermissionsApi::class)

package io.github.nativra.permissions

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Looper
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
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class AndroidPermissionObservationOffMainTest {
    @AfterTest
    fun tearDown() {
        AndroidPermissionObservation.testQueryObserver = null
        AndroidPermissionObservation.resetCacheForTesting()
    }

    @Test
    fun compositionResumeAndLaunchNeverInvokePackageManagerOrLocationServiceOnMainThread() = runBlocking {
        AndroidPermissionObservation.resetCacheForTesting()
        val recorder = QueryRecorder()
        AndroidPermissionObservation.testQueryObserver = recorder::record

        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        installPermissions(
            activity,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        val customFine = Permission("off-main-custom-fine")
        AndroidPermissionRegistry.register(
            customFine,
            AndroidPermissionMapping(Manifest.permission.ACCESS_FINE_LOCATION),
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
                    state = rememberMultiplePermissionsState(listOf(customFine, Permission.Notification), results::add)
                }
            }
            // Immediately after composition on Main: zero main-thread Binder IPC calls.
            assertEquals(0, recorder.packageInfoOnMain.get())
            assertEquals(0, recorder.locationEnabledOnMain.get())

            awaitCondition { state.permissions.first().details.locationServicesEnabled != null }
            assertEquals(1, recorder.packageInfoCalls.get(), "getPackageInfo must run once per Application")
            assertEquals(0, recorder.packageInfoOnMain.get(), "getPackageInfo must never run on Main thread")
            assertEquals(0, recorder.locationEnabledOnMain.get(), "LocationManager query must never run on Main thread")

            val locCallsAfterInit = recorder.locationEnabledCalls.get()
            assertTrue(locCallsAfterInit >= 1)

            // Resume refreshes location services off-main without re-calling getPackageInfo.
            Settings.Secure.putInt(activity.contentResolver, Settings.Secure.LOCATION_MODE, Settings.Secure.LOCATION_MODE_OFF)
            owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            awaitCondition { state.permissions.first().details.locationServicesEnabled == false }
            assertEquals(1, recorder.packageInfoCalls.get(), "getPackageInfo must stay cached across ON_RESUME")
            assertEquals(0, recorder.packageInfoOnMain.get())
            assertEquals(0, recorder.locationEnabledOnMain.get())
            assertTrue(recorder.locationEnabledCalls.get() > locCallsAfterInit)

            // Launching a request must never perform Main-thread Binder IPC.
            state.launchMultiplePermissionRequest()
            assertEquals(0, recorder.packageInfoOnMain.get())
            assertEquals(0, recorder.locationEnabledOnMain.get())
            assertEquals(1, recorder.packageInfoCalls.get())
        } finally {
            composition.dispose()
            recomposer.close()
            owner.lifecycle.currentState = Lifecycle.State.DESTROYED
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun nonLocationPermissionsSkipPackageManagerAndLocationServiceEntirely() = runBlocking {
        AndroidPermissionObservation.resetCacheForTesting()
        val recorder = QueryRecorder()
        AndroidPermissionObservation.testQueryObserver = recorder::record

        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        installPermissions(activity)
        val registry = RecordingRegistry(activity)
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.STARTED }
        }
        val recomposer = Recomposer(coroutineContext)
        val composition = Composition(NoNodes(), recomposer)
        try {
            composition.setContent {
                CompositionLocalProvider(
                    LocalContext provides activity,
                    LocalActivityResultRegistryOwner provides registry,
                    LocalLifecycleOwner provides owner,
                ) {
                    rememberPermissionState(Permission.Notification)
                }
            }
            owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            delay(30)
            assertEquals(0, recorder.packageInfoCalls.get())
            assertEquals(0, recorder.locationEnabledCalls.get())
        } finally {
            composition.dispose()
            recomposer.close()
            owner.lifecycle.currentState = Lifecycle.State.DESTROYED
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun earlyLaunchBeforeInitialIoFinishesAwaitsDeclarationsAndFailsClosed() = runBlocking {
        AndroidPermissionObservation.resetCacheForTesting()
        val recorder = QueryRecorder()
        AndroidPermissionObservation.testQueryObserver = recorder::record

        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        installPermissions(activity)
        val customFine = Permission("off-main-early-launch-fine")
        AndroidPermissionRegistry.register(
            customFine,
            AndroidPermissionMapping(Manifest.permission.ACCESS_FINE_LOCATION),
        )
        val gate = CompletableDeferred<Unit>()
        val gatedDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                Dispatchers.IO.dispatch(context) {
                    runBlocking { gate.await() }
                    block.run()
                }
            }
        }
        val observation = AndroidPermissionObservation(activity, ioDispatcher = gatedDispatcher)
        val results = mutableListOf<Boolean>()
        val state = MutablePermissionStateImpl(
            permission = customFine,
            context = activity,
            activity = activity,
            scope = this,
            observation = observation,
            onPermissionResult = results::add,
        )
        try {
            // Invoke launchPermissionRequest BEFORE the off-main load has finished.
            state.launchPermissionRequest()
            assertTrue(results.isEmpty())
            assertEquals(0, recorder.packageInfoOnMain.get())

            // Release the IO gate: launch should complete fail-closed as ConfigurationError.
            gate.complete(Unit)
            awaitCondition { results.size == 1 }
            assertEquals(listOf(false), results)
            assertEquals(PermissionRequestability.ConfigurationError, state.details.requestability)
            assertEquals(PermissionRequestOutcome.ConfigurationError, state.details.lastRequest)
            assertEquals(0, recorder.packageInfoOnMain.get())
            assertEquals(0, recorder.locationEnabledOnMain.get())
        } finally {
            state.dispose()
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun disposalDuringInFlightIoLoadCancelsWithoutPublishingOrCallingBack() = runBlocking {
        AndroidPermissionObservation.resetCacheForTesting()
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        installPermissions(activity)
        val customFine = Permission("off-main-dispose-fine")
        AndroidPermissionRegistry.register(
            customFine,
            AndroidPermissionMapping(Manifest.permission.ACCESS_FINE_LOCATION),
        )
        val gate = CompletableDeferred<Unit>()
        val gatedDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                Dispatchers.IO.dispatch(context) {
                    runBlocking { gate.await() }
                    block.run()
                }
            }
        }
        val observation = AndroidPermissionObservation(activity, ioDispatcher = gatedDispatcher)
        val results = mutableListOf<Boolean>()
        val state = MutablePermissionStateImpl(
            permission = customFine,
            context = activity,
            activity = activity,
            scope = this,
            observation = observation,
            onPermissionResult = results::add,
        )
        try {
            state.launchPermissionRequest()
            state.dispose()
            gate.complete(Unit)
            delay(50)
            assertTrue(results.isEmpty())
            assertFalse(state.details.lastRequest == PermissionRequestOutcome.ConfigurationError)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun installPermissions(activity: Activity, vararg declared: String) {
        val info = activity.packageManager.getPackageInfo(activity.packageName, PackageManager.GET_PERMISSIONS)
        info.requestedPermissions = declared.toList().toTypedArray()
        shadowOf(activity.packageManager).installPackage(info)
    }

    private suspend fun awaitCondition(maxAttempts: Int = 200, condition: () -> Boolean) {
        repeat(maxAttempts) {
            Snapshot.sendApplyNotifications()
            if (condition()) return
            delay(5)
        }
        Snapshot.sendApplyNotifications()
    }

    private class QueryRecorder {
        val packageInfoCalls = AtomicInteger(0)
        val packageInfoOnMain = AtomicInteger(0)
        val locationEnabledCalls = AtomicInteger(0)
        val locationEnabledOnMain = AtomicInteger(0)

        fun record(kind: String) {
            val isMain = Looper.myLooper() == Looper.getMainLooper()
            when (kind) {
                "packageInfo" -> {
                    packageInfoCalls.incrementAndGet()
                    if (isMain) packageInfoOnMain.incrementAndGet()
                }
                "locationEnabled" -> {
                    locationEnabledCalls.incrementAndGet()
                    if (isMain) locationEnabledOnMain.incrementAndGet()
                }
            }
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
            requests += checkNotNull(
                contract.createIntent(activity, input).getStringArrayExtra(
                    ActivityResultContracts.RequestMultiplePermissions.EXTRA_PERMISSIONS,
                ),
            ).toList()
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
