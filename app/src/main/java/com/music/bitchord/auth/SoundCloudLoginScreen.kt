package com.music.bitchord.auth

import android.annotation.SuppressLint
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.music.bitchord.data.web.QuietWebChromeClient
import kotlinx.coroutines.delay
import java.net.URLDecoder
import java.util.concurrent.atomic.AtomicBoolean

private const val SOUNDCLOUD_LOGIN_URL = "https://soundcloud.com/signin"

private val SOUNDCLOUD_COOKIE_URLS = listOf(
    "https://m.soundcloud.com",
    "https://soundcloud.com",
    "https://secure.soundcloud.com",
    "https://api-v2.sndcdn.com",
    "https://api-auth.soundcloud.com",
)

private const val JS_READ_OAUTH_COOKIE = """
    (function() {
      try {
        var m = document.cookie.match(/(?:^|;\s*)(?:oauth_token|sc_oauth_token)=([^;]+)/);
        if (m && m[1]) return decodeURIComponent(m[1]).replace(/^"|"$/g, '');
        var ls = window.localStorage;
        if (ls) {
          var direct = ls.getItem('oauth_token') || ls.getItem('sc_oauth_token') || ls.getItem('access_token');
          if (direct) return direct.replace(/^"|"$/g, '');
        }
        return '';
      } catch (e) {
        return '';
      }
    })();
"""

/**
 * Parses SoundCloud's `oauth_token` (or `sc_oauth_token`) value from a `Cookie` header string.
 */
internal fun extractSoundCloudOAuthTokenFromCookieHeader(rawCookie: String?): String? {
    if (rawCookie.isNullOrBlank()) return null
    val raw = rawCookie.split(";")
        .map { it.trim() }
        .firstOrNull { it.startsWith("oauth_token=") || it.startsWith("sc_oauth_token=") }
        ?.substringAfter("=")
        ?.trim()
        ?: return null
    val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
    val cleaned = decoded.trim().trim('"').trim('\'')
    return cleaned.takeIf { it.length > 8 && !it.equals("null", ignoreCase = true) && !it.equals("undefined", ignoreCase = true) }
}

/**
 * Extracts a SoundCloud OAuth token from an HTTP `Authorization` header (`OAuth <token>` or `Bearer <token>`).
 */
internal fun extractSoundCloudTokenFromAuthHeader(authHeader: String?): String? {
    val trimmed = authHeader?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val token = when {
        trimmed.startsWith("OAuth ", ignoreCase = true) -> trimmed.substring(6).trim()
        trimmed.startsWith("Bearer ", ignoreCase = true) -> trimmed.substring(7).trim()
        else -> return null
    }
    val cleaned = token.trim('"').trim('\'')
    return cleaned.takeIf { it.length > 8 && !it.equals("null", ignoreCase = true) }
}

/**
 * Checks all SoundCloud WebView cookie origins for an active `oauth_token`.
 */
fun harvestSoundCloudTokenFromCookies(extraUrl: String? = null): String? {
    val cookies = runCatching { CookieManager.getInstance() }.getOrNull() ?: return null
    runCatching { cookies.flush() }
    val origins = buildList {
        if (!extraUrl.isNullOrBlank() && extraUrl.startsWith("https://")) add(extraUrl)
        addAll(SOUNDCLOUD_COOKIE_URLS)
    }.distinct()
    for (origin in origins) {
        val raw = runCatching { cookies.getCookie(origin) }.getOrNull()
        extractSoundCloudOAuthTokenFromCookieHeader(raw)?.let { return it }
    }
    return null
}

/**
 * Clears SoundCloud WebView cookies and storage so disconnecting allows signing into
 * another SoundCloud account without leaving a stale session or triggering a login loop.
 */
