@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.nativra.permissions.MultiplePermissionsState
import io.github.nativra.permissions.Permission
import io.github.nativra.permissions.PermissionStatus
import io.github.nativra.permissions.registerBackgroundLocationPermission
import io.github.nativra.permissions.rememberMultiplePermissionsState
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedAlways
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.Foundation.NSThread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackgroundLocationBatchTest {
    @Test
    fun foregroundRunsBeforeAlwaysAndReentryStartsAFreshBatch() = withBatch { batch, _ ->
        batch.state.launchMultiplePermissionRequest()
        batch.state.launchMultiplePermissionRequest()
        assertEquals(listOf("foreground"), batch.events)

        batch.grantForeground()
        assertEquals(listOf("foreground", "always"), batch.events)
        batch.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
        batch.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse, modern = true)
        assertTrue(batch.results.isEmpty())

        batch.onResult = {
            if (batch.results.size == 1) {
                batch.manager.status = kCLAuthorizationStatusAuthorizedWhenInUse
                batch.state.launchMultiplePermissionRequest()
            }
        }
        batch.manager.emit(kCLAuthorizationStatusAuthorizedAlways, modern = true)
        assertEquals(listOf("foreground", "always", "result", "foreground"), batch.events)
        assertEquals(listOf(batch.permissions.associateWith { true }), batch.results)
        assertEquals(batch.permissions, batch.results.single().keys.toList())

        batch.grantForeground()
        assertEquals(listOf("foreground", "always", "result", "foreground", "always"), batch.events)
        batch.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
        assertEquals(listOf(batch.permissions.associateWith { true }, batch.permissions.associateWith { true }), batch.results)
        assertEquals(2, batch.manager.requests)
        assertEquals(2, batch.cancelledTimers)
    }

    @Test
    fun disposalDuringAlwaysUpgradeDropsLateDelegateAndTimeout() = withBatch { batch, dispose ->
        batch.state.launchMultiplePermissionRequest()
        batch.grantForeground()
        val delegate = assertNotNull(batch.manager.delegate)

        dispose()
        assertNull(batch.manager.delegate)
        assertEquals(1, batch.cancelledTimers)
        batch.manager.emit(kCLAuthorizationStatusAuthorizedAlways, modern = true, target = delegate)
        batch.manager.emit(kCLAuthorizationStatusAuthorizedAlways, target = delegate)
        batch.timeouts.single()()
        batch.state.launchMultiplePermissionRequest()

        assertTrue(batch.results.isEmpty())
        assertEquals(listOf("foreground", "always"), batch.events)
    }

    private fun withBatch(verify: (Batch, () -> Unit) -> Unit) = runBlocking {
        assertTrue(NSThread.isMainThread)
        val batch = Batch()
        val compositionJob = SupervisorJob()
        val recomposer = Recomposer(coroutineContext + compositionJob)
        val composition = Composition(NoNodes(), recomposer)
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.CREATED }
        }
        try {
            batch.install()
            composition.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    batch.state = rememberMultiplePermissionsState(batch.permissions) { result ->
                        batch.events += "result"
                        batch.results += result
                        batch.onResult()
                    }
                }
            }
            verify(batch, composition::dispose)
        } finally {
            composition.dispose()
            recomposer.cancel()
            compositionJob.cancelAndJoin()
        }
    }

    private class Batch {
        private val foreground = Permission("BackgroundLocationBatchTest.Foreground")
        private var foregroundGranted = false
        private val foregroundCallbacks = ArrayDeque<(Boolean) -> Unit>()
        private val background = Permission("BackgroundLocationBatchTest.Background")
        val permissions = listOf(background, foreground)
        val events = mutableListOf<String>()
        val results = mutableListOf<Map<Permission, Boolean>>()
        val timeouts = mutableListOf<() -> Unit>()
        var cancelledTimers = 0
            private set
        var onResult: () -> Unit = {}
        lateinit var state: MultiplePermissionsState
        val manager = ControlledBackgroundLocationManager().apply {
            onRequest = { events += "always" }
        }

        fun install() {
            PermissionDelegateRegistry.register(foreground, "nativra.location.whenInUse") {
                object : PermissionHelper {
                    override fun launchPermissionRequest(onPermissionResult: (Boolean) -> Unit) {
                        events += "foreground"
                        foregroundCallbacks += onPermissionResult
                    }

                    override fun getPermissionStatus(onPermissionResult: (PermissionStatus) -> Unit) {
                        onPermissionResult(if (foregroundGranted) PermissionStatus.Granted else PermissionStatus.Denied(false))
                    }
                }
            }
            registerBackgroundLocationPermission(background) {
                BackgroundLocationPermissionHelper(
                    createManager = { manager },
                    dispatch = { it() },
                    scheduleTimeout = { action ->
                        timeouts += action
                        val cancel: () -> Unit = { cancelledTimers++ }
                        cancel
                    },
                    isConfigured = { true },
                )
            }
        }

        fun grantForeground() {
            foregroundGranted = true
            manager.status = kCLAuthorizationStatusAuthorizedWhenInUse
            foregroundCallbacks.removeFirst()(true)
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
