package com.homenas.pico.data

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.ByteArrayInputStream
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.math.max

data class ResolvedStreamSource(
    val url: String,
    val headers: Map<String, String>,
)

/**
 * Multi-protocol cloud drive & remote media link repository supporting:
 * 1. **WebDAV** (`PROPFIND` Depth: 1 + Basic/Bearer auth) — Synology, fnOS, ZSpace, Jianguoyun,
 *    Nextcloud, rclone, AList/OpenList `/dav`, and 3rd-party Aliyun/Quark/115 WebDAV bridges.
 * 2. **AList / OpenList v3 Open API** (`/api/auth/login`, `/api/fs/list`, `/api/fs/get`) —
 *    automatically resolves fresh expiring CDN stream links and custom provider headers.
 * 3. **Direct Media Links / M3U Playlists / HTTP AutoIndex Directories** — instant playback of
 *    `.mp4/.mkv/.m3u8/.mpd/.jpg` URLs, M3U playlists, and Nginx/Apache/Caddy directory indexes.
 */
object CloudDriveRepository {

    const val CLOUD_PATH_PREFIX = "cloud://"
    private const val DEFAULT_USER_AGENT = "HomeNAS-PicoSpatial/2.1"

    private val alistTokenCache = ConcurrentHashMap<String, String>()

