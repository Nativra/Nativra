// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.sample.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.nativra.sample.alertinput.sampleAlertDialogInputFields
import io.github.nativra.sample.components.SampleScreenScaffold
import io.github.nativra.sample.currentPlatform
import io.github.nativra.ui.button.AdaptiveButton
import io.github.nativra.ui.ExperimentalNativraUiApi
import io.github.nativra.ui.dialog.AdaptiveAlertDialog
import io.github.nativra.ui.dialog.AdaptiveAlertDialogTextField
import io.github.nativra.ui.dialog.AdaptiveBasicAlertDialog
import io.github.nativra.ui.dialog.uikit.AlertDialogIosAction
import io.github.nativra.ui.dialog.uikit.AlertDialogIosActionStyle
import io.github.nativra.ui.dialog.uikit.AlertDialogIosSeverity
import io.github.nativra.ui.dialog.uikit.AlertDialogIosStyle
import io.github.nativra.ui.dialog.uikit.rememberAlertDialogIosProperties
import io.github.nativra.ui.uikit.IosKeyboardType
import io.github.nativra.ui.progress.AdaptiveCircularProgressIndicator

@OptIn(ExperimentalNativraUiApi::class)
@Composable
fun AlertDialogScreen(
    navigateBack: () -> Unit
) {
    var showProgressDialog by remember { mutableStateOf(false) }
    var dialogOutcome by remember { mutableStateOf("No dialog action") }
    var showSimpleDialog by remember { mutableStateOf(false) }
    var showSingleButtonDialog by remember { mutableStateOf(false) }
    var showTextFieldDialog by remember { mutableStateOf(false) }
    var textFieldValue by remember { mutableStateOf("") }
    var showFormDialog by remember { mutableStateOf(false) }
    var formAccountName by remember { mutableStateOf("") }
    var formPassword by remember { mutableStateOf("") }
    var showComplexDialog by remember { mutableStateOf(false) }
    var showActionSheetDialog by remember { mutableStateOf(false) }

    SampleScreenScaffold(
        title = "Adaptive Alert Dialog",
        navigateBack = navigateBack,
    ) { padding ->
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(16.dp)
        ) {
            Text(
                text = "Demonstrates native alert dialogs. On iOS, uses UIAlertController. On other platforms, uses Material3 AlertDialog.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(24.dp))

            Text(
                text = "Simple Alert Dialog",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(8.dp))
            AdaptiveButton(
                onClick = { showSimpleDialog = true },
            ) {
                Text("Show Alert Dialog")
            }

            Spacer(modifier = Modifier.height(24.dp))

            Text(
                text = "Single Button Alert Dialog",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Omit dismissText to show only the confirm button",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(8.dp))
            AdaptiveButton(
                onClick = { showSingleButtonDialog = true },
            ) {
                Text("Show Single Button Dialog")
            }

            Spacer(modifier = Modifier.height(16.dp))
            AdaptiveButton(onClick = { showProgressDialog = true }) {
                Text("Show Progress Dialog")
            }
            if (currentPlatform.isIOS) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    "The native iOS alert shows a text message. The progress indicator uses the Material content slot.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(dialogOutcome, style = MaterialTheme.typography.bodyMedium)

            Spacer(modifier = Modifier.height(24.dp))

            Text(
                text = "Dialog with Text Field",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Cross-platform native text field dialog; confirm is disabled until text is entered",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(8.dp))
            AdaptiveButton(
                onClick = {
                    textFieldValue = ""
                    showTextFieldDialog = true
                },
            ) {
                Text("Show Text Field Dialog")
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "Multi-Field Form Dialog",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Native UIAlertController fields on iOS, Material 3 OutlinedTextFields elsewhere",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(8.dp))
            AdaptiveButton(
                onClick = {
                    formAccountName = ""
                    formPassword = ""
                    showFormDialog = true
                },
            ) {
                Text("Show Form Dialog")
            }

            if (currentPlatform.isIOS) {
                Spacer(modifier = Modifier.height(24.dp))

                Text(
                    text = "iOS Complex Alert Dialog",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(8.dp))
                AdaptiveButton(
                    onClick = { showComplexDialog = true },
                ) {
                    Text("Show Complex Dialog")
                }

                Spacer(modifier = Modifier.height(24.dp))

                Text(
                    text = "iOS ActionSheet Dialog",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(8.dp))
                AdaptiveButton(
                    onClick = { showActionSheetDialog = true },
                ) {
                    Text("Show ActionSheet")
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }


        if (showProgressDialog) {
            AdaptiveAlertDialog(
                onConfirm = {
                    showProgressDialog = false
                    dialogOutcome = "Progress dialog dismissed"
                },
                onDismiss = {
                    showProgressDialog = false
                    dialogOutcome = "Progress dialog dismissed"
                },
                confirmText = "Close",
                title = "Preparing preview",
                text = "Please wait…",
                materialText = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AdaptiveCircularProgressIndicator()
                        Text("Please wait…")
                    }
                },
            )
        }

        if (showSimpleDialog) {
            AdaptiveAlertDialog(
                onConfirm = {
                    showSimpleDialog = false
                    dialogOutcome = "Alert confirmed"
                },
                onDismiss = {
                    showSimpleDialog = false
                    dialogOutcome = "Alert dismissed"
                },
                confirmText = "Ok",
                dismissText = "Cancel",
                title = "Alert Dialog",
                text = "This is a native alert dialog from Nativra",
            )
        }

        if (showSingleButtonDialog) {
            AdaptiveAlertDialog(
                onConfirm = {
                    showSingleButtonDialog = false
                },
                onDismiss = {
                    showSingleButtonDialog = false
                },
                confirmText = "Got it",
                title = "Single Button",
                text = "This dialog only has a confirm button.",
            )
        }

        if (showTextFieldDialog) {
            AdaptiveAlertDialog(
                onConfirm = {
                    dialogOutcome = "Entered name: $textFieldValue"
                    showTextFieldDialog = false
                },
                onDismiss = {
                    dialogOutcome = "Text field dialog cancelled"
                    showTextFieldDialog = false
                },
                confirmText = "Confirm",
                dismissText = "Cancel",
                title = "Enter Name",
                text = "Please type a name to enable the confirm button.",
                confirmEnabled = textFieldValue.isNotBlank(),
                textFields = listOf(
                    AdaptiveAlertDialogTextField(
                        value = textFieldValue,
                        onValueChange = { textFieldValue = it },
                        placeholder = "Name",
                        label = "Name",
                    ),
                ),
            )
        }

        if (showFormDialog) {
            AdaptiveAlertDialog(
                onConfirm = {
                    dialogOutcome = "Saved account \"$formAccountName\" (${formPassword.length} chars)"
                    showFormDialog = false
                },
                onDismiss = {
                    dialogOutcome = "Form dialog cancelled"
                    showFormDialog = false
                },
                confirmText = "Save",
                dismissText = "Cancel",
                title = "Sign In",
                text = "Enter your account name and password.",
                confirmEnabled = formAccountName.isNotBlank() && formPassword.isNotBlank(),
                textFields = listOf(
                    AdaptiveAlertDialogTextField(
                        value = formAccountName,
                        onValueChange = { formAccountName = it },
                        placeholder = "Account name",
                        label = "Account name",
                        keyboardType = IosKeyboardType.EmailAddress,
                    ),
                    AdaptiveAlertDialogTextField(
                        value = formPassword,
                        onValueChange = { formPassword = it },
                        placeholder = "Password",
                        label = "Password",
                        isSecure = true,
                    ),
                ),
            )
        }

        val complexDialogIosProperties = rememberAlertDialogIosProperties(
            title = "Alert Dialog",
            text = "This is a native alert dialog from Nativra",
            animated = true,
            style = AlertDialogIosStyle.Alert,
            severity = AlertDialogIosSeverity.Critical,
            actions = listOf(
                AlertDialogIosAction(
                    title = "Ok",
                    style = AlertDialogIosActionStyle.Default,
                    onClick = {
                        showComplexDialog = false
                    }
                ),
                AlertDialogIosAction(
                    title = "Cancel",
                    style = AlertDialogIosActionStyle.Cancel,
                    enabled = false,
                    onClick = {
                        showComplexDialog = false
                    }
                ),
                AlertDialogIosAction(
                    title = "Remove",
                    style = AlertDialogIosActionStyle.Destructive,
                    onClick = {
                        showComplexDialog = false
                    }
                ),
            ),
            textFields = sampleAlertDialogInputFields()
        )

        if (showComplexDialog) {
            AdaptiveBasicAlertDialog(
                onDismissRequest = {
                    showComplexDialog = false
                },
                iosProperties = complexDialogIosProperties,
                materialContent = {
                    Button(
                        onClick = {
                            showComplexDialog = false
                        }
                    ) {
                        Text("Confirm")
                    }
                },
            )
        }

        val actionSheetDialogIosProperties = rememberAlertDialogIosProperties(
            title = "Alert Dialog",
            text = "This is a native alert dialog from Nativra",
            animated = true,
            style = AlertDialogIosStyle.ActionSheet,
            severity = AlertDialogIosSeverity.Default,
            actions = listOf(
                AlertDialogIosAction(
                    title = "Ok",
                    style = AlertDialogIosActionStyle.Default,
                    onClick = {
                        showActionSheetDialog = false
                    }
                ),
                AlertDialogIosAction(
                    title = "Cancel",
                    style = AlertDialogIosActionStyle.Cancel,
                    onClick = {
                        showActionSheetDialog = false
                    }
                ),
                AlertDialogIosAction(
                    title = "Remove",
                    style = AlertDialogIosActionStyle.Destructive,
                    enabled = false,
                    onClick = {
                        showActionSheetDialog = false
                    }
                ),
            ),
        )

        if (showActionSheetDialog) {
            AdaptiveBasicAlertDialog(
                onDismissRequest = {
                    showActionSheetDialog = false
                },
                iosProperties = actionSheetDialogIosProperties,
                materialContent = {
                    Button(
                        onClick = {
                            showActionSheetDialog = false
                        }
                    ) {
                        Text("Confirm")
                    }
                },
            )
        }
    }
}