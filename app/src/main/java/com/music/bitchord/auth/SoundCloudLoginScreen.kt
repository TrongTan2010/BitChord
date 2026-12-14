package com.music.bitchord.auth

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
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
    "https://api-v2.soundcloud.com",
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
 * Installs a lightweight fetch/XHR hook inside SoundCloud pages to capture:
 * 1. `Authorization: OAuth <token>` / `Bearer <token>` headers sent to SoundCloud APIs, and
 * 2. `access_token` / `oauth_token` fields returned in JSON responses from SoundCloud's PKCE
 *    OAuth exchange (`api-auth.soundcloud.com` / `secure.soundcloud.com`).
 */
private const val JS_INSTALL_TOKEN_HOOK = """
    (function() {
      try {
        if (window.__bitchordScHooked) return;
        window.__bitchordScHooked = true;
        function report(tok) {
          if (!tok || typeof tok !== 'string') return;
          var clean = tok.replace(/^(?:OAuth|Bearer)\s+/i, '').replace(/^["']|["']$/g, '').trim();
          if (clean.length > 8 && clean.toLowerCase() !== 'null' && clean.toLowerCase() !== 'undefined') {
            if (window.SoundCloudAuthBridge && window.SoundCloudAuthBridge.onToken) {
              window.SoundCloudAuthBridge.onToken(clean);
            }
          }
        }
        function inspectHeaders(headers) {
          if (!headers) return;
          try {
            if (typeof headers.forEach === 'function') {
              headers.forEach(function(v, k) {
                if (String(k).toLowerCase() === 'authorization') report(String(v));
              });
            } else if (Array.isArray(headers)) {
              for (var i = 0; i < headers.length; i++) {
                if (headers[i] && String(headers[i][0]).toLowerCase() === 'authorization') report(String(headers[i][1]));
              }
            } else if (typeof headers === 'object') {
              for (var key in headers) {
                if (String(key).toLowerCase() === 'authorization') report(String(headers[key]));
              }
            }
          } catch (e) {}
        }
        function inspectJsonText(text) {
          if (!text || text.indexOf('token') === -1) return;
          try {
            var obj = JSON.parse(text);
            if (obj && typeof obj === 'object') {
              if (obj.access_token) report(obj.access_token);
              if (obj.oauth_token) report(obj.oauth_token);
              if (obj.session && obj.session.access_token) report(obj.session.access_token);
            }
          } catch (e) {}
        }
        var origFetch = window.fetch;
        if (typeof origFetch === 'function') {
          window.fetch = function(input, init) {
            try {
              if (init && init.headers) inspectHeaders(init.headers);
              if (input && input.headers) inspectHeaders(input.headers);
            } catch (e) {}
            var p = origFetch.apply(this, arguments);
            try {
              var url = typeof input === 'string' ? input : (input && input.url ? input.url : '');
              if (url && (url.indexOf('soundcloud.com') !== -1 || url.indexOf('sndcdn.com') !== -1)) {
                p.then(function(resp) {
                  try {
                    if (resp && resp.clone) {
                      resp.clone().text().then(inspectJsonText).catch(function(){});
                    }
                  } catch (e) {}
                }).catch(function(){});
              }
            } catch (e) {}
            return p;
          };
        }
        var origSetHeader = XMLHttpRequest.prototype.setRequestHeader;
        XMLHttpRequest.prototype.setRequestHeader = function(name, value) {
          try {
            if (String(name).toLowerCase() === 'authorization') report(String(value));
          } catch (e) {}
          return origSetHeader.apply(this, arguments);
        };
        var origSend = XMLHttpRequest.prototype.send;
        XMLHttpRequest.prototype.send = function() {
          try {
            this.addEventListener('load', function() {
              try {
                if (this.responseURL && (this.responseURL.indexOf('soundcloud.com') !== -1 || this.responseURL.indexOf('sndcdn.com') !== -1)) {
                  inspectJsonText(this.responseText);
                }
              } catch (e) {}
            });
          } catch (e) {}
          return origSend.apply(this, arguments);
        };
      } catch (e) {}
    })();
"""

/**
 * Kept in `proguard-rules.pro` so R8 release builds preserve `@JavascriptInterface`.
 */
