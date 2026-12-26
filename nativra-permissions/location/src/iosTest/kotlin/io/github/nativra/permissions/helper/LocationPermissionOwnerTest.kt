@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class, kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.nativra.permissions.helper

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.nativra.permissions.MultiplePermissionsState
import io.github.nativra.permissions.Permission
import io.github.nativra.permissions.PermissionState
import io.github.nativra.permissions.PermissionStatus
import io.github.nativra.permissions.rememberMultiplePermissionsState
import io.github.nativra.permissions.rememberPermissionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.CoreLocation.kCLAuthorizationStatusDenied
import platform.CoreLocation.kCLAuthorizationStatusNotDetermined
import platform.Foundation.NSDate
import platform.Foundation.NSRunLoop
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate

class LocationPermissionOwnerTest {
    @Test
    fun singleOwnerUsesLatestCallbackAndDisposesItsPendingHelper() = runBlocking {
        val registration = RegisteredLocationOwner("single-latest")
        val owner = ControlledOwnerComposition(this)
        val results = mutableListOf<String>()
        val callback = mutableStateOf<(Boolean) -> Unit>({ results.add("old:$it") })
        lateinit var state: PermissionState
        try {
            owner.setContent {
                state = rememberPermissionState(registration.permission, callback.value)
            }
            val original = state
            val manager = registration.managers.single()
            state.launchPermissionRequest()
            callback.value = { results.add("latest:$it") }
            owner.recompose()
            assertSame(original, state)
            manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
            assertEquals(listOf("latest:true"), results)

            manager.status = kCLAuthorizationStatusNotDetermined
            state.launchPermissionRequest()
            val retained = assertNotNull(manager.delegate)
            owner.disposeContent()
            assertNull(manager.delegate)
            manager.emit(kCLAuthorizationStatusDenied, target = retained)
            manager.emit(kCLAuthorizationStatusDenied, modern = true, target = retained)
            state.launchPermissionRequest()
            assertEquals(listOf("latest:true"), results)
            assertEquals(2, manager.requests)
            assertEquals(1, manager.detachments)
        } finally {
            owner.close()
            registration.releaseFactory()
        }
    }

    @Test
    fun multipleOwnerUsesLatestCallbackAndDisposesAllPendingHelpers() = runBlocking {
        val first = RegisteredLocationOwner("multiple-latest-first")
        val second = RegisteredLocationOwner("multiple-latest-second")
        val owner = ControlledOwnerComposition(this)
        val results = mutableListOf<Pair<String, Map<Permission, Boolean>>>()
        val callback = mutableStateOf<(Map<Permission, Boolean>) -> Unit>({ results.add("old" to it) })
        val permissions = listOf(first.permission, second.permission)
        lateinit var state: MultiplePermissionsState
        try {
            owner.setContent {
                state = rememberMultiplePermissionsState(permissions, callback.value)
            }
            val original = state
            state.launchMultiplePermissionRequest()
            callback.value = { results.add("latest" to it) }
            owner.recompose()
            assertSame(original, state)
            val firstManager = first.managers.single()
            val secondManager = second.managers.single()
            firstManager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
            secondManager.emit(kCLAuthorizationStatusDenied)
            val expected = listOf(
                "latest" to mapOf(first.permission to true, second.permission to false),
            )
            assertEquals(expected, results)

            firstManager.status = kCLAuthorizationStatusNotDetermined
            secondManager.status = kCLAuthorizationStatusNotDetermined
            state.launchMultiplePermissionRequest()
            val firstRetained = assertNotNull(firstManager.delegate)
            val secondRetained = assertNotNull(secondManager.delegate)
            owner.disposeContent()
            assertNull(firstManager.delegate)
            assertNull(secondManager.delegate)
            firstManager.emit(kCLAuthorizationStatusDenied, target = firstRetained)
            secondManager.emit(kCLAuthorizationStatusAuthorizedWhenInUse, modern = true, target = secondRetained)
            state.launchMultiplePermissionRequest()
            assertEquals(expected, results)
            assertEquals(2, firstManager.requests)
            assertEquals(1, secondManager.requests)
            assertEquals(1, firstManager.detachments)
            assertEquals(1, secondManager.detachments)
        } finally {
            owner.close()
            first.releaseFactory()
            second.releaseFactory()
        }
    }

