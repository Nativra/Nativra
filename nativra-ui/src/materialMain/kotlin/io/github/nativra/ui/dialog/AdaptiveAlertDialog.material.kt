package io.github.nativra.ui.dialog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import io.github.nativra.ui.dialog.uikit.AlertDialogIosActionStyle
import io.github.nativra.ui.dialog.uikit.AlertDialogIosProperties
import io.github.nativra.ui.dialog.uikit.AlertDialogIosStyle
import io.github.nativra.ui.uikit.IosKeyboardType

@Suppress("UNUSED_PARAMETER")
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
    val dismissButton: (@Composable () -> Unit)? = materialDismissButton
        ?: dismissLabelOrNull(dismissText)?.let { label ->
            {
                TextButton(
                    onClick = onDismiss,
                ) {
                    Text(label)
                }
            }
        }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = materialConfirmButton ?: {
            TextButton(
                onClick = onConfirm,
                colors = if (iosConfirmButtonStyle == AlertDialogIosActionStyle.Destructive) {
                    ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                } else {
                    ButtonDefaults.textButtonColors()
                },
            ) {
                Text(confirmText)
            }
        },
        dismissButton = dismissButton,
        icon = materialIcon,
        title = materialTitle ?: title.takeIf { it.isNotEmpty() }?.let { { Text(it) } },
        text = materialText ?: text.takeIf { it.isNotEmpty() }?.let { { Text(it) } },
        shape = shape,
        containerColor = containerColor,
        iconContentColor = iconContentColor,
        titleContentColor = titleContentColor,
        textContentColor = textContentColor,
        tonalElevation = tonalElevation,
        properties = properties,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
actual fun AdaptiveBasicAlertDialog(
    onDismissRequest: () -> Unit,
    modifier: Modifier,
    iosProperties: AlertDialogIosProperties,
    properties: DialogProperties,
    materialContent: @Composable () -> Unit,
) {
    BasicAlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        properties = properties,
        content = materialContent,
    )
}

@Suppress("UNUSED_PARAMETER")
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
    val focusManager = LocalFocusManager.current
    val dismissButton: (@Composable () -> Unit)? = dismissLabelOrNull(dismissText)?.let { label ->
        {
            TextButton(onClick = onDismiss) {
                Text(label)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = confirmEnabled,
                colors = if (iosConfirmButtonStyle == AlertDialogIosActionStyle.Destructive) {
                    ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                } else {
                    ButtonDefaults.textButtonColors()
                },
            ) {
                Text(confirmText)
            }
        },
        dismissButton = dismissButton,
        icon = materialIcon,
        title = title.takeIf { it.isNotEmpty() }?.let { { Text(it) } },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (text.isNotEmpty()) {
                    Text(text)
                }
                textFields.forEachIndexed { index, field ->
                    val isLast = index == textFields.lastIndex
                    OutlinedTextField(
                        value = field.value,
                        onValueChange = field.onValueChange,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = field.label?.takeIf { it.isNotEmpty() }?.let { { Text(it) } },
                        placeholder = field.placeholder.takeIf { it.isNotEmpty() }?.let { { Text(it) } },
                        supportingText = field.supportingText?.takeIf { it.isNotEmpty() }?.let { { Text(it) } },
                        isError = field.isError,
                        visualTransformation = if (field.isSecure) {
                            PasswordVisualTransformation()
                        } else {
                            VisualTransformation.None
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = field.keyboardType.toMaterialKeyboardType(),
                            imeAction = if (isLast) ImeAction.Done else ImeAction.Next,
                        ),
                        keyboardActions = KeyboardActions(
                            onNext = { focusManager.moveFocus(FocusDirection.Down) },
                            onDone = {
                                focusManager.clearFocus()
                                if (confirmEnabled) onConfirm()
                            },
                        ),
                    )
                }
            }
        },
        shape = shape,
        containerColor = containerColor,
        iconContentColor = iconContentColor,
        titleContentColor = titleContentColor,
        textContentColor = textContentColor,
        tonalElevation = tonalElevation,
        properties = properties,
        modifier = modifier,
    )
}

private fun IosKeyboardType.toMaterialKeyboardType(): KeyboardType = when (this) {
    IosKeyboardType.EmailAddress -> KeyboardType.Email
    IosKeyboardType.NumberPad,
    IosKeyboardType.AsciiCapableNumberPad,
    IosKeyboardType.NumbersAndPunctuation,
    -> KeyboardType.Number
    IosKeyboardType.DecimalPad -> KeyboardType.Decimal
    IosKeyboardType.PhonePad,
    IosKeyboardType.NamePhonePad,
    -> KeyboardType.Phone
    IosKeyboardType.URL,
    IosKeyboardType.WebSearch,
    -> KeyboardType.Uri
    IosKeyboardType.AsciiCapable -> KeyboardType.Ascii
    else -> KeyboardType.Text
}