fun clearSoundCloudWebSession() {
    val cookies = runCatching { CookieManager.getInstance() }.getOrNull()
    if (cookies != null) {
        for (url in SOUNDCLOUD_COOKIE_URLS) {
            val names = cookies.getCookie(url)?.split(";")
                ?.map { it.substringBefore("=").trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            for (name in names) {
                val expired = "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/"
                cookies.setCookie(url, expired)
                cookies.setCookie(url, "$expired; Domain=.soundcloud.com")
                cookies.setCookie(url, "$expired; Domain=.sndcdn.com")
            }
        }
        runCatching { cookies.flush() }
    }
    runCatching {
        val storage = WebStorage.getInstance()
        SOUNDCLOUD_COOKIE_URLS.forEach { storage.deleteOrigin(it) }
    }
}

private fun isSoundCloudApiHost(uri: Uri?): Boolean {
    val host = uri?.host?.lowercase() ?: return false
    return host == "soundcloud.com" ||
        host.endsWith(".soundcloud.com") ||
        host == "sndcdn.com" ||
        host.endsWith(".sndcdn.com")
}

/**
 * One-shot SoundCloud OAuth sign-in WebView.
 *
 * Captures the token across all SoundCloud origins (`m.soundcloud.com`, `soundcloud.com`,
 * `secure.soundcloud.com`, `api-v2.sndcdn.com`) via:
 * 1. `shouldInterceptRequest` (`Authorization: OAuth / Bearer` header on API calls),
 * 2. `CookieManager` across all SoundCloud domains on page/history updates, and
 * 3. Periodic polling + `document.cookie` JS check (handles SoundCloud's async PKCE
 *    `signin/callback` exchange that writes `oauth_token` after `onPageFinished`).
 *
 * Uses an [AtomicBoolean] guard so post-login SPA redirects cannot re-trigger [onConnected].
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SoundCloudLoginScreen(
    onConnected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    val completed = remember { AtomicBoolean(false) }

    fun deliverToken(view: WebView?, rawToken: String?) {
        val cleaned = rawToken?.trim()?.trim('"')?.takeIf { it.length > 8 } ?: return
        if (completed.compareAndSet(false, true)) {
            view?.post {
                view.visibility = View.GONE
                onConnected(cleaned)
            } ?: onConnected(cleaned)
        }
    }

    fun tryExtractFromCookies(view: WebView?, url: String?) {
        if (completed.get()) return
        harvestSoundCloudTokenFromCookies(url)?.let { deliverToken(view, it) }
    }

    // SoundCloud mobile web performs PKCE OAuth exchange asynchronously in JS after
    // /signin/callback finishes loading. Poll cookies & document.cookie while visible.
    LaunchedEffect(webView) {
        val view = webView ?: return@LaunchedEffect
        while (!completed.get()) {
            delay(800L)
            if (completed.get()) break
            tryExtractFromCookies(view, view.url)
            if (completed.get()) break
            val currentUrl = view.url.orEmpty()
            val host = runCatching { Uri.parse(currentUrl).host?.lowercase() }.getOrNull().orEmpty()
            if (host == "soundcloud.com" || host.endsWith(".soundcloud.com")) {
                view.evaluateJavascript(JS_READ_OAUTH_COOKIE) { jsResult ->
                    if (completed.get() || jsResult.isNullOrBlank() || jsResult == "null") return@evaluateJavascript
                    val unquoted = jsResult.trim().trim('"')
                    val token = unquoted
                        .replace("\\\"", "\"")
                        .trim('"')
                        .takeIf { it.length > 8 && !it.equals("null", ignoreCase = true) }
                    if (token != null) deliverToken(view, token)
                }
            }
        }
    }

    AndroidView(
        modifier = modifier.fillMaxSize(),
        factory = { context ->
            WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.databaseEnabled = true
                settings.javaScriptCanOpenWindowsAutomatically = true
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                settings.userAgentString = browserUserAgent(settings.userAgentString)
                setBackgroundColor(0xFF121212.toInt())
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                webChromeClient = QuietWebChromeClient()
                webViewClient = object : WebViewClient() {
                    // Allow all HTTPS auth/SSO/captcha redirects inside the WebView,
                    // while blocking external app deep links (soundcloud://, intent://, etc.)
                    // so the native SoundCloud app never hijacks login.
                    override fun shouldOverrideUrlLoading(
                        view: WebView,
                        request: WebResourceRequest,
                    ): Boolean {
                        val scheme = request.url?.scheme?.lowercase()
                        return scheme != "https" && scheme != "http"
                    }

                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest,
                    ): WebResourceResponse? {
                        if (!completed.get() && isSoundCloudApiHost(request.url)) {
                            val auth = request.requestHeaders?.entries
                                ?.firstOrNull { it.key.equals("Authorization", ignoreCase = true) }
                                ?.value
                            extractSoundCloudTokenFromAuthHeader(auth)?.let { token ->
                                deliverToken(view, token)
                            }
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        canGoBack = view.canGoBack()
                        tryExtractFromCookies(view, url)
                    }

                    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                        super.doUpdateVisitedHistory(view, url, isReload)
                        canGoBack = view.canGoBack()
                        tryExtractFromCookies(view, url)
                    }
                }
                webView = this
                loadUrl(SOUNDCLOUD_LOGIN_URL)
            }
        },
        onRelease = { it.destroy() },
    )

    BackHandler(enabled = canGoBack) {
        webView?.goBack()
    }
}
