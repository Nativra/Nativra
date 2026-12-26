@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    io.github.nativra.ui.ExperimentalNativraUiApi::class,
)

package io.github.nativra.ui.dropdown

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import io.github.nativra.ui.internal.requireOwnedApplicationWindow
import io.github.nativra.ui.internal.runApplicationUiTest
import io.github.nativra.ui.internal.waitForNative
import platform.UIKit.UISemanticContentAttributeForceRightToLeft
import platform.UIKit.UIUserInterfaceStyle
import platform.UIKit.UIView
import platform.UIKit.accessibilityLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeMenuButtonTest {
    @Test
    fun mountsPrimaryActionNativeMenuButtonUpdatesTraitsAndDisposesCleanly() = runApplicationUiTest {
        val enabled = mutableStateOf(true)
        val dark = mutableStateOf(false)
        val rtl = mutableStateOf(false)
        val mounted = mutableStateOf(true)
        val root = runOnIdle { requireNotNull(requireOwnedApplicationWindow().rootViewController).view }

        setContent {
            MaterialTheme(colorScheme = if (dark.value) darkColorScheme() else lightColorScheme()) {
                CompositionLocalProvider(
                    LocalLayoutDirection provides if (rtl.value) LayoutDirection.Rtl else LayoutDirection.Ltr,
                ) {
                    if (mounted.value) {
                        AdaptiveMenuButton(
                            items = listOf(
                                AdaptiveDropDownItem(title = "Copy", onClick = {}),
                                AdaptiveDropDownItem(title = "Share", onClick = {}),
                            ),
                            sections = listOf(
                                AdaptiveDropDownSection(
                                    title = "Empty",
                                    items = emptyList(),
                                ),
                                AdaptiveDropDownSection(
                                    title = "Danger",
                                    items = listOf(
                                        AdaptiveDropDownItem(title = "Delete", isDestructive = true, onClick = {}),
                                    ),
                                ),
                            ),
                            enabled = enabled.value,
                            contentDescription = "Quick actions",
                        ) {
                            Text("Actions")
                        }
                    }
                }
            }
        }

        waitForNative { root.findMenuTriggerButton() != null }

        val button = runOnIdle {
            val trigger = requireNotNull(root.findMenuTriggerButton())
            assertTrue(trigger.showsMenuAsPrimaryAction)
            assertFalse(trigger.opaque)
            assertTrue(trigger.enabled)
            assertTrue(trigger.userInteractionEnabled)
            assertEquals("Quick actions", trigger.accessibilityLabel)
            val menu = assertNotNull(trigger.menu)
            // 2 top-level actions + 1 inline section menu
            assertEquals(3, menu.children.size)

            enabled.value = false
            dark.value = true
            rtl.value = true
            trigger
        }

        waitForIdle()
        runOnIdle {
            assertFalse(button.enabled)
            assertFalse(button.userInteractionEnabled)
            assertEquals(UIUserInterfaceStyle.UIUserInterfaceStyleDark, button.overrideUserInterfaceStyle)
            assertEquals(UISemanticContentAttributeForceRightToLeft, button.semanticContentAttribute)
            mounted.value = false
        }

        waitForNative { root.findMenuTriggerButton() == null && button.menu == null }
        runOnIdle {
            assertNull(button.menu)
            assertNull(button.menuDelegate)
        }
    }

    private fun UIView.findMenuTriggerButton(): NativeMenuTriggerButton? {
        if (this is NativeMenuTriggerButton) return this
        return subviews.filterIsInstance<UIView>().firstNotNullOfOrNull { it.findMenuTriggerButton() }
    }
}
