package io.github.nativra.sample.webwasm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.ComposeViewport
import io.github.nativra.sample.App
import io.github.nativra.sample.probe.startWebVerificationProbe

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    if (startWebVerificationProbe()) return

    ComposeViewport("composeApp", configure = { isA11YEnabled = true }) {
        Box(
            modifier = Modifier.fillMaxSize(),
        ) {
            App()
        }
    }
}
