// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.nativra.ui.web

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import platform.UIKit.UIScreen
import platform.UIKit.UISemanticContentAttributeForceLeftToRight
import platform.UIKit.UISemanticContentAttributeForceRightToLeft
import io.github.nativra.ui.web.helper.NSKeyValueObservingProtocol
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.objcPtr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.Foundation.NSHashTable
import platform.Foundation.NSKeyValueObservingOptionNew
import platform.Foundation.NSPointerFunctionsObjectPointerPersonality
import platform.Foundation.NSPointerFunctionsWeakMemory
import platform.Foundation.NSURL
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSError
import platform.Foundation.addObserver
import platform.Foundation.allHTTPHeaderFields
import platform.Foundation.removeObserver
import platform.WebKit.*
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.Foundation.NSThread
import platform.Foundation.setValue
import platform.CoreGraphics.CGRectMake
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.WeakReference

/**
 * A wrapper around WKWebView to provide a basic WebView composable for iOS.
 *
 * If you require more customisation you are most likely better rolling your own and using this
 * wrapper as an example.
 *
 * @param state The webview state holder where the Uri to load is defined.
 * @param modifier A compose modifier
 * @param captureBackPresses Set to true to have this Composable capture back presses and navigate
 * the WebView back. On iOS this controls the back/forward navigation swipe gesture.
 * @param navigator An optional navigator object that can be used to control the WebView's
 * navigation from outside the composable.
 * @param onCreated Called when the WebView is first created. The underlying WKWebView can be
 * accessed via [WebViewState.webView] for additional configuration. On supported iOS
 * versions, assign a custom `UIDelegate` during this callback so the library can forward
 * its UI callbacks while retaining `mediaCapturePermissionPolicy` enforcement.
 * @param onDispose Called when the WebView is destroyed.
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalComposeUiApi::class)
@Composable
actual fun WebView(
    state: WebViewState,
    modifier: Modifier,
    captureBackPresses: Boolean,
    navigator: WebViewNavigator,
    onCreated: () -> Unit,
    onDispose: () -> Unit,
) {
    key(state) {
        val layoutDirection = LocalLayoutDirection.current
        val currentCreated by rememberUpdatedState(onCreated)
        val currentDisposed by rememberUpdatedState(onDispose)
        val webView = state.webView
        SideEffect {
            state.navigator = navigator
            state.captureBackPresses = captureBackPresses
        }
        webView?.let { view ->
            LaunchedEffect(view, navigator) { navigator.handleNavigationEvents(view, state) }
            LaunchedEffect(view, state) {
                snapshotFlow { state.content }.collect { content ->
                    if (hasSameNativeWebView(state.webView, view)) loadIosContent(view, state, content)
                }
            }
        }
        UIKitView(
            factory = {
                check(state.webView == null) { "A WebViewState may own only one mounted WKWebView" }
                val configuration = WKWebViewConfiguration().apply {
                    allowsInlineMediaPlayback = state.settings.iosSettings.allowsInlineMediaPlayback
                    preferences.javaScriptEnabled = state.settings.javaScriptEnabled
                    defaultWebpagePreferences.allowsContentJavaScript = state.settings.javaScriptEnabled
                    preferences.javaScriptCanOpenWindowsAutomatically = state.settings.javaScriptCanOpenWindowsAutomatically
                }
                val view = WKWebView(frame = UIScreen.mainScreen.bounds, configuration = configuration)
                try {
                    view.setUserInteractionEnabled(true)
                    state.captureBackPresses = captureBackPresses
                    view.applySettings(state.settings, captureBackPresses)
                    state.navigator = navigator
                    state.webView = view
                    state.initialAllowsInlineMediaPlayback = state.settings.iosSettings.allowsInlineMediaPlayback
                    view.navigationDelegate = state
                    if (supportsIosMediaCapturePermissions()) {
                        // WKWebView holds its UI delegate weakly.
                        state.nativeUiDelegate = IosMediaCaptureUiDelegate(state)
                        view.UIDelegate = state.nativeUiDelegate
                    }
                    // Retain the observer before registering any key, including partial failures.
                    state.nativeObserver = WKWebViewObserver(state)
                    state.nativeObserver?.startObserving(view)
                    currentCreated()
                    state.nativeUiDelegate?.let { installed ->
                        val custom = view.UIDelegate
                        if (custom?.objcPtr() != installed.objcPtr()) {
                            val wrapper = if (custom == null) installed else IosMediaCaptureUiDelegate(state, custom)
                            state.nativeUiDelegate = wrapper
                            view.UIDelegate = wrapper
                        }
                    }
                    view
                } catch (error: Throwable) {
                    runWebViewCleanup(error, { releaseIosWebView(state, view) {} })
                    throw error
                }
            },
            update = { view ->
                state.captureBackPresses = captureBackPresses
                state.navigator = navigator
                view.applySettings(state.settings, captureBackPresses)
                view.semanticContentAttribute = when (layoutDirection) {
                    LayoutDirection.Rtl -> UISemanticContentAttributeForceRightToLeft
                    else -> UISemanticContentAttributeForceLeftToRight
                }
            },
            properties = UIKitInteropProperties(interactionMode = UIKitInteropInteractionMode.NonCooperative),
            onRelease = { view -> releaseIosWebView(state, view) { currentDisposed() } },
            modifier = modifier,
        )
    }
}

private fun releaseIosWebView(state: WebViewState, view: WKWebView, onDispose: () -> Unit) {
    val owned = hasSameNativeWebView(state.webView, view)
    val observer = state.nativeObserver?.takeIf { owned }
    val installedUiDelegate = state.nativeUiDelegate?.takeIf { owned }
    runWebViewCleanup(null,
        onDispose,
        { observer?.stopObserving(view) },
        { view.navigationDelegate = null },
        {
            if (installedUiDelegate != null && view.UIDelegate?.objcPtr() == installedUiDelegate.objcPtr()) {
                view.UIDelegate = null
            }
        },
        { view.stopLoading() },
        // UIKitView removes its grouping wrapper, not this child. A caller retaining
        // the native view or wrapper must not keep the released child attached until GC.
        // onRelease guarantees that this instance will never be reused by Compose.
        { view.removeFromSuperview() },
        {
            if (hasSameNativeWebView(state.webView, view)) {
                state.clearIosRequestMetadata()
                state.nativeObserver = null
                state.nativeUiDelegate = null
                state.webView = null
                state.navigator = null
                state.loadingState = LoadingState.Finished
            }
        },
    )
}

internal fun runOnIosMain(action: () -> Unit) {
    if (NSThread.isMainThread) action() else dispatch_async(dispatch_get_main_queue()) { action() }
}

private fun loadIosContent(view: WKWebView, state: WebViewState, content: WebContent) {
    // NavigatorOnly is not a request and must not revoke an existing document witness.
    if (content == WebContent.NavigatorOnly) return
    val iosRequest = state.prepareIosRequest()
    if (!state.acceptContent(content, WebContentPlatform.Ios)) {
        state.rejectIosRequest(iosRequest)
        return
    }
    when (content) {
        is WebContent.Url -> {
            val url = NSURL.URLWithString(content.url)
            if (url == null) {
                state.errorsForCurrentRequest = listOf(WebViewError(-1, "Invalid URL"))
                state.loadingState = LoadingState.Finished
                state.rejectIosRequest(iosRequest)
                return
            }
            val request = NSMutableURLRequest().apply {
                setURL(url)
                content.additionalHttpHeaders.forEach { (key, value) -> setValue(value, forHTTPHeaderField = key) }
            }
            if (content.additionalHttpHeaders.isNotEmpty()) {
                state.additionalHeadersOrigin = IosHeaderOrigin.from(url)
                state.additionalHeaderKeys = content.additionalHttpHeaders.keys.toSet()
            } else {
                state.additionalHeadersOrigin = null
                state.additionalHeaderKeys = emptySet()
            }
            state.bindIosNavigation(view, iosRequest, view.loadRequest(request))
        }
        is WebContent.Data -> {
            val baseUrl = content.baseUrl?.let { NSURL.URLWithString(it) }
            if (content.baseUrl != null && baseUrl == null) {
                state.errorsForCurrentRequest = listOf(WebViewError(-1, "Invalid base URL"))
                state.loadingState = LoadingState.Finished
                state.rejectIosRequest(iosRequest)
            } else {
                // The same Unicode HTML loader serves state and navigator. Unsupported byte
                // encodings/MIME/history options were rejected above, never relabeled as UTF-8.
                state.bindIosNavigation(view, iosRequest, view.loadHTMLString(content.data, baseUrl))
            }
        }
        WebContent.NavigatorOnly -> Unit
    }
}

/** Internal only: loading KVO and nil callbacks cannot establish a document commit. */
internal enum class IosWebViewRequestPhase {
    AwaitingStart,
    Provisional,
    Committed,
    FinishedCommitted,
    FinishedUncommitted,
    SuspendedCommitted,
}

