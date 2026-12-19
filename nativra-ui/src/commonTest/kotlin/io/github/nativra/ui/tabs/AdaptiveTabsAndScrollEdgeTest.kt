package io.github.nativra.ui.tabs

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import io.github.nativra.ui.navigation.AdaptiveScrollEdgeState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdaptiveTabsAndScrollEdgeTest {
    @Test
    fun tabItemRequiresLabelOrIcon() {
        assertFailsWith<IllegalArgumentException> {
            AdaptiveTabItem(label = null, icon = null)
        }
        val textTab = AdaptiveTabItem(label = "Pending")
        assertEquals("Pending", textTab.label)
        assertEquals("Pending", textTab.contentDescription)
    }

    @Test
    fun scrollEdgeStateTracksDownwardScrollAndResetsAtTopEdge() {
        val state = AdaptiveScrollEdgeState()
        assertFalse(state.isScrolled)

        state.nestedScrollConnection.onPostScroll(
            consumed = Offset(0f, -48f),
            available = Offset.Zero,
            source = NestedScrollSource.UserInput,
        )
        assertTrue(state.isScrolled)
        assertEquals(-48f, state.contentOffset)

        // Scrolling back up reduces offset; reaching top edge (available.y > 0) resets to 0.
        state.nestedScrollConnection.onPostScroll(
            consumed = Offset.Zero,
            available = Offset(0f, 24f),
            source = NestedScrollSource.UserInput,
        )
        assertFalse(state.isScrolled)
        assertEquals(0f, state.contentOffset)
    }
}
