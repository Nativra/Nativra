// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.sheet

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalAbsoluteTonalElevation
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.uikit.LocalUIViewController
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.isFinite
import io.github.nativra.ui.utils.LocalBackdrop
import io.github.nativra.ui.utils.isDark
import io.github.nativra.ui.utils.surfaceColorAtElevation

@OptIn(ExperimentalMaterial3Api::class)
@Composable
actual fun AdaptiveBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier,
    adaptiveSheetState: AdaptiveSheetState,
    sheetMaxWidth: Dp,
    shape: Shape,
    containerColor: Color,
    contentColor: Color,
    tonalElevation: Dp,
    scrimColor: Color,
    dragHandle: @Composable (() -> Unit)?,
    contentWindowInsets: @Composable () -> WindowInsets,
    properties: ModalBottomSheetProperties,
    content: @Composable ColumnScope.() -> Unit,
) {
    val compositionLocalContext = rememberUpdatedState(currentCompositionLocalContext)
    val currentUIViewController = LocalUIViewController.current
    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current

    val modifierState = rememberUpdatedState(modifier)
    val sheetMaxWidthState = rememberUpdatedState(sheetMaxWidth)
    val containerColorState = rememberUpdatedState(containerColor)
    val contentColorState = rememberUpdatedState(contentColor)
    val tonalElevationState = rememberUpdatedState(tonalElevation)
    val contentState = rememberUpdatedState(content)
    val contentWindowInsetsState = rememberUpdatedState(contentWindowInsets)
    val onDismissRequestState = rememberUpdatedState(onDismissRequest)

    val defaultSheetShape = BottomSheetDefaults.ExpandedShape
    val preferredCornerRadiusPt = remember(shape, defaultSheetShape, density) {
        if (shape == defaultSheetShape) {
            null
        } else {
            (shape as? CornerBasedShape)?.let { cornerShape ->
                val px = cornerShape.topStart.toPx(Size(1000f, 1000f), density)
                if (px.isFinite() && px >= 0f && density.density > 0f) (px / density.density).toDouble() else null
            }
        }
    }

    val absoluteElevation = LocalAbsoluteTonalElevation.current + tonalElevation

    val containerColorAtElevation =
        surfaceColorAtElevation(
            color = containerColor,
            elevation = absoluteElevation
        )

    val isDark = if (containerColorAtElevation.alpha > 0.01f) {
        isDark(containerColorAtElevation)
    } else {
        isDark(MaterialTheme.colorScheme.surface)
    }

    val sheetManager = remember(currentUIViewController, adaptiveSheetState) {
        BottomSheetManager(
            parentUIViewController = currentUIViewController,
            isDark = isDark,
            containerColor = containerColorAtElevation,
            onDismiss = {
                onDismissRequestState.value.invoke()
            },
            confirmValueChange = {
                adaptiveSheetState.permits(it)
            },
            onStateChanged = { current, target ->
                adaptiveSheetState.iosCurrentValue = current
                adaptiveSheetState.iosTargetValue = target
            },
            content = {
                val sheetCompositionLocalContext = currentCompositionLocalContext

                CompositionLocalProvider(compositionLocalContext.value) {
                    CompositionLocalProvider(sheetCompositionLocalContext) {
                        // Isolate the modal VC's ComposeScene from the parent VC's LayerBackdrop so
                        // Liquid Glass controls inside the sheet never sample across VC hierarchies.
                        CompositionLocalProvider(LocalBackdrop provides null) {
                            Surface(
                                color = containerColorState.value,
                                contentColor = contentColorState.value,
                                tonalElevation = tonalElevationState.value,
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.TopCenter,
                                ) {
                                    val maxWidth = sheetMaxWidthState.value
                                    val widthModifier = if (maxWidth != Dp.Unspecified && maxWidth.isFinite) {
                                        Modifier.widthIn(max = maxWidth).fillMaxWidth()
                                    } else {
                                        Modifier.fillMaxWidth()
                                    }
                                    Column(
                                        modifier = widthModifier
                                            .windowInsetsPadding(contentWindowInsetsState.value.invoke())
                                            .then(modifierState.value),
                                        content = contentState.value,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        )
    }

    /**
     * Update adaptive sheet state properties
     */

    SideEffect {
        adaptiveSheetState.showDragHandle = dragHandle != null
        sheetManager.allowInteractiveDismiss = properties.shouldDismissOnClickOutside
    }

    /**
     * Update ios sheet manager properties
     */

    LaunchedEffect(sheetManager, dragHandle != null) {
        sheetManager.applyShowDragHandle(dragHandle != null)
    }

    LaunchedEffect(sheetManager, layoutDirection) {
        sheetManager.applyLayoutDirection(layoutDirection)
    }

    LaunchedEffect(sheetManager, isDark) {
        sheetManager.applyTheme(isDark)
    }

    LaunchedEffect(sheetManager, containerColorAtElevation) {
        sheetManager.applyContainerColor(containerColorAtElevation)
    }

    LaunchedEffect(sheetManager, preferredCornerRadiusPt) {
        sheetManager.applyCornerRadius(preferredCornerRadiusPt)
    }

    /**
     * Bind native manager before show() and hide sheet on dispose
     */

    DisposableEffect(adaptiveSheetState, sheetManager) {
        adaptiveSheetState.iosSheetManager = sheetManager
        onDispose {
            adaptiveSheetState.detach(sheetManager)
            sheetManager.dispose()
        }
    }

    /**
     * Show sheet on init
     */

    LaunchedEffect(adaptiveSheetState, sheetManager) {
        adaptiveSheetState.show()
    }
}
