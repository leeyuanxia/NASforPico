package com.homenas.pico.data

import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Pure media URL sniffer, Bilibili DASH/DURL/Live stream extractor, and DOM bridge parser for
 * the built-in 3D/VR Spatial Web Browser.
 *
 * Extracts playable video streams (Bilibili dual-track DASH video+audio `.m4s`, MP4, HLS `.m3u8`,
 * DASH `.mpd`, WebM, MKV) and high-res photos along with exact `Referer` / `User-Agent` / `Cookie`
 * headers so web media plays natively inside HomeNAS's GPU real-time 2D→3D and VR 180°/360° engine
 * without any VirtualDisplay mirroring.
 */
object WebMediaSniffer {

    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    const val MOBILE_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15; PICO) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val BVID_REGEX = Regex("""/(BV[0-9A-Za-z]{10,12})""", RegexOption.IGNORE_CASE)
    private val EP_REGEX = Regex("""/bangumi/play/ep(\d+)""", RegexOption.IGNORE_CASE)
    private val PAGE_NUM_REGEX = Regex("""[?&]p=(\d+)""")
    private val HONGGUO_PLAYER_VID_REGEX = Regex("""/player/\d+/(v\d+_[0-9A-Za-z_-]{6,})""", RegexOption.IGNORE_CASE)

    /**
     * Converts mobile Bilibili URLs (`m.bilibili.com` / `h5.bilibili.com`) to PC desktop URLs.
     * Returns `null` if [desktopMode] is false or URL is not a mobile Bilibili host.
     */
    fun rewriteMobileBilibiliToDesktop(url: String, desktopMode: Boolean): String? {
        if (!desktopMode) return null
        val u = runCatching { URL(url) }.getOrNull() ?: return null
        val host = u.host.lowercase()
        if (host != "m.bilibili.com" && host != "h5.bilibili.com") return null
        val path = u.path.orEmpty()
        val query = u.query?.takeIf { it.isNotBlank() }?.let { "?$it" }.orEmpty()
        return when {
            path.startsWith("/space/") -> "https://space.bilibili.com/${path.removePrefix("/space/")}$query"
            path.startsWith("/search") -> "https://search.bilibili.com/all$query"
            path.isBlank() || path == "/" -> "https://www.bilibili.com/"
            else -> "https://www.bilibili.com$path$query"
        }
    }

    /** True for Bilibili main browsing hosts that should always receive full PC Desktop HTML. */
    fun isBilibiliDesktopPageHost(host: String): Boolean {
        val h = host.lowercase()
        return h == "www.bilibili.com" ||
            h == "bilibili.com" ||
            h == "m.bilibili.com" ||
            h == "h5.bilibili.com" ||
            h == "search.bilibili.com" ||
            h == "space.bilibili.com" ||
            h == "live.bilibili.com" ||
            h == "t.bilibili.com"
    }

    /** True for Hongguo Short Drama official PC web hosts (`hongguoduanju.com`). */
    fun isHongguoHost(host: String): Boolean {
        val h = host.lowercase()
        return h == "hongguoduanju.com" || h == "www.hongguoduanju.com"
    }

    /** True for desktop-preferred sites where PICO WebView's mobile UA triggers mobile redirects/interstitials. */
    fun needsDesktopHtmlProxyHost(host: String): Boolean =
        isBilibiliDesktopPageHost(host) || isHongguoHost(host)

    /** Extracts the official public clear MP4 URL from a Hongguo `/player/<series>/<vid>` URL when present. */
    fun extractHongguoPublicMp4Url(url: String): String? {
        val m = HONGGUO_PLAYER_VID_REGEX.find(url) ?: return null
        val vid = m.groupValues[1]
        return "https://hongguoduanju.com/video/public/$vid/360p.mp4"
    }

    /** Standard extra headers that ask Chromium-aware sites (including Bilibili) for full PC Desktop HTML. */
    fun desktopRequestHeaders(): Map<String, String> = mapOf(
        "Sec-CH-UA-Mobile" to "?0",
        "Sec-CH-UA-Platform" to "\"Windows\"",
    )

    /** Extracts `(bvid, pageNumber)` from a Bilibili video URL (e.g. `.../video/BV1xx411c7mD?p=2`). */
    fun extractBilibiliBvidAndPage(url: String): Pair<String, Int>? {
        val m = BVID_REGEX.find(url) ?: return null
        val bvid = m.groupValues[1]
        val p = PAGE_NUM_REGEX.find(url)?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        return bvid to p
    }

    /** Extracts Bangumi episode id from `https://www.bilibili.com/bangumi/play/ep12345`. */
    fun extractBilibiliEpId(url: String): Long? =
        EP_REGEX.find(url)?.groupValues?.getOrNull(1)?.toLongOrNull()

    /**
     * Parses Bilibili `window.__playinfo__`, `/x/player/wbi/playurl`, `/x/player/playurl`,
     * `/pgc/player/web/v2/playurl` (Bangumi), or live `getRoomPlayInfo` JSON into a ready-to-play
     * [SniffedWebMedia] with paired `url` (video `.m4s`/`.mp4`/`.m3u8`) and `audioStreamUrl` (`.m4s`).
     */
    fun parseBilibiliPlayInfoJson(
        json: String,
        pageUrl: String,
        pageTitle: String,
        cookieHeader: String?,
        userAgent: String = DESKTOP_USER_AGENT,
    ): SniffedWebMedia? {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val container = root.optJSONObject("data")
            ?: root.optJSONObject("result")?.let { r -> r.optJSONObject("video_info") ?: r }
            ?: root

        val headers = buildBilibiliPlaybackHeaders(pageUrl, cookieHeader, userAgent)
        val cleanTitle = pageTitle
            .replace("_哔哩哔哩_bilibili", "")
            .replace("-哔哩哔哩", "")
            .trim()
            .ifBlank { "哔哩哔哩视频" }
        val now = System.currentTimeMillis()

        // 1. Standard & Bangumi DASH dual-track streams (`dash.video[]` + `dash.audio[]`)
        val dash = container.optJSONObject("dash")
        if (dash != null) {
            val videoArr = dash.optJSONArray("video")
            val bestVideo = selectBestBilibiliVideo(videoArr)
            if (bestVideo != null) {
                val (audioUrl, fallbackAudioUrl) = selectBestBilibiliAudio(dash)
                val (proj, fmt) = detectVrAndStereoHints("$cleanTitle $pageUrl", bestVideo.width, bestVideo.height)
                val resTag = when {
                    bestVideo.height >= 2160 -> "BILI 4K"
                    bestVideo.height >= 1080 -> "BILI 1080P"
                    bestVideo.height >= 720 -> "BILI 720P"
                    bestVideo.height > 0 -> "BILI ${bestVideo.height}P"
                    else -> "BILI DASH"
                }
                return SniffedWebMedia(
                    url = bestVideo.url,
                    fallbackUrl = bestVideo.fallbackUrl,
                    audioStreamUrl = audioUrl.orEmpty(),
                    fallbackAudioStreamUrl = fallbackAudioUrl.orEmpty(),
                    title = cleanTitle.take(60),
                    kind = FileKind.VIDEO,
                    formatTag = resTag,
                    width = bestVideo.width,
                    height = bestVideo.height,
                    headers = headers,
                    suggestedProjection = proj,
                    suggestedFormat = fmt,
                    isBlobOnly = false,
                    detectedAtMs = now,
                )
            }
        }

        // 2. Progressive MP4/FLV fallback (`durl[0].url`)
        val durl = container.optJSONArray("durl")
        if (durl != null && durl.length() > 0) {
            val first = durl.optJSONObject(0)
            val rankedDurl = first?.let { rankBiliStreamUrls(it) }.orEmpty()
            val streamUrl = rankedDurl.firstOrNull().orEmpty()
            if (streamUrl.isNotEmpty()) {
                val (proj, fmt) = detectVrAndStereoHints("$cleanTitle $pageUrl")
                return SniffedWebMedia(
                    url = streamUrl,
                    fallbackUrl = rankedDurl.getOrNull(1).orEmpty(),
                    audioStreamUrl = "",
                    title = cleanTitle.take(60),
                    kind = FileKind.VIDEO,
                    formatTag = "BILI MP4",
                    headers = headers,
                    suggestedProjection = proj,
                    suggestedFormat = fmt,
                    isBlobOnly = false,
                    detectedAtMs = now,
                )
            }
        }

        // 3. Bilibili Live HLS/fMP4 (`playurl_info.playurl.stream`)
        val liveStreams = container.optJSONObject("playurl_info")
            ?.optJSONObject("playurl")
            ?.optJSONArray("stream")
        if (liveStreams != null) {
            var bestLiveUrl = ""
            for (s in 0 until liveStreams.length()) {
                val st = liveStreams.optJSONObject(s) ?: continue
                val proto = st.optString("protocol_name", "")
                val formats = st.optJSONArray("format") ?: continue
                for (f in 0 until formats.length()) {
                    val fmtObj = formats.optJSONObject(f) ?: continue
                    val codecs = fmtObj.optJSONArray("codec") ?: continue
                    for (c in 0 until codecs.length()) {
                        val codecObj = codecs.optJSONObject(c) ?: continue
                        val basePath = codecObj.optString("base_url", "")
                        val urlInfos = codecObj.optJSONArray("url_info") ?: continue
                        val ui = urlInfos.optJSONObject(0) ?: continue
                        val host = ui.optString("host", "")
                        val extra = ui.optString("extra", "")
                        if (host.startsWith("http", true) && basePath.isNotBlank()) {
                            val full = "$host$basePath$extra"
                            if (proto.contains("hls", true) || bestLiveUrl.isBlank()) {
                                bestLiveUrl = full
                                if (proto.contains("hls", true)) break
                            }
                        }
                    }
                }
            }
            if (bestLiveUrl.isNotBlank()) {
                val (proj, fmt) = detectVrAndStereoHints("$cleanTitle $pageUrl")
                return SniffedWebMedia(
                    url = bestLiveUrl,
                    audioStreamUrl = "",
                    title = cleanTitle.take(60),
                    kind = FileKind.VIDEO,
                    formatTag = "BILI 直播",
                    headers = headers,
                    suggestedProjection = proj,
                    suggestedFormat = fmt,
                    isBlobOnly = false,
                    detectedAtMs = now,
                )
            }
        }

        return null
    }

    private data class BiliVideoCandidate(
        val url: String,
        val fallbackUrl: String,
        val width: Int,
        val height: Int,
        val bandwidth: Long,
        val codecRank: Int,
    )

    private fun selectBestBilibiliVideo(arr: JSONArray?): BiliVideoCandidate? {
        if (arr == null || arr.length() == 0) return null
        val candidates = mutableListOf<BiliVideoCandidate>()
        for (i in 0 until arr.length()) {
            val v = arr.optJSONObject(i) ?: continue
            val rankedUrls = rankBiliStreamUrls(v)
            val url = rankedUrls.firstOrNull() ?: continue
            val fallback = rankedUrls.getOrNull(1).orEmpty()
            val w = v.optInt("width", 0).coerceAtLeast(0)
            val h = v.optInt("height", 0).coerceAtLeast(0)
            val bw = v.optLong("bandwidth", 0L).coerceAtLeast(0L)
            val codecs = v.optString("codecs", "").lowercase()
            // On Snapdragon XR2+ Gen 2 (PICO), H.264 (avc1) & HEVC (hev1/hvc1) have rock-solid
            // zero-stall MediaCodec hardware decode; prefer HEVC/H.264 over AV1 at equal resolution!
            val codecRank = when {
                codecs.startsWith("avc1") -> 3
                codecs.startsWith("hev1") || codecs.startsWith("hvc1") -> 2
                codecs.startsWith("av01") -> 1
                else -> 0
            }
            candidates += BiliVideoCandidate(url, fallback, w, h, bw, codecRank)
        }
        if (candidates.isEmpty()) return null
        val hwFriendly = candidates.filter { it.codecRank >= 2 }
        val pool = if (hwFriendly.isNotEmpty()) hwFriendly else candidates
        return pool.sortedWith(
            compareByDescending<BiliVideoCandidate> { it.height }
                .thenByDescending { it.width }
                .thenByDescending { it.codecRank }
                .thenByDescending { it.bandwidth }
        ).firstOrNull()
    }

    private fun selectBestBilibiliAudio(dash: JSONObject): Pair<String?, String?> {
        val audioArr = dash.optJSONArray("audio")
        if (audioArr != null && audioArr.length() > 0) {
            var bestPair: Pair<String?, String?> = null to null
            var bestScore = -1L
            for (i in 0 until audioArr.length()) {
                val a = audioArr.optJSONObject(i) ?: continue
                val ranked = rankBiliStreamUrls(a)
                val primary = ranked.firstOrNull() ?: continue
                val bw = a.optLong("bandwidth", 0L).coerceAtLeast(0L)
                val codecs = a.optString("codecs", "").lowercase()
                val bonus = if (codecs.startsWith("mp4a")) 1_000_000_000L else 0L
                val score = bonus + bw
                if (score > bestScore) {
                    bestScore = score
                    bestPair = primary to ranked.getOrNull(1)
                }
            }
            if (bestPair.first != null) return bestPair
        }
        val flacAudio = dash.optJSONObject("flac")?.optJSONObject("audio")
        val flacRanked = flacAudio?.let { rankBiliStreamUrls(it) }.orEmpty()
        return flacRanked.firstOrNull() to flacRanked.getOrNull(1)
    }

    /**
     * Ranks Bilibili DASH CDN URLs from highest reliability to lowest, avoiding flaky third-party
     * PCDN peer nodes (`mcdn.bilivideo.cn:8082`, `*.edge.mountaintoys.cn:4483`, `*.szbdyd.com`)
     * that frequently drop TCP connections mid-stream and cause `EOFException` in ExoPlayer.
     */
    internal fun rankBiliStreamUrls(obj: JSONObject): List<String> {
        val raw = LinkedHashSet<String>()
        listOf("baseUrl", "base_url", "url").forEach { key ->
            val u = obj.optString(key, "").trim()
            if (u.startsWith("http://", true) || u.startsWith("https://", true)) raw += u
        }
        listOf("backupUrl", "backup_url").forEach { key ->
            val arr = obj.optJSONArray(key)
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val u = arr.optString(i, "").trim()
                    if (u.startsWith("http://", true) || u.startsWith("https://", true)) raw += u
                }
            }
        }
        return raw.sortedByDescending { scoreBiliCdnReliability(it) }
    }

    internal fun scoreBiliCdnReliability(url: String): Int {
        val parsed = runCatching { URL(url) }.getOrNull() ?: return 0
        val host = parsed.host.lowercase()
        val port = parsed.port // -1 means default 80/443
        val hasCustomPort = port != -1 && port != 80 && port != 443
        val isPcdn = hasCustomPort ||
            host.contains("mcdn.bilivideo") ||
            host.contains("pcdn") ||
            host.contains("mountaintoys") ||
            host.contains("szbdyd") ||
            host.contains("bcache") ||
            host.contains(".edge.")
        return when {
            !isPcdn && host.startsWith("upos-") && host.endsWith(".bilivideo.com") -> 100
            !isPcdn && host.startsWith("upos-") -> 92
            !isPcdn && host.endsWith(".bilivideo.com") -> 85
            !isPcdn && host.endsWith(".bilivideo.cn") -> 75
            !isPcdn && host.endsWith(".hdslb.com") -> 70
            !isPcdn -> 50
            else -> 10
        }
    }

    fun buildBilibiliPlaybackHeaders(
        pageUrl: String,
        cookieHeader: String?,
        userAgent: String = DESKTOP_USER_AGENT,
    ): Map<String, String> = buildMap {
        put("User-Agent", userAgent.ifBlank { DESKTOP_USER_AGENT })
        put("Referer", pageUrl.takeIf { it.contains("bilibili.com", true) } ?: "https://www.bilibili.com/")
        put("Origin", "https://www.bilibili.com")
        if (!cookieHeader.isNullOrBlank()) {
            put("Cookie", cookieHeader)
        }
    }

    fun normalizeAddressInput(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return NasConfigStore.DEFAULT_WEB_HOME_URL
        if (t.startsWith("http://", true) || t.startsWith("https://", true)) return t
        val looksLikeHost = !t.contains(' ') && (
            t.contains('.') ||
                t.startsWith("localhost", true) ||
                t.contains(":80") ||
                t.contains(":443") ||
                t.contains(":5244")
            )
        return if (looksLikeHost) {
            "https://$t"
        } else {
            "https://cn.bing.com/search?q=${URLEncoder.encode(t, "UTF-8")}"
        }
    }

    /**
     * Passively classifies an intercepted WebView HTTP request URL into a playable video or
     * high-resolution image candidate, skipping ads, icons, avatars, and tiny fragments.
     */
    fun classifyNetworkUrl(
        url: String,
        pageUrl: String,
        pageTitle: String,
        requestHeaders: Map<String, String>,
        cookieHeader: String?,
        userAgent: String,
    ): SniffedWebMedia? {
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return null
        val lower = url.lowercase()
        val pathOnly = lower.substringBefore('?').substringBefore('#')

        // Reject common non-media static assets & trackers fast
        if (pathOnly.endsWith(".js") || pathOnly.endsWith(".css") || pathOnly.endsWith(".json") ||
            pathOnly.endsWith(".svg") || pathOnly.endsWith(".ico") || pathOnly.endsWith(".woff") ||
            pathOnly.endsWith(".woff2") || pathOnly.endsWith(".ttf") || pathOnly.endsWith(".html") ||
            pathOnly.endsWith(".htm") || pathOnly.endsWith(".xml") || pathOnly.endsWith(".vtt") ||
            lower.contains("favicon") || lower.contains("sprite") || lower.contains("analytics") ||
            lower.contains("pixel.") || lower.contains("beacon") || lower.contains("doubleclick") ||
            lower.contains("googlesyndication") || lower.contains("qznovelvod.com")
        ) {
            return null
        }

        val videoTag = detectVideoFormatTag(lower, pathOnly)
        val imageTag = if (videoTag == null) detectHighResImageTag(lower, pathOnly) else null
        if (videoTag == null && imageTag == null) return null

        val kind = if (videoTag != null) FileKind.VIDEO else FileKind.IMAGE
        val formatTag = videoTag ?: imageTag.orEmpty()
        val headers = buildPlaybackHeaders(pageUrl, requestHeaders, cookieHeader, userAgent)

        val fileName = guessLabelFromUrl(url)
        val title = when {
            kind == FileKind.VIDEO && pageTitle.isNotBlank() -> {
                val base = pageTitle.trim().take(48)
                if (fileName.isNotBlank() && !fileName.equals("index.m3u8", true) && !fileName.equals("master.m3u8", true) && fileName.length <= 28) {
                    "$base · $fileName"
                } else {
                    base
                }
            }
            fileName.isNotBlank() -> fileName
            else -> pageTitle.ifBlank { "网页${kind.label}" }
        }
        val (proj, fmt) = detectVrAndStereoHints("$pageTitle $url")

        return SniffedWebMedia(
            url = url,
            title = title,
            kind = kind,
            formatTag = formatTag,
            headers = headers,
            suggestedProjection = proj,
            suggestedFormat = fmt,
            detectedAtMs = System.currentTimeMillis(),
        )
    }

    /** Parses the JSON array posted by [DOM_SCAN_AND_HOOK_JS] from the live webpage. */
    fun parseDomMediaJson(
        json: String,
        pageUrl: String,
        pageTitle: String,
        cookieHeader: String?,
        userAgent: String,
    ): List<SniffedWebMedia> {
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        val headers = buildPlaybackHeaders(pageUrl, emptyMap(), cookieHeader, userAgent)
        val now = System.currentTimeMillis()
        val out = mutableListOf<SniffedWebMedia>()
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url", "").trim()
            if (url.isEmpty() || !seen.add(url)) continue
            val isBlob = url.startsWith("blob:", true)
            if (!isBlob && !url.startsWith("http://", true) && !url.startsWith("https://", true)) continue
            val typeStr = o.optString("type", "image").lowercase()
            val kind = if (typeStr == "video") FileKind.VIDEO else FileKind.IMAGE
            val w = o.optInt("w", 0).coerceAtLeast(0)
            val h = o.optInt("h", 0).coerceAtLeast(0)
            val rawLabel = o.optString("title", "").trim()
            val title = rawLabel.ifBlank {
                if (kind == FileKind.VIDEO && pageTitle.isNotBlank()) pageTitle.take(48)
                else guessLabelFromUrl(url).ifBlank { "网页${kind.label}" }
            }
            val lower = url.lowercase()
            val fmtTag = if (isBlob) {
                "BLOB"
            } else if (kind == FileKind.VIDEO) {
                detectVideoFormatTag(lower, lower.substringBefore('?')) ?: "VIDEO"
            } else {
                detectHighResImageTag(lower, lower.substringBefore('?')) ?: "IMG"
            }
            val (proj, fmt) = detectVrAndStereoHints("$pageTitle $title $url", w, h)
            out += SniffedWebMedia(
                url = url,
                title = title,
                kind = kind,
                formatTag = fmtTag,
                width = w,
                height = h,
                headers = headers,
                suggestedProjection = proj,
                suggestedFormat = fmt,
                isBlobOnly = isBlob,
                detectedAtMs = now,
            )
        }
        return out
    }

    private fun detectVideoFormatTag(lowerUrl: String, pathOnly: String): String? = when {
        pathOnly.endsWith(".m3u8") || lowerUrl.contains(".m3u8?") -> "HLS"
        pathOnly.endsWith(".mpd") || lowerUrl.contains(".mpd?") -> "DASH"
        pathOnly.endsWith(".mp4") || lowerUrl.contains(".mp4?") -> "MP4"
        pathOnly.endsWith(".m4v") -> "M4V"
        pathOnly.endsWith(".webm") || lowerUrl.contains(".webm?") -> "WEBM"
        pathOnly.endsWith(".mkv") -> "MKV"
        pathOnly.endsWith(".mov") -> "MOV"
        pathOnly.endsWith(".flv") || lowerUrl.contains(".flv?") -> "FLV"
        lowerUrl.contains("mime=video") || lowerUrl.contains("mime%3dvideo") -> "STREAM"
        (lowerUrl.contains("bilivideo.com") || lowerUrl.contains("bilivideo.cn")) &&
            (pathOnly.endsWith(".mp4") || pathOnly.endsWith(".flv")) -> "BILI"
        else -> null
    }

    private fun detectHighResImageTag(lowerUrl: String, pathOnly: String): String? {
        val ext = when {
            pathOnly.endsWith(".jpg") || pathOnly.endsWith(".jpeg") -> "JPG"
            pathOnly.endsWith(".png") -> "PNG"
            pathOnly.endsWith(".webp") -> "WEBP"
            pathOnly.endsWith(".avif") -> "AVIF"
            else -> return null
        }
        if (lowerUrl.contains("avatar") || lowerUrl.contains("emoji") || lowerUrl.contains("icon") ||
            lowerUrl.contains("logo") || lowerUrl.contains("badge") || lowerUrl.contains("thumb_small") ||
            lowerUrl.contains("w=32") || lowerUrl.contains("w=48") || lowerUrl.contains("w=64") ||
            lowerUrl.contains("s=48") || lowerUrl.contains("32x32") || lowerUrl.contains("48x48") ||
            lowerUrl.contains("64x64") || lowerUrl.contains("100x100")
        ) {
            return null
        }
        return ext
    }

    private fun buildPlaybackHeaders(
        pageUrl: String,
        requestHeaders: Map<String, String>,
        cookieHeader: String?,
        userAgent: String,
    ): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        out["User-Agent"] = requestHeaders.entries
            .firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?.takeIf { it.isNotBlank() } ?: userAgent
        val referer = requestHeaders.entries
            .firstOrNull { it.key.equals("Referer", true) }?.value
            ?.takeIf { it.isNotBlank() }
            ?: pageUrl.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
        if (!referer.isNullOrBlank()) {
            out["Referer"] = referer
        }
        if (!cookieHeader.isNullOrBlank()) {
            out["Cookie"] = cookieHeader
        }
        return out
    }

    private fun guessLabelFromUrl(url: String): String {
        val pathPart = runCatching { URL(url).path }.getOrDefault(url.substringBefore('?'))
        val seg = pathPart.trimEnd('/').substringAfterLast('/')
        return runCatching { URLDecoder.decode(seg, "UTF-8") }.getOrDefault(seg).take(42)
    }

    /**
     * Injected into loaded pages to:
     * 1. Scan `<video>` + `<source>` + large `<img>` elements cleanly.
     * 2. Capture Bilibili `window.__playinfo__` AND SPA `fetch`/`XMLHttpRequest` playurl responses
     *    (`wbi/playurl`, `playurl`, `pgc/player/web/v2/playurl`, `getRoomPlayInfo`) for instant
     *    1-tap hardware-decoded real-time 2D→3D right inside the browser viewport!
     * 3. Support optional `window.__homenasClickImg3D` tap-photo-to-3D mode.
     */
    val DOM_SCAN_AND_HOOK_JS: String = """
        (function() {
          if (typeof HomeNasBridge === 'undefined') return;
          function isBiliPlayUrl(u) {
            if (!u || typeof u !== 'string') return false;
            return u.indexOf('/player/wbi/playurl') >= 0 ||
                   u.indexOf('/x/player/playurl') >= 0 ||
                   u.indexOf('/pgc/player/web/v2/playurl') >= 0 ||
                   u.indexOf('/pgc/player/web/playurl') >= 0 ||
                   u.indexOf('getRoomPlayInfo') >= 0;
          }
          function reportBiliPlayInfoObj(obj) {
            try {
              if (!obj || typeof obj !== 'object') return;
              var str = JSON.stringify(obj);
              if (str && str.length > 64 && str.length < 1800000) {
                HomeNasBridge.onBiliPlayInfo(str, location.href || '', document.title || '');
              }
            } catch (e) {}
          }
          function pickBestImgSrc(img) {
            var cands = [
              img.getAttribute('data-original'),
              img.getAttribute('data-src'),
              img.getAttribute('data-large-file'),
              img.currentSrc,
              img.src
            ];
            var srcset = img.getAttribute('srcset');
            if (srcset) {
              var bestUrl = '';
              var bestW = 0;
              srcset.split(',').forEach(function(part) {
                var segs = part.trim().split(/\s+/);
                if (segs.length >= 2) {
                  var m = segs[1].match(/^(\d+)w$/);
                  var w = m ? parseInt(m[1], 10) : 0;
                  if (w > bestW) { bestW = w; bestUrl = segs[0]; }
                }
              });
              if (bestUrl) cands.unshift(bestUrl);
            }
            for (var i = 0; i < cands.length; i++) {
              var u = cands[i];
              if (u && (u.indexOf('http://') === 0 || u.indexOf('https://') === 0 || u.indexOf('//') === 0)) {
                if (u.indexOf('//') === 0) u = location.protocol + u;
                return u;
              }
            }
            return '';
          }
          function scanNow() {
            try {
              if (window.__playinfo__ && typeof window.__playinfo__ === 'object') {
                reportBiliPlayInfoObj(window.__playinfo__);
              }
              var items = [];
              var seen = {};
              var videos = document.querySelectorAll('video');
              for (var i = 0; i < videos.length; i++) {
                var v = videos[i];
                var urls = [];
                if (v.currentSrc) urls.push(v.currentSrc);
                if (v.src && urls.indexOf(v.src) < 0) urls.push(v.src);
                var sources = v.querySelectorAll('source');
                for (var s = 0; s < sources.length; s++) {
                  var su = sources[s].src;
                  if (su && urls.indexOf(su) < 0) urls.push(su);
                }
                for (var uIdx = 0; uIdx < urls.length; uIdx++) {
                  var vu = urls[uIdx];
                  if (!vu || seen[vu]) continue;
                  seen[vu] = 1;
                  items.push({
                    type: 'video',
                    url: vu,
                    title: v.getAttribute('title') || v.getAttribute('aria-label') || document.title || '',
                    w: v.videoWidth || v.clientWidth || 0,
                    h: v.videoHeight || v.clientHeight || 0
                  });
                }
              }
              var imgs = document.querySelectorAll('img');
              for (var j = 0; j < imgs.length && items.length < 48; j++) {
                var im = imgs[j];
                var nw = im.naturalWidth || im.clientWidth || 0;
                var nh = im.naturalHeight || im.clientHeight || 0;
                if (Math.max(nw, nh) < 420 || Math.min(nw, nh) < 220) continue;
                var iu = pickBestImgSrc(im);
                if (!iu || seen[iu]) continue;
                seen[iu] = 1;
                items.push({
                  type: 'image',
                  url: iu,
                  title: im.alt || im.title || '',
                  w: nw,
                  h: nh
                });
              }
              if (items.length > 0) {
                HomeNasBridge.onDomMedia(JSON.stringify(items));
              }
            } catch (e) {}
          }
          window.__homenasScanNow = scanNow;
          if (!window.__homenasHooksInstalled) {
            window.__homenasHooksInstalled = true;
            // Hook fetch() for Bilibili SPA playurl JSON responses
            if (window.fetch) {
              var origFetch = window.fetch;
              window.fetch = function(input, init) {
                var reqUrl = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                var p = origFetch.apply(this, arguments);
                if (isBiliPlayUrl(reqUrl)) {
                  p.then(function(resp) {
                    try {
                      resp.clone().text().then(function(txt) {
                        if (txt && txt.length > 64 && txt.length < 1800000) {
                          HomeNasBridge.onBiliPlayInfo(txt, location.href || '', document.title || '');
                        }
                      }).catch(function(){});
                    } catch (e) {}
                  }).catch(function(){});
                }
                return p;
              };
            }
            // Hook XMLHttpRequest for Bilibili SPA playurl JSON responses
            try {
              var origOpen = XMLHttpRequest.prototype.open;
              var origSend = XMLHttpRequest.prototype.send;
              XMLHttpRequest.prototype.open = function(method, url) {
                this.__hnUrl = (typeof url === 'string') ? url : '';
                return origOpen.apply(this, arguments);
              };
              XMLHttpRequest.prototype.send = function() {
                if (isBiliPlayUrl(this.__hnUrl)) {
                  this.addEventListener('load', function() {
                    try {
                      var txt = this.responseText;
                      if (txt && txt.length > 64 && txt.length < 1800000) {
                        HomeNasBridge.onBiliPlayInfo(txt, location.href || '', document.title || '');
                      }
                    } catch (e) {}
                  });
                }
                return origSend.apply(this, arguments);
              };
            } catch (e) {}
            document.addEventListener('play', function() { setTimeout(scanNow, 250); }, true);
            document.addEventListener('loadedmetadata', function() { setTimeout(scanNow, 250); }, true);
            document.addEventListener('click', function(ev) {
              if (!window.__homenasClickImg3D) return;
              var el = ev.target;
              while (el && el.tagName !== 'IMG' && el.parentElement) { el = el.parentElement; }
              if (el && el.tagName === 'IMG') {
                var nw = el.naturalWidth || el.clientWidth || 0;
                var nh = el.naturalHeight || el.clientHeight || 0;
                var iu = pickBestImgSrc(el);
                if (iu && Math.max(nw, nh) >= 240) {
                  ev.preventDefault();
                  ev.stopPropagation();
                  scanNow();
                  HomeNasBridge.onImageClicked(iu, el.alt || el.title || '', nw, nh);
                }
              }
            }, true);
          }
          scanNow();
        })();
    """.trimIndent()

    /** Reinforces PC Desktop browser signals so Bilibili stays on full desktop player UI. */
    val DESKTOP_HINT_JS: String = """
        (function() {
          try {
            Object.defineProperty(navigator, 'platform', { get: function() { return 'Win32'; }, configurable: true });
            Object.defineProperty(navigator, 'maxTouchPoints', { get: function() { return 0; }, configurable: true });
          } catch (e) {}
        })();
    """.trimIndent()

    /**
     * Synchronously snapshots the active `<video>` playback position, direct non-blob sources,
     * page URL/title, and inline `window.__playinfo__` when the user triggers real-time 2D→3D!
     */
    val EXTRACT_ACTIVE_VIDEO_JS: String = """
        (function() {
          try {
            var vids = Array.prototype.slice.call(document.querySelectorAll('video'));
            var best = null;
            var bestScore = -1;
            vids.forEach(function(v) {
              var r = v.getBoundingClientRect();
              var score = (!v.paused ? 1e9 : 0) + (v.readyState >= 2 ? 1e6 : 0) + (r.width * r.height);
              if (score > bestScore) { bestScore = score; best = v; }
            });
            var directUrls = [];
            if (best) {
              var cands = [best.currentSrc, best.src];
              var srcs = best.querySelectorAll('source');
              for (var s = 0; s < srcs.length; s++) cands.push(srcs[s].src);
              for (var i = 0; i < cands.length; i++) {
                var u = cands[i];
                if (u && (u.indexOf('http://') === 0 || u.indexOf('https://') === 0) && directUrls.indexOf(u) < 0) {
                  directUrls.push(u);
                }
              }
            }
            var playinfoStr = '';
            try {
              if (window.__playinfo__ && typeof window.__playinfo__ === 'object') {
                var pi = JSON.stringify(window.__playinfo__);
                if (pi && pi.length < 1500000) playinfoStr = pi;
              }
            } catch (e) {}
            var ldContentUrl = '';
            try {
              var lds = document.querySelectorAll('script[type="application/ld+json"]');
              for (var k = 0; k < lds.length && !ldContentUrl; k++) {
                var rawLd = (lds[k].textContent || '').trim();
                if (!rawLd || rawLd.indexOf('contentUrl') < 0) continue;
                var parsed = JSON.parse(rawLd);
                var arr = Array.isArray(parsed) ? parsed : [parsed];
                for (var a = 0; a < arr.length; a++) {
                  var cu = arr[a] && arr[a].contentUrl;
                  if (typeof cu === 'string' && (cu.indexOf('http://') === 0 || cu.indexOf('https://') === 0)) {
                    ldContentUrl = cu;
                    break;
                  }
                }
              }
            } catch (e) {}
            var posMs = (best && isFinite(best.currentTime) && best.currentTime >= 0) ? Math.round(best.currentTime * 1000) : 0;
            var durMs = (best && isFinite(best.duration) && best.duration > 0) ? Math.round(best.duration * 1000) : 0;
            return JSON.stringify({
              hasVideo: !!best,
              playing: !!(best && !best.paused && !best.ended),
              posMs: posMs,
              durMs: durMs,
              w: best ? (best.videoWidth || 0) : 0,
              h: best ? (best.videoHeight || 0) : 0,
              pageUrl: location.href || '',
              title: document.title || '',
              directUrls: directUrls,
              playinfo: playinfoStr,
              ldContentUrl: ldContentUrl
            });
          } catch (e) {
            return JSON.stringify({hasVideo: false, pageUrl: location.href || '', title: document.title || ''});
          }
        })();
    """.trimIndent()

    fun buildSeekPageVideoJs(posMs: Long): String = """
        (function() {
          try {
            var vids = Array.prototype.slice.call(document.querySelectorAll('video'));
            var best = null;
            var bestScore = -1;
            vids.forEach(function(v) {
              var r = v.getBoundingClientRect();
              var score = (v.readyState >= 1 ? 1e6 : 0) + (r.width * r.height);
              if (score > bestScore) { bestScore = score; best = v; }
            });
            if (best) {
              var target = Math.max(0, ${posMs} / 1000.0);
              if (isFinite(best.duration) && best.duration > 0) target = Math.min(best.duration, target);
              best.currentTime = target;
            }
          } catch (e) {}
        })();
    """.trimIndent()
}
