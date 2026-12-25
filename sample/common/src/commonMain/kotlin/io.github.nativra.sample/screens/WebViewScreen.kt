// Modified for nativra migration (2026-10-24): sample identity only.
package io.github.nativra.sample.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.nativra.sample.currentPlatform
import io.github.nativra.ui.button.AdaptiveIconButton
import io.github.nativra.ui.toggle.AdaptiveSwitch
import io.github.nativra.ui.ExperimentalNativraUiApi
import io.github.nativra.ui.navigation.UIKitUIBarButtonItem
import io.github.nativra.ui.toolbar.AdaptiveToolbar
import io.github.nativra.ui.uikit.UIKitImage
import io.github.nativra.sf.symbols.SFSymbol
import io.github.nativra.ui.web.Cookie
import io.github.nativra.ui.web.CookieManager
import io.github.nativra.ui.web.LoadingState
import io.github.nativra.ui.web.WebView
import io.github.nativra.ui.web.rememberWebViewNavigator
import io.github.nativra.ui.web.rememberWebViewStateWithHTMLData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val DEMO_COOKIE = "nativra"
private const val NATIVE_COOKIE_URL = "https://example.test/"

internal class BrowserCookieScope(val url: String, val clear: suspend () -> Unit)

internal expect fun CookieManager.browserCookieScope(): BrowserCookieScope?

private val INITIAL_URL =
    if (currentPlatform.isWeb)
        "https://en.wikipedia.org/wiki/Main_Page/"
    else
        "https://github.com/Nativra/Nativra"

private val SECOND_HTML = """
    <!DOCTYPE html>
    <html>
    <head>
        <meta name="viewport" content="width=device-width, initial-scale=1.0">
        <title>Nativra Second Page</title>
        <style>
            body {
                font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                margin: 0;
                padding: 24px;
                color: #1b1b1f;
                background-color: #fbfbff;
            }
        </style>
    </head>
    <body><h1 id="second">Second deterministic page</h1></body>
    </html>
""".trimIndent()

private val DUMMY_HTML = """
    <!DOCTYPE html>
    <html>
    <head>
        <meta name="viewport" content="width=device-width, initial-scale=1.0">
        <title>Nativra WebView Demo</title>
        <style>
            body {
                font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                margin: 0;
                padding: 24px;
                background-color: #4f46e5;
                background-image: linear-gradient(135deg, #4f46e5 0%, #764ba2 100%);
                color: #ffffff;
                min-height: 100vh;
                box-sizing: border-box;
            }
            h1 { margin-top: 0; }
            .card {
                background-color: rgba(255,255,255,0.18);
                border: 1px solid rgba(255,255,255,0.28);
                border-radius: 12px;
                padding: 16px;
                margin: 12px 0;
            }
            a { color: #ffd700; }
            ul { padding-left: 20px; }
            li { margin: 6px 0; }
        </style>
    </head>
    <body>
        <h1>Nativra WebView</h1>
        <div class="card">
            <h2>Hello from loadHtml!</h2>
            <p>This page was loaded using <strong>navigator.loadHtml()</strong> with inline HTML content.</p>
        </div>
        <div class="card">
            <h3>Navigation Test</h3>
            <p>Try using the navigation buttons below:</p>
            <ul>
                <li><strong>Back / Forward</strong> – navigate through history</li>
                <li><strong>Reload</strong> – reload this page</li>
                <li><strong>Stop</strong> – stop loading</li>
                <li><strong>Load URL</strong> – load a remote URL</li>
                <li><strong>Load second HTML page</strong> – load a different local page</li>
            </ul>
        </div>
        <div class="card">
            <p>Visit <a href="https://github.com/nickel-lang/nickel">a link</a> to test in-page navigation.</p>
        </div>
    </body>
    </html>
""".trimIndent()

