package io.github.nativra.sample.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.nativra.permissions.ContactPickerResult
import io.github.nativra.permissions.OtpAutofill
import io.github.nativra.permissions.OtpCodeParser
import io.github.nativra.permissions.OtpRetrievalRequest
import io.github.nativra.permissions.OtpRetrievalResult
import io.github.nativra.permissions.rememberContactPickerLauncher
import io.github.nativra.permissions.rememberOtpRetrieverLauncher
import io.github.nativra.sample.components.SampleScreenScaffold

@Composable
internal fun ContactsOtpScreen(navigateBack: () -> Unit) {
    var contactStatus by remember { mutableStateOf("No result yet") }
    var otpStatus by remember { mutableStateOf("No result yet") }
    var pickingContact by remember { mutableStateOf(false) }
    var retrievingOtp by remember { mutableStateOf(false) }
    var sampleSms by remember { mutableStateOf("Your verification code is 123456.") }
    val parser = remember { OtpCodeParser() }

    val contactPicker = rememberContactPickerLauncher { result ->
        pickingContact = false
        contactStatus = when (result) {
            is ContactPickerResult.Success -> with(result.contact) {
                "Success — ${displayName ?: "Unnamed contact"} (${phoneNumbers.size} phone, ${emails.size} email)"
            }
            ContactPickerResult.Cancelled -> "Cancelled"
            is ContactPickerResult.Unsupported -> "Unsupported — ${result.reason}"
            is ContactPickerResult.Error -> "Error — ${result.message}"
        }
    }
    val otpRetriever = rememberOtpRetrieverLauncher { result ->
        retrievingOtp = false
        otpStatus = when (result) {
            is OtpRetrievalResult.Success -> "Success — code ${result.code}"
            OtpRetrievalResult.Cancelled -> "Cancelled"
            OtpRetrievalResult.TimedOut -> "Timed out"
            is OtpRetrievalResult.Unsupported -> "Unsupported — ${result.reason}"
            is OtpRetrievalResult.Error -> "Error — ${result.message}"
        }
    }
    val contactCapabilities = contactPicker.capabilities
    val otpCapabilities = otpRetriever.capabilities
    val parsedCode = remember(sampleSms, parser) { parser.parse(sampleSms) }

    SampleScreenScaffold(title = "Contacts Picker & OTP", navigateBack = navigateBack) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Contact picker", style = MaterialTheme.typography.titleMedium)
            Text(
                "Can pick contact: ${contactCapabilities.canPickContact}\n" +
                    "Browser contact picker available: ${contactCapabilities.browserContactPickerAvailable}",
                modifier = Modifier.testTag("contacts-otp.contact-capabilities"),
            )
            Button(
                onClick = {
                    pickingContact = true
                    contactStatus = "Waiting for contact selection"
                    try {
                        contactPicker.launch()
                    } catch (error: Exception) {
                        pickingContact = false
                        contactStatus = "Failed: ${error.message ?: "Unable to launch picker"}"
                    }
                },
                enabled = !pickingContact,
            ) { Text("Pick one contact") }
            Text("Contact result: $contactStatus", modifier = Modifier.testTag("contacts-otp.contact-result"))

            Text("One-time code", style = MaterialTheme.typography.titleMedium)
            Text(
                "Can retrieve SMS: ${otpCapabilities.canRetrieveSms}\nAutofill: ${formatOtpAutofill(otpCapabilities.autofill)}",
                modifier = Modifier.testTag("contacts-otp.otp-capabilities"),
            )
            Button(
                onClick = {
                    retrievingOtp = true
                    otpStatus = "Waiting for an SMS"
                    try {
                        otpRetriever.launch(OtpRetrievalRequest(parser = parser))
                    } catch (error: Exception) {
                        retrievingOtp = false
                        otpStatus = "Failed: ${error.message ?: "Unable to start OTP retrieval"}"
                    }
                },
                enabled = !retrievingOtp,
            ) { Text("Start OTP retrieval") }
            if (retrievingOtp) {
                OutlinedButton(onClick = otpRetriever::cancel) { Text("Cancel OTP retrieval") }
            }
            Text("OTP result: $otpStatus", modifier = Modifier.testTag("contacts-otp.otp-result"))
            OutlinedTextField(
                value = sampleSms,
                onValueChange = { sampleSms = it },
                label = { Text("Sample SMS") },
                modifier = Modifier.fillMaxWidth().testTag("contacts-otp.sample-sms"),
            )
            Text(
                "Parsed code: ${parsedCode ?: "No matching code"}",
                modifier = Modifier.testTag("contacts-otp.parsed-code"),
            )
        }
    }
}

private fun formatOtpAutofill(autofill: OtpAutofill): String = when (autofill) {
    OtpAutofill.None -> "None"
    OtpAutofill.AndroidSmsOtpHint -> "Android SMS OTP hint"
    OtpAutofill.IosKeyboardOneTimeCode -> "iOS keyboard one-time code"
    OtpAutofill.WebOneTimeCodeAutocomplete -> "Web one-time code autocomplete"
}
