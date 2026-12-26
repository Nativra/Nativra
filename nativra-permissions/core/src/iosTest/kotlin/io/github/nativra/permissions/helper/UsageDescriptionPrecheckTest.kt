@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class, kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.*
import platform.Foundation.NSBundle
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUUID
import platform.Foundation.writeToFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UsageDescriptionPrecheckTest {
    @Test
    fun hasUsageDescriptionAcceptsNonBlankAndLocalizedInfoPlistStringsAndRejectsBlankOrMissing() {
        val fm = NSFileManager.defaultManager
        val bundlePath = "${NSTemporaryDirectory()}nativra-usage-test-${NSUUID().UUIDString}.bundle"
        val lprojPath = "$bundlePath/en.lproj"
        try {
            assertTrue(fm.createDirectoryAtPath(lprojPath, withIntermediateDirectories = true, attributes = null, error = null))
            val plist = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
                <plist version="1.0">
                <dict>
                    <key>CFBundleDevelopmentRegion</key>
                    <string>en</string>
                    <key>CFBundleIdentifier</key>
                    <string>io.github.nativra.test.usage</string>
                    <key>NSCameraUsageDescription</key>
                    <string>Take photos for this feature.</string>
                    <key>NSMicrophoneUsageDescription</key>
                    <string>   </string>
                    <key>NSContactsUsageDescription</key>
                    <integer>42</integer>
                    <key>NSLocationWhenInUseUsageDescription</key>
                    <string>Foreground location.</string>
                </dict>
                </plist>
            """.trimIndent()
            val localized = "\"NSPhotoLibraryUsageDescription\" = \"Localized photo access.\";\n"
            assertTrue((plist as NSString).writeToFile("$bundlePath/Info.plist", atomically = true, encoding = NSUTF8StringEncoding, error = null))
            assertTrue((localized as NSString).writeToFile("$lprojPath/InfoPlist.strings", atomically = true, encoding = NSUTF8StringEncoding, error = null))

            val bundle = requireNotNull(NSBundle.bundleWithPath(bundlePath))
            assertTrue(hasUsageDescription("NSCameraUsageDescription", bundle = bundle))
            assertTrue(hasUsageDescription("NSPhotoLibraryUsageDescription", bundle = bundle))
            assertFalse(hasUsageDescription("NSMicrophoneUsageDescription", bundle = bundle))
            assertFalse(hasUsageDescription("NSContactsUsageDescription", bundle = bundle))
            assertFalse(hasUsageDescription("NSBluetoothAlwaysUsageDescription", bundle = bundle))
            assertFalse(
                hasUsageDescription(
                    "NSLocationWhenInUseUsageDescription",
                    "NSLocationAlwaysAndWhenInUseUsageDescription",
                    bundle = bundle,
                ),
            )
            assertFalse(hasUsageDescription(bundle = bundle))
        } finally {
            fm.removeItemAtPath(bundlePath, error = null)
        }
    }

    @Test
    fun withOutcomeMapsConfigurationErrorOnlyForRequestableOrUnknownSnapshots() {
        val requestable = PermissionSnapshot(
            PermissionStatus.Denied(false),
            PermissionDetails(
                availability = PermissionAvailability.Available,
                access = PermissionAccess.Unknown,
                requestability = PermissionRequestability.Requestable,
            ),
        )
        val configured = requestable.withOutcome(PermissionRequestOutcome.ConfigurationError)
        assertEquals(PermissionRequestability.ConfigurationError, configured.details.requestability)
        assertEquals(PermissionRequestOutcome.ConfigurationError, configured.details.lastRequest)

        val timedOut = requestable.withOutcome(PermissionRequestOutcome.TimedOut)
        assertEquals(PermissionRequestability.Requestable, timedOut.details.requestability)
        assertEquals(PermissionRequestOutcome.TimedOut, timedOut.details.lastRequest)

        val granted = PermissionSnapshot(
            PermissionStatus.Granted,
            PermissionDetails(
                availability = PermissionAvailability.Available,
                access = PermissionAccess.Full,
                requestability = PermissionRequestability.NotRequired,
            ),
        )
        val grantedWithErr = granted.withOutcome(PermissionRequestOutcome.ConfigurationError)
        assertEquals(PermissionRequestability.NotRequired, grantedWithErr.details.requestability)
    }
}