    private val standardClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val lanLenientClient: OkHttpClient by lazy {
        @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ssl = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(tm), SecureRandom())
        }
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .sslSocketFactory(ssl.socketFactory, tm)
            .hostnameVerifier(HostnameVerifier { host, _ -> NasApiClient.isPrivateOrLoopbackHost(host) })
            .build()
    }

    private fun clientFor(url: String, trustSelfSignedLan: Boolean): OkHttpClient {
        if (!trustSelfSignedLan) return standardClient
        val host = runCatching { URL(url).host }.getOrDefault("")
        return if (url.startsWith("https://", true) && NasApiClient.isPrivateOrLoopbackHost(host)) {
            lanLenientClient
        } else {
            standardClient
        }
    }

    fun isCloudPath(path: String): Boolean = path.startsWith(CLOUD_PATH_PREFIX)

    fun buildCloudPath(mountId: String, relPath: String): String {
        val clean = normalizeRelPath(relPath)
        return "$CLOUD_PATH_PREFIX$mountId$clean"
    }

    fun parseCloudPath(path: String): Pair<String, String>? {
        if (!path.startsWith(CLOUD_PATH_PREFIX)) return null
        val rest = path.removePrefix(CLOUD_PATH_PREFIX)
        val slash = rest.indexOf('/')
        return if (slash < 0) {
            rest to "/"
        } else {
            rest.substring(0, slash) to normalizeRelPath(rest.substring(slash))
        }
    }

    fun normalizeRelPath(raw: String): String {
        val trimmed = raw.trim().replace('\\', '/')
        if (trimmed.isEmpty() || trimmed == "/") return "/"
        val parts = trimmed.split('/').filter { it.isNotBlank() && it != "." }
        if (parts.isEmpty()) return "/"
        return "/" + parts.joinToString("/")
    }

    fun parseExtraHeaders(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        raw.lineSequence().forEach { line ->
            val idx = line.indexOf(':')
            if (idx > 0) {
                val k = line.substring(0, idx).trim()
                val v = line.substring(idx + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty()) {
                    out[k] = v
                }
            }
        }
        return out
    }

    fun buildAuthHeaders(mount: CloudMount): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        out["User-Agent"] = DEFAULT_USER_AGENT
        if (mount.type == CloudMountType.WEBDAV || mount.type == CloudMountType.DIRECT_LINK) {
            if (mount.username.isNotBlank() || mount.password.isNotBlank()) {
                out["Authorization"] = Credentials.basic(mount.username, mount.password, Charsets.UTF_8)
            }
        }
        out.putAll(parseExtraHeaders(mount.extraHeaders))
        return out
    }

    fun clearTokenCache(mountId: String? = null) {
        if (mountId == null) alistTokenCache.clear() else alistTokenCache.remove(mountId)
    }

    fun buildQuickSingleMediaEntry(
        url: String,
        title: String = "",
        extraHeaders: Map<String, String> = emptyMap(),
        forcedProjection: VrProjectionMode? = null,
        forcedFormat: VideoInputFormat? = null,
    ): NasEntry {
        val cleanUrl = normalizeHttpUrl(url)
        val decodedName = title.trim().ifBlank { guessFileNameFromUrl(cleanUrl) }
        val ext = extractExt(decodedName).ifBlank { extractExt(cleanUrl.substringBefore('?')) }
        val kind = classifyCloudKind(ext, isDir = false, urlHint = cleanUrl)
        val (autoProj, autoFmt) = detectVrAndStereoHints("$decodedName $cleanUrl")
        return NasEntry(
            name = decodedName,
            path = "webmedia://$cleanUrl",
            isDir = false,
            size = 0L,
            sizeText = if (ext.isNotBlank()) ext.uppercase() else "在线流",
            mtime = 0L,
            kind = kind,
            ext = ext,
            isLocal = false,
            origin = EntryOrigin.WEB,
            streamUrl = cleanUrl,
            httpHeaders = extraHeaders,
            vrHintProjection = forcedProjection ?: autoProj.takeIf { it != VrProjectionMode.FLAT },
            vrHintFormat = forcedFormat ?: autoFmt.takeIf { it != VideoInputFormat.MONO_2D },
        )
    }

    suspend fun testMount(
        mount: CloudMount,
        trustSelfSignedLan: Boolean = true,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val res = listDirectorySync(
                mount = mount,
                relPath = "/",
                sort = SortField.NAME,
                desc = false,
                trustSelfSignedLan = trustSelfSignedLan,
            )
            "连接成功 · 发现 ${res.entries.size} 项内容"
        }
    }

    suspend fun list(
        mount: CloudMount,
        relPath: String,
        sort: SortField,
        desc: Boolean,
        trustSelfSignedLan: Boolean = true,
    ): Result<NasListResponse> = withContext(Dispatchers.IO) {
        runCatching {
            listDirectorySync(mount, relPath, sort, desc, trustSelfSignedLan)
        }
    }

    suspend fun search(
        mount: CloudMount,
        relPath: String,
        query: String,
        trustSelfSignedLan: Boolean = true,
    ): Result<NasSearchResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val q = query.trim().lowercase()
            if (q.isEmpty()) return@runCatching NasSearchResponse(emptyList(), 0, false)
            if (mount.type == CloudMountType.ALIST) {
                val apiFound = runCatching {
                    searchAlistSync(mount, relPath, query.trim(), trustSelfSignedLan)
                }.getOrNull()
                if (apiFound != null) return@runCatching apiFound
            }
            // Fallback: list current folder & filter matching names
            val current = listDirectorySync(mount, relPath, SortField.NAME, false, trustSelfSignedLan)
            val hits = current.entries.filter { it.name.lowercase().contains(q) }
            NasSearchResponse(results = hits, count = hits.size, truncated = false)
        }
    }

    /**
     * Resolves a fresh playable HTTP(S) URL + headers for any [EntryOrigin.CLOUD] or [EntryOrigin.WEB] entry.
     * For AList/OpenList entries, queries `/api/fs/get` to obtain a fresh signed CDN direct link.
     */
    suspend fun resolveMediaStream(
        entry: NasEntry,
        mount: CloudMount?,
        trustSelfSignedLan: Boolean = true,
    ): Result<ResolvedStreamSource> = withContext(Dispatchers.IO) {
        runCatching {
            if (entry.origin == EntryOrigin.WEB) {
                val url = entry.streamUrl.ifBlank { entry.path.removePrefix("webmedia://") }
                if (url.isBlank()) throw IllegalStateException("无效的在线媒体地址")
                return@runCatching ResolvedStreamSource(url = url, headers = entry.httpHeaders)
            }
            if (mount != null && mount.type == CloudMountType.ALIST) {
                val parsed = parseCloudPath(entry.path)
                val rel = parsed?.second ?: "/"
                val resolved = resolveAlistFileSync(mount, rel, trustSelfSignedLan)
                if (resolved != null) return@runCatching resolved
            }
            val url = entry.streamUrl
            if (url.isBlank()) throw IllegalStateException("无法获取该网盘文件的直链地址")
            val hdrs = LinkedHashMap<String, String>()
            if (mount != null) hdrs.putAll(buildAuthHeaders(mount))
            hdrs.putAll(entry.httpHeaders)
            ResolvedStreamSource(url = url, headers = hdrs)
        }
    }

    suspend fun fetchImageBitmap(
        url: String,
        headers: Map<String, String> = emptyMap(),
        maxDimension: Int = 3072,
        trustSelfSignedLan: Boolean = true,
    ): Result<Bitmap> = withContext(Dispatchers.IO) {
        runCatching {
            val reqBuilder = Request.Builder().url(url).get()
            if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                reqBuilder.header("User-Agent", DEFAULT_USER_AGENT)
            }
            headers.forEach { (k, v) -> reqBuilder.header(k, v) }
            clientFor(url, trustSelfSignedLan).newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw NasApiException(resp.code, "图片加载失败 (HTTP ${resp.code})")
                }
                val bytes = resp.body?.bytes() ?: throw NasApiException(500, "图片响应为空")
                if (bytes.isEmpty()) throw NasApiException(500, "图片数据为空")
                decodeExifBitmap(bytes, maxDimension)
                    ?: throw NasApiException(500, "无法解码图片格式")
            }
        }
    }

    suspend fun fetchTextPreview(
        url: String,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Int = 512 * 1024,
        trustSelfSignedLan: Boolean = true,
    ): Result<NasTextResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-$maxBytes")
                .get()
            if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                reqBuilder.header("User-Agent", DEFAULT_USER_AGENT)
            }
            headers.forEach { (k, v) -> reqBuilder.header(k, v) }
            clientFor(url, trustSelfSignedLan).newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) throw NasApiException(resp.code, "文本读取失败 (HTTP ${resp.code})")
                val stream = resp.body?.byteStream() ?: return@use NasTextResponse("", false)
                val buf = ByteArray(maxBytes + 1)
                var read = 0
                while (read < buf.size) {
                    val n = stream.read(buf, read, buf.size - read)
                    if (n <= 0) break
                    read += n
                }
                val truncated = read > maxBytes
                val actual = if (truncated) maxBytes else read
                NasTextResponse(
                    text = String(buf, 0, actual, Charsets.UTF_8),
                    truncated = truncated,
                )
            }
        }
    }

    internal fun listDirectorySync(
        mount: CloudMount,
        relPath: String,
        sort: SortField,
        desc: Boolean,
        trustSelfSignedLan: Boolean,
    ): NasListResponse {
        val normRel = normalizeRelPath(relPath)
        val rawEntries = when (mount.type) {
            CloudMountType.WEBDAV -> listWebDavSync(mount, normRel, trustSelfSignedLan)
            CloudMountType.ALIST -> listAlistSync(mount, normRel, trustSelfSignedLan)
            CloudMountType.DIRECT_LINK -> listDirectLinkSync(mount, normRel, trustSelfSignedLan)
        }
        val sorted = sortEntries(rawEntries, sort, desc)
        val totalBytes = sorted.asSequence().filter { !it.isDir }.sumOf { it.size.coerceAtLeast(0L) }
        val crumbs = buildCrumbs(mount, normRel)
        val parent = if (normRel == "/") {
            ""
        } else {
            val idx = normRel.lastIndexOf('/')
            val parentRel = if (idx <= 0) "/" else normRel.substring(0, idx)
            buildCloudPath(mount.id, parentRel)
        }
        return NasListResponse(
            path = buildCloudPath(mount.id, normRel),
            parent = parent,
            crumbs = crumbs,
            entries = sorted,
            count = sorted.size,
            totalSize = totalBytes,
            totalSizeText = if (totalBytes > 0L) formatBytes(totalBytes) else "${sorted.size} 项",
            readonly = true,
        )
    }

    // -------------------------------------------------------------------------
    // Protocol 1: WebDAV (RFC 4918 PROPFIND Depth: 1)
    // -------------------------------------------------------------------------

    private fun listWebDavSync(
        mount: CloudMount,
        relPath: String,
        trustSelfSignedLan: Boolean,
    ): List<NasEntry> {
        val targetUrl = joinBaseAndRelPath(mount.url, relPath, trailingSlash = true)
        val authHeaders = buildAuthHeaders(mount)
        val propBody = """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:displayname/><d:getcontentlength/><d:getlastmodified/><d:resourcetype/></d:prop></d:propfind>"""
            .toRequestBody("application/xml; charset=utf-8".toMediaType())

        val reqBuilder = Request.Builder()
            .url(targetUrl)
            .method("PROPFIND", propBody)
            .header("Depth", "1")
        authHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }

        clientFor(targetUrl, trustSelfSignedLan).newCall(reqBuilder.build()).execute().use { resp ->
            val code = resp.code
            val xml = resp.body?.string().orEmpty()
            if (code == 401 || code == 403) {
                throw NasApiException(code, "WebDAV 鉴权失败 (HTTP $code)，请检查用户名/密码或应用专用密码")
            }
            if (code == 404) {
                throw NasApiException(code, "WebDAV 目录不存在 (HTTP 404)")
            }
            if (code !in 200..299 && code != 207) {
                throw NasApiException(code, "WebDAV 请求失败 (HTTP $code)")
            }
            return parseWebDavMultiStatus(
                xml = xml,
                mount = mount,
                requestedUrl = targetUrl,
                currentRelPath = relPath,
                authHeaders = authHeaders,
            )
        }
    }

    internal fun parseWebDavMultiStatus(
        xml: String,
        mount: CloudMount,
        requestedUrl: String,
        currentRelPath: String,
        authHeaders: Map<String, String>,
    ): List<NasEntry> {
        if (xml.isBlank()) return emptyList()
        val reqUri = URI(requestedUrl)
        val reqNormPath = normalizeDecodedPath(reqUri.rawPath.orEmpty())
        val baseMountUri = URI(normalizeHttpUrl(mount.url).trimEnd('/') + "/")
        val baseMountPath = normalizeDecodedPath(baseMountUri.rawPath.orEmpty())

        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val doc = factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
        val responseNodes = doc.getElementsByTagNameNS("*", "response")

        fun firstChildText(parent: Element, localName: String): String {
            val nl = parent.getElementsByTagNameNS("*", localName)
            if (nl.length <= 0) return ""
            return nl.item(0)?.textContent.orEmpty().trim()
        }

        val entries = mutableListOf<NasEntry>()
        for (i in 0 until responseNodes.length) {
            val respEl = responseNodes.item(i) as? Element ?: continue
            val trimmedHref = firstChildText(respEl, "href")
            if (trimmedHref.isEmpty()) continue
            val resolvedUri = runCatching { reqUri.resolve(trimmedHref) }.getOrNull() ?: continue
            val itemNormPath = normalizeDecodedPath(resolvedUri.rawPath.orEmpty())
            // Skip the directory itself
            if (itemNormPath.equals(reqNormPath, ignoreCase = true)) continue

            val displayName = firstChildText(respEl, "displayname")
            val contentLen = firstChildText(respEl, "getcontentlength").toLongOrNull() ?: 0L
            val lastModified = firstChildText(respEl, "getlastmodified")
            val isCollection = respEl.getElementsByTagNameNS("*", "collection").length > 0
            val dirFlag = isCollection || trimmedHref.endsWith("/")
            val segName = itemNormPath.trimEnd('/').substringAfterLast('/')
            val cleanName = displayName.ifBlank { segName }
            if (cleanName.isBlank() || cleanName == "." || cleanName == "..") continue

            val childRel = computeChildRelPath(
                itemNormPath = itemNormPath,
                baseMountPath = baseMountPath,
                currentRelPath = currentRelPath,
                fallbackName = cleanName,
            )
            val ext = if (dirFlag) "" else extractExt(cleanName)
            val kind = classifyCloudKind(ext, isDir = dirFlag)
            val directUrl = resolvedUri.toASCIIString()
            val (autoProj, autoFmt) = if (kind == FileKind.VIDEO || kind == FileKind.IMAGE) {
                detectVrAndStereoHints(cleanName)
            } else {
                VrProjectionMode.FLAT to VideoInputFormat.MONO_2D
            }
            entries += NasEntry(
                name = cleanName,
                path = buildCloudPath(mount.id, childRel),
                isDir = dirFlag,
                size = if (dirFlag) 0L else contentLen,
                sizeText = if (dirFlag) "" else formatBytes(contentLen),
                mtime = parseHttpOrIsoDate(lastModified),
                kind = kind,
                ext = ext,
                isLocal = false,
                origin = EntryOrigin.CLOUD,
                streamUrl = if (dirFlag) "" else directUrl,
                httpHeaders = authHeaders,
                cloudMountId = mount.id,
                vrHintProjection = autoProj.takeIf { it != VrProjectionMode.FLAT },
                vrHintFormat = autoFmt.takeIf { it != VideoInputFormat.MONO_2D },
            )
        }
        return entries
    }

    // -------------------------------------------------------------------------
    // Protocol 2: AList / OpenList v3 HTTP API
    // -------------------------------------------------------------------------

    private fun alistBaseRoot(mountUrl: String): Pair<String, String> {
        val u = URL(normalizeHttpUrl(mountUrl))
        val portPart = if (u.port > 0 && u.port != u.defaultPort) ":${u.port}" else ""
        val origin = "${u.protocol}://${u.host}$portPart"
        val sub = normalizeRelPath(u.path.orEmpty())
        return origin to sub
    }

    private fun combineAlistPath(mountSubPath: String, relPath: String): String {
        val a = mountSubPath.trimEnd('/')
        val b = normalizeRelPath(relPath)
        return when {
            a.isEmpty() || a == "/" -> b
            b == "/" -> a
            else -> "$a$b"
        }
    }

    private fun alistHeaders(mount: CloudMount, token: String?): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        out["User-Agent"] = DEFAULT_USER_AGENT
        out.putAll(parseExtraHeaders(mount.extraHeaders))
        if (!token.isNullOrBlank() && out.keys.none { it.equals("Authorization", true) }) {
            out["Authorization"] = token
        }
        return out
    }

    private fun loginAlistSync(mount: CloudMount, origin: String, trustSelfSignedLan: Boolean): String? {
        if (mount.username.isBlank()) return null
        val payload = JSONObject()
            .put("username", mount.username)
            .put("password", mount.password)
            .toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder()
            .url("$origin/api/auth/login")
            .header("User-Agent", DEFAULT_USER_AGENT)
            .post(payload)
            .build()
        clientFor(origin, trustSelfSignedLan).newCall(req).execute().use { resp ->
            val txt = resp.body?.string().orEmpty()
            if (!resp.isSuccessful || txt.isBlank()) return null
            val obj = runCatching { JSONObject(txt) }.getOrNull() ?: return null
            if (obj.optInt("code", -1) != 200) return null
            val tok = obj.optJSONObject("data")?.optString("token", "").orEmpty()
            if (tok.isNotBlank()) {
                alistTokenCache[mount.id] = tok
                return tok
            }
            return null
        }
    }

    private fun postAlistJson(
        mount: CloudMount,
        origin: String,
        endpoint: String,
        bodyJson: JSONObject,
        trustSelfSignedLan: Boolean,
    ): JSONObject {
        var token = alistTokenCache[mount.id]
        if (token.isNullOrBlank() && mount.username.isNotBlank()) {
            token = loginAlistSync(mount, origin, trustSelfSignedLan)
        }
        for (attempt in 0..1) {
            val reqBuilder = Request.Builder()
                .url("$origin$endpoint")
                .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            alistHeaders(mount, token).forEach { (k, v) -> reqBuilder.header(k, v) }
            var retryWithNewToken = false
            val resultObj = clientFor(origin, trustSelfSignedLan).newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful && raw.isBlank()) {
                    throw NasApiException(resp.code, "AList 请求失败 (HTTP ${resp.code})")
                }
                val obj = runCatching { JSONObject(raw) }.getOrNull()
                    ?: throw NasApiException(resp.code, "AList 返回格式无效 (HTTP ${resp.code})")
                val apiCode = obj.optInt("code", resp.code)
                if (apiCode == 401 && attempt == 0 && mount.username.isNotBlank()) {
                    retryWithNewToken = true
                    null
                } else if (apiCode != 200) {
                    val msg = obj.optString("message", "").ifBlank { "AList 错误 ($apiCode)" }
                    throw NasApiException(apiCode, msg)
                } else {
                    obj
                }
            }
            if (resultObj != null) return resultObj
            if (retryWithNewToken) {
                alistTokenCache.remove(mount.id)
                token = loginAlistSync(mount, origin, trustSelfSignedLan)
            }
        }
        throw NasApiException(401, "AList 登录认证失败，请检查账号或密码")
    }

    private fun listAlistSync(
        mount: CloudMount,
        relPath: String,
        trustSelfSignedLan: Boolean,
    ): List<NasEntry> {
        val (origin, subPath) = alistBaseRoot(mount.url)
        val fullPath = combineAlistPath(subPath, relPath)
        val folderPass = if (mount.username.isBlank()) mount.password else ""
        val body = JSONObject()
            .put("path", fullPath)
            .put("password", folderPass)
            .put("page", 1)
            .put("per_page", 0)
            .put("refresh", false)
        val obj = postAlistJson(mount, origin, "/api/fs/list", body, trustSelfSignedLan)
        val content = obj.optJSONObject("data")?.optJSONArray("content") ?: return emptyList()
        val extraHdrs = parseExtraHeaders(mount.extraHeaders)

        return buildList(content.length()) {
            for (i in 0 until content.length()) {
                val item = content.optJSONObject(i) ?: continue
                val name = item.optString("name", "").trim()
                if (name.isEmpty()) continue
                val isDir = item.optBoolean("is_dir", false)
                val size = item.optLong("size", 0L)
                val modified = item.optString("modified", "")
                val sign = item.optString("sign", "")
                val rawUrl = item.optString("raw_url", "").trim()
                val childRel = if (relPath == "/") "/$name" else "${relPath.trimEnd('/')}/$name"
                val ext = if (isDir) "" else extractExt(name)
                val kind = classifyCloudKind(ext, isDir = isDir)
                val fallbackDUrl = if (!isDir) {
                    val childFull = combineAlistPath(subPath, childRel)
                    val encoded = childFull.split('/').joinToString("/") { seg ->
                        if (seg.isEmpty()) "" else encodePathSegment(seg)
                    }
                    if (sign.isNotBlank()) "$origin/d$encoded?sign=${URLEncoder.encode(sign, "UTF-8")}" else "$origin/d$encoded"
                } else ""
                val (autoProj, autoFmt) = if (kind == FileKind.VIDEO || kind == FileKind.IMAGE) {
                    detectVrAndStereoHints(name)
                } else {
                    VrProjectionMode.FLAT to VideoInputFormat.MONO_2D
                }
                add(
                    NasEntry(
                        name = name,
                        path = buildCloudPath(mount.id, childRel),
                        isDir = isDir,
                        size = if (isDir) 0L else size,
                        sizeText = if (isDir) "" else formatBytes(size),
                        mtime = parseHttpOrIsoDate(modified),
                        kind = kind,
                        ext = ext,
                        isLocal = false,
                        origin = EntryOrigin.CLOUD,
                        streamUrl = rawUrl.ifBlank { fallbackDUrl },
                        httpHeaders = extraHdrs,
                        cloudMountId = mount.id,
                        vrHintProjection = autoProj.takeIf { it != VrProjectionMode.FLAT },
                        vrHintFormat = autoFmt.takeIf { it != VideoInputFormat.MONO_2D },
                    )
                )
            }
        }
    }

    private fun resolveAlistFileSync(
        mount: CloudMount,
        relPath: String,
        trustSelfSignedLan: Boolean,
    ): ResolvedStreamSource? {
        val (origin, subPath) = alistBaseRoot(mount.url)
        val fullPath = combineAlistPath(subPath, relPath)
        val folderPass = if (mount.username.isBlank()) mount.password else ""
        val body = JSONObject()
            .put("path", fullPath)
            .put("password", folderPass)
        val obj = postAlistJson(mount, origin, "/api/fs/get", body, trustSelfSignedLan)
        val data = obj.optJSONObject("data") ?: return null
        val rawUrl = data.optString("raw_url", "").trim()
        if (rawUrl.isBlank()) return null
        val hdrs = LinkedHashMap<String, String>()
        hdrs.putAll(parseExtraHeaders(mount.extraHeaders))
        // AList v3 may return provider-specific headers (e.g. Referer / User-Agent for Aliyun/Quark/Baidu!)
        val rawHdr = data.opt("header")
        if (rawHdr is JSONObject) {
            val keys = rawHdr.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = rawHdr.optString(k, "")
                if (v.isNotBlank()) hdrs[k] = v
            }
        }
        return ResolvedStreamSource(url = rawUrl, headers = hdrs)
    }

    private fun searchAlistSync(
        mount: CloudMount,
        relPath: String,
        keyword: String,
        trustSelfSignedLan: Boolean,
    ): NasSearchResponse? {
        val (origin, subPath) = alistBaseRoot(mount.url)
        val parentFull = combineAlistPath(subPath, relPath)
        val folderPass = if (mount.username.isBlank()) mount.password else ""
        val body = JSONObject()
            .put("parent", parentFull)
            .put("keywords", keyword)
            .put("scope", 0)
            .put("page", 1)
            .put("per_page", 100)
            .put("password", folderPass)
        val obj = postAlistJson(mount, origin, "/api/fs/search", body, trustSelfSignedLan)
        val data = obj.optJSONObject("data") ?: return null
        val content = data.optJSONArray("content") ?: return NasSearchResponse(emptyList(), 0, false)
        val extraHdrs = parseExtraHeaders(mount.extraHeaders)
        val list = buildList(content.length()) {
            for (i in 0 until content.length()) {
                val item = content.optJSONObject(i) ?: continue
                val name = item.optString("name", "").trim()
                val parent = item.optString("parent", "").trim()
                if (name.isEmpty()) continue
                val isDir = item.optBoolean("is_dir", false)
                val size = item.optLong("size", 0L)
                val fullItemPath = if (parent == "/" || parent.isEmpty()) "/$name" else "${parent.trimEnd('/')}/$name"
                val relToMount = if (subPath != "/" && fullItemPath.startsWith(subPath)) {
                    normalizeRelPath(fullItemPath.removePrefix(subPath))
                } else {
                    normalizeRelPath(fullItemPath)
                }
                val ext = if (isDir) "" else extractExt(name)
                val kind = classifyCloudKind(ext, isDir = isDir)
                val (autoProj, autoFmt) = if (kind == FileKind.VIDEO || kind == FileKind.IMAGE) {
                    detectVrAndStereoHints(name)
                } else {
                    VrProjectionMode.FLAT to VideoInputFormat.MONO_2D
                }
                add(
                    NasEntry(
                        name = name,
                        path = buildCloudPath(mount.id, relToMount),
                        isDir = isDir,
                        size = if (isDir) 0L else size,
                        sizeText = if (isDir) "" else formatBytes(size),
                        mtime = 0L,
                        kind = kind,
                        ext = ext,
                        rel = parent,
                        isLocal = false,
                        origin = EntryOrigin.CLOUD,
                        streamUrl = "",
                        httpHeaders = extraHdrs,
                        cloudMountId = mount.id,
                        vrHintProjection = autoProj.takeIf { it != VrProjectionMode.FLAT },
                        vrHintFormat = autoFmt.takeIf { it != VideoInputFormat.MONO_2D },
                    )
                )
            }
        }
        return NasSearchResponse(results = list, count = list.size, truncated = data.optInt("total", list.size) > list.size)
    }

    // -------------------------------------------------------------------------
    // Protocol 3: Direct Media URL / M3U Playlist / HTTP AutoIndex HTML
    // -------------------------------------------------------------------------

    private fun listDirectLinkSync(
        mount: CloudMount,
        relPath: String,
        trustSelfSignedLan: Boolean,
    ): List<NasEntry> {
        val baseUrl = normalizeHttpUrl(mount.url)
        val authHeaders = buildAuthHeaders(mount)
        val baseExt = extractExt(baseUrl.substringBefore('?').substringBefore('#'))

        // Fast-path direct binary video/image/audio URL (no need to download a 4GB movie to list it!)
        if (relPath == "/" && baseExt in DIRECT_MEDIA_EXTS && baseExt != "m3u" && baseExt != "m3u8") {
            return listOf(buildDirectMediaEntry(mount, baseUrl, mount.name.ifBlank { guessFileNameFromUrl(baseUrl) }, authHeaders))
        }

        val targetUrl = if (relPath == "/") baseUrl else joinBaseAndRelPath(baseUrl, relPath, trailingSlash = true)

        // Probe via HEAD first when URL has no obvious extension so we never download a huge binary video!
        if (baseExt !in setOf("m3u", "m3u8", "html", "htm", "txt") && !targetUrl.endsWith("/")) {
            val headReq = Request.Builder().url(targetUrl).head().apply {
                authHeaders.forEach { (k, v) -> header(k, v) }
            }.build()
            val headType = runCatching {
                clientFor(targetUrl, trustSelfSignedLan).newCall(headReq).execute().use { r ->
                    if (r.isSuccessful) r.header("Content-Type").orEmpty().lowercase() else ""
                }
            }.getOrDefault("")
            if (headType.startsWith("video/") || headType.startsWith("image/") ||
                headType.startsWith("audio/") || headType.contains("octet-stream")
            ) {
                val forcedKind = when {
                    headType.startsWith("image/") -> FileKind.IMAGE
                    headType.startsWith("audio/") -> FileKind.AUDIO
                    else -> FileKind.VIDEO
                }
                return listOf(
                    buildDirectMediaEntry(
                        mount = mount,
                        url = targetUrl,
                        title = mount.name.ifBlank { guessFileNameFromUrl(targetUrl) },
                        authHeaders = authHeaders,
                        overrideKind = forcedKind,
                    )
                )
            }
        }

        // Fetch text/html/m3u safely capped at 1.5 MB
        val getReq = Request.Builder()
            .url(targetUrl)
            .header("Range", "bytes=0-1572864")
            .get()
            .apply { authHeaders.forEach { (k, v) -> header(k, v) } }
            .build()

        clientFor(targetUrl, trustSelfSignedLan).newCall(getReq).execute().use { resp ->
            val code = resp.code
            if (code !in 200..299) {
                throw NasApiException(code, "链接访问失败 (HTTP $code)")
            }
            val ct = resp.header("Content-Type").orEmpty().lowercase()
            if (ct.startsWith("video/") || ct.startsWith("image/") || ct.startsWith("audio/")) {
                val forcedKind = when {
                    ct.startsWith("image/") -> FileKind.IMAGE
                    ct.startsWith("audio/") -> FileKind.AUDIO
                    else -> FileKind.VIDEO
                }
                return listOf(
                    buildDirectMediaEntry(
                        mount = mount,
                        url = targetUrl,
                        title = mount.name.ifBlank { guessFileNameFromUrl(targetUrl) },
                        authHeaders = authHeaders,
                        overrideKind = forcedKind,
                    )
                )
            }

            val bodyText = resp.body?.string().orEmpty()
            val trimmed = bodyText.trimStart()
            if (trimmed.startsWith("#EXTM3U", ignoreCase = true) || baseExt == "m3u" || baseExt == "m3u8") {
                val parsed = parseM3uPlaylist(bodyText, targetUrl, mount, authHeaders)
                if (parsed != null) return parsed
                // HLS live/VOD media stream itself -> expose as a single playable video entry!
                return listOf(
                    buildDirectMediaEntry(
                        mount = mount,
                        url = targetUrl,
                        title = mount.name.ifBlank { guessFileNameFromUrl(targetUrl) },
                        authHeaders = authHeaders,
                        overrideKind = FileKind.VIDEO,
                        overrideExt = "m3u8",
                    )
                )
            }

            if (ct.contains("text/html") || trimmed.startsWith("<")) {
                val htmlEntries = parseHtmlDirectoryListing(bodyText, targetUrl, mount, relPath, authHeaders)
                if (htmlEntries.isNotEmpty()) return htmlEntries
            }

            // Plain text newline-separated list of URLs?
            val urlLines = bodyText.lineSequence()
                .map { it.trim() }
                .filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
                .toList()
            if (urlLines.isNotEmpty()) {
                return urlLines.mapIndexed { idx, lineUrl ->
                    buildDirectMediaEntry(
                        mount = mount,
                        url = lineUrl,
                        title = guessFileNameFromUrl(lineUrl).ifBlank { "媒体 #${idx + 1}" },
                        authHeaders = authHeaders,
                    )
                }
            }

            // Fallback: treat the link itself as a direct playable stream
            return listOf(
                buildDirectMediaEntry(
                    mount = mount,
                    url = targetUrl,
                    title = mount.name.ifBlank { guessFileNameFromUrl(targetUrl) },
                    authHeaders = authHeaders,
                )
            )
        }
    }

    /**
     * Parses an M3U playlist containing multiple media entries (`#EXTINF:...`).
     * Returns `null` if the document is an HLS video manifest (`#EXT-X-TARGETDURATION` / `#EXT-X-STREAM-INF`)
     * so callers play it directly as a single HLS stream via Media3 ExoPlayer!
     */
    internal fun parseM3uPlaylist(
        content: String,
        playlistUrl: String,
        mount: CloudMount,
        authHeaders: Map<String, String>,
    ): List<NasEntry>? {
        val upper = content.uppercase()
        if (upper.contains("#EXT-X-TARGETDURATION") ||
            upper.contains("#EXT-X-MEDIA-SEQUENCE") ||
            upper.contains("#EXT-X-STREAM-INF")
        ) {
            return null
        }
        val baseUri = runCatching { URI(playlistUrl) }.getOrNull()
        val entries = mutableListOf<NasEntry>()
        var pendingTitle = ""
        var index = 0
        for (rawLine in content.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                pendingTitle = line.substringAfter(',', "").trim()
                continue
            }
            if (line.startsWith("#")) continue
            val resolved = if (line.startsWith("http://", true) || line.startsWith("https://", true)) {
                line
            } else {
                runCatching { baseUri?.resolve(line)?.toASCIIString() }.getOrNull() ?: continue
            }
            index++
            val title = pendingTitle.ifBlank { guessFileNameFromUrl(resolved).ifBlank { "节目 #$index" } }
            pendingTitle = ""
            entries += buildDirectMediaEntry(mount, resolved, title, authHeaders, idxSuffix = index)
        }
        return entries.takeIf { it.isNotEmpty() }
    }

    internal fun parseHtmlDirectoryListing(
        html: String,
        pageUrl: String,
        mount: CloudMount,
        currentRelPath: String,
        authHeaders: Map<String, String>,
    ): List<NasEntry> {
        val baseUri = runCatching { URI(if (pageUrl.endsWith("/")) pageUrl else "$pageUrl/") }.getOrNull()
            ?: return emptyList()
        val hrefRegex = Regex("""(?i)<a\s+[^>]*href\s*=\s*["']([^"']+)["'][^>]*>(.*?)</a>""")
        val seen = HashSet<String>()
        val entries = mutableListOf<NasEntry>()
        for (m in hrefRegex.findAll(html)) {
            val rawHref = m.groupValues[1].trim()
            if (rawHref.isEmpty() || rawHref.startsWith("?") || rawHref.startsWith("#") ||
                rawHref.startsWith("javascript:", true) || rawHref.startsWith("mailto:", true) ||
                rawHref == "/" || rawHref == "./" || rawHref == "../" || rawHref.startsWith("../")
            ) {
                continue
            }
            val resolved = runCatching { baseUri.resolve(rawHref) }.getOrNull() ?: continue
            if (resolved.host != baseUri.host) continue
            val fullUrl = resolved.toASCIIString()
            if (!seen.add(fullUrl)) continue

            val isDir = rawHref.endsWith("/")
            val labelText = m.groupValues[2].replace(Regex("<[^>]+>"), "").trim()
            val decodedSeg = runCatching {
                URLDecoder.decode(resolved.rawPath.orEmpty().trimEnd('/').substringAfterLast('/'), "UTF-8")
            }.getOrDefault("")
            val name = decodedSeg.ifBlank { labelText.trimEnd('/') }
            if (name.isBlank() || name.equals("Parent Directory", true)) continue

            val childRel = if (currentRelPath == "/") "/$name" else "${currentRelPath.trimEnd('/')}/$name"
            val ext = if (isDir) "" else extractExt(name)
            val kind = classifyCloudKind(ext, isDir = isDir)
            val (autoProj, autoFmt) = if (kind == FileKind.VIDEO || kind == FileKind.IMAGE) {
                detectVrAndStereoHints(name)
            } else {
                VrProjectionMode.FLAT to VideoInputFormat.MONO_2D
            }
            entries += NasEntry(
                name = name,
                path = buildCloudPath(mount.id, childRel),
                isDir = isDir,
                size = 0L,
                sizeText = if (isDir) "" else ext.uppercase(),
                mtime = 0L,
                kind = kind,
                ext = ext,
                isLocal = false,
                origin = EntryOrigin.CLOUD,
                streamUrl = if (isDir) "" else fullUrl,
                httpHeaders = authHeaders,
                cloudMountId = mount.id,
                vrHintProjection = autoProj.takeIf { it != VrProjectionMode.FLAT },
                vrHintFormat = autoFmt.takeIf { it != VideoInputFormat.MONO_2D },
            )
        }
        return entries
    }

    private fun buildDirectMediaEntry(
        mount: CloudMount,
        url: String,
        title: String,
        authHeaders: Map<String, String>,
        overrideKind: FileKind? = null,
        overrideExt: String? = null,
        idxSuffix: Int = 0,
    ): NasEntry {
        val ext = overrideExt ?: extractExt(title).ifBlank { extractExt(url.substringBefore('?')) }
        val kind = overrideKind ?: classifyCloudKind(ext, isDir = false, urlHint = url)
        val (autoProj, autoFmt) = detectVrAndStereoHints("$title $url")
        val pathKey = if (idxSuffix > 0) "/item_${idxSuffix}_$title" else "/$title"
        return NasEntry(
            name = title,
            path = buildCloudPath(mount.id, pathKey),
            isDir = false,
            size = 0L,
            sizeText = ext.uppercase().ifBlank { "在线流" },
            mtime = 0L,
            kind = kind,
            ext = ext,
            isLocal = false,
            origin = EntryOrigin.CLOUD,
            streamUrl = url,
            httpHeaders = authHeaders,
            cloudMountId = mount.id,
            vrHintProjection = autoProj.takeIf { it != VrProjectionMode.FLAT },
            vrHintFormat = autoFmt.takeIf { it != VideoInputFormat.MONO_2D },
        )
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun buildCrumbs(mount: CloudMount, relPath: String): List<NasCrumb> {
        val out = mutableListOf(NasCrumb(name = mount.name, path = buildCloudPath(mount.id, "/")))
        if (relPath != "/") {
            val parts = relPath.trim('/').split('/').filter { it.isNotBlank() }
            var acc = ""
            for (p in parts) {
                acc += "/$p"
                out += NasCrumb(name = p, path = buildCloudPath(mount.id, acc))
            }
        }
        return out
    }

    private fun sortEntries(entries: List<NasEntry>, sort: SortField, desc: Boolean): List<NasEntry> {
        val dirComparator = compareBy<NasEntry> { !it.isDir }
        val fieldComparator: Comparator<NasEntry> = when (sort) {
            SortField.NAME -> compareBy { it.name.lowercase() }
            SortField.TIME -> compareBy<NasEntry> { it.mtime }.thenBy { it.name.lowercase() }
            SortField.SIZE -> compareBy<NasEntry> { it.size }.thenBy { it.name.lowercase() }
            SortField.TYPE -> compareBy<NasEntry> { it.ext.lowercase() }.thenBy { it.name.lowercase() }
        }
        val finalField = if (desc) fieldComparator.reversed() else fieldComparator
        return entries.sortedWith(dirComparator.then(finalField))
    }

    private fun joinBaseAndRelPath(baseUrl: String, relPath: String, trailingSlash: Boolean): String {
        val cleanBase = normalizeHttpUrl(baseUrl).trimEnd('/')
        val norm = normalizeRelPath(relPath)
        if (norm == "/") {
            return if (trailingSlash) "$cleanBase/" else cleanBase
        }
        val encoded = norm.trim('/').split('/').joinToString("/") { encodePathSegment(it) }
        return if (trailingSlash) "$cleanBase/$encoded/" else "$cleanBase/$encoded"
    }

    fun normalizeHttpUrl(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return ""
        return if (t.startsWith("http://", true) || t.startsWith("https://", true)) t else "https://$t"
    }

    private fun encodePathSegment(seg: String): String =
        URLEncoder.encode(seg, "UTF-8").replace("+", "%20")

    private fun normalizeDecodedPath(rawPath: String): String {
        val decoded = runCatching { URLDecoder.decode(rawPath, "UTF-8") }.getOrDefault(rawPath)
        val collapsed = decoded.replace(Regex("/+"), "/")
        return if (collapsed.length > 1) collapsed.trimEnd('/') else collapsed.ifEmpty { "/" }
    }

    private fun computeChildRelPath(
        itemNormPath: String,
        baseMountPath: String,
        currentRelPath: String,
        fallbackName: String,
    ): String {
        val cleanBase = baseMountPath.trimEnd('/')
        if (cleanBase.isEmpty() || cleanBase == "/") {
            return normalizeRelPath(itemNormPath)
        }
        if (itemNormPath.startsWith("$cleanBase/", ignoreCase = true)) {
            return normalizeRelPath(itemNormPath.substring(cleanBase.length))
        }
        return if (currentRelPath == "/") "/$fallbackName" else "${currentRelPath.trimEnd('/')}/$fallbackName"
    }

    private fun guessFileNameFromUrl(url: String): String {
        val pathPart = runCatching { URL(url).path }.getOrDefault(url.substringBefore('?'))
        val seg = pathPart.trimEnd('/').substringAfterLast('/')
        return runCatching { URLDecoder.decode(seg, "UTF-8") }.getOrDefault(seg).ifBlank { "在线媒体" }
    }

    private fun extractExt(name: String): String {
        val clean = name.substringBefore('?').substringBefore('#')
        val dot = clean.lastIndexOf('.')
        if (dot <= 0 || dot >= clean.lastIndex) return ""
        val ext = clean.substring(dot + 1).lowercase()
        return if (ext.length <= 6 && ext.all { it.isLetterOrDigit() }) ext else ""
    }

    fun classifyCloudKind(ext: String, isDir: Boolean, urlHint: String = ""): FileKind {
        if (isDir) return FileKind.FOLDER
        val e = ext.lowercase()
        return when {
            e in VIDEO_EXTS -> FileKind.VIDEO
            e in IMAGE_EXTS -> FileKind.IMAGE
            e in AUDIO_EXTS -> FileKind.AUDIO
            e in TEXT_EXTS -> FileKind.TEXT
            e == "pdf" -> FileKind.PDF
            e in ARCHIVE_EXTS -> FileKind.ARCHIVE
            urlHint.contains(".m3u8", true) || urlHint.contains(".mpd", true) ||
                urlHint.contains("videoplayback", true) || urlHint.contains("mime=video", true) -> FileKind.VIDEO
            else -> FileKind.FILE
        }
    }

    private fun parseHttpOrIsoDate(raw: String): Long {
        if (raw.isBlank()) return 0L
        val patterns = arrayOf(
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd HH:mm:ss",
        )
        for (p in patterns) {
            runCatching {
                val sdf = SimpleDateFormat(p, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
                val dt = sdf.parse(raw)
                if (dt != null) return dt.time / 1000L
            }
        }
        return 0L
    }

    private fun decodeExifBitmap(data: ByteArray, maxDimension: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val longest = max(bounds.outWidth, bounds.outHeight)
        while (longest / (sample * 2) >= maxDimension) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        val decoded = BitmapFactory.decodeByteArray(data, 0, data.size, opts) ?: return null
        val orientation = runCatching {
            ExifInterface(ByteArrayInputStream(data)).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return ensureMaxDim(decoded, maxDimension)
        }
        val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (rotated !== decoded) decoded.recycle()
        return ensureMaxDim(rotated, maxDimension)
    }

    private fun ensureMaxDim(bmp: Bitmap, maxDim: Int): Bitmap {
        val w = bmp.width
        val h = bmp.height
        val longest = max(w, h)
        if (longest <= maxDim) return bmp
        val scale = maxDim.toFloat() / longest.toFloat()
        val dst = Bitmap.createScaledBitmap(
            bmp,
            (w * scale).toInt().coerceAtLeast(1),
            (h * scale).toInt().coerceAtLeast(1),
            true,
        )
        if (dst !== bmp) bmp.recycle()
        return dst
    }

    private val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "mov", "m4v", "avi", "ts", "m2ts", "flv", "wmv", "3gp", "m3u8", "mpd", "rmvb", "mpg", "mpeg")
    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif")
    private val AUDIO_EXTS = setOf("mp3", "flac", "wav", "aac", "m4a", "ogg", "opus", "wma", "ape", "alac")
    private val TEXT_EXTS = setOf("txt", "md", "json", "xml", "yaml", "yml", "srt", "ass", "ssa", "vtt", "log", "ini", "csv", "nfo")
    private val ARCHIVE_EXTS = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz")
    private val DIRECT_MEDIA_EXTS = VIDEO_EXTS + IMAGE_EXTS + AUDIO_EXTS
}
