package io.github.nativra.ui.dialog.uikit

/**
 * UIKit action titles/styles and field count/keyboard structure cannot be replaced in place on a
 * presented controller; placeholder and isSecure ARE updated in place to preserve typed input.
 */
internal fun AlertDialogIosProperties.structure(): List<Any> = listOf(
    style,
    severity,
    actions.map { it.title to it.style },
    textFields.map { it.keyboardType },
)