@OptIn(ExperimentalMaterial3Api::class, ExperimentalNativraUiApi::class, ExperimentalLayoutApi::class)
@Composable
fun WebViewScreen(
    navigateBack: () -> Unit
) {
    val state = rememberWebViewStateWithHTMLData(data = DUMMY_HTML)
    val navigator = rememberWebViewNavigator()
    val scope = rememberCoroutineScope()
    var cookieStatus by remember { mutableStateOf("No cookie operation") }
    var javaScriptEnabled by remember { mutableStateOf(true) }

    fun runCookieOperation(operation: suspend CookieManager.() -> String) {
        scope.launch {
            cookieStatus = try {
                state.cookieManager.operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                "Cookie operation failed: ${error.message ?: "Unknown error"}"
            }
        }
    }

    val iosItems by remember(navigator.canGoBack, navigator.canGoForward) {
        mutableStateOf(
            listOf(
                UIKitUIBarButtonItem(
                    image = UIKitImage.SystemName(SFSymbol.chevronLeft),
                    enabled = navigator.canGoBack,
                    accessibilityLabel = "Navigate Back",
                    onClick = { navigator.navigateBack() },
                ),
                UIKitUIBarButtonItem(
                    image = UIKitImage.SystemName(SFSymbol.chevronRight),
                    enabled = navigator.canGoForward,
                    accessibilityLabel = "Navigate Forward",
                    onClick = { navigator.navigateForward() },
                ),
                UIKitUIBarButtonItem.flexibleSpace(),
                UIKitUIBarButtonItem(
                    image = UIKitImage.SystemName(SFSymbol.arrowClockwise),
                    accessibilityLabel = "Reload",
                    onClick = { navigator.reload() },
                ),
                UIKitUIBarButtonItem.flexibleSpace(),
                UIKitUIBarButtonItem(
                    image = UIKitImage.SystemName(SFSymbol.xmark),
                    accessibilityLabel = "Stop Loading",
                    onClick = { navigator.stopLoading() },
                ),
                UIKitUIBarButtonItem.flexibleSpace(),
                UIKitUIBarButtonItem(
                    image = UIKitImage.SystemName(SFSymbol.globe),
                    accessibilityLabel = "Load URL",
                    onClick = { navigator.loadUrl(INITIAL_URL) },
                ),
            )
        )
    }

    LaunchedEffect(Unit) {
        state.settings.javaScriptEnabled = true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    AdaptiveIconButton(onClick = { navigateBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    AdaptiveIconButton(
                        onClick = {
                            runCookieOperation {
                                val url = browserCookieScope()?.url ?: NATIVE_COOKIE_URL
                                setCookie(url, Cookie(name = DEMO_COOKIE, value = "1"))
                                val cookie = getCookies(url).firstOrNull { it.name == DEMO_COOKIE }
                                cookie?.let { "${it.name}=${it.value}" } ?: "Demo cookie is unavailable"
                            }
                        },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(Icons.Filled.Check, contentDescription = "Set and read cookie")
                    }
                    AdaptiveIconButton(
                        onClick = { navigator.loadUrl("https://nonexistent.invalid/") },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(Icons.Filled.Warning, contentDescription = "Load invalid URL")
                    }
                    AdaptiveIconButton(
                        onClick = {
                            state.evaluateJavascript(
                                """
                                (() => {
                                    const heading = document.getElementById("second");
                                    const rect = heading && heading.getBoundingClientRect();
                                    if (rect && rect.width > 0 && rect.height > 0 &&
                                        rect.bottom > 0 && rect.top < window.innerHeight &&
                                        rect.right > 0 && rect.left < window.innerWidth) {
                                        return document.title + " · " + heading.innerText;
                                    }
                                    return document.title;
                                })()
                                """.trimIndent()
                            ) { result ->
                                cookieStatus = "JS: ${result ?: "null"}"
                            }
                        },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(Icons.Filled.Build, contentDescription = "Evaluate JavaScript title")
                    }
                    AdaptiveIconButton(
                        onClick = {
                            runCookieOperation {
                                val browser = browserCookieScope()
                                if (browser == null) {
                                    removeAllCookies()
                                    "Cookies cleared"
                                } else {
                                    browser.clear()
                                    "Cleared cookies set by this demo"
                                }
                            }
                        },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = if (currentPlatform.isWeb) "Clear demo cookies" else "Clear cookies",
                        )
                    }
                },
                title = {
                    Text(
                        text = state.pageTitle ?: "Web View",
                        color = MaterialTheme.colorScheme.onBackground,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.ime)
            .testTag("screen.web-view")
    ) { paddingValues ->
        val loading = when (state.loadingState) {
            is LoadingState.Initializing -> "Initializing"
            is LoadingState.Loading -> "Loading"
            is LoadingState.Finished -> "Finished"
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .background(MaterialTheme.colorScheme.background)
        ) {
            Text(
                text = "$loading · errors ${state.errorsForCurrentRequest.size} · back ${navigator.canGoBack} · $cookieStatus",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clickable {
                        javaScriptEnabled = !javaScriptEnabled
                        state.settings.javaScriptEnabled = javaScriptEnabled
                    },
                ) {
                    Text(
                        text = "JavaScript: ${if (javaScriptEnabled) "on" else "off"}",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    AdaptiveSwitch(
                        checked = javaScriptEnabled,
                        onCheckedChange = {
                            javaScriptEnabled = it
                            state.settings.javaScriptEnabled = it
                        },
                    )
                }
                TextButton(
                    onClick = {
                        navigator.loadUrl(
                            url = "https://nativra.github.io/Nativra/webview-w1.html",
                            additionalHttpHeaders = mapOf("X-Nativra-W1" to "1"),
                        )
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text("Load W1 HTTPS", maxLines = 1, softWrap = false)
                }
                TextButton(
                    onClick = { navigator.loadHtml(SECOND_HTML) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text("Load second HTML page", maxLines = 1, softWrap = false)
                }
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                WebView(
                    state = state,
                    navigator = navigator,
                    modifier = Modifier.fillMaxSize(),
                )

                val loadingState = state.loadingState
                if (loadingState is LoadingState.Loading) {
                    val progress = loadingState.progress
                    if (progress in 0.0f..1.0f) {
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopCenter)
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopCenter)
                        )
                    }
                }
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .padding(vertical = 8.dp),
            ) {
                AdaptiveToolbar(
                    expanded = true,
                    content = {
                        AdaptiveIconButton(
                            onClick = { navigator.navigateBack() },
                            enabled = navigator.canGoBack,
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Navigate Back")
                        }
                        AdaptiveIconButton(
                            onClick = { navigator.navigateForward() },
                            enabled = navigator.canGoForward,
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Navigate Forward")
                        }
                        AdaptiveIconButton(onClick = { navigator.reload() }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Reload")
                        }
                        AdaptiveIconButton(onClick = { navigator.stopLoading() }) {
                            Icon(Icons.Filled.Close, contentDescription = "Stop Loading")
                        }
                        AdaptiveIconButton(onClick = { navigator.loadUrl(INITIAL_URL) }) {
                            Icon(Icons.Filled.Language, contentDescription = "Load URL")
                        }
                    },
                    iosItems = iosItems,
                )
            }
        }
    }
}