/** Bounded live references, not exported addresses or an accumulating callback log. */
internal class IosWebViewRequest(
    internal var navigation: WKNavigation? = null,
    internal val supersededNavigation: WKNavigation? = null,
) {
    internal var phase = IosWebViewRequestPhase.AwaitingStart
    internal var stoppedBeforeCommit = false
}

/**
 * A state holder to hold the state for the WebView. In most cases this will be remembered
 * using the rememberWebViewState(uri) function.
 */
@Stable
actual class WebViewState actual constructor(
    webContent: WebContent
) : NSObject(), WKNavigationDelegateProtocol {
    internal actual var isCurrentRequestRejected by mutableStateOf(false)

    actual var requestedUrl: String? by mutableStateOf(null)
        internal set

    actual var lastLoadedUrl: String? by mutableStateOf(null)
        internal set

    /**
     *  The content being loaded by the WebView
     */
    actual var content: WebContent by mutableStateOf(webContent)

    /**
     * Whether the WebView is currently [LoadingState.Loading] data in its main frame (along with
     * progress) or the data loading has [LoadingState.Finished]. See [LoadingState]
     */
    actual var loadingState: LoadingState by mutableStateOf(LoadingState.Initializing)
        internal set

    /**
     * Whether the webview is currently loading data in its main frame
     */
    actual val isLoading: Boolean
        get() = loadingState !is LoadingState.Finished

    /**
     * The title received from the loaded content of the current page
     */
    actual var pageTitle: String? by mutableStateOf(null)
        internal set

    actual val settings: WebSettings = WebSettings(
        onSettingsChanged = {
            applySetting()
        }
    )

    actual val cookieManager: CookieManager = CookieManager()

    actual var errorsForCurrentRequest: List<WebViewError> by mutableStateOf(emptyList())
        internal set

    private fun applySetting() {
        val view = webView ?: return
        runOnIosMain {
            if (!hasSameNativeWebView(webView, view)) return@runOnIosMain
            view.applySettings(settings, captureBackPresses)
            if (initialAllowsInlineMediaPlayback != settings.iosSettings.allowsInlineMediaPlayback) {
                val error = WebViewError(-2, "allowsInlineMediaPlayback is creation-only; remount with a new state")
                if (error !in errorsForCurrentRequest) errorsForCurrentRequest = errorsForCurrentRequest + error
            }
        }
    }

    actual fun evaluateJavascript(script: String, callback: ((String?) -> Unit)?) {
        val view = webView
        runOnIosMain {
            if (view == null || !hasSameNativeWebView(webView, view)) callback?.invoke(null)
            else view.evaluateJavaScript(script) { result, error ->
                callback?.invoke(if (error == null) result?.toString() else null)
            }
        }
    }

    internal var captureBackPresses = true
    internal var initialAllowsInlineMediaPlayback = true
    internal var nativeObserver: WKWebViewObserver? = null
    internal var nativeUiDelegate: IosMediaCaptureUiDelegate? = null

    private var iosRequest: IosWebViewRequest? = null

    // Native weak keys remember issued/observed handles only while their native objects
    // remain alive. Object-pointer personality is independent of Kotlin wrapper/value
    // equality. The table retains no navigation objects and exports no addresses.
    private val knownIosNavigations = NSHashTable(
        options = NSPointerFunctionsWeakMemory or NSPointerFunctionsObjectPointerPersonality,
        capacity = 0uL,
    )

    internal fun prepareIosRequest(): IosWebViewRequest {
        val previous = iosRequest
        return IosWebViewRequest(
            supersededNavigation = previous?.navigation ?: previous?.supersededNavigation,
        ).also { iosRequest = it }
    }

    internal fun rejectIosRequest(request: IosWebViewRequest) {
        if (iosRequest === request) request.phase = IosWebViewRequestPhase.FinishedUncommitted
    }

    internal fun bindIosNavigation(view: WKWebView, request: IosWebViewRequest, navigation: WKNavigation?) {
        if (!hasSameNativeWebView(webView, view) || navigation == null) return
        // Even a return after reentrant request replacement is a known issued handle.
        // Remember it weakly, but only the still-current record may bind its identity.
        knownIosNavigations.addObject(navigation)
        if (iosRequest !== request) return
        // A native callback may already have advanced or replaced this request. Never reopen
        // its phase or overwrite a newer native start when the issuing call returns.
        if (request.navigation == null) request.navigation = navigation
    }

    internal fun stopIosRequestBeforeCommit() {
        val request = iosRequest ?: return
        if (request.phase == IosWebViewRequestPhase.AwaitingStart ||
            request.phase == IosWebViewRequestPhase.Provisional) {
            // Keep the live identity for the actual cancellation NSError; Stop is not a commit.
            request.stoppedBeforeCommit = true
        }
    }

    internal fun noteIosNativeLoading() {
        val request = iosRequest ?: return
        if (request.phase == IosWebViewRequestPhase.FinishedCommitted) {
            // Native loading can precede the delegate start. Revoke KVO publication only:
            // real link starts must still observe the prior errors before beginRequest.
            request.phase = IosWebViewRequestPhase.SuspendedCommitted
        }
    }

    internal fun canPublishIosPageMetadata(view: WKWebView): Boolean {
        val request = iosRequest ?: return false
        return hasSameNativeWebView(webView, view) && !view.loading &&
            (request.phase == IosWebViewRequestPhase.Committed ||
                request.phase == IosWebViewRequestPhase.FinishedCommitted)
    }

    internal fun clearIosRequestMetadata() {
        knownIosNavigations.removeAllObjects()
        iosRequest = null
    }

    private fun requestFor(navigation: WKNavigation?): IosWebViewRequest? =
        iosRequest?.takeIf { hasSameNativeNavigation(it.navigation, navigation) }

    private fun beginIosNavigation(view: WKWebView, navigation: WKNavigation?) {
        if (navigation == null) return
        val previous = iosRequest
        // A current handle remains authoritative. Any other still-live handle already
        // issued or observed is stale, even after more than one owned replacement.
        // An unseen genuine native link/history start can still replace an active request.
        if (!hasSameNativeNavigation(previous?.navigation, navigation) &&
            (knownIosNavigations.containsObject(navigation) ||
                hasSameNativeNavigation(previous?.supersededNavigation, navigation))) return
        val request = when {
            previous != null && hasSameNativeNavigation(previous.navigation, navigation) -> {
                if (previous.phase != IosWebViewRequestPhase.AwaitingStart || previous.stoppedBeforeCommit) return
                previous
            }
            previous != null && previous.navigation == null &&
                previous.phase == IosWebViewRequestPhase.AwaitingStart -> {
                if (previous.stoppedBeforeCommit) return
                previous.also { it.navigation = navigation }
            }
            else -> IosWebViewRequest(
                navigation = navigation,
                supersededNavigation = previous?.navigation ?: previous?.supersededNavigation,
            ).also { iosRequest = it }
        }
        knownIosNavigations.addObject(navigation)
        request.phase = IosWebViewRequestPhase.Provisional
        beginRequest(view.URL?.absoluteString ?: requestedUrl)
    }

    private fun failIosNavigation(navigation: WKNavigation?, withError: NSError) {
        val request = requestFor(navigation) ?: return
        request.phase = when (request.phase) {
            IosWebViewRequestPhase.Committed -> IosWebViewRequestPhase.FinishedCommitted
            IosWebViewRequestPhase.AwaitingStart,
            IosWebViewRequestPhase.Provisional -> IosWebViewRequestPhase.FinishedUncommitted
            else -> return
        }
        loadingState = LoadingState.Finished
        errorsForCurrentRequest = errorsForCurrentRequest + WebViewError(
            code = withError.code.toInt(),
            description = withError.localizedDescription
        )
    }

    internal var additionalHeadersOrigin: IosHeaderOrigin? = null
    internal var additionalHeaderKeys: Set<String> = emptySet()

    // Store the native WKWebView outside Compose's MVCC snapshot records so a retained
    // WebViewState never keeps a disposed WKWebView/WebContent process alive via history records.
    private var attachedWebView: WKWebView? = null
    private var attachmentVersion by mutableStateOf(0L)
    var webView: WKWebView?
        get() {
            attachmentVersion
            return attachedWebView
        }
        internal set(value) {
            if (!hasSameNativeWebView(attachedWebView, value)) {
                attachedWebView = value
                attachmentVersion++
            }
        }

    // Navigator reference for updating canGoBack/canGoForward
    internal var navigator: WebViewNavigator? = null

    @Suppress("PARAMETER_NAME_CHANGED_ON_OVERRIDE")
    @ObjCSignatureOverride
    override fun webView(
        webView: WKWebView,
        decidePolicyForNavigationAction: WKNavigationAction,
        decisionHandler: (WKNavigationActionPolicy) -> Unit,
    ) {
        val isMainFrame = decidePolicyForNavigationAction.targetFrame?.isMainFrame() != false
        val origin = additionalHeadersOrigin
        val targetUrl = decidePolicyForNavigationAction.request.URL
        if (hasSameNativeWebView(this.webView, webView) && isMainFrame && origin != null && targetUrl != null) {
            val targetOrigin = IosHeaderOrigin.from(targetUrl)
            if (targetOrigin != origin) {
                val requestHeaders = decidePolicyForNavigationAction.request.allHTTPHeaderFields
                val leakedCustomHeader = requestHeaders?.keys?.any { key ->
                    val name = key as? String ?: return@any false
                    additionalHeaderKeys.any { it.equals(name, ignoreCase = true) }
                } == true
                additionalHeadersOrigin = null
                additionalHeaderKeys = emptySet()
                if (leakedCustomHeader) {
                    decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyCancel)
                    val cleanRequest = NSMutableURLRequest.requestWithURL(targetUrl)
                    val iosRequest = prepareIosRequest()
                    bindIosNavigation(webView, iosRequest, webView.loadRequest(cleanRequest))
                    return
                }
            }
        }
        decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyAllow)
    }

    @Suppress("PARAMETER_NAME_CHANGED_ON_OVERRIDE")
    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) {
        if (!hasSameNativeWebView(this.webView, webView)) return
        additionalHeadersOrigin = null
        additionalHeaderKeys = emptySet()
        if (didFinishNavigation == null) {
            // Preserve the untracked current-view bridge check, not successful page evidence.
            if (iosRequest == null) loadingState = LoadingState.Finished
            return
        }
        val request = requestFor(didFinishNavigation) ?: return
        when (request.phase) {
            IosWebViewRequestPhase.Committed -> {
                request.phase = IosWebViewRequestPhase.FinishedCommitted
                lastLoadedUrl = webView.URL?.absoluteString
                pageTitle = webView.title
            }
            IosWebViewRequestPhase.AwaitingStart,
            IosWebViewRequestPhase.Provisional -> request.phase = IosWebViewRequestPhase.FinishedUncommitted
            else -> return
        }
        loadingState = LoadingState.Finished
        navigator?.canGoBack = webView.canGoBack
        navigator?.canGoForward = webView.canGoForward
        webView.setNeedsLayout()
        webView.setNeedsDisplay()
        webView.scrollView.setNeedsLayout()
    }

    @Suppress("PARAMETER_NAME_CHANGED_ON_OVERRIDE")
    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didStartProvisionalNavigation: WKNavigation?) {
        if (!hasSameNativeWebView(this.webView, webView)) return
        beginIosNavigation(webView, didStartProvisionalNavigation)
    }

    @Suppress("PARAMETER_NAME_CHANGED_ON_OVERRIDE")
    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didCommitNavigation: WKNavigation?) {
        if (!hasSameNativeWebView(this.webView, webView)) return
        val request = requestFor(didCommitNavigation) ?: return
        if (request.phase != IosWebViewRequestPhase.Provisional || request.stoppedBeforeCommit) return
        request.phase = IosWebViewRequestPhase.Committed
        loadingState = LoadingState.Loading(webView.estimatedProgress.toFloat())
        lastLoadedUrl = webView.URL?.absoluteString
        pageTitle = webView.title
        navigator?.canGoBack = webView.canGoBack
        navigator?.canGoForward = webView.canGoForward
        webView.setNeedsLayout()
        webView.setNeedsDisplay()
    }

    @Suppress("PARAMETER_NAME_CHANGED_ON_OVERRIDE")
    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didFailNavigation: WKNavigation?, withError: NSError) {
        if (!hasSameNativeWebView(this.webView, webView)) return
        failIosNavigation(didFailNavigation, withError)
    }

    @Suppress("PARAMETER_NAME_CHANGED_ON_OVERRIDE")
    @ObjCSignatureOverride
    override fun webView(
        webView: WKWebView,
        didFailProvisionalNavigation: WKNavigation?,
        withError: NSError
    ) {
        if (!hasSameNativeWebView(this.webView, webView)) return
        failIosNavigation(didFailProvisionalNavigation, withError)
    }
}

