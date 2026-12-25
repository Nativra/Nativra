// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.web

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.Foundation.*
import platform.WebKit.WKHTTPCookieStore
import platform.WebKit.WKWebsiteDataStore
import kotlin.concurrent.AtomicInt
import kotlin.coroutines.resume

/** Owns no global store; all WKHTTPCookieStore operations are confined to the main dispatcher. */
public actual class CookieManager internal constructor(
    private val store: CookieStore,
    private val now: () -> Double,
) {
    internal constructor(store: CookieStore) : this(store, { NSDate().timeIntervalSince1970 })

    public actual constructor() : this(DefaultCookieStore())

    public actual suspend fun setCookie(url: String, cookie: Cookie): Unit = withContext(Dispatchers.Main) {
        val request = cookieUrl(url)
        validateCookieHost(cookie, request.host!!, request.scheme.equals("https", true))
        val expires = cookie.expiresDate?.let { epoch ->
            NSDateFormatter().apply {
                calendar = NSCalendar(calendarIdentifier = NSCalendarIdentifierGregorian)
                locale = NSLocale(localeIdentifier = "en_US_POSIX")
                timeZone = NSTimeZone.timeZoneForSecondsFromGMT(0)
                dateFormat = "EEE, dd MMM yyyy HH:mm:ss 'GMT'"
            }.stringFromDate(NSDate.dateWithTimeIntervalSince1970(epoch / 1000.0))
        }
        val header = cookieHeader(cookie.copy(path = cookie.path ?: defaultCookiePath(request.cookiePath())), expires)
        val native = NSHTTPCookie.cookiesWithResponseHeaderFields(mapOf("Set-Cookie" to header), request)
            .filterIsInstance<NSHTTPCookie>().singleOrNull()
            ?: throw IllegalArgumentException("Foundation rejected the cookie attributes")
        awaitCookieOperation<Unit> { complete -> store.setCookie(native) { complete(Unit) } }
    }

    public actual suspend fun getCookies(url: String): List<Cookie> = withContext(Dispatchers.Main) {
        val request = cookieUrl(url)
        val cookies = allCookies()
        val readTime = now()
        val path = request.cookiePath()
        cookies.filter { native ->
            // Apple does not expose an independent RFC host-only flag here. A leading-dot domain
            // permits suffixes; a bare domain is conservatively exact, never over-exposes cookies.
            cookieMatchesRequest(request.host!!, path, request.scheme.equals("https", true),
                native.domain, native.path, native.isSecure(), !native.domain.startsWith('.')) &&
                (native.expiresDate?.timeIntervalSince1970?.let { it > readTime } ?: true)
        }.map { native ->
            Cookie(native.name, native.value, native.domain, native.path,
                native.expiresDate?.timeIntervalSince1970?.let { (it * 1000).toLong() }, native.isSecure(), native.isHTTPOnly())
        }
    }

    public actual suspend fun removeAllCookies(): Unit = withContext(Dispatchers.Main) {
        allCookies().forEach { cookie ->
            awaitCookieOperation<Unit> { complete -> store.deleteCookie(cookie) { complete(Unit) } }
        }
    }

    private suspend fun allCookies(): List<NSHTTPCookie> = awaitCookieOperation(store::getAllCookies)
}

// Cancelling stops later registrations. An operation already handed to WebKit can still mutate
// the store. Each native callback may resume the caller at most once.
private suspend fun <T> awaitCookieOperation(register: ((T) -> Unit) -> Unit): T {
    currentCoroutineContext().ensureActive()
    return suspendCancellableCoroutine { continuation ->
        val completed = AtomicInt(0)
        if (continuation.isActive) {
            register { result ->
                if (completed.compareAndSet(0, 1) && continuation.isActive) continuation.resume(result)
            }
        }
    }
}

internal interface CookieStore {
    fun setCookie(cookie: NSHTTPCookie, completion: () -> Unit)
    fun getAllCookies(completion: (List<NSHTTPCookie>) -> Unit)
    fun deleteCookie(cookie: NSHTTPCookie, completion: () -> Unit)
}

internal class DefaultCookieStore : CookieStore {
    private val httpCookieStore: WKHTTPCookieStore
        get() {
            assertCookieStoreMainThread()
            return WKWebsiteDataStore.defaultDataStore().httpCookieStore
        }

    override fun setCookie(cookie: NSHTTPCookie, completion: () -> Unit) {
        httpCookieStore.setCookie(cookie) { completion() }
    }

    override fun getAllCookies(completion: (List<NSHTTPCookie>) -> Unit) {
        httpCookieStore.getAllCookies { cookies ->
            completion(cookies.orEmpty().filterIsInstance<NSHTTPCookie>())
        }
    }

    override fun deleteCookie(cookie: NSHTTPCookie, completion: () -> Unit) {
        httpCookieStore.deleteCookie(cookie) { completion() }
    }
}

internal fun assertCookieStoreMainThread() {
    check(NSThread.isMainThread) { "WKHTTPCookieStore must only be accessed from the main thread" }
}

private fun cookieUrl(url: String): NSURL {
    val parsed = NSURL.URLWithString(url)
    require(parsed?.host != null && (parsed.scheme.equals("https", true) || parsed.scheme.equals("http", true))) {
        "Cookie URL must be absolute HTTP(S)"
    }
    return parsed
}

private fun NSURL.cookiePath(): String =
    NSURLComponents.componentsWithURL(this, resolvingAgainstBaseURL = false)?.percentEncodedPath.orEmpty()
