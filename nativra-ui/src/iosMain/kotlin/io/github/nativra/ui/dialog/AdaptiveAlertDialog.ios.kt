// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.dialog

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.uikit.LocalUIViewController
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.window.DialogProperties
import io.github.nativra.core.InternalNativraApi
import io.github.nativra.ui.dialog.uikit.AlertDialogIosAction
import io.github.nativra.ui.dialog.uikit.AlertDialogIosActionStyle
import io.github.nativra.ui.dialog.uikit.AlertDialogIosProperties
import io.github.nativra.ui.dialog.uikit.AlertDialogIosStyle
import io.github.nativra.ui.dialog.uikit.AlertDialogIosTextField
import io.github.nativra.ui.dialog.uikit.LocalAlertDialogIosPopoverAnchor
import io.github.nativra.ui.utils.isDark

@OptIn(InternalNativraApi::class)
@Composable
actual fun AdaptiveAlertDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmText: String,
    dismissText: String?,
    title: String,
    text: String,
    materialConfirmButton: @Composable (() -> Unit)?,
    materialDismissButton: @Composable (() -> Unit)?,
    materialIcon: @Composable (() -> Unit)?,
    materialTitle: @Composable (() -> Unit)?,
    materialText: @Composable (() -> Unit)?,
    shape: Shape,
    containerColor: Color,
    iconContentColor: Color,
    titleContentColor: Color,
    textContentColor: Color,
    tonalElevation: Dp,
    iosDialogStyle: AlertDialogIosStyle,
    iosConfirmButtonStyle: AlertDialogIosActionStyle,
    iosDismissButtonStyle: AlertDialogIosActionStyle,
    iosConfirmButtonIsPreferred: Boolean,
    properties: DialogProperties,
    modifier: Modifier,
) {
    val currentUIViewController = LocalUIViewController.current
    val layoutDirection = LocalLayoutDirection.current
    val popoverAnchor = LocalAlertDialogIosPopoverAnchor.current
    val darkTheme = isDark(MaterialTheme.colorScheme.surface)

    fun createIosDialogProperties(): AlertDialogIosProperties {
        return AlertDialogIosProperties(
            title = title,
            text = text,
            style = iosDialogStyle,
            actions = adaptiveAlertDialogIosActions(
                confirmText = confirmText,
                dismissText = dismissText,
                onConfirm = onConfirm,
                onDismiss = onDismiss,
                confirmStyle = iosConfirmButtonStyle,
                dismissStyle = iosDismissButtonStyle,
                confirmIsPreferred = iosConfirmButtonIsPreferred,
            ),
        )
    }

    val alertDialogManager = remember(currentUIViewController) {
        AlertDialogManager(
            parentUIViewController = currentUIViewController,
            onDismissRequest = onDismiss,
            iosProperties = createIosDialogProperties(),
            properties = properties,
            layoutDirection = layoutDirection,
            isDark = darkTheme,
        ).also { it.popoverAnchor = popoverAnchor }
    }

    SideEffect {
        alertDialogManager.popoverAnchor = popoverAnchor
        alertDialogManager.onDismissRequest = onDismiss
        alertDialogManager.iosProperties = createIosDialogProperties()
        alertDialogManager.properties = properties
        alertDialogManager.layoutDirection = layoutDirection
        alertDialogManager.isDark = darkTheme
        alertDialogManager.updateDialogProperties()
    }

    DisposableEffect(alertDialogManager) {
        alertDialogManager.showAlertDialog()

        onDispose {
            alertDialogManager.dispose()
        }
    }
}