    @Test
    fun multipleOwnerDisposesEveryHelperBeforeRethrowingTheFirstFailure() = runBlocking {
        val firstPermission = Permission("PERM-010-owner-test-throwing-first")
        val secondPermission = Permission("PERM-010-owner-test-throwing-second")
        val firstFailure = IllegalStateException("first custom disposal failure")
        val secondFailure = IllegalArgumentException("second custom disposal failure")
        val first = ThrowingLocationOwnerHelper(firstFailure)
        val second = ThrowingLocationOwnerHelper(secondFailure)
        PermissionDelegateRegistry.register(firstPermission) { first }
        PermissionDelegateRegistry.register(secondPermission) { second }
        val location = RegisteredLocationOwner("after-throwing-custom-disposers")
        val owner = ControlledOwnerComposition(this)
        val results = mutableListOf<Map<Permission, Boolean>>()
        lateinit var state: MultiplePermissionsState
        try {
            owner.setContent {
                state = rememberMultiplePermissionsState(
                    listOf(firstPermission, secondPermission, location.permission),
                ) { results.add(it) }
            }
            state.launchMultiplePermissionRequest()
            val manager = location.managers.single()
            val retainedDelegate = assertNotNull(manager.delegate)
            val failure = assertFailsWith<IllegalStateException> { owner.disposeContent() }
            assertSame(firstFailure, failure)
            assertEquals(listOf<Throwable>(secondFailure), failure.suppressedExceptions)
            assertEquals(1, first.disposals)
            assertEquals(1, second.disposals)
            assertNull(manager.delegate)
            assertEquals(1, manager.detachments)

            first.retainedResult?.invoke(true)
            second.retainedResult?.invoke(false)
            manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse, target = retainedDelegate)
            manager.emit(kCLAuthorizationStatusDenied, modern = true, target = retainedDelegate)
            state.launchMultiplePermissionRequest()
            assertTrue(results.isEmpty())
            assertEquals(1, first.requests)
            assertEquals(0, second.requests)
            assertEquals(0, manager.requests)
        } finally {
            try {
                owner.close()
            } finally {
                PermissionDelegateRegistry.register(firstPermission) { ReleasedLocationTestHelper }
                PermissionDelegateRegistry.register(secondPermission) { ReleasedLocationTestHelper }
                location.releaseFactory()
            }
        }
    }

    @Test
    fun singleOwnerReplacementDisposesOldInstanceWithoutLeakingIntoNewOne() = runBlocking {
        val first = RegisteredLocationOwner("single-replacement-first")
        val second = RegisteredLocationOwner("single-replacement-second")
        val owner = ControlledOwnerComposition(this)
        val selection = mutableStateOf(first.permission)
        val results = mutableListOf<Boolean>()
        lateinit var state: PermissionState
        try {
            owner.setContent {
                state = rememberPermissionState(selection.value) { results.add(it) }
            }
            val oldState = state
            oldState.launchPermissionRequest()
            val oldManager = first.managers.single()
            val oldDelegate = assertNotNull(oldManager.delegate)
            selection.value = second.permission
            owner.recompose()
            assertNotSame(oldState, state)
            assertNull(oldManager.delegate)
            state.launchPermissionRequest()
            oldManager.emit(kCLAuthorizationStatusAuthorizedWhenInUse, target = oldDelegate)
            oldState.launchPermissionRequest()
            assertTrue(results.isEmpty())
            second.managers.single().emit(kCLAuthorizationStatusDenied)
            assertEquals(listOf(false), results)
            assertEquals(1, oldManager.requests)
            assertEquals(1, oldManager.detachments)
        } finally {
            owner.close()
            first.releaseFactory()
            second.releaseFactory()
        }
    }

    @Test
    fun multipleOwnerReplacementRetiresEvenTheRecreatedOverlappingPermission() = runBlocking {
        val first = RegisteredLocationOwner("multiple-replacement-first")
        val second = RegisteredLocationOwner("multiple-replacement-second")
        val third = RegisteredLocationOwner("multiple-replacement-third")
        val owner = ControlledOwnerComposition(this)
        val selection = mutableStateOf(listOf(first.permission, second.permission))
        val results = mutableListOf<Map<Permission, Boolean>>()
        lateinit var state: MultiplePermissionsState
        try {
            owner.setContent {
                state = rememberMultiplePermissionsState(selection.value) { results.add(it) }
            }
            val oldState = state
            oldState.launchMultiplePermissionRequest()
            val firstManager = first.managers.single()
            val secondOldManager = second.managers.single()
            val firstDelegate = assertNotNull(firstManager.delegate)
            val secondOldDelegate = assertNotNull(secondOldManager.delegate)
            selection.value = listOf(second.permission, third.permission)
            owner.recompose()
            assertNotSame(oldState, state)
            assertNull(firstManager.delegate)
            assertNull(secondOldManager.delegate)
            assertEquals(2, second.managers.size)
            state.launchMultiplePermissionRequest()
            firstManager.emit(kCLAuthorizationStatusAuthorizedWhenInUse, target = firstDelegate)
            secondOldManager.emit(kCLAuthorizationStatusDenied, modern = true, target = secondOldDelegate)
            oldState.launchMultiplePermissionRequest()
            assertTrue(results.isEmpty())
            second.managers.last().emit(kCLAuthorizationStatusAuthorizedWhenInUse)
            third.managers.single().emit(kCLAuthorizationStatusDenied)
            val expected = listOf(mapOf(second.permission to true, third.permission to false))
            assertEquals(expected, results)
            assertEquals(listOf(second.permission, third.permission), results.single().keys.toList())
            firstManager.emit(kCLAuthorizationStatusDenied, modern = true, target = firstDelegate)
            secondOldManager.emit(kCLAuthorizationStatusAuthorizedWhenInUse, target = secondOldDelegate)
            oldState.launchMultiplePermissionRequest()
            assertEquals(expected, results)
            assertEquals(1, firstManager.requests)
            assertEquals(0, secondOldManager.requests)
            assertEquals(1, firstManager.detachments)
            assertEquals(1, secondOldManager.detachments)
        } finally {
            owner.close()
            first.releaseFactory()
            second.releaseFactory()
            third.releaseFactory()
        }
    }
}

