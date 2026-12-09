package com.homenas.pico.data

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.math.max

/**
 * Pure-stdlib HTTP client for the HomeNAS LAN PC Server (`pc_server/homenas_server.py` &
 * `homenas_win_server.ps1`). Supports signed `nas_session` cookies, `X-Requested-With: HomeNAS`
 * CSRF header, signed `/api/share` stream tokens, and EXIF-aware downsampled image decoding.
 */
class NasApiClient(
    @Volatile var baseUrl: String = NasConfigStore.DEFAULT_SERVER_URL,
    @Volatile var sessionToken: String = "",
    @Volatile var trustSelfSignedLan: Boolean = true,
) {
    private val lenientSslContext: SSLContext by lazy {
        @SuppressLint("CustomX509TrustManager")
        val tm = object : X509TrustManager {
            @SuppressLint("TrustAllX509TrustManager")
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

            @SuppressLint("TrustAllX509TrustManager")
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(tm), SecureRandom())
        }
    }

    private val lenientHostVerifier = HostnameVerifier { host, _ -> isPrivateOrLoopbackHost(host) }

    fun encodeParam(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    fun authHeaders(): Map<String, String> =
        if (sessionToken.isNotBlank()) mapOf("Cookie" to "nas_session=$sessionToken") else emptyMap()

    fun rawUrl(path: String, sig: String? = null, download: Boolean = false): String {
        val sb = StringBuilder(baseUrl.trimEnd('/'))
            .append("/api/raw?path=")
            .append(encodeParam(path))
        if (!sig.isNullOrBlank()) {
            sb.append("&sig=").append(encodeParam(sig))
        }
        if (download) {
            sb.append("&dl=1")
        }
        return sb.toString()
    }

    fun thumbUrl(path: String, width: Int = 320): String =
        "${baseUrl.trimEnd('/')}/api/thumb?path=${encodeParam(path)}&w=$width"

    suspend fun ping(overrideBaseUrl: String? = null): Result<Pair<String, Long>> = withContext(Dispatchers.IO) {
        runCatching {
            val target = (overrideBaseUrl ?: baseUrl).trimEnd('/')
            val t0 = System.nanoTime()
            val resp = requestBytes(
                fullUrl = "$target/api/ping",
                method = "GET",
                connectTimeoutMs = 3500,
                readTimeoutMs = 3500,
                sendAuth = false,
            )
            val ms = (System.nanoTime() - t0) / 1_000_000L
            if (resp.code != 200) throw NasApiException(resp.code, parseError(resp.bytes, "HTTP ${resp.code}"))
            val obj = JSONObject(resp.bytes.decodeToString())
            if (!obj.optBoolean("ok", false)) throw NasApiException(500, "服务端响应异常")
            val version = obj.optString("version", "1.0")
            version to ms
        }
    }

    suspend fun me(): Result<NasMeResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val obj = getJson("/api/me", timeoutMs = 4500, requireAuth = false)
            NasMeResponse(
                authed = obj.optBoolean("authed", false),
                readonly = obj.optBoolean("readonly", false),
            )
        }
    }

    suspend fun login(password: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject().put("password", password).toString().toByteArray(Charsets.UTF_8)
            val resp = requestBytes(
                fullUrl = "${baseUrl.trimEnd('/')}/api/login",
                method = "POST",
                body = body,
                contentType = "application/json; charset=utf-8",
                extraHeaders = mapOf("X-Requested-With" to "HomeNAS"),
                connectTimeoutMs = 5000,
                readTimeoutMs = 8000,
                sendAuth = false,
            )
            if (resp.code != 200) {
                throw NasApiException(resp.code, parseError(resp.bytes, "登录失败 (HTTP ${resp.code})"))
            }
            val token = extractSessionCookie(resp.setCookies)
                ?: throw NasApiException(500, "登录成功但未收到会话 Cookie")
            sessionToken = token
            token
        }
    }

    suspend fun logout(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            runCatching {
                requestBytes(
                    fullUrl = "${baseUrl.trimEnd('/')}/api/logout",
                    method = "POST",
                    body = ByteArray(0),
                    extraHeaders = mapOf("X-Requested-With" to "HomeNAS"),
                    connectTimeoutMs = 3000,
                    readTimeoutMs = 3000,
                )
            }
            sessionToken = ""
        }
    }

    suspend fun roots(): Result<NasRootsResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val obj = getJson("/api/roots")
            val drives = buildList {
                val arr = obj.optJSONArray("drives") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val d = arr.getJSONObject(i)
                    add(
                        NasDrive(
                            name = d.optString("name"),
                            label = d.optString("label"),
                            path = d.optString("path"),
                            total = d.optLong("total", 0L),
                            free = d.optLong("free", 0L),
                        )
                    )
                }
            }
            val quick = buildList {
                val arr = obj.optJSONArray("quick") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val q = arr.getJSONObject(i)
                    add(
                        NasQuickLink(
                            name = q.optString("name"),
                            path = q.optString("path"),
                        )
                    )
                }
            }
            NasRootsResponse(
                drives = drives,
                quick = quick,
                host = obj.optString("host", "HomeNAS"),
                readonly = obj.optBoolean("readonly", false),
            )
        }
    }

    suspend fun list(
        path: String,
        sort: SortField = SortField.NAME,
        desc: Boolean = false,
        showHidden: Boolean = false,
    ): Result<NasListResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val q = "/api/list?path=${encodeParam(path)}&sort=${sort.apiValue}&desc=${if (desc) 1 else 0}&hidden=${if (showHidden) 1 else 0}"
            val obj = getJson(q, timeoutMs = 15_000)
            val crumbs = buildList {
                val arr = obj.optJSONArray("crumbs") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val c = arr.getJSONObject(i)
                    add(NasCrumb(name = c.optString("name"), path = c.optString("path")))
                }
            }
            val entries = parseEntries(obj.optJSONArray("entries"))
            NasListResponse(
                path = obj.optString("path", path),
                parent = obj.optString("parent", ""),
                crumbs = crumbs,
                entries = entries,
                count = obj.optInt("count", entries.size),
                totalSize = obj.optLong("totalSize", 0L),
                totalSizeText = obj.optString("totalSizeText", formatBytes(obj.optLong("totalSize", 0L))),
                readonly = obj.optBoolean("readonly", false),
            )
        }
    }

    suspend fun search(path: String, query: String): Result<NasSearchResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val q = "/api/search?path=${encodeParam(path)}&q=${encodeParam(query)}"
            val obj = getJson(q, timeoutMs = 20_000)
            val results = parseEntries(obj.optJSONArray("results"))
            NasSearchResponse(
                results = results,
                count = obj.optInt("count", results.size),
                truncated = obj.optBoolean("truncated", false),
            )
        }
    }

    suspend fun text(path: String): Result<NasTextResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val obj = getJson("/api/text?path=${encodeParam(path)}", timeoutMs = 12_000)
            NasTextResponse(
                text = obj.optString("text", ""),
                truncated = obj.optBoolean("truncated", false),
            )
        }
    }

    suspend fun shareSig(path: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val obj = getJson("/api/share?path=${encodeParam(path)}", timeoutMs = 6_000)
            obj.optString("sig", "").ifBlank { throw NasApiException(500, "未返回分享签名") }
        }
    }

    suspend fun fetchThumbnail(path: String, width: Int = 320): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val resp = requestBytes(
                fullUrl = thumbUrl(path, width),
                method = "GET",
                connectTimeoutMs = 4500,
                readTimeoutMs = 9000,
            )
            if (resp.code == 401) throw NasAuthExpiredException()
            if (resp.code != 200 || resp.bytes.isEmpty()) return@runCatching null
            BitmapFactory.decodeByteArray(resp.bytes, 0, resp.bytes.size)
        }.getOrNull()
    }

    suspend fun fetchImageBitmap(
        path: String,
        maxDimension: Int = 2048,
        sig: String? = null,
    ): Result<Bitmap> = withContext(Dispatchers.IO) {
        runCatching {
            val resp = requestBytes(
                fullUrl = rawUrl(path, sig = sig),
                method = "GET",
                connectTimeoutMs = 6000,
                readTimeoutMs = 25_000,
            )
            if (resp.code == 401) throw NasAuthExpiredException()
            if (resp.code != 200) {
                throw NasApiException(resp.code, parseError(resp.bytes, "图片加载失败 (HTTP ${resp.code})"))
            }
            decodeExifRotatedBitmap(resp.bytes, maxDimension)
                ?: throw NasApiException(500, "无法解码图片格式")
        }
    }

    private fun getJson(routeAndQuery: String, timeoutMs: Int = 10_000, requireAuth: Boolean = true): JSONObject {
        val resp = requestBytes(
            fullUrl = "${baseUrl.trimEnd('/')}$routeAndQuery",
            method = "GET",
            connectTimeoutMs = 5000,
            readTimeoutMs = timeoutMs,
        )
        if (resp.code == 401 && requireAuth) {
            throw NasAuthExpiredException(parseError(resp.bytes, "登录已过期，请重新登录"))
        }
        if (resp.code != 200) {
            throw NasApiException(resp.code, parseError(resp.bytes, "请求失败 (HTTP ${resp.code})"))
        }
        return JSONObject(resp.bytes.decodeToString())
    }

    private data class RawResponse(
        val code: Int,
        val bytes: ByteArray,
        val setCookies: List<String>,
    )

    private fun requestBytes(
        fullUrl: String,
        method: String,
        body: ByteArray? = null,
        contentType: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        connectTimeoutMs: Int = 5000,
        readTimeoutMs: Int = 12_000,
        sendAuth: Boolean = true,
    ): RawResponse {
        val url = URL(fullUrl)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            if (this is HttpsURLConnection && trustSelfSignedLan && isPrivateOrLoopbackHost(url.host)) {
                sslSocketFactory = lenientSslContext.socketFactory
                hostnameVerifier = lenientHostVerifier
            }
            requestMethod = method
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            useCaches = false
            instanceFollowRedirects = true
            setRequestProperty("Accept", "*/*")
            if (sendAuth && sessionToken.isNotBlank()) {
                setRequestProperty("Cookie", "nas_session=$sessionToken")
            }
            for ((k, v) in extraHeaders) {
                setRequestProperty(k, v)
            }
            if (body != null) {
                doOutput = true
                if (contentType != null) setRequestProperty("Content-Type", contentType)
                setRequestProperty("Content-Length", body.size.toString())
            }
        }
        try {
            if (body != null) {
                conn.outputStream.use { os ->
                    if (body.isNotEmpty()) os.write(body)
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val out = ByteArrayOutputStream()
            stream?.use { ins ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
            }
            val cookies = conn.headerFields.entries
                .filter { it.key != null && it.key.equals("Set-Cookie", ignoreCase = true) }
                .flatMap { it.value }
            return RawResponse(code = code, bytes = out.toByteArray(), setCookies = cookies)
        } finally {
            conn.disconnect()
        }
    }

    private fun parseEntries(arr: JSONArray?): List<NasEntry> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val e = arr.getJSONObject(i)
                val isDir = e.optBoolean("dir", false)
                add(
                    NasEntry(
                        name = e.optString("name"),
                        path = e.optString("path"),
                        isDir = isDir,
                        size = e.optLong("size", 0L),
                        sizeText = e.optString("sizeText", ""),
                        mtime = e.optLong("mtime", 0L),
                        kind = FileKind.fromApi(e.optString("kind", "file"), isDir),
                        ext = e.optString("ext", ""),
                        rel = e.optString("rel", ""),
                    )
                )
            }
        }
    }

    private fun parseError(bytes: ByteArray, fallback: String): String {
        if (bytes.isEmpty()) return fallback
        return runCatching {
            JSONObject(bytes.decodeToString()).optString("error").ifBlank { fallback }
        }.getOrDefault(fallback)
    }

    private fun extractSessionCookie(headers: List<String>): String? {
        for (h in headers) {
            val first = h.substringBefore(';').trim()
            if (first.startsWith("nas_session=")) {
                val value = first.substringAfter("nas_session=").trim()
                if (value.isNotEmpty()) return value
            }
        }
        return null
    }

    private fun decodeExifRotatedBitmap(data: ByteArray, maxDimension: Int): Bitmap? {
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
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f); matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f); matrix.postScale(-1f, 1f)
            }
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
        val nw = (w * scale).toInt().coerceAtLeast(1)
        val nh = (h * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bmp, nw, nh, true)
        if (scaled !== bmp) bmp.recycle()
        return scaled
    }

    companion object {
        fun isPrivateOrLoopbackHost(host: String?): Boolean {
            val h = host?.lowercase(Locale.US)?.trim().orEmpty()
            if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local")) return true
            if (h.startsWith("127.") || h.startsWith("10.") || h.startsWith("192.168.")) return true
            if (h.startsWith("172.")) {
                val second = h.removePrefix("172.").substringBefore('.').toIntOrNull() ?: return false
                return second in 16..31
            }
            return false
        }
    }
}
