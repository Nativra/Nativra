package io.github.nativra.ui.dialog

import androidx.compose.runtime.Immutable
import io.github.nativra.ui.uikit.IosKeyboardType

/**
 * Describes a text input field inside a cross-platform form [AdaptiveAlertDialog].
 *
 * On iOS, each field is rendered as a native `UITextField` via
 * `UIAlertController.addTextFieldWithConfigurationHandler`.
 * On Android, Desktop, and Web, each field is rendered as a Material 3 `OutlinedTextField`.
 *
 * @param value Current text value of the field. On iOS this seeds `initialValue` when the
 * native controller is created and syncs when the field is not actively focused.
 * @param onValueChange Invoked whenever the user edits the field text.
 * @param placeholder Placeholder hint displayed when the field is empty.
 * @param label Optional label displayed on Material `OutlinedTextField`s; falls back to
 * [placeholder] on iOS when [placeholder] is blank.
 * @param keyboardType Keyboard type mapped to `UIKeyboardType` on iOS and `KeyboardType` on Material.
 * @param isSecure Whether the field masks input (e.g., passwords or PINs).
 * @param supportingText Optional helper or validation text shown below the field on Material.
 * @param isError Whether the field is currently in an error state on Material.
 */
@Immutable
data class AdaptiveAlertDialogTextField(
    val value: String,
    val onValueChange: (String) -> Unit,
    val placeholder: String = "",
    val label: String? = null,
    val keyboardType: IosKeyboardType = IosKeyboardType.Default,
    val isSecure: Boolean = false,
    val supportingText: String? = null,
    val isError: Boolean = false,
)