private fun WKWebView.applySettings(webSettings: WebSettings, captureBackPresses: Boolean) {
    configuration.defaultWebpagePreferences.allowsContentJavaScript = webSettings.javaScriptEnabled
    configuration.preferences.javaScriptEnabled = webSettings.javaScriptEnabled
    configuration.preferences.javaScriptCanOpenWindowsAutomatically = webSettings.javaScriptCanOpenWindowsAutomatically
    allowsBackForwardNavigationGestures = captureBackPresses && webSettings.iosSettings.allowsBackForwardNavigationGestures
    // allowsInlineMediaPlayback is applied to WKWebViewConfiguration before construction only.
}

internal suspend fun WebViewNavigator.handleNavigationEvents(webView: WKWebView, state: WebViewState): Nothing =
    withContext(Dispatchers.Main) {
        consumeNavigationEvents(onAttached = {
            if (hasSameNativeWebView(state.webView, webView)) {
                canGoBack = webView.canGoBack
                canGoForward = webView.canGoForward
            }
        }) { event ->
            if (hasSameNativeWebView(state.webView, webView)) {
                val content = event.contentOrNull()
                if (content != null) loadIosContent(webView, state, content) else when (event) {
                    WebViewNavigator.NavigationEvent.Back -> if (webView.canGoBack) webView.goBack()
                    WebViewNavigator.NavigationEvent.Forward -> if (webView.canGoForward) webView.goForward()
                    WebViewNavigator.NavigationEvent.Reload -> {
                        val request = state.prepareIosRequest()
                        state.beginRequest(webView.URL?.absoluteString ?: state.requestedUrl)
                        state.bindIosNavigation(webView, request, webView.reload())
                    }
                    WebViewNavigator.NavigationEvent.StopLoading -> {
                        state.stopIosRequestBeforeCommit()
                        webView.stopLoading()
                    }
                    else -> Unit
                }
            }
        }
    }

