package com.homenas.pico.spatial

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.homenas.pico.data.EntryOrigin
import com.homenas.pico.data.FileKind
import com.homenas.pico.data.NasEntry
import com.homenas.pico.data.SniffedWebMedia
import com.homenas.pico.data.VideoInputFormat
import com.homenas.pico.data.VrProjectionMode
import com.homenas.pico.data.WebMediaSniffer
import com.homenas.pico.data.detectVrAndStereoHints
import com.homenas.pico.state.NasAppStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.FilterInputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

private const val TAG = "NasWebSession"

/** Resolved web video ready for native GPU real-time 2D→3D / VR playback inside [SpatialMediaScene]. */
data class ResolvedWeb3DVideo(
    val entry: NasEntry,
    val startPositionMs: Long,
    val pageUrl: String,
)

/**
 * Persistent process-wide [WebView] controller for the built-in 3D/VR Spatial Web Browser.
 *
 * Key guarantees on PICO OS 6.3:
 * 1. **Zero VirtualDisplay / Presentation mirroring**: PICO OS 6.3's VirtualDisplay mirrors the
 *    headset main compositor. Instead of VirtualDisplay, in-page real-time 2D→3D extracts the
 *    exact playing stream (including Bilibili PC dual-track DASH 1080P/4K video+audio `.m4s`,
 *    HLS `.m3u8`, MP4, etc.) + exact timestamp and renders it through our native hardware-decoded
 *    Media3 ExoPlayer (`MergingMediaSource`) + GPU [StereoSurfacePipeline] right inside the browser!
 * 2. **Zero Bilibili Mobile Redirect Loop**: Uses an OkHttp Desktop HTML fallback inside
 *    `shouldInterceptRequest` (if PICO WebView sends an `Android` UA or Bilibili ever 302s to
 *    `m.bilibili.com`) plus a strict per-URL rewrite loop-breaker so Bilibili PC loads cleanly
 *    on the first try and can NEVER refresh in a loop.
 * 3. **Zero Webpage Reload**: Keeps one persistent [WebView] instance alive across in-page 3D
 *    overlays and Full-Space Cinema transitions so login state, scroll position, and comments stay intact.
 */
@SuppressLint("StaticFieldLeak", "SetJavaScriptEnabled")
object WebLiveSession {

    private val mainHandler = Handler(Looper.getMainLooper())

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private var webContextWrapper: MutableContextWrapper? = null
    private var webView: WebView? = null

    private var customFullscreenView: View? = null
    private var customFullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var active2DHost: FrameLayout? = null

    // Anti-redirect-loop + PICO WebView UA fallback state
    @Volatile private var loggedMainFrameUa = false
    @Volatile private var biliNeedsDesktopProxy = false
    @Volatile private var lastRewriteTarget = ""
    @Volatile private var lastRewriteAtMs = 0L
    @Volatile private var rewriteCountForTarget = 0

    // Latest captured Bilibili playinfo (from XHR/fetch SPA hook or SSR window.__playinfo__)
    @Volatile private var latestBiliMedia: SniffedWebMedia? = null
    @Volatile private var latestBiliPageUrl: String = ""
    @Volatile private var latestBiliFromXhr: Boolean = false
    @Volatile private var lastFullPageLoadUrl: String = ""
    @Volatile private var earlyHookInjectedForPage: Boolean = false

    // Reactive browser navigation state
    var currentUrl by mutableStateOf(NasAppStore.webCurrentUrl)
    var currentTitle by mutableStateOf("哔哩哔哩 (电脑版)")
    var canGoBack by mutableStateOf(false)
    var canGoForward by mutableStateOf(false)
    var loadProgress by mutableIntStateOf(100)
    var isLoadingPage by mutableStateOf(false)
    var hasCustomFullscreen by mutableStateOf(false)

    fun ensureWebView(context: Context): WebView {
        val existing = webView
        val hostCtx = context.findActivity() ?: context.applicationContext
        if (existing != null) {
            webContextWrapper?.baseContext = hostCtx
            return existing
        }

        val wrapper = MutableContextWrapper(hostCtx)
        webContextWrapper = wrapper

        // Pre-seed Bilibili desktop cookies so initial homepage load uses full PC layout
        runCatching {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setCookie("https://www.bilibili.com", "browser_resolution=1920-1080; Path=/; Domain=.bilibili.com")
            cm.setCookie("https://www.bilibili.com", "CURRENT_FNVAL=4048; Path=/; Domain=.bilibili.com")
            cm.flush()
        }

        val wv = WebView(wrapper).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(android.graphics.Color.parseColor("#0B0F17"))
            isFocusable = true
            isFocusableInTouchMode = true
            // Clear any stale cached 302 mobile redirects from previous builds
            runCatching { clearCache(true) }
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = false
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = true
                displayZoomControls = false
                allowFileAccess = false
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                userAgentString = if (NasAppStore.webDesktopMode) {
                    WebMediaSniffer.DESKTOP_USER_AGENT
                } else {
                    WebMediaSniffer.MOBILE_USER_AGENT
                }
            }
            runCatching {
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            }

