package io.github.nativra.ui.navigation

import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource

/**
 * Tracks whether scrollable content inside [AdaptiveScaffold] has scrolled beneath the top bar.
 *
 * Any child `LazyColumn`, `LazyVerticalGrid`, or `verticalScroll` automatically reports scroll
 * deltas through [nestedScrollConnection], so top scroll-edge depth shadows activate out of the
 * box even when callers do not manually pass a `TopAppBarScrollBehavior`.
 */
@Stable
internal class AdaptiveScrollEdgeState {
    var contentOffset by mutableFloatStateOf(0f)
        private set

    val isScrolled: Boolean
        get() = contentOffset < -2f

    val nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource,
        ): Offset {
            if (consumed.y == 0f && available.y > 0f) {
                contentOffset = 0f
            } else if (consumed.y != 0f) {
                contentOffset = (contentOffset + consumed.y).coerceAtMost(0f)
            }
            return Offset.Zero
        }
    }
}

internal val LocalAdaptiveScrollEdgeState = compositionLocalOf<AdaptiveScrollEdgeState?> { null }
