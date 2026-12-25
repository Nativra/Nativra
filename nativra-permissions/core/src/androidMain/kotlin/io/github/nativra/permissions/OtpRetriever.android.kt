package io.github.nativra.permissions

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/** The Android Autofill Framework hint for a field that accepts a complete SMS OTP. */
const val AUTOFILL_HINT_SMS_OTP = "smsOTPCode"

fun View.enableSmsOtpAutofill() {
    if (Build.VERSION.SDK_INT >= 26) setAutofillHints(AUTOFILL_HINT_SMS_OTP)
}

sealed interface AndroidSmsUserConsentStartResult {
    data object Started : AndroidSmsUserConsentStartResult
    data object Unavailable : AndroidSmsUserConsentStartResult
    data class Failed(val cause: Throwable? = null) : AndroidSmsUserConsentStartResult
}

/**
 * Adapter for hosts that already include the Play Services SMS User Consent client.
 * Call getClient(context).startSmsUserConsent(senderAddress) and report the outcome.
 * Report [AndroidSmsUserConsentStartResult.Unavailable] when the client or service is unavailable.
 */
fun interface AndroidSmsUserConsentStarter {
    fun start(
        context: Context,
        senderAddress: String?,
        onStarted: (AndroidSmsUserConsentStartResult) -> Unit,
    )
}

val LocalAndroidSmsUserConsentStarter = staticCompositionLocalOf<AndroidSmsUserConsentStarter?> { null }

@Composable
actual fun rememberOtpRetrieverLauncher(onResult: (OtpRetrievalResult) -> Unit): OtpRetrieverLauncher {
    val context = LocalContext.current.applicationContext
    val starter by rememberUpdatedState(LocalAndroidSmsUserConsentStarter.current)
    val callback by rememberUpdatedState(onResult)
    val consentPending = rememberSaveable { mutableStateOf(false) }
    val owner = remember(context) {
        AndroidOtpRetrieverLauncher(context, consentPending, { starter }) { callback(it) }
    }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        owner.onConsentResult(result.resultCode, result.data)
    }
    DisposableEffect(owner, consent) {
        owner.launchConsent = { consent.launch(it) }
        onDispose { owner.launchConsent = null }
    }
    DisposableEffect(owner) {
        onDispose { owner.dispose() }
    }
    return owner
}

internal const val SMS_RETRIEVED_ACTION = "com.google.android.gms.auth.api.phone.SMS_RETRIEVED"
internal const val SMS_RETRIEVER_SEND_PERMISSION = "com.google.android.gms.auth.api.phone.permission.SEND"
internal const val SMS_CONSENT_INTENT = "com.google.android.gms.auth.api.phone.EXTRA_CONSENT_INTENT"
internal const val SMS_CONSENT_MESSAGE = "com.google.android.gms.auth.api.phone.EXTRA_SMS_MESSAGE"