@OptIn(InternalNativraApi::class)
@Composable
actual fun AdaptiveBasicAlertDialog(
    onDismissRequest: () -> Unit,
    modifier: Modifier,
    iosProperties: AlertDialogIosProperties,
    properties: DialogProperties,
    materialContent: @Composable () -> Unit,
) {
    val currentUIViewController = LocalUIViewController.current
    val layoutDirection = LocalLayoutDirection.current
    val popoverAnchor = LocalAlertDialogIosPopoverAnchor.current
    val darkTheme = isDark(MaterialTheme.colorScheme.surface)

    val alertDialogManager = remember(currentUIViewController) {
        AlertDialogManager(
            parentUIViewController = currentUIViewController,
            onDismissRequest = onDismissRequest,
            iosProperties = iosProperties,
            properties = properties,
            layoutDirection = layoutDirection,
            isDark = darkTheme,
        ).also { it.popoverAnchor = popoverAnchor }
    }

    SideEffect {
        alertDialogManager.popoverAnchor = popoverAnchor
        alertDialogManager.onDismissRequest = onDismissRequest
        alertDialogManager.iosProperties = iosProperties
        alertDialogManager.properties = properties
        alertDialogManager.layoutDirection = layoutDirection
        alertDialogManager.isDark = darkTheme
        alertDialogManager.updateDialogProperties()
    }

    DisposableEffect(alertDialogManager) {
        alertDialogManager.showAlertDialog()

        onDispose {
            alertDialogManager.dispose()
        }
    }
}

@OptIn(InternalNativraApi::class)
@Composable
actual fun AdaptiveAlertDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmText: String,
    textFields: List<AdaptiveAlertDialogTextField>,
    dismissText: String?,
    title: String,
    text: String,
    confirmEnabled: Boolean,
    materialIcon: @Composable (() -> Unit)?,
    shape: Shape,
    containerColor: Color,
    iconContentColor: Color,
    titleContentColor: Color,
    textContentColor: Color,
    tonalElevation: Dp,
    iosConfirmButtonStyle: AlertDialogIosActionStyle,
    iosDismissButtonStyle: AlertDialogIosActionStyle,
    iosConfirmButtonIsPreferred: Boolean,
    properties: DialogProperties,
    modifier: Modifier,
) {
    val currentUIViewController = LocalUIViewController.current
    val layoutDirection = LocalLayoutDirection.current
    val popoverAnchor = LocalAlertDialogIosPopoverAnchor.current
    val darkTheme = isDark(MaterialTheme.colorScheme.surface)

    fun createIosDialogProperties(): AlertDialogIosProperties {
        val actions = buildList {
            add(
                AlertDialogIosAction(
                    title = confirmText,
                    style = iosConfirmButtonStyle,
                    onClick = onConfirm,
                    isPreferred = iosConfirmButtonIsPreferred,
                    enabled = confirmEnabled,
                ),
            )
            dismissLabelOrNull(dismissText)?.let { label ->
                add(
                    AlertDialogIosAction(
                        title = label,
                        style = iosDismissButtonStyle,
                        onClick = onDismiss,
                    ),
                )
            }
        }
        return AlertDialogIosProperties(
            title = title,
            text = text,
            style = AlertDialogIosStyle.Alert,
            actions = actions,
            textFields = textFields.map { field ->
                AlertDialogIosTextField(
                    placeholder = field.placeholder.ifEmpty { field.label.orEmpty() },
                    initialValue = field.value,
                    keyboardType = field.keyboardType,
                    isSecure = field.isSecure,
                    onValueChange = field.onValueChange,
                )
            },
        )
    }

    val alertDialogManager = remember(currentUIViewController) {
        AlertDialogManager(
            parentUIViewController = currentUIViewController,
            onDismissRequest = onDismiss,
            iosProperties = createIosDialogProperties(),
            properties = properties,
            layoutDirection = layoutDirection,
            isDark = darkTheme,
        ).also { it.popoverAnchor = popoverAnchor }
    }

    SideEffect {
        alertDialogManager.popoverAnchor = popoverAnchor
        alertDialogManager.onDismissRequest = onDismiss
        alertDialogManager.iosProperties = createIosDialogProperties()
        alertDialogManager.properties = properties
        alertDialogManager.layoutDirection = layoutDirection
        alertDialogManager.isDark = darkTheme
        alertDialogManager.updateDialogProperties()
    }

    DisposableEffect(alertDialogManager) {
        alertDialogManager.showAlertDialog()

        onDispose {
            alertDialogManager.dispose()
        }
    }
}
