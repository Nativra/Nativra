@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    io.github.nativra.ui.ExperimentalNativraUiApi::class,
)

package io.github.nativra.ui.search

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import io.github.nativra.ui.internal.requireOwnedApplicationWindow
import io.github.nativra.ui.internal.runApplicationUiTest
import io.github.nativra.ui.internal.waitForNative
import platform.Foundation.valueForKey
import platform.UIKit.UISearchBar
import platform.UIKit.UISearchBarStyle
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

class NativeSearchBarTest {
    @Test
    fun mountsGenuineUISearchBarSyncsDelegateTraitsAndDisposesCleanly() = runApplicationUiTest {
        val query = mutableStateOf("")
        val enabled = mutableStateOf(true)
        val dark = mutableStateOf(false)
        val rtl = mutableStateOf(false)
        val mounted = mutableStateOf(true)
        val submitted = mutableListOf<String>()
        var cancelCalls = 0
        val root = runOnIdle { requireNotNull(requireOwnedApplicationWindow().rootViewController).view }

        setContent {
            MaterialTheme(colorScheme = if (dark.value) darkColorScheme() else lightColorScheme()) {
                CompositionLocalProvider(
                    LocalLayoutDirection provides if (rtl.value) LayoutDirection.Rtl else LayoutDirection.Ltr,
                ) {
                    if (mounted.value) {
                        AdaptiveSearchBar(
                            query = query.value,
                            onQueryChange = { query.value = it },
                            placeholder = "Search components",
                            onSearch = { submitted += it },
                            enabled = enabled.value,
                            showCancelButton = true,
                            onCancel = { cancelCalls++ },
                            textFieldTestTag = "home.search",
                        )
                    }
                }
            }
        }

        waitForNative { root.findDescendantSearchBar() != null }

        val searchBar = runOnIdle {
            val bar = requireNotNull(root.findDescendantSearchBar())
            assertEquals(UISearchBarStyle.UISearchBarStyleMinimal, bar.searchBarStyle)
            assertFalse(bar.opaque)
            assertEquals("Search components", bar.placeholder)
            assertEquals("home.search", bar.searchTextField.valueForKey("accessibilityIdentifier") as? String)
            assertEquals("Search components", bar.searchTextField.accessibilityLabel)
            assertTrue(bar.userInteractionEnabled)
            assertTrue(bar.searchTextField.enabled)

            val delegate = assertNotNull(bar.delegate)
            assertTrue(delegate.searchBarShouldBeginEditing(bar))
            assertFalse(bar.showsCancelButton)
            delegate.searchBarTextDidBeginEditing(bar)
            bar.text = "Tab"
            delegate.searchBar(bar, textDidChange = "Tab")
            assertEquals("Tab", query.value)
            assertTrue(bar.showsCancelButton)
            bar
        }

        // Trigger a parent recomposition while editing (mirrors imePadding frames)
        // and verify text and cancel-button state stay intact without clobbering UIKit.
        waitForIdle()
        runOnIdle {
            assertEquals("Tab", searchBar.text)
            assertTrue(searchBar.showsCancelButton)
            val delegate = assertNotNull(searchBar.delegate)
            delegate.searchBarSearchButtonClicked(searchBar)
            assertEquals(listOf("Tab"), submitted)
            delegate.searchBarTextDidEndEditing(searchBar)
            assertFalse(searchBar.showsCancelButton)
            delegate.searchBarCancelButtonClicked(searchBar)
            assertEquals("", query.value)
            assertEquals(1, cancelCalls)

            enabled.value = false
            dark.value = true
            rtl.value = true
        }

        waitForIdle()
        runOnIdle {
            assertFalse(searchBar.userInteractionEnabled)
            assertFalse(searchBar.searchTextField.enabled)
            assertFalse(assertNotNull(searchBar.delegate).searchBarShouldBeginEditing(searchBar))
            assertEquals(UIUserInterfaceStyle.UIUserInterfaceStyleDark, searchBar.overrideUserInterfaceStyle)
            assertEquals(UISemanticContentAttributeForceRightToLeft, searchBar.semanticContentAttribute)
            mounted.value = false
        }

        waitForNative { root.findDescendantSearchBar() == null && searchBar.delegate == null }
        runOnIdle {
            assertNull(searchBar.delegate)
        }
    }

    private fun UIView.findDescendantSearchBar(): UISearchBar? {
        if (this is UISearchBar) return this
        return subviews.filterIsInstance<UIView>().firstNotNullOfOrNull { it.findDescendantSearchBar() }
    }
}
