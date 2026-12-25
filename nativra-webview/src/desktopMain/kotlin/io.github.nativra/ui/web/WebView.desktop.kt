// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.web

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import javafx.application.Platform
import javafx.beans.value.ChangeListener
import javafx.concurrent.Worker
import javafx.embed.swing.JFXPanel
import javafx.scene.Scene
import javafx.scene.web.WebView
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import java.awt.GraphicsEnvironment
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Check before rendering on a host which may omit the explicitly required JavaFX runtime. */
fun isDesktopWebViewAvailable(): Boolean = !GraphicsEnvironment.isHeadless() && runCatching {
    listOf("javafx.scene.web.WebView", "javafx.embed.swing.JFXPanel").forEach {
        Class.forName(it, false, WebViewState::class.java.classLoader)
    }
}.isSuccess

/**
 * The host supplies matching JavaFX 21 runtime modules/classifiers. JavaFX startup is deferred to
 * the next AWT event, outside composition, and the toolkit is shared across windows. The host must
 * not call Platform.exit() while a WebView is mounted. A new state owns a new native view.
 */
@Composable
actual fun WebView(
    state: WebViewState,
    modifier: Modifier,
    captureBackPresses: Boolean,
    navigator: WebViewNavigator,
    onCreated: () -> Unit,
    onDispose: () -> Unit,
) {
    check(isDesktopWebViewAvailable()) {
        "Desktop WebView needs a graphical session and matching JavaFX 21 base/graphics/controls/" +
            "media/web/swing runtime modules for this host. See docs/development/NATIVE.md."
    }
    key(state) {
        val currentCreated by rememberUpdatedState(onCreated)
        val currentDisposed by rememberUpdatedState(onDispose)
        val currentNavigator by rememberUpdatedState(navigator)
        var panel by remember { mutableStateOf<JFXPanel?>(null) }
        // In particular, do not cold-initialize JFXPanel inside remember/composition (NATIVE-018).
        LaunchedEffect(state) { panel = createPanelOutsideComposition() }
        panel?.let { nativePanel ->
            val owner = remember(state, nativePanel) {
                DesktopWebViewOwner(state, nativePanel, { currentNavigator }, { currentCreated() }, { currentDisposed() })
            }
            DisposableEffect(owner) {
                owner.create()
                onDispose { owner.dispose() }
            }
            LaunchedEffect(owner, navigator) {
                owner.updateHistory()
                navigator.consumeNavigationEvents { owner.navigate(it) }
            }
            LaunchedEffect(owner, state) {
                snapshotFlow { state.content }.collect { owner.load(it) }
            }
            // JFXPanel.addNotify initializes NodeHelper on the EDT under the AWT tree lock.
            // Wait for the FX thread to create the Scene and finish Node initialization
            // before Swing can attach the panel and race the reciprocal class initializers.
            if (state.webView != null && state.owner === owner) {
                SwingPanel(factory = { nativePanel }, modifier = modifier)
            }
        }
    }
}

// The first JFXPanel can pump a secondary AWT loop while JavaFX starts. Keep
// another mount from constructing a panel on that loop, even on the same EDT.
private val desktopPanelInitialization = Mutex()

internal suspend fun createPanelOutsideComposition(
    initialize: () -> JFXPanel = { JFXPanel().also { Platform.setImplicitExit(false) } },
): JFXPanel {
    desktopPanelInitialization.lock()
    return suspendCancellableCoroutine { continuation ->
        try {
            SwingUtilities.invokeLater {
                try {
                    if (!continuation.isActive) return@invokeLater
                    val panel = try {
                        initialize()
                    } catch (error: Throwable) {
                        continuation.resumeWithException(IllegalStateException(
                            "Could not initialize the JavaFX WebView toolkit. Check the graphical session and " +
                                "matching JavaFX 21 runtime modules and native libraries for this host.",
                            error,
                        ))
                        return@invokeLater
                    }
                    // No native WebView/Scene exists yet, so cancellation here cannot retain a page.
                    continuation.resume(panel)
                } finally {
                    // Cancellation must not release this permit while the EDT is still inside JavaFX.
                    desktopPanelInitialization.unlock()
                }
            }
        } catch (error: Throwable) {
            desktopPanelInitialization.unlock()
            continuation.resumeWithException(error)
        }
    }
}