internal class AndroidOtpRetrieverLauncher(
    private val context: Context,
    private val consentPending: MutableState<Boolean>,
    private val getStarter: () -> AndroidSmsUserConsentStarter?,
    private val onResult: (OtpRetrievalResult) -> Unit,
) : OtpRetrieverLauncher {
    private class Session(val request: OtpRetrievalRequest) {
        var stopListening: (() -> Unit)? = null
        var timeout: Runnable? = null
    }

    internal var launchConsent: ((Intent) -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private var active: Session? = null
    private var disposed = false

    override val capabilities: OtpCapabilities
        get() = OtpCapabilities(getStarter() != null, OtpAutofill.AndroidSmsOtpHint)

    override fun launch(request: OtpRetrievalRequest) {
        if (disposed || consentPending.value || active != null) return
        val starter = getStarter()
        if (starter == null) {
            onResult(unavailableResult())
            return
        }
        val session = Session(request)
        active = session
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == SMS_RETRIEVED_ACTION && active === session && !consentPending.value) {
                    onSmsRetrieved(session, intent)
                }
            }
        }
        val timeout = Runnable { finish(session, OtpRetrievalResult.TimedOut) }
        try {
            ContextCompat.registerReceiver(
                context, receiver, IntentFilter(SMS_RETRIEVED_ACTION),
                SMS_RETRIEVER_SEND_PERMISSION, main, ContextCompat.RECEIVER_EXPORTED,
            )
            session.stopListening = { context.unregisterReceiver(receiver) }
            session.timeout = timeout
            main.postDelayed(timeout, request.timeoutMillis.toLong())
            starter.start(context, request.senderAddress) { outcome ->
                main.post {
                    if (!consentPending.value) {
                        when (outcome) {
                            AndroidSmsUserConsentStartResult.Started -> Unit
                            AndroidSmsUserConsentStartResult.Unavailable -> finish(session, unavailableResult())
                            is AndroidSmsUserConsentStartResult.Failed -> finish(
                                session, OtpRetrievalResult.Error("Could not start SMS User Consent", outcome.cause),
                            )
                        }
                    }
                }
            }
        } catch (failure: Exception) {
            finish(session, OtpRetrievalResult.Error("Could not start SMS User Consent", failure))
        }
    }

    private fun onSmsRetrieved(session: Session, intent: Intent) {
        val consentIntent = try {
            intent.readConsentIntent()
        } catch (failure: RuntimeException) {
            finish(session, OtpRetrievalResult.Error("Could not read the SMS consent request", failure))
            return
        }
        // Play Services sends a consent intent on success and a status-only broadcast on timeout.
        if (consentIntent == null) {
            finish(session, OtpRetrievalResult.TimedOut)
            return
        }
        stopListening(session)
        try {
            val launch = checkNotNull(launchConsent) { "No activity can present SMS consent" }
            consentPending.value = true
            launch(consentIntent)
        } catch (failure: Exception) {
            if (active !== session) throw failure
            consentPending.value = false
            finish(session, OtpRetrievalResult.Error("Could not open the SMS consent prompt", failure))
        }
    }

    internal fun onConsentResult(resultCode: Int, data: Intent?) {
        if (!consentPending.value) return
        consentPending.value = false
        val session = active ?: return
        val result = when (resultCode) {
            Activity.RESULT_CANCELED -> OtpRetrievalResult.Cancelled
            Activity.RESULT_OK -> try {
                val message = data?.getStringExtra(SMS_CONSENT_MESSAGE)
                if (message == null) OtpRetrievalResult.Error("SMS consent returned no message")
                else parseOtpResult(session.request.parser, message, session.request.senderAddress)
            } catch (failure: RuntimeException) {
                OtpRetrievalResult.Error("Could not read the SMS consent result", failure)
            }
            else -> OtpRetrievalResult.Error("SMS consent returned an unexpected activity result")
        }
        finish(session, result)
    }

    override fun cancel() {
        active?.let { finish(it, OtpRetrievalResult.Cancelled) }
    }

    private fun finish(session: Session, result: OtpRetrievalResult) {
        if (active !== session) return
        active = null
        release(session)
        onResult(result)
    }

    private fun stopListening(session: Session) {
        session.stopListening?.invoke()
        session.stopListening = null
    }

    private fun release(session: Session) {
        stopListening(session)
        session.timeout?.let(main::removeCallbacks)
        session.timeout = null
    }

    internal fun dispose() {
        disposed = true
        launchConsent = null
        val session = active ?: return
        active = null
        release(session)
    }

    private fun unavailableResult() = OtpRetrievalResult.Unsupported("Google Play Services SMS User Consent is unavailable")
}

@Suppress("DEPRECATION")
private fun Intent.readConsentIntent(): Intent? =
    if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(SMS_CONSENT_INTENT, Intent::class.java)
    else getParcelableExtra<Intent>(SMS_CONSENT_INTENT)
