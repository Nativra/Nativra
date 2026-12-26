@file:OptIn(ExperimentalPermissionsApi::class)

package io.github.nativra.permissions

import android.Manifest
import android.app.Activity
import android.os.Build
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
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
@Config(sdk = [29, 30, 31, 34], manifest = Config.NONE)
class AndroidBluetoothPermissionsTest {
    @Test
    fun bluetoothLeIsCappedAtMaxSdk30AndNeverRequestedOnApi31Plus() = withBatch(
        permissions = listOf(Permission.BluetoothLe, Permission.BluetoothScan, Permission.BluetoothConnect),
    ) { state, registry, activity, results ->
        val sdk = Build.VERSION.SDK_INT
        val ble = state.permissions[0]
        val scan = state.permissions[1]
        val connect = state.permissions[2]

        if (sdk <= 30) {
            assertEquals(PermissionAvailability.Available, ble.details.availability)
            assertFalse(ble.status.isGranted)
            assertEquals(PermissionAvailability.NotRequired, scan.details.availability)
            assertTrue(scan.status.isGranted)
            assertEquals(PermissionAvailability.NotRequired, connect.details.availability)
            assertTrue(connect.status.isGranted)

            state.launchMultiplePermissionRequest()
            assertEquals(listOf(listOf(Manifest.permission.BLUETOOTH)), registry.requests)
            shadowOf(activity.application).grantPermissions(Manifest.permission.BLUETOOTH)
            registry.respond(Manifest.permission.BLUETOOTH)
            assertEquals(
                mapOf(
                    Permission.BluetoothLe to true,
                    Permission.BluetoothScan to true,
                    Permission.BluetoothConnect to true,
                ),
                results.single(),
            )
            assertTrue(ble.status.isGranted)
        } else {
            // On Android 12+ (API 31+), BLUETOOTH is capped at maxSdkVersion="30", so BluetoothLe
            // must be NotRequired/Granted and must not block Scan/Connect batches.
            assertEquals(PermissionAvailability.NotRequired, ble.details.availability)
            assertEquals(PermissionRequestability.NotRequired, ble.details.requestability)
            assertTrue(ble.status.isGranted)
            assertEquals(PermissionAvailability.Available, scan.details.availability)
            assertEquals(PermissionAvailability.Available, connect.details.availability)

            state.launchMultiplePermissionRequest()
            assertEquals(
                listOf(listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)),
                registry.requests,
            )
            shadowOf(activity.application).grantPermissions(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
            )
            registry.respond(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            assertEquals(
                mapOf(
                    Permission.BluetoothLe to true,
                    Permission.BluetoothScan to true,
                    Permission.BluetoothConnect to true,
                ),
                results.single(),
            )
            assertTrue(state.allPermissionsGranted)
        }
    }

    @Test
    fun bluetoothAdvertiseIsNotRequiredBelowApi31AndRequestableOnApi31Plus() = withBatch(
        permissions = listOf(Permission.BluetoothAdvertise),
    ) { state, registry, activity, results ->
        val sdk = Build.VERSION.SDK_INT
        val advertise = state.permissions.single()
        if (sdk <= 30) {
            assertEquals(PermissionAvailability.NotRequired, advertise.details.availability)
            assertTrue(advertise.status.isGranted)
            state.launchMultiplePermissionRequest()
            assertTrue(registry.requests.isEmpty())
            assertEquals(mapOf(Permission.BluetoothAdvertise to true), results.single())
        } else {
            assertEquals(PermissionAvailability.Available, advertise.details.availability)
            state.launchMultiplePermissionRequest()
            assertEquals(listOf(listOf(Manifest.permission.BLUETOOTH_ADVERTISE)), registry.requests)
            shadowOf(activity.application).grantPermissions(Manifest.permission.BLUETOOTH_ADVERTISE)
            registry.respond(Manifest.permission.BLUETOOTH_ADVERTISE)
            assertEquals(mapOf(Permission.BluetoothAdvertise to true), results.single())
        }
    }

    private fun withBatch(
        permissions: List<Permission>,
        verify: (
            MultiplePermissionsState,
            RecordingRegistry,
            Activity,
            MutableList<Map<Permission, Boolean>>,
        ) -> Unit,
    ) = runBlocking {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        activity.getSharedPreferences("nativra.permission.requests", Activity.MODE_PRIVATE).edit().clear().commit()
        shadowOf(activity.application).denyPermissions(
            Manifest.permission.BLUETOOTH,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_ADVERTISE,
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
                    state = rememberMultiplePermissionsState(permissions, results::add)
                }
            }
            verify(state, registry, activity, results)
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
            requests += checkNotNull(
                contract.createIntent(activity, input).getStringArrayExtra(
                    ActivityResultContracts.RequestMultiplePermissions.EXTRA_PERMISSIONS,
                ),
            ).toList()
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