actual fun WebViewState.evaluateJavascriptResult(script: String, callback: (JavascriptResult) -> Unit) {
    val view = webView
    runOnIosMain {
        when {
            view == null || !hasSameNativeWebView(webView, view) -> callback(JavascriptResult.Unavailable("WebView is not attached"))
            !settings.javaScriptEnabled -> callback(JavascriptResult.Unavailable("JavaScript is disabled"))
            else -> view.evaluateJavaScript(javascriptResultScript(script)) { value, error ->
                val result = when {
                    !hasSameNativeWebView(webView, view) -> JavascriptResult.Unavailable("WebView is not attached")
                    error != null -> JavascriptResult.Error(error.localizedDescription)
                    else -> decodeJavascriptResult(value as? String)
                }
                callback(result)
            }
        }
    }
}

/**
 * KVO observer for WKWebView properties.
 * Observes estimatedProgress, title, URL, canGoBack, and canGoForward.
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
internal class WKWebViewObserver(
    state: WebViewState,
) : NSObject(), NSKeyValueObservingProtocol {
    private val weakState = WeakReference(state)

    private val observedKeyPaths = listOf(
        "estimatedProgress",
        "loading",
        "title",
        "URL",
        "canGoBack",
        "canGoForward",
    )
    private val registeredKeyPaths = mutableListOf<String>()

    fun startObserving(webView: WKWebView) {
        check(registeredKeyPaths.isEmpty()) { "Observer is already registered" }
        observedKeyPaths.forEach { keyPath ->
            webView.addObserver(
                observer = this,
                forKeyPath = keyPath,
                options = NSKeyValueObservingOptionNew,
                context = null,
            )
            registeredKeyPaths.add(keyPath)
        }
    }

    fun stopObserving(webView: WKWebView) {
        val registered = registeredKeyPaths.toList()
        registeredKeyPaths.clear()
        runWebViewCleanup(stages = registered.map { keyPath ->
            { webView.removeObserver(observer = this, forKeyPath = keyPath) }
        }.toTypedArray())
    }

    override fun observeValueForKeyPath(
        keyPath: String?,
        ofObject: Any?,
        change: Map<Any?, *>?,
        context: COpaquePointer?,
    ) {
        val state = weakState.get() ?: return
        val webView = ofObject as? WKWebView ?: return
        if (!hasSameNativeWebView(state.webView, webView)) return

        when (keyPath) {
            "estimatedProgress" -> {
                val progress = webView.estimatedProgress.toFloat()
                if (state.isLoading) {
                    state.loadingState = LoadingState.Loading(progress)
                }
            }

            "loading" -> {
                if (webView.loading) {
                    state.noteIosNativeLoading()
                    state.loadingState = LoadingState.Loading(webView.estimatedProgress.toFloat())
                } else {
                    state.loadingState = LoadingState.Finished
                }
            }

            "title" -> {
                if (state.canPublishIosPageMetadata(webView)) state.pageTitle = webView.title
            }

            "URL" -> {
                if (state.canPublishIosPageMetadata(webView)) state.lastLoadedUrl = webView.URL?.absoluteString
            }

            "canGoBack" -> {
                state.navigator?.canGoBack = webView.canGoBack
            }

            "canGoForward" -> {
                state.navigator?.canGoForward = webView.canGoForward
            }
        }
    }
}

actual val WebStateSaver: Saver<WebViewState, Any> = urlReloadWebStateSaver(WebContentPlatform.Ios)

internal data class IosHeaderOrigin(val scheme: String, val host: String, val port: Int) {
    companion object {
        fun from(url: NSURL): IosHeaderOrigin? {
            val scheme = url.scheme?.lowercase() ?: return null
            val host = url.host?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            val port = url.port?.intValue ?: if (scheme == "https") 443 else 80
            return IosHeaderOrigin(scheme, host, port)
        }
    }
}