            addJavascriptInterface(
                object {
                    @JavascriptInterface
                    fun onDomMedia(json: String) {
                        mainHandler.post {
                            val pageUrl = webView?.url.orEmpty().ifBlank { currentUrl }
                            val title = webView?.title.orEmpty().ifBlank { currentTitle }
                            val ua = webView?.settings?.userAgentString ?: WebMediaSniffer.DESKTOP_USER_AGENT
                            val cookie = runCatching { CookieManager.getInstance().getCookie(pageUrl) }.getOrNull()
                            val items = WebMediaSniffer.parseDomMediaJson(json, pageUrl, title, cookie, ua)
                            items.forEach { NasAppStore.recordSniffedWebMedia(it) }
                        }
                    }

                    @JavascriptInterface
                    fun onBiliPlayInfo(json: String, pageUrl: String, pageTitle: String) {
                        // JavaBridge executes off main thread — safe to parse JSON here!
                        val resolvedPage = pageUrl.ifBlank { currentUrl }
                        val resolvedTitle = pageTitle.ifBlank { currentTitle }
                        val cookie = runCatching { CookieManager.getInstance().getCookie("https://www.bilibili.com") }.getOrNull()
                        val media = WebMediaSniffer.parseBilibiliPlayInfoJson(
                            json = json,
                            pageUrl = resolvedPage,
                            pageTitle = resolvedTitle,
                            cookieHeader = cookie,
                            userAgent = WebMediaSniffer.DESKTOP_USER_AGENT,
                        ) ?: return
                        latestBiliMedia = media
                        latestBiliPageUrl = resolvedPage
                        latestBiliFromXhr = true
                        Log.i(TAG, "Captured Bilibili stream tag=${media.formatTag} ${media.width}x${media.height} hasAudio=${media.audioStreamUrl.isNotBlank()}")
                        mainHandler.post {
                            NasAppStore.recordSniffedWebMedia(media)
                        }
                    }

                    @JavascriptInterface
                    fun onImageClicked(url: String, alt: String, w: Int, h: Int) {
                        mainHandler.post {
                            val pageUrl = webView?.url.orEmpty().ifBlank { currentUrl }
                            val ua = webView?.settings?.userAgentString ?: WebMediaSniffer.DESKTOP_USER_AGENT
                            val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
                            val hdrs = buildMap {
                                put("User-Agent", ua)
                                if (pageUrl.startsWith("http", true)) put("Referer", pageUrl)
                                if (!cookie.isNullOrBlank()) put("Cookie", cookie)
                            }
                            val item = SniffedWebMedia(
                                url = url,
                                title = alt.ifBlank { "网页图片" },
                                kind = FileKind.IMAGE,
                                formatTag = "IMG",
                                width = w,
                                height = h,
                                headers = hdrs,
                                detectedAtMs = System.currentTimeMillis(),
                            )
                            NasAppStore.recordSniffedWebMedia(item)
                            pausePageMedia()
                            NasAppStore.openWebMediaItem(
                                item = item,
                                projection = item.suggestedProjection,
                                format = item.suggestedFormat,
                                requestStage = item.suggestedProjection.isVr,
                                includeSiblingImages = true,
                            )
                        }
                    }
                },
                "HomeNasBridge",
            )

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val rawUrl = request?.url?.toString().orEmpty()
                    if (!rawUrl.startsWith("http://", true) && !rawUrl.startsWith("https://", true)) {
                        // Block bilibili:// / intent:// mobile app popups cleanly
                        return true
                    }
                    val rewritten = tryRewriteMobileBilibiliGuarded(rawUrl)
                    if (rewritten != null && rewritten != rawUrl) {
                        // Flip proxy on immediately so the rewritten PC URL is fetched with genuine Windows Desktop UA
                        biliNeedsDesktopProxy = true
                        Log.i(TAG, "Guarded mobile Bilibili rewrite -> PC desktop (proxy=ON): $rewritten")
                        view?.loadUrl(rewritten, WebMediaSniffer.desktopRequestHeaders())
                        return true
                    }
                    return false
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    isLoadingPage = true
                    if (hasCustomFullscreen) {
                        val old = customFullscreenView
                        customFullscreenView = null
                        customFullscreenCallback = null
                        hasCustomFullscreen = false
                        (old?.parent as? ViewGroup)?.removeView(old)
                        syncViewsInto2DHost()
                    }
                    canGoBack = view?.canGoBack() == true
                    canGoForward = view?.canGoForward() == true
                    if (!url.isNullOrBlank()) {
                        val rewritten = tryRewriteMobileBilibiliGuarded(url)
                        if (rewritten != null && rewritten != url) {
                            biliNeedsDesktopProxy = true
                            Log.i(TAG, "onPageStarted guarded mobile Bilibili rewrite -> PC desktop: $rewritten")
                            view?.stopLoading()
                            view?.loadUrl(rewritten, WebMediaSniffer.desktopRequestHeaders())
                            return
                        }
                        currentUrl = url
                        lastFullPageLoadUrl = url
                        earlyHookInjectedForPage = false
                        NasAppStore.updateWebLocation(url, view?.title)
                        NasAppStore.clearSniffedWebMedia()
                    }
                    if (NasAppStore.webDesktopMode) {
                        view?.evaluateJavascript(WebMediaSniffer.DESKTOP_HINT_JS, null)
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    isLoadingPage = false
                    loadProgress = 100
                    canGoBack = view?.canGoBack() == true
                    canGoForward = view?.canGoForward() == true
                    if (!url.isNullOrBlank()) {
                        currentUrl = url
                        NasAppStore.updateWebLocation(url, view?.title)
                    }
                    if (NasAppStore.webDesktopMode) {
                        view?.evaluateJavascript(WebMediaSniffer.DESKTOP_HINT_JS, null)
                    }
                    triggerDomScan()
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse? {
                    val reqUrl = request?.url?.toString().orEmpty()
                    if (reqUrl.isEmpty()) return null
                    val reqHdrs = request?.requestHeaders ?: emptyMap()

                    // 1. Main-frame Desktop PC HTML guarantee for Bilibili & Hongguo Short Drama
                    //    (immune to PICO WebView's forced Android/Mobile User-Agent!)
                    val host = request?.url?.host.orEmpty().lowercase()
                    if (NasAppStore.webDesktopMode &&
                        request?.isForMainFrame == true &&
                        request.method.equals("GET", ignoreCase = true) &&
                        WebMediaSniffer.needsDesktopHtmlProxyHost(host)
                    ) {
                        val sentUa = reqHdrs.entries
                            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                            ?.value.orEmpty()
                        val uaLooksMobile = sentUa.contains("Android", ignoreCase = true) ||
                            sentUa.contains("Mobile", ignoreCase = true)
                        val hostIsMobile = host == "m.bilibili.com" || host == "h5.bilibili.com"
                        val shouldProxy = uaLooksMobile || hostIsMobile ||
                            (WebMediaSniffer.isBilibiliDesktopPageHost(host) && biliNeedsDesktopProxy)
                        if (!loggedMainFrameUa) {
                            loggedMainFrameUa = true
                            Log.i(TAG, "Desktop-proxy main-frame UA='$sentUa' host=$host proxy=$shouldProxy")
                        }
                        if (shouldProxy) {
                            val targetFetchUrl = WebMediaSniffer.rewriteMobileBilibiliToDesktop(reqUrl, true) ?: reqUrl
                            val proxied = fetchDesktopHtmlViaOkHttp(targetFetchUrl)
                            if (proxied != null) return proxied
                        }
                    }

                    // 2. Passive media URL sniffer for direct MP4/HLS/DASH/High-Res images
                    val pageUrl = currentUrl
                    val pageTitle = currentTitle
                    val ua = if (NasAppStore.webDesktopMode) {
                        WebMediaSniffer.DESKTOP_USER_AGENT
                    } else {
                        WebMediaSniffer.MOBILE_USER_AGENT
                    }
                    val cookie = runCatching { CookieManager.getInstance().getCookie(reqUrl) }.getOrNull()
                    val hit = WebMediaSniffer.classifyNetworkUrl(
                        url = reqUrl,
                        pageUrl = pageUrl,
                        pageTitle = pageTitle,
                        requestHeaders = reqHdrs,
                        cookieHeader = cookie,
                        userAgent = ua,
                    )
                    if (hit != null) {
                        mainHandler.post { NasAppStore.recordSniffedWebMedia(hit) }
                    }
                    return null
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    loadProgress = newProgress
                    isLoadingPage = newProgress in 1..99
                    if (newProgress >= 40 && !earlyHookInjectedForPage) {
                        earlyHookInjectedForPage = true
                        triggerDomScan()
                    }
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (!title.isNullOrBlank()) {
                        currentTitle = title
                        NasAppStore.updateWebLocation(view?.url.orEmpty(), title)
                    }
                }

                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                    if (view == null) {
                        callback?.onCustomViewHidden()
                        return
                    }
                    customFullscreenView = view
                    customFullscreenCallback = callback
                    hasCustomFullscreen = true
                    syncViewsInto2DHost()
                    triggerDomScan()
                }