internal suspend fun <T> onFxThread(action: () -> T): T = suspendCancellableCoroutine { continuation ->
    Platform.runLater {
        if (!continuation.isActive) return@runLater
        val result = runCatching(action)
        result.fold({ continuation.resume(it) }, { continuation.resumeWithException(it) })
    }
}

/** Distinguishes an unavailable native owner from an actual JavaScript/native evaluator failure. */
private class DetachedDesktopWebViewException : IllegalStateException("WebView is not attached")

/** Published only at a completed UI notification, never while a settings batch is in progress. */
internal data class DesktopWebSettingsSnapshot(val javaScriptEnabled: Boolean, val customUserAgent: String?)

// The native data URL contains the caller's complete inline document. Keep it native-only,
// including when WebHistory returns to it without another declarative load.
private fun String?.isDesktopInlineLocation(): Boolean = this?.startsWith("data:", ignoreCase = true) == true
private fun String?.publicDesktopLocation(): String? = this?.takeIf { it.isNotBlank() && !it.isDesktopInlineLocation() }

/** One native view, its listeners and queued work have exactly one disposable owner. */
internal class DesktopWebViewOwner(
    private val state: WebViewState,
    private val panel: JFXPanel,
    private val navigator: () -> WebViewNavigator,
    private val onCreated: () -> Unit,
    private val onDispose: () -> Unit,
) {
    private val disposed = AtomicBoolean(false)
    private val settingsQueued = AtomicBoolean(false)
    private var native: WebView? = null // FX-thread confined
    private var defaultUserAgent: String? = null
    private var workerListener: ChangeListener<Worker.State>? = null
    private var progressListener: ChangeListener<Number>? = null
    private var titleListener: ChangeListener<String>? = null
    private var inlineRequest = false // FX-confined; no copy of the document/data URL is retained here.
    // FX-confined completed native applications, exposed internally for real-queue regression tests.
    internal var settingsApplicationCount = 0
        private set

    fun create() {
        Platform.runLater { createNow() }
    }

    /** Separate only so real-FX tests can observe failures without an uncaught event-loop error. */
    fun createNow() {
        check(Platform.isFxApplicationThread()) { "WebView creation must run on JavaFX Main" }
        if (disposed.get()) return
        check(state.webView == null) { "A WebViewState may own only one mounted WebView" }
        try {
            val view = WebView()
            val engine = view.engine
            native = view
            defaultUserAgent = engine.userAgent
            applySettingsNow(view)
            workerListener = ChangeListener { _, _, status ->
                if (disposed.get() || state.webView !== view) return@ChangeListener
                when (status) {
                    // JavaFX publishes the newly started URL before SCHEDULED. Keeping the
                    // previous requestedUrl here incorrectly attributes native link/history
                    // navigations to the preceding page. Redirects may later change final URL.
                    Worker.State.SCHEDULED -> {
                        inlineRequest = engine.location.isDesktopInlineLocation()
                        state.beginRequest(engine.location.publicDesktopLocation())
                    }
                    Worker.State.RUNNING -> state.loadingState = LoadingState.Loading(0f)
                    Worker.State.SUCCEEDED -> {
                        state.loadingState = LoadingState.Finished
                        state.pageTitle = engine.title
                        inlineRequest = engine.location.isDesktopInlineLocation()
                        state.lastLoadedUrl = engine.location.publicDesktopLocation()
                        if (inlineRequest) state.requestedUrl = null
                        updateHistoryNow(view)
                    }
                    Worker.State.FAILED -> {
                        state.loadingState = LoadingState.Finished
                        val inline = inlineRequest || engine.location.isDesktopInlineLocation()
                        if (inline) { state.requestedUrl = null; state.lastLoadedUrl = null }
                        // Native failure messages can contain the complete data URL. Never publish
                        // that inline source through the library's request/error diagnostics.
                        state.errorsForCurrentRequest = listOf(WebViewError(-1,
                            if (inline) "Inline HTML load failed" else engine.loadWorker.exception?.message ?: "Page load failed"))
                    }
                    Worker.State.CANCELLED -> state.loadingState = LoadingState.Finished
                    else -> Unit
                }
            }
            progressListener = ChangeListener { _, _, progress ->
                if (!disposed.get() && state.webView === view && state.loadingState is LoadingState.Loading) {
                    state.loadingState = LoadingState.Loading(progress.toFloat().coerceIn(0f, 1f))
                }
            }
            titleListener = ChangeListener { _, _, title ->
                if (!disposed.get() && state.webView === view) state.pageTitle = title
            }
            engine.loadWorker.stateProperty().addListener(workerListener)
            engine.loadWorker.progressProperty().addListener(progressListener)
            engine.titleProperty().addListener(titleListener)
            panel.scene = Scene(view)
            state.owner = this
            state.webView = view
            // State and library-owned listeners/settings are installed before customization.
            onCreated()
        } catch (error: Throwable) {
            disposed.set(true)
            // DisposableEffect may not yet have registered or onCreated may have thrown. Release
            // everything allocated so far without reporting a successfully-created lifecycle.
            releaseNow(error, notifyDisposal = false)
            throw error
        }
    }

    fun dispose() {
        if (!disposed.compareAndSet(false, true)) return
        Platform.runLater { releaseNow() }
    }

    private fun releaseNow(primary: Throwable? = null, notifyDisposal: Boolean = true) {
        val view = native
        if (view == null) { primary?.let { throw it }; return }
        val ownsState = state.webView === view
        runWebViewCleanup(primary,
            { if (notifyDisposal) onDispose() },
            { workerListener?.let { view.engine.loadWorker.stateProperty().removeListener(it) } },
            { progressListener?.let { view.engine.loadWorker.progressProperty().removeListener(it) } },
            { titleListener?.let { view.engine.titleProperty().removeListener(it) } },
            { view.engine.loadWorker.cancel() },
            { view.engine.load(null) }, // Release document/media, even if a prior cleanup stage fails.
            { panel.scene = null },
            {
                native = null
                workerListener = null
                progressListener = null
                titleListener = null
            },
            {
                if (state.webView === view) {
                    state.webView = null
                    state.owner = null
                    state.loadingState = LoadingState.Finished
                }
            },
            { if (ownsState) navigator().canGoBack = false },
            { if (ownsState) navigator().canGoForward = false },
        )
    }

    fun settingsChanged() {
        if (disposed.get() || !settingsQueued.compareAndSet(false, true)) return
        Platform.runLater {
            settingsQueued.set(false)
            if (!disposed.get()) native?.let(::applySettingsNow)
        }
    }

    private fun applySettingsNow(view: WebView) {
        val settings = state.desktopSettingsSnapshot.get()
        view.engine.isJavaScriptEnabled = settings.javaScriptEnabled
        view.engine.userAgent = settings.customUserAgent ?: defaultUserAgent
        settingsApplicationCount++
    }

    suspend fun updateHistory() = onFxThread { native?.takeUnless { disposed.get() }?.let(::updateHistoryNow) }

    private fun updateHistoryNow(view: WebView) {
        navigator().canGoBack = view.engine.history.currentIndex > 0
        navigator().canGoForward = view.engine.history.currentIndex < view.engine.history.entries.size - 1
    }

    suspend fun load(content: WebContent) = onFxThread {
        val view = native?.takeUnless { disposed.get() } ?: return@onFxThread
        loadNow(view, content)
    }

    private fun loadNow(view: WebView, content: WebContent) {
        if (!state.acceptContent(content, WebContentPlatform.Desktop)) return
        inlineRequest = content is WebContent.Data || (content as? WebContent.Url)?.url.isDesktopInlineLocation()
        try {
            when (content) {
                is WebContent.Url -> view.engine.load(content.url)
                // Feed exact UTF-8 bytes over an ASCII-only URL. JavaFX21 loadContent corrupts
                // supplementary characters at document ingress on the observed Linux runtime.
                // No HTML rewrite/base URL/history emulation or modified native bridge is used.
                is WebContent.Data -> view.engine.load("data:text/html;charset=utf-8;base64," +
                    Base64.getEncoder().encodeToString(content.data.toByteArray(Charsets.UTF_8)))
                WebContent.NavigatorOnly -> Unit
            }
        } catch (error: Exception) {
            state.errorsForCurrentRequest = listOf(WebViewError(-1,
                if (inlineRequest) "Inline HTML load failed" else error.message ?: "Invalid WebView content"))
            state.loadingState = LoadingState.Finished
        }
    }

    suspend fun navigate(event: WebViewNavigator.NavigationEvent) = onFxThread {
        val view = native?.takeUnless { disposed.get() } ?: return@onFxThread
        val engine = view.engine
        val content = event.contentOrNull()
        if (content != null) loadNow(view, content) else when (event) {
            WebViewNavigator.NavigationEvent.Back -> if (engine.history.currentIndex > 0) engine.history.go(-1)
            WebViewNavigator.NavigationEvent.Forward -> if (engine.history.currentIndex < engine.history.entries.size - 1) engine.history.go(1)
            WebViewNavigator.NavigationEvent.Reload -> engine.reload()
            WebViewNavigator.NavigationEvent.StopLoading -> engine.loadWorker.cancel() // Never enqueue another command.
            else -> Unit
        }
    }

    fun evaluate(script: String, callback: (Result<Any?>) -> Unit) {
        Platform.runLater {
            val view = native?.takeUnless { disposed.get() }
            val result = when {
                view == null -> Result.failure(DetachedDesktopWebViewException())
                !view.engine.isJavaScriptEnabled || !state.desktopSettingsSnapshot.get().javaScriptEnabled ->
                    Result.failure(JavaScriptDisabledDesktopWebViewException())
                else -> runCatching { view.engine.executeScript(script) }
            }
            callback(result) // Deliberately outside the platform try/catch.
        }
    }
}

