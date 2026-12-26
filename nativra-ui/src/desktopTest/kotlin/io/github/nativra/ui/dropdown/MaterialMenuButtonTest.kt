package io.github.nativra.ui.dropdown

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import io.github.nativra.ui.ExperimentalNativraUiApi
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class, ExperimentalNativraUiApi::class)
class MaterialMenuButtonTest {
    @Test
    fun singleTapOpensMenuRendersItemsAndSectionsAndInvokesSelectedAction() = runComposeUiTest {
        val invoked = mutableListOf<String>()
        setContent {
            MaterialTheme {
                AdaptiveMenuButton(
                    items = listOf(
                        AdaptiveDropDownItem(title = "Copy", onClick = { invoked += "copy" }),
                        AdaptiveDropDownItem(title = "Disabled Item", isDisabled = true, onClick = { invoked += "disabled" }),
                    ),
                    sections = listOf(
                        AdaptiveDropDownSection(
                            title = "Danger",
                            items = listOf(
                                AdaptiveDropDownItem(title = "Delete", isDestructive = true, onClick = { invoked += "delete" }),
                            ),
                        ),
                    ),
                    modifier = Modifier.testTag("menu-button"),
                    contentDescription = "Quick actions",
                ) {
                    Text("Actions")
                }
            }
        }

        onNodeWithTag("menu-button").performClick()
        waitForIdle()
        onNodeWithText("Copy").assertIsDisplayed()
        onNodeWithText("Disabled Item").assertIsDisplayed()
        onNodeWithText("Danger").assertIsDisplayed()
        onNodeWithText("Delete").assertIsDisplayed()

        onNodeWithText("Delete").performClick()
        waitForIdle()
        assertEquals(listOf("delete"), invoked)
        onNodeWithText("Copy").assertDoesNotExist()
    }
}