class SoundCloudAuthBridge(
    private val onTokenCaptured: (String) -> Unit,
) {
    @JavascriptInterface
    fun onToken(token: String?) {
        if (!token.isNullOrBlank()) onTokenCaptured(token)
    }
}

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
 * One-shot SoundCloud OAuth sign-in WebView with multi-window popup support (required for
 * Google/Apple/Facebook OAuth and `secure.soundcloud.com` popups) plus JS fetch/XHR +
 * `shouldInterceptRequest` + multi-origin cookie token capture.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SoundCloudLoginScreen(
    onConnected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var mainWebView by remember { mutableStateOf<WebView?>(null) }
    var popupWebView by remember { mutableStateOf<WebView?>(null) }
    var containerView by remember { mutableStateOf<FrameLayout?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    val completed = remember { AtomicBoolean(false) }

    fun deliverToken(rawToken: String?) {
        val cleaned = rawToken?.trim()
            ?.removePrefix("OAuth ")
            ?.removePrefix("oauth ")
            ?.removePrefix("Bearer ")
            ?.removePrefix("bearer ")
            ?.trim()
            ?.trim('"')
            ?.trim('\'')
            ?.takeIf { it.length > 8 && !it.equals("null", ignoreCase = true) && !it.equals("undefined", ignoreCase = true) }
            ?: return
        if (completed.compareAndSet(false, true)) {
            val host = containerView
            if (host != null) {
                host.post {
                    host.visibility = View.GONE
                    onConnected(cleaned)
                }
            } else {
                onConnected(cleaned)
            }
        }
    }

    fun tryExtractFromCookies(url: String?) {
        if (completed.get()) return
        harvestSoundCloudTokenFromCookies(url)?.let { deliverToken(it) }
    }

    fun closePopup() {
        val popup = popupWebView ?: return
        popupWebView = null
        containerView?.removeView(popup)
        runCatching { popup.destroy() }
        tryExtractFromCookies(mainWebView?.url)
        canGoBack = mainWebView?.canGoBack() == true
    }

    fun configureCommonSettings(view: WebView) {
        view.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.javaScriptCanOpenWindowsAutomatically = true
        view.settings.setSupportMultipleWindows(true)
        view.settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        view.settings.userAgentString = browserUserAgent(view.settings.userAgentString)
        view.setBackgroundColor(0xFF121212.toInt())
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        view.addJavascriptInterface(SoundCloudAuthBridge { tok -> deliverToken(tok) }, "SoundCloudAuthBridge")
    }

    fun createClient(isPopup: Boolean): WebViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(
            view: WebView,
            request: WebResourceRequest,
        ): Boolean {
            val scheme = request.url?.scheme?.lowercase()
            return scheme != "https" && scheme != "http"
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            super.onPageStarted(view, url, favicon)
            if (isSoundCloudApiHost(runCatching { Uri.parse(url.orEmpty()) }.getOrNull())) {
                view.evaluateJavascript(JS_INSTALL_TOKEN_HOOK, null)
            }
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
                    deliverToken(token)
                }
            }
            return super.shouldInterceptRequest(view, request)
        }

        override fun onPageFinished(view: WebView, url: String?) {
            canGoBack = popupWebView != null || mainWebView?.canGoBack() == true
            if (isSoundCloudApiHost(runCatching { Uri.parse(url.orEmpty()) }.getOrNull())) {
                view.evaluateJavascript(JS_INSTALL_TOKEN_HOOK, null)
            }
            tryExtractFromCookies(url)
            if (isPopup && !completed.get() && url?.contains("soundcloud.com", ignoreCase = true) == true) {
                view.evaluateJavascript(JS_READ_OAUTH_COOKIE) { res ->
                    if (!completed.get() && !res.isNullOrBlank() && res != "null") {
                        deliverToken(res.trim().trim('"').replace("\\\"", "\""))
                    }
                }
            }
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
            super.doUpdateVisitedHistory(view, url, isReload)
            canGoBack = popupWebView != null || mainWebView?.canGoBack() == true
            tryExtractFromCookies(url)
        }
    }

    // SoundCloud mobile web performs PKCE OAuth exchange asynchronously in JS after
    // /signin/callback finishes loading. Poll cookies & document.cookie while visible.
    LaunchedEffect(mainWebView) {
        val view = mainWebView ?: return@LaunchedEffect
        while (!completed.get()) {
            delay(800L)
            if (completed.get()) break
            tryExtractFromCookies(popupWebView?.url ?: view.url)
            if (completed.get()) break
            val activeView = popupWebView ?: view
            val currentUrl = activeView.url.orEmpty()
            val host = runCatching { Uri.parse(currentUrl).host?.lowercase() }.getOrNull().orEmpty()
            if (host == "soundcloud.com" || host.endsWith(".soundcloud.com")) {
                activeView.evaluateJavascript(JS_INSTALL_TOKEN_HOOK, null)
                activeView.evaluateJavascript(JS_READ_OAUTH_COOKIE) { jsResult ->
                    if (completed.get() || jsResult.isNullOrBlank() || jsResult == "null") return@evaluateJavascript
                    val unquoted = jsResult.trim().trim('"').replace("\\\"", "\"")
                    deliverToken(unquoted)
                }
            }
        }
    }

    AndroidView(
        modifier = modifier.fillMaxSize(),
        factory = { context ->
            FrameLayout(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                setBackgroundColor(0xFF121212.toInt())
                containerView = this

                val primary = WebView(context).apply {
                    configureCommonSettings(this)
                    webViewClient = createClient(isPopup = false)
                    webChromeClient = object : QuietWebChromeClient() {
                        override fun onCreateWindow(
                            view: WebView?,
                            isDialog: Boolean,
                            isUserGesture: Boolean,
                            resultMsg: Message?,
                        ): Boolean {
                            val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                            val child = WebView(context).apply {
                                configureCommonSettings(this)
                                webViewClient = createClient(isPopup = true)
                                webChromeClient = object : QuietWebChromeClient() {
                                    override fun onCloseWindow(window: WebView?) {
                                        closePopup()
                                    }
                                }
                            }
                            closePopup()
                            popupWebView = child
                            addView(child)
                            canGoBack = true
                            transport.webView = child
                            resultMsg.sendToTarget()
                            return true
                        }

                        override fun onCloseWindow(window: WebView?) {
                            closePopup()
                        }
                    }
                    loadUrl(SOUNDCLOUD_LOGIN_URL)
                }
                mainWebView = primary
                addView(primary)
            }
        },
        onRelease = { container ->
            popupWebView?.let {
                container.removeView(it)
                runCatching { it.destroy() }
            }
            popupWebView = null
            mainWebView?.let {
                container.removeView(it)
                runCatching { it.destroy() }
            }
            mainWebView = null
            containerView = null
        },
    )

    BackHandler(enabled = canGoBack) {
        val popup = popupWebView
        when {
            popup != null && popup.canGoBack() -> popup.goBack()
            popup != null -> closePopup()
            mainWebView?.canGoBack() == true -> mainWebView?.goBack()
        }
    }
}