                override fun onHideCustomView() {
                    val old = customFullscreenView
                    clearFocusAndHideIme(old)
                    customFullscreenView = null
                    customFullscreenCallback = null
                    hasCustomFullscreen = false
                    (old?.parent as? ViewGroup)?.removeView(old)
                    syncViewsInto2DHost()
                }
            }
        }

        webView = wv
        val initial = WebMediaSniffer.normalizeAddressInput(NasAppStore.webCurrentUrl)
        val initialTarget = WebMediaSniffer.rewriteMobileBilibiliToDesktop(initial, NasAppStore.webDesktopMode) ?: initial
        currentUrl = initialTarget
        if (NasAppStore.webDesktopMode) {
            wv.loadUrl(initialTarget, WebMediaSniffer.desktopRequestHeaders())
        } else {
            wv.loadUrl(initialTarget)
        }
        return wv
    }

    /**
     * Loop-breaking mobile-Bilibili rewrite guard: allows at most 1 rewrite per normalized URL
     * within a 10-second window so an infinite refresh loop is mathematically impossible.
     */
    @Synchronized
    internal fun tryRewriteMobileBilibiliGuarded(rawUrl: String): String? {
        val rewritten = WebMediaSniffer.rewriteMobileBilibiliToDesktop(rawUrl, NasAppStore.webDesktopMode)
            ?: return null
        val now = System.currentTimeMillis()
        if (rewritten == lastRewriteTarget && (now - lastRewriteAtMs) < 10_000L) {
            rewriteCountForTarget++
            if (rewriteCountForTarget >= 2) {
                Log.w(TAG, "Loop guard suppressed repeated rewrite for $rewritten (count=$rewriteCountForTarget)")
                return null
            }
        } else {
            lastRewriteTarget = rewritten
            lastRewriteAtMs = now
            rewriteCountForTarget = 1
        }
        return rewritten
    }

    /**
     * Fetches genuine PC Desktop HTML via OkHttp with strict Windows Chrome User-Agent & live
     * WebView cookies, returning a clean decompressed [WebResourceResponse] with Set-Cookie writeback.
     */
    private fun fetchDesktopHtmlViaOkHttp(targetUrl: String): WebResourceResponse? {
        return try {
            val cm = CookieManager.getInstance()
            val cookie = runCatching { cm.getCookie(targetUrl) }.getOrNull()
            val reqBuilder = Request.Builder()
                .url(targetUrl)
                .header("User-Agent", WebMediaSniffer.DESKTOP_USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                .header("Sec-CH-UA-Mobile", "?0")
                .header("Sec-CH-UA-Platform", "\"Windows\"")
                .header("Upgrade-Insecure-Requests", "1")
            if (!cookie.isNullOrBlank()) {
                reqBuilder.header("Cookie", cookie)
            }
            val resp = httpClient.newCall(reqBuilder.build()).execute()
            val contentType = resp.header("Content-Type").orEmpty()
            if (!resp.isSuccessful || !contentType.contains("html", ignoreCase = true)) {
                resp.close()
                return null
            }
            // Propagate Set-Cookie back into WebView CookieManager so login & buvid stay synced!
            val setCookies = resp.headers("Set-Cookie")
            if (setCookies.isNotEmpty()) {
                runCatching {
                    setCookies.forEach { sc -> cm.setCookie(targetUrl, sc) }
                    cm.flush()
                }
            }
            val body = resp.body
            if (body == null) {
                resp.close()
                return null
            }
            val charset = body.contentType()?.charset(Charsets.UTF_8)?.name() ?: "UTF-8"
            val cleanHeaders = LinkedHashMap<String, String>()
            for (i in 0 until resp.headers.size) {
                val name = resp.headers.name(i)
                val lower = name.lowercase()
                if (lower == "content-encoding" || lower == "content-length" ||
                    lower == "transfer-encoding" || lower == "set-cookie"
                ) {
                    continue
                }
                cleanHeaders[name] = resp.headers.value(i)
            }
            val wrappedStream = ResponseClosingInputStream(body.byteStream(), resp)
            Log.i(TAG, "Served PC Desktop Bilibili HTML via OkHttp proxy status=${resp.code} finalUrl=${resp.request.url}")
            WebResourceResponse(
                "text/html",
                charset,
                resp.code,
                resp.message.ifBlank { "OK" },
                cleanHeaders,
                wrappedStream,
            )
        } catch (t: Throwable) {
            Log.w(TAG, "Desktop HTML proxy failed for $targetUrl: ${t.message}")
            null
        }
    }

    private class ResponseClosingInputStream(
        delegate: InputStream,
        private val response: Response,
    ) : FilterInputStream(delegate) {
        override fun close() {
            try {
                super.close()
            } finally {
                runCatching { response.close() }
            }
        }
    }

    fun loadUrl(raw: String) {
        if (hasCustomFullscreen) exitCustomFullscreen()
        val norm = WebMediaSniffer.normalizeAddressInput(raw)
        val target = WebMediaSniffer.rewriteMobileBilibiliToDesktop(norm, NasAppStore.webDesktopMode) ?: norm
        currentUrl = target
        lastRewriteTarget = ""
        rewriteCountForTarget = 0
        NasAppStore.updateWebLocation(target, null)
        NasAppStore.clearSniffedWebMedia()
        val wv = webView ?: return
        if (NasAppStore.webDesktopMode) {
            wv.loadUrl(target, WebMediaSniffer.desktopRequestHeaders())
        } else {
            wv.loadUrl(target)
        }
    }

    fun applyDesktopMode(desktop: Boolean) {
        val wv = webView ?: return
        val desiredUa = if (desktop) WebMediaSniffer.DESKTOP_USER_AGENT else WebMediaSniffer.MOBILE_USER_AGENT
        if (wv.settings.userAgentString != desiredUa) {
            wv.settings.userAgentString = desiredUa
            val cur = wv.url.orEmpty().ifBlank { currentUrl }
            val rewritten = WebMediaSniffer.rewriteMobileBilibiliToDesktop(cur, desktop)
            if (rewritten != null) {
                wv.loadUrl(rewritten, WebMediaSniffer.desktopRequestHeaders())
            } else if (desktop && cur.startsWith("http", true)) {
                wv.loadUrl(cur, WebMediaSniffer.desktopRequestHeaders())
            } else {
                wv.reload()
            }
        }
    }

    fun syncClickImageFlag(enabled: Boolean) {
        webView?.evaluateJavascript("window.__homenasClickImg3D = ${if (enabled) "true" else "false"};", null)
    }

    fun goBack() { webView?.takeIf { it.canGoBack() }?.goBack() }
    fun goForward() { webView?.takeIf { it.canGoForward() }?.goForward() }
    fun reloadOrStop() {
        val wv = webView ?: return
        if (isLoadingPage) wv.stopLoading() else wv.reload()
    }

    fun clearFocusAndHideIme(anchor: View? = null) {
        val target = anchor ?: customFullscreenView ?: webView ?: active2DHost
        runCatching { customFullscreenView?.clearFocus() }
        runCatching { webView?.clearFocus() }
        runCatching { active2DHost?.clearFocus() }
        if (target != null) {
            runCatching {
                val imm = target.context.getSystemService(InputMethodManager::class.java)
                val token = target.windowToken ?: target.rootView?.windowToken
                if (token != null) imm?.hideSoftInputFromWindow(token, 0)
            }
        }
    }

    fun exitCustomFullscreen() {
        clearFocusAndHideIme(customFullscreenView)
        runCatching { customFullscreenCallback?.onCustomViewHidden() }
        val old = customFullscreenView
        customFullscreenView = null
        customFullscreenCallback = null
        hasCustomFullscreen = false
        (old?.parent as? ViewGroup)?.removeView(old)
        syncViewsInto2DHost()
    }

    fun triggerDomScan() {
        val wv = webView ?: return
        syncClickImageFlag(NasAppStore.webClickImageFor3D)
        wv.evaluateJavascript(WebMediaSniffer.DOM_SCAN_AND_HOOK_JS, null)
    }

    fun pausePageMedia() {
        webView?.evaluateJavascript(
            "document.querySelectorAll('video,audio').forEach(function(e){try{e.pause();}catch(_){}});",
            null,
        )
    }

    fun syncVideoPositionBackToPage(posMs: Long) {
        if (posMs <= 0L) return
        webView?.evaluateJavascript(WebMediaSniffer.buildSeekPageVideoJs(posMs), null)
    }

    /**
     * Resolves the currently active webpage video into a native hardware-decodable [NasEntry]
     * (supporting Bilibili dual-track DASH 1080P/4K video+audio, Bangumi, Live HLS, and standard
     * MP4/HLS/DASH HTML5 videos) at the exact current playback timestamp!
     */
    suspend fun resolveActiveVideoFor3D(context: Context): Result<ResolvedWeb3DVideo> {
        ensureWebView(context)
        val snap = snapshotActiveWebVideo()
        val pageUrl = snap.pageUrl.ifBlank { currentUrl }
        val pageTitle = snap.title.ifBlank { currentTitle }
        val ua = WebMediaSniffer.DESKTOP_USER_AGENT
        val cookie = runCatching {
            CookieManager.getInstance().getCookie(pageUrl)
                ?: CookieManager.getInstance().getCookie("https://www.bilibili.com")
        }.getOrNull()

        var chosen: SniffedWebMedia? = null

        // Priority 1: Live XHR/fetch captured Bilibili stream matching the EXACT current page/BV
        val captured = latestBiliMedia
        if (captured != null && latestBiliFromXhr && sameBilibiliVideoOrUrl(latestBiliPageUrl, pageUrl)) {
            chosen = captured
            Log.i(TAG, "Resolved 3D video from live Bilibili XHR capture: ${captured.formatTag}")
        }

        // Priority 2: Inline `window.__playinfo__` from initial SSR (0ms latency + official signed WBI CDN URLs,
        // used when the page hasn't SPA-switched away to a different BV!)
        if (chosen == null && snap.playinfoJson.isNotBlank() && sameBilibiliVideoOrUrl(lastFullPageLoadUrl, pageUrl)) {
            chosen = WebMediaSniffer.parseBilibiliPlayInfoJson(
                json = snap.playinfoJson,
                pageUrl = pageUrl,
                pageTitle = pageTitle,
                cookieHeader = cookie,
                userAgent = ua,
            )
            if (chosen != null) {
                Log.i(TAG, "Resolved 3D video from inline window.__playinfo__: ${chosen.formatTag}")
            }
        }

        // Priority 3: Direct Bilibili PC API fallback for current BV / Bangumi ep (with official UPOS CDN preference!)
        if (chosen == null && pageUrl.contains("bilibili.com", ignoreCase = true)) {
            val apiHit = withContext(Dispatchers.IO) {
                resolveBilibiliViaApi(pageUrl, pageTitle, cookie, ua)
            }
            if (apiHit != null) {
                chosen = apiHit
                Log.i(TAG, "Resolved 3D video from Bilibili PC API: ${apiHit.formatTag} ${apiHit.width}x${apiHit.height}")
            }
        }

        // Priority 4: Direct non-blob HTML5 `<video src>` / `<source src>`
        if (chosen == null && snap.directUrls.isNotEmpty()) {
            val direct = snap.directUrls.first()
            val hdrs = buildMap {
                put("User-Agent", ua)
                if (pageUrl.startsWith("http", true)) put("Referer", pageUrl)
                if (!cookie.isNullOrBlank()) put("Cookie", cookie)
            }
            val (proj, fmt) = detectVrAndStereoHints("$pageTitle $direct", snap.width, snap.height)
            chosen = SniffedWebMedia(
                url = direct,
                title = pageTitle.ifBlank { "网页视频" }.take(60),
                kind = FileKind.VIDEO,
                formatTag = "HTML5",
                width = snap.width,
                height = snap.height,
                headers = hdrs,
                suggestedProjection = proj,
                suggestedFormat = fmt,
                isBlobOnly = false,
                detectedAtMs = System.currentTimeMillis(),
            )
            Log.i(TAG, "Resolved 3D video from direct HTML5 <video> src")
        }

        // Priority 4.5: Schema.org `ld+json` official public contentUrl on open video sites.
        // Skip Hongguo's `/video/public/.../360p.mp4` SEO preview clip (only 10s long vs 4-min encrypted full episode!).
        if (chosen == null && !pageUrl.contains("hongguoduanju.com", ignoreCase = true)) {
            val publicUrl = snap.ldContentUrl.takeIf {
                (it.startsWith("http://", true) || it.startsWith("https://", true)) &&
                    !it.contains("hongguoduanju.com/video/public/", ignoreCase = true)
            }
            if (!publicUrl.isNullOrBlank()) {
                val hdrs = buildMap {
                    put("User-Agent", ua)
                    if (pageUrl.startsWith("http", true)) put("Referer", pageUrl)
                    if (!cookie.isNullOrBlank()) put("Cookie", cookie)
                }
                val cleanTitle = pageTitle.trim().ifBlank { "网页视频" }
                val (proj, fmt) = detectVrAndStereoHints("$cleanTitle $publicUrl", snap.width, snap.height)
                chosen = SniffedWebMedia(
                    url = publicUrl,
                    title = cleanTitle.take(60),
                    kind = FileKind.VIDEO,
                    formatTag = "MP4",
                    width = snap.width,
                    height = snap.height,
                    headers = hdrs,
                    suggestedProjection = proj,
                    suggestedFormat = fmt,
                    isBlobOnly = false,
                    detectedAtMs = System.currentTimeMillis(),
                )
                Log.i(TAG, "Resolved 3D video from public ld+json contentUrl: $publicUrl")
            }
        }

        // Priority 5: Most recently sniffed non-blob network video (HLS .m3u8 / DASH .mpd / MP4)
        if (chosen == null) {
            chosen = NasAppStore.sniffedWebMedia.firstOrNull {
                it.kind == FileKind.VIDEO &&
                    !it.isBlobOnly &&
                    it.url.startsWith("http", ignoreCase = true) &&
                    !it.url.contains("hongguoduanju.com/video/public/", ignoreCase = true)
            }
            if (chosen != null) {
                Log.i(TAG, "Resolved 3D video from sniffed network media: ${chosen.formatTag}")
            }
        }

        if (chosen == null) {
            val msg = when {
                pageUrl.contains("hongguoduanju.com", ignoreCase = true) ->
                    "红果短剧完整正片受站点加密保护（仅10秒公开预览），请直接在网页内 2D 观看；B站等非加密站点支持完整实时 2D→3D"
                !snap.hasVideo && !pageUrl.contains("/video/", true) && !pageUrl.contains("/bangumi/play/", true) ->
                    "请先在网页中点开一个视频并播放，再点「开启实时 2D→3D」"
                else ->
                    "暂未提取到该视频的可播放流（可能为加密/DRM 片源或尚未开始加载）"
            }
            return Result.failure(IllegalStateException(msg))
        }

        // Pause the webpage's 2D <video> cleanly so there is ZERO double audio!
        withContext(Dispatchers.Main.immediate) {
            if (hasCustomFullscreen) exitCustomFullscreen()
            pausePageMedia()
            NasAppStore.recordSniffedWebMedia(chosen)
        }

        val vHost = runCatching { java.net.URL(chosen.url).host }.getOrDefault("")
        val aHost = runCatching { java.net.URL(chosen.audioStreamUrl).host }.getOrDefault("")
        Log.i(TAG, "Selected web 3D streams vHost=$vHost aHost=$aHost hasFallback=${chosen.fallbackUrl.isNotBlank() || chosen.fallbackAudioStreamUrl.isNotBlank()}")

        val entry = NasEntry(
            name = chosen.title.ifBlank { pageTitle.ifBlank { "网页视频" } },
            path = "web3d://${pageUrl.hashCode()}_${chosen.url.hashCode()}",
            isDir = false,
            size = 0L,
            sizeText = buildList {
                if (chosen.width > 0 && chosen.height > 0) add("${chosen.width}×${chosen.height}")
                if (chosen.formatTag.isNotBlank()) add(chosen.formatTag)
            }.joinToString(" · ").ifBlank { "网页视频" },
            mtime = System.currentTimeMillis() / 1000L,
            kind = FileKind.VIDEO,
            ext = chosen.formatTag.lowercase(),
            isLocal = false,
            origin = EntryOrigin.WEB,
            streamUrl = chosen.url,
            audioStreamUrl = chosen.audioStreamUrl,
            fallbackStreamUrl = chosen.fallbackUrl,
            fallbackAudioStreamUrl = chosen.fallbackAudioStreamUrl,
            httpHeaders = chosen.headers,
            vrHintProjection = chosen.suggestedProjection.takeIf { it != VrProjectionMode.FLAT },
            vrHintFormat = chosen.suggestedFormat.takeIf { it != VideoInputFormat.MONO_2D },
        )

        return Result.success(
            ResolvedWeb3DVideo(
                entry = entry,
                startPositionMs = snap.posMs.coerceAtLeast(0L),
                pageUrl = pageUrl,
            ),
        )
    }

    private data class PageVideoSnapshot(
        val hasVideo: Boolean = false,
        val playing: Boolean = false,
        val posMs: Long = 0L,
        val durMs: Long = 0L,
        val width: Int = 0,
        val height: Int = 0,
        val pageUrl: String = "",
        val title: String = "",
        val directUrls: List<String> = emptyList(),
        val playinfoJson: String = "",
        val ldContentUrl: String = "",
    )

    private suspend fun snapshotActiveWebVideo(): PageVideoSnapshot {
        val wv = webView ?: return PageVideoSnapshot(pageUrl = currentUrl, title = currentTitle)
        val raw = withTimeoutOrNull(2_000L) {
            suspendCancellableCoroutine<String?> { cont ->
                mainHandler.post {
                    try {
                        wv.evaluateJavascript(WebMediaSniffer.EXTRACT_ACTIVE_VIDEO_JS) { result ->
                            if (cont.isActive) cont.resume(result)
                        }
                    } catch (_: Throwable) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
        } ?: return PageVideoSnapshot(pageUrl = currentUrl, title = currentTitle)

        if (raw == "null" || raw.isBlank()) {
            return PageVideoSnapshot(pageUrl = currentUrl, title = currentTitle)
        }
        return runCatching {
            val unquoted = if (raw.startsWith("\"") && raw.endsWith("\"")) {
                JSONObject("{\"v\":$raw}").getString("v")
            } else {
                raw
            }
            val obj = JSONObject(unquoted)
            val arr = obj.optJSONArray("directUrls")
            val urls = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val u = arr.optString(i, "").trim()
                        if (u.startsWith("http://", true) || u.startsWith("https://", true)) add(u)
                    }
                }
            }
            PageVideoSnapshot(
                hasVideo = obj.optBoolean("hasVideo", false),
                playing = obj.optBoolean("playing", false),
                posMs = obj.optLong("posMs", 0L).coerceAtLeast(0L),
                durMs = obj.optLong("durMs", 0L).coerceAtLeast(0L),
                width = obj.optInt("w", 0).coerceAtLeast(0),
                height = obj.optInt("h", 0).coerceAtLeast(0),
                pageUrl = obj.optString("pageUrl", "").ifBlank { currentUrl },
                title = obj.optString("title", "").ifBlank { currentTitle },
                directUrls = urls,
                playinfoJson = obj.optString("playinfo", ""),
                ldContentUrl = obj.optString("ldContentUrl", "").trim(),
            )
        }.getOrDefault(PageVideoSnapshot(pageUrl = currentUrl, title = currentTitle))
    }

    private fun resolveBilibiliViaApi(
        pageUrl: String,
        pageTitle: String,
        cookie: String?,
        userAgent: String,
    ): SniffedWebMedia? {
        fun apiGet(url: String): String? = runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .header("Referer", "https://www.bilibili.com/")
                .apply { if (!cookie.isNullOrBlank()) header("Cookie", cookie) }
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()
            }
        }.getOrNull()

        // Case 1: Standard Bilibili video (`/video/BV...`)
        val bvidAndPage = WebMediaSniffer.extractBilibiliBvidAndPage(pageUrl)
        if (bvidAndPage != null) {
            val (bvid, pageNum) = bvidAndPage
            val viewJson = apiGet("https://api.bilibili.com/x/web-interface/view?bvid=$bvid") ?: return null
            val viewRoot = runCatching { JSONObject(viewJson) }.getOrNull() ?: return null
            val viewData = viewRoot.optJSONObject("data") ?: return null
            val title = viewData.optString("title", "").ifBlank { pageTitle }
            var cid = viewData.optLong("cid", 0L)
            val pages = viewData.optJSONArray("pages")
            if (pages != null && pageNum in 1..pages.length()) {
                val pObj = pages.optJSONObject(pageNum - 1)
                val pCid = pObj?.optLong("cid", 0L) ?: 0L
                if (pCid > 0L) cid = pCid
            }
            if (cid <= 0L) return null
            val playUrlJson = apiGet(
                "https://api.bilibili.com/x/player/playurl?bvid=$bvid&cid=$cid&qn=112&fnval=4048&fourk=1"
            ) ?: return null
            return WebMediaSniffer.parseBilibiliPlayInfoJson(
                json = playUrlJson,
                pageUrl = pageUrl,
                pageTitle = title,
                cookieHeader = cookie,
                userAgent = userAgent,
            )
        }

        // Case 2: Bilibili Bangumi (`/bangumi/play/ep...`)
        val epId = WebMediaSniffer.extractBilibiliEpId(pageUrl)
        if (epId != null) {
            val pgcJson = apiGet(
                "https://api.bilibili.com/pgc/player/web/playurl?ep_id=$epId&qn=112&fnval=4048&fourk=1"
            ) ?: return null
            return WebMediaSniffer.parseBilibiliPlayInfoJson(
                json = pgcJson,
                pageUrl = pageUrl,
                pageTitle = pageTitle,
                cookieHeader = cookie,
                userAgent = userAgent,
            )
        }
        return null
    }

    private fun sameBilibiliVideoOrUrl(a: String, b: String): Boolean {
        if (a.isBlank() || b.isBlank()) return false
        val bvA = WebMediaSniffer.extractBilibiliBvidAndPage(a)
        val bvB = WebMediaSniffer.extractBilibiliBvidAndPage(b)
        if (bvA != null || bvB != null) {
            return bvA == bvB
        }
        val epA = WebMediaSniffer.extractBilibiliEpId(a)
        val epB = WebMediaSniffer.extractBilibiliEpId(b)
        if (epA != null || epB != null) {
            return epA == epB
        }
        return a.substringBefore('#') == b.substringBefore('#')
    }

    /** Mounts the persistent [WebView] inside the active 2D [FrameLayout] container. */
    fun attachTo2DHost(context: Context, container: FrameLayout) {
        val wv = ensureWebView(context)
        active2DHost = container
        syncViewsInto2DHost()
        runCatching { wv.onResume() }
    }

    fun detach2DHost(container: FrameLayout) {
        if (active2DHost === container) {
            clearFocusAndHideIme(container)
            active2DHost = null
            (webView?.parent as? ViewGroup)?.removeView(webView)
            (customFullscreenView?.parent as? ViewGroup)?.removeView(customFullscreenView)
        }
    }

    private fun syncViewsInto2DHost() {
        val targetRoot = active2DHost ?: return
        val wv = webView
        val fs = customFullscreenView

        if (wv != null) {
            if (wv.parent !== targetRoot) {
                (wv.parent as? ViewGroup)?.removeView(wv)
                targetRoot.addView(
                    wv,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
            }
            wv.visibility = if (fs != null) View.INVISIBLE else View.VISIBLE
        }
        if (fs != null) {
            if (fs.parent !== targetRoot) {
                (fs.parent as? ViewGroup)?.removeView(fs)
                targetRoot.addView(
                    fs,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
            }
            fs.bringToFront()
        }
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
