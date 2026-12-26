package io.github.nativra.ui.navigation

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.FabPosition
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Modifier.Companion
import androidx.compose.ui.graphics.Color
import io.github.nativra.ui.ExperimentalNativraUiApi

/**
 * An adaptive scaffold that coordinates Material3 [Scaffold] layout with native UIKit bars and
 * live Liquid Glass backdrop layers on iOS.
 *
 * @param modifier The modifier to be applied to the scaffold.
 * @param containerColor The color used for the background of this scaffold.
 * @param contentColor The preferred color for content inside this scaffold.
 * @param content The main screen body receiving scaffold [PaddingValues].
 */
@ExperimentalNativraUiApi
@Composable
expect fun AdaptiveScaffold(
    modifier: Modifier = Modifier,
    topBar: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    floatingActionButtonPosition: FabPosition = FabPosition.End,
    containerColor: Color = MaterialTheme.colorScheme.background,
    contentColor: Color = contentColorFor(containerColor),
    contentWindowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets,
    content: @Composable (PaddingValues) -> Unit
)
