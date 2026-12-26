package io.github.nativra.sample.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import io.github.nativra.ui.ExperimentalNativraUiApi
import io.github.nativra.ui.button.AdaptiveIconButton
import io.github.nativra.ui.navigation.AdaptiveScaffold
import io.github.nativra.ui.navigation.AdaptiveTopBar
import io.github.nativra.ui.navigation.UIKitUIBarButtonItem

@Composable
fun SampleBackNavigationIcon(navigateBack: () -> Unit) {
    AdaptiveIconButton(onClick = navigateBack) {
        Icon(
            Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = "Back",
        )
    }
}

@OptIn(ExperimentalNativraUiApi::class)
fun sampleIosBackItem(navigateBack: () -> Unit): UIKitUIBarButtonItem =
    UIKitUIBarButtonItem(
        title = "Back",
        accessibilityLabel = "Back",
        onClick = navigateBack,
    )

@OptIn(ExperimentalMaterial3Api::class, ExperimentalNativraUiApi::class)
@Composable
fun SampleScreenScaffold(
    title: String,
    navigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    iosTrailingItems: List<UIKitUIBarButtonItem> = emptyList(),
    content: @Composable (PaddingValues) -> Unit,
) {
    val screenTag = "screen." + title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    AdaptiveScaffold(
        modifier = modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection)
            .testTag(screenTag),
        topBar = {
            AdaptiveTopBar(
                title = { Text(title) },
                navigationIcon = { SampleBackNavigationIcon(navigateBack) },
                actions = actions,
                scrollBehavior = scrollBehavior,
                iosTitle = title,
                iosLeadingItems = listOf(sampleIosBackItem(navigateBack)),
                iosTrailingItems = iosTrailingItems,
            )
        },
        content = content,
    )
}