private class ThrowingLocationOwnerHelper(
    private val failure: Throwable,
) : PermissionHelper, PermissionLifecycleHelper {
    var disposals = 0
    var requests = 0
    var retainedResult: ((Boolean) -> Unit)? = null

    override fun launchPermissionRequest(onPermissionResult: (Boolean) -> Unit) {
        requests++
        retainedResult = onPermissionResult
    }

    override fun getPermissionStatus(onPermissionResult: (PermissionStatus) -> Unit) {
        onPermissionResult(PermissionStatus.Denied(shouldShowRationale = false))
    }

    override fun dispose() {
        disposals++
        throw failure
    }
}

private class RegisteredLocationOwner(name: String) {
    val permission = Permission("PERM-010-owner-test-$name")
    val managers = mutableListOf<ControlledLocationManager>()

    init {
        PermissionDelegateRegistry.register(permission) {
            val manager = ControlledLocationManager()
            managers.add(manager)
            LocationPermissionHelper({ manager }, { it() }, isConfigured = { true })
        }
    }

    fun releaseFactory() {
        PermissionDelegateRegistry.register(permission) { ReleasedLocationTestHelper }
    }
}

private object ReleasedLocationTestHelper : PermissionHelper {
    override fun launchPermissionRequest(onPermissionResult: (Boolean) -> Unit) {
        error("released test registration")
    }

    override fun getPermissionStatus(onPermissionResult: (PermissionStatus) -> Unit) {
        error("released test registration")
    }
}

private class ControlledOwnerComposition(scope: CoroutineScope) {
    private val frameClock = BroadcastFrameClock()
    private var frameTime = 0L
    private val generation = mutableStateOf(0)
    private var committed = -1
    private val compositionJob = SupervisorJob()
    private val compositionScope = CoroutineScope(scope.coroutineContext + compositionJob + frameClock)
    private val recomposer = Recomposer(compositionScope.coroutineContext)
    private val composition = Composition(LocationOwnerApplier(), recomposer)
    private val runner = compositionScope.launch(start = CoroutineStart.UNDISPATCHED) {
        recomposer.runRecomposeAndApplyChanges()
    }
    private val lifecycleOwner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this).apply {
            currentState = Lifecycle.State.CREATED
        }
    }

    fun setContent(content: @Composable () -> Unit) {
        composition.setContent {
            val current = generation.value
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                content()
            }
            SideEffect { committed = current }
        }
    }

    suspend fun recompose() {
        withTimeout(5_000) {
            generation.value++
            do {
                Snapshot.sendApplyNotifications()
                yield()
                // A frame sent before the recomposer registers its awaiter is lost.
                // Changes made by remember/effects can also require a subsequent frame.
                if (frameClock.hasAwaiters) frameClock.sendFrame(++frameTime)
                yield()
                NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.001))
            } while (committed != generation.value || recomposer.hasPendingWork)
        }
    }

    fun disposeContent() {
        composition.dispose()
    }

    suspend fun close() {
        try {
            composition.dispose()
        } finally {
            recomposer.cancel()
            runner.cancelAndJoin()
            compositionJob.cancelAndJoin()
        }
    }
}

private class LocationOwnerApplier : AbstractApplier<Unit>(Unit) {
    override fun insertTopDown(index: Int, instance: Unit) = error("unexpected UI node")
    override fun insertBottomUp(index: Int, instance: Unit) = error("unexpected UI node")
    override fun move(from: Int, to: Int, count: Int) = error("unexpected UI node")
    override fun remove(index: Int, count: Int) = error("unexpected UI node")
    override fun onClear() = Unit
}