private class JavaScriptDisabledDesktopWebViewException : IllegalStateException("JavaScript is disabled")

@Stable
actual class WebViewState actual constructor(webContent: WebContent) {
    internal actual var isCurrentRequestRejected by mutableStateOf(false)

    actual var requestedUrl: String? by mutableStateOf(null)
        internal set
    actual var lastLoadedUrl: String? by mutableStateOf(null)
        internal set
    actual var content: WebContent by mutableStateOf(webContent)
    actual var loadingState: LoadingState by mutableStateOf(LoadingState.Initializing)
        internal set
    actual val isLoading: Boolean get() = loadingState !is LoadingState.Finished
    actual var pageTitle: String? by mutableStateOf(null)
        internal set
    actual val settings: WebSettings = WebSettings { publishDesktopSettings() }
    // Keep pre-mount notifications too: an FX owner may not yet exist when the UI changes settings.
    internal val desktopSettingsSnapshot = AtomicReference(captureDesktopSettings())
    actual val cookieManager: CookieManager = CookieManager()
    actual var errorsForCurrentRequest: List<WebViewError> by mutableStateOf(emptyList())
        internal set
    actual fun evaluateJavascript(script: String, callback: ((String?) -> Unit)?) {
        val current = owner
        if (current == null) callback?.invoke(null)
        else current.evaluate(script) { callback?.invoke(it.getOrNull()?.toString()) }
    }
    // Snapshot state deliberately retains predecessor records. Storing the native view there
    // keeps the last disposed WebEngine/document alive when callers retain this state. Observe
    // only an invalidation token; the owned handle is always current, never snapshot-historical.
    private val attachedWebView = AtomicReference<WebView?>(null)
    private var attachmentVersion by mutableLongStateOf(0L)
    var webView: WebView?
        get() {
            attachmentVersion // Register Compose reads without retaining native predecessors.
            return attachedWebView.get()
        }
        internal set(value) {
            if (attachedWebView.getAndSet(value) !== value) attachmentVersion++
        }
    @Volatile internal var owner: DesktopWebViewOwner? = null

    private fun captureDesktopSettings() = DesktopWebSettingsSnapshot(
        settings.javaScriptEnabled, settings.desktopSettings.customUserAgent,
    )

    /** All settings writers are UI-confined; only this immutable pair crosses to JavaFX. */
    private fun publishDesktopSettings() {
        desktopSettingsSnapshot.set(captureDesktopSettings())
        owner?.settingsChanged()
    }
}

actual fun WebViewState.evaluateJavascriptResult(script: String, callback: (JavascriptResult) -> Unit) {
    val current = owner
    if (current == null) {
        callback(JavascriptResult.Unavailable("WebView is not attached"))
    } else if (!desktopSettingsSnapshot.get().javaScriptEnabled) {
        callback(JavascriptResult.Unavailable("JavaScript is disabled"))
    } else {
        current.evaluate(javascriptResultScript(script)) { result ->
            callback(result.fold(
                { decodeJavascriptResult(it as? String) },
                {
                    when (it) {
                        is DetachedDesktopWebViewException -> JavascriptResult.Unavailable("WebView is not attached")
                        is JavaScriptDisabledDesktopWebViewException -> JavascriptResult.Unavailable("JavaScript is disabled")
                        else -> JavascriptResult.Error(it.message ?: "Script evaluation failed")
                    }
                },
            ))
        }
    }
}

actual val WebStateSaver: Saver<WebViewState, Any> = urlReloadWebStateSaver(WebContentPlatform.Desktop)
