@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package io.github.nativra.sample.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.waitUntilExactlyOneExists
import io.github.nativra.io.KmpFile
import io.github.nativra.sample.App
import java.awt.Desktop
import kotlin.io.path.createTempDirectory
import kotlin.test.Test

class ShowcasePlatformDemosDesktopTest {
    @Test
    fun homeOpensFilePreviewAndReportsDesktopCapabilities() = runComposeUiTest {
        val available = Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)
        setContent { App() }

        onNodeWithTag("home.search").performTextReplacement("Native File Preview")
        onNodeWithTag("home.entry.FilePreview").performClick()

        onNodeWithTag("screen.native-file-preview").assertIsDisplayed()
        onNodeWithTag("file-preview.capabilities").assertIsDisplayed().assertTextEquals(
            "Preview available: $available\nObserves dismissal: false\nRequires user gesture: false",
        )
        onNodeWithTag("file-preview.launch").assertIsNotEnabled()
        onNodeWithTag("file-preview.result").assertTextEquals("Preview result: No result yet")
    }

    @Test
    fun previewButtonDisplaysTheLaunchersErrorForAMissingFile() {
        val directory = createTempDirectory().toFile()
        try {
            val file = KmpFile(directory.resolve("missing.txt"))
            runComposeUiTest {
                setContent {
                    MaterialTheme {
                        Column {
                            FilePreviewDemo(file, "Selected: missing.txt", onPickFile = {})
                        }
                    }
                }

                onNodeWithTag("file-preview.launch").performClick()
                val error = "Preview result: Error — Could not open the desktop file preview"
                waitUntilExactlyOneExists(
                    hasTestTag("file-preview.result") and hasText(error),
                    timeoutMillis = 20_000,
                )
                onNodeWithText(error).assertIsDisplayed()
            }
        } finally {
            directory.delete()
        }
    }

    @Test
    fun homeOpensContactsOtpAndReportsDesktopResultsAndLiveParsing() = runComposeUiTest {
        setContent { App() }

        onNodeWithTag("home.search").performTextReplacement("Contacts Picker & OTP")
        onNodeWithTag("home.entry.ContactsOtp").performClick()

        onNodeWithTag("screen.contacts-picker-otp").assertIsDisplayed()
        onNodeWithTag("contacts-otp.contact-capabilities").assertIsDisplayed().assertTextEquals(
            "Can pick contact: false\nBrowser contact picker available: false",
        )
        onNodeWithTag("contacts-otp.otp-capabilities").assertIsDisplayed().assertTextEquals(
            "Can retrieve SMS: false\nAutofill: None",
        )

        onNodeWithText("Pick one contact").performClick()
        onNodeWithTag("contacts-otp.contact-result").assertTextEquals(
            "Contact result: Unsupported — System contact selection is unavailable on desktop",
        )
        onNodeWithText("Start OTP retrieval").performClick()
        onNodeWithTag("contacts-otp.otp-result").assertTextEquals(
            "OTP result: Unsupported — SMS retrieval is unavailable on desktop",
        )

        val sms = onNodeWithTag("contacts-otp.sample-sms")
        val parsed = onNodeWithTag("contacts-otp.parsed-code")
        parsed.performScrollTo().assertIsDisplayed().assertTextEquals("Parsed code: 123456")
        sms.performScrollTo().performTextReplacement("Your one-time code is 045678.")
        parsed.assertTextEquals("Parsed code: 045678")
        sms.performTextReplacement("The total is 123456 USD.")
        parsed.assertTextEquals("Parsed code: No matching code")
    }
}
