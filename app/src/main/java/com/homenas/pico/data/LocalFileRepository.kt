package com.homenas.pico.data

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.util.Size
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import kotlin.math.max

/**
 * Pure on-device file browser & reader for PICO headset internal storage (`/storage/emulated/0`),
 * mounted USB-C / external volumes, and the app-private external directory.
 *
 * Strictly read-only (browse, search, thumbnails, image/video/audio/text playback).
 */
object LocalFileRepository {
    private const val MAX_TEXT_PREVIEW_BYTES = 512 * 1024
    private const val MAX_SEARCH_RESULTS = 300
    private const val MAX_SEARCH_VISITED = 15_000

    private val IMAGE_EXTS = setOf(
        "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif", "dng",
    )
    private val VIDEO_EXTS = setOf(
        "mp4", "mkv", "mov", "avi", "webm", "m4v", "flv", "ts", "m2ts",
        "wmv", "mpg", "mpeg", "3gp", "rmvb", "vob",
    )
    private val AUDIO_EXTS = setOf(
        "mp3", "flac", "wav", "m4a", "aac", "ogg", "opus", "wma", "alac", "ape", "aiff",
    )
    private val TEXT_EXTS = setOf(
        "txt", "md", "markdown", "json", "xml", "yaml", "yml", "log",
        "ini", "cfg", "conf", "toml", "csv", "srt", "ass", "ssa", "vtt", "lrc",
        "kt", "java", "py", "js", "tsx", "jsx", "dart", "c", "cpp", "h", "hpp",
        "rs", "go", "sh", "bat", "ps1", "html", "htm", "css", "sql",
    )
    private val ARCHIVE_EXTS = setOf(
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz", "apk",
    )
    private val DOC_EXTS = setOf(
        "doc", "docx", "xls", "xlsx", "ppt", "pptx", "epub", "rtf", "odt",
    )

    val MEDIA_PERMISSIONS = arrayOf(
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_AUDIO,
    )

    fun hasAllFilesAccess(): Boolean =
        runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)

    fun hasAnyMediaPermission(context: Context): Boolean {
        val perms = MEDIA_PERMISSIONS + Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        return perms.any {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun buildAllFilesSettingsIntent(context: Context): Intent {
        val pkgIntent = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pm = context.packageManager
        return if (pkgIntent.resolveActivity(pm) != null) {
            pkgIntent
        } else {
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun primaryStoragePath(): String =
        runCatching { Environment.getExternalStorageDirectory().canonicalPath }
            .getOrElse { "/storage/emulated/0" }

    suspend fun loadRoots(context: Context): NasRootsResponse = withContext(Dispatchers.IO) {
        val primaryDir = Environment.getExternalStorageDirectory()
        val primaryPath = runCatching { primaryDir.canonicalPath }.getOrElse { primaryDir.absolutePath }

        val drives = mutableListOf<NasDrive>()
        val seenRoots = HashSet<String>()

        fun addDrive(dir: File, label: String, shortName: String) {
            val canon = runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }
            if (!seenRoots.add(canon)) return
            val (total, free) = queryStorageStats(dir)
            drives += NasDrive(
                name = shortName,
                label = label,
                path = canon,
                total = total,
                free = free,
            )
        }

        addDrive(primaryDir, label = "头显内置存储", shortName = "内部存储")

        // Detect optional mounted USB-C / secondary external storage volumes (e.g. /storage/XXXX-XXXX)
        runCatching {
            val dirs = context.getExternalFilesDirs(null)
            for (d in dirs) {
                if (d == null) continue
                val p = runCatching { d.canonicalPath }.getOrElse { d.absolutePath }
                val idx = p.indexOf("/Android/data/")
                if (idx > 0) {
                    val volRoot = File(p.substring(0, idx))
                    val volCanon = runCatching { volRoot.canonicalPath }.getOrElse { volRoot.absolutePath }
                    if (volCanon != primaryPath && volRoot.exists() && volRoot.isDirectory) {
                        addDrive(volRoot, label = "外接存储", shortName = volRoot.name.ifBlank { "USB" })
                    }
                }
            }
        }

        val quick = mutableListOf<NasQuickLink>()
        val candidates = listOf(
            "视频 (Movies)" to File(primaryDir, Environment.DIRECTORY_MOVIES),
            "下载 (Download)" to File(primaryDir, Environment.DIRECTORY_DOWNLOADS),
            "相册 (DCIM)" to File(primaryDir, Environment.DIRECTORY_DCIM),
            "图片 (Pictures)" to File(primaryDir, Environment.DIRECTORY_PICTURES),
            "音乐 (Music)" to File(primaryDir, Environment.DIRECTORY_MUSIC),
            "文档 (Documents)" to File(primaryDir, Environment.DIRECTORY_DOCUMENTS),
        )
        for ((title, dir) in candidates) {
            if (dir.exists() && dir.isDirectory) {
                val canon = runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }
                quick += NasQuickLink(name = title, path = canon)
            }
        }

        // App-private external dir is always readable even before granting MANAGE_EXTERNAL_STORAGE
        context.getExternalFilesDir(null)?.let { appDir ->
            if (!appDir.exists()) runCatching { appDir.mkdirs() }
            if (appDir.exists() && appDir.isDirectory) {
                val canon = runCatching { appDir.canonicalPath }.getOrElse { appDir.absolutePath }
                quick += NasQuickLink(name = "应用目录", path = canon)
            }
        }

        NasRootsResponse(
            drives = drives,
            quick = quick,
            host = "PICO 本机",
            readonly = true,
        )
    }

    private fun queryStorageStats(dir: File): Pair<Long, Long> = runCatching {
        val stat = StatFs(dir.path)
        stat.totalBytes.coerceAtLeast(0L) to stat.availableBytes.coerceAtLeast(0L)
    }.getOrElse { 0L to 0L }

    suspend fun list(
        path: String,
        rootPaths: List<Pair<String, String>>,
        sort: SortField = SortField.NAME,
        desc: Boolean = false,
        showHidden: Boolean = false,
    ): Result<NasListResponse> = withContext(Dispatchers.IO) {
        runCatching {
            listDirectorySync(
                path = path,
                rootPaths = rootPaths,
                sort = sort,
                desc = desc,
                showHidden = showHidden,
            )
        }
    }

    internal fun listDirectorySync(
        path: String,
        rootPaths: List<Pair<String, String>>,
        sort: SortField = SortField.NAME,
        desc: Boolean = false,
        showHidden: Boolean = false,
    ): NasListResponse {
        val dir = File(path)
        if (!dir.exists()) throw IllegalStateException("本地目录不存在：$path")
        if (!dir.isDirectory) throw IllegalStateException("该路径不是文件夹：$path")

        val canonical = runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }
        val children = dir.listFiles()
            ?: throw SecurityException("无法读取该目录，请先授予“所有文件访问权限”")

        var totalSize = 0L
        val entries = buildList(children.size) {
            for (child in children) {
                val name = child.name
                if (name.isEmpty()) continue
                if (!showHidden && name.startsWith('.')) continue
                val isDir = child.isDirectory
                val size = if (isDir) 0L else child.length().coerceAtLeast(0L)
                if (!isDir) totalSize += size
                val ext = if (isDir) "" else name.substringAfterLast('.', "").takeIf { it != name }.orEmpty().lowercase(Locale.ROOT)
                val kind = classifyKind(ext, isDir)
                val childPath = runCatching { child.canonicalPath }.getOrElse { child.absolutePath }
                add(
                    NasEntry(
                        name = name,
                        path = childPath,
                        isDir = isDir,
                        size = size,
                        sizeText = if (isDir) "" else formatBytes(size),
                        mtime = (child.lastModified() / 1000L).coerceAtLeast(0L),
                        kind = kind,
                        ext = ext,
                        isLocal = true,
                    ),
                )
            }
        }

        val sorted = sortEntries(entries, sort, desc)
        val matchedRoot = matchRoot(canonical, rootPaths)
        val rootPath = matchedRoot.first
        val rootLabel = matchedRoot.second
        val crumbs = buildCrumbs(canonical, rootPath, rootLabel)
        val parent = if (crumbs.size >= 2) crumbs[crumbs.size - 2].path else ""

        return NasListResponse(
            path = canonical,
            parent = parent,
            crumbs = crumbs,
            entries = sorted,
            count = sorted.size,
            totalSize = totalSize,
            totalSizeText = if (totalSize > 0L) formatBytes(totalSize) else "",
            readonly = true,
        )
    }

    suspend fun search(
        basePath: String,
        query: String,
        ownPackageName: String = "",
        maxResults: Int = MAX_SEARCH_RESULTS,
        maxVisited: Int = MAX_SEARCH_VISITED,
    ): Result<NasSearchResponse> = withContext(Dispatchers.IO) {
        runCatching {
            searchDirectorySync(
                basePath = basePath,
                query = query,
                ownPackageName = ownPackageName,
                maxResults = maxResults,
                maxVisited = maxVisited,
            )
        }
    }

    internal fun searchDirectorySync(
        basePath: String,
        query: String,
        ownPackageName: String = "",
        maxResults: Int = MAX_SEARCH_RESULTS,
        maxVisited: Int = MAX_SEARCH_VISITED,
    ): NasSearchResponse {
        val root = File(basePath)
        if (!root.exists() || !root.isDirectory) {
            return NasSearchResponse(results = emptyList(), count = 0, truncated = false)
        }
        val needle = query.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty()) {
            return NasSearchResponse(results = emptyList(), count = 0, truncated = false)
        }

        val baseCanon = runCatching { root.canonicalPath }.getOrElse { root.absolutePath }
        val results = ArrayList<NasEntry>()
        val queue = ArrayDeque<File>()
        val visited = HashSet<String>()
        visited.add(baseCanon)
        queue.add(root)

        var visitedCount = 0
        var truncated = false
        val sep = File.separatorChar

        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            val files = current.listFiles() ?: continue
            for (child in files) {
                visitedCount++
                if (visitedCount > maxVisited) {
                    truncated = true
                    break
                }
                val name = child.name
                if (name.isEmpty() || name.startsWith('.')) continue

                val childCanon = runCatching { child.canonicalPath }.getOrElse { child.absolutePath }
                val isDir = child.isDirectory
                val normalizedSlash = childCanon.replace('\\', '/')
                // Skip restricted Android/obb and other apps' Android/data subtrees
                if (isDir && (normalizedSlash.endsWith("/Android/obb") ||
                        (normalizedSlash.contains("/Android/data/") &&
                            (ownPackageName.isBlank() || !normalizedSlash.contains("/Android/data/$ownPackageName"))))
                ) {
                    continue
                }

                if (name.lowercase(Locale.ROOT).contains(needle)) {
                    val size = if (isDir) 0L else child.length().coerceAtLeast(0L)
                    val ext = if (isDir) "" else name.substringAfterLast('.', "").takeIf { it != name }.orEmpty().lowercase(Locale.ROOT)
                    val rel = childCanon.removePrefix(baseCanon).trimStart(sep, '/', '\\')
                    results += NasEntry(
                        name = name,
                        path = childCanon,
                        isDir = isDir,
                        size = size,
                        sizeText = if (isDir) "" else formatBytes(size),
                        mtime = (child.lastModified() / 1000L).coerceAtLeast(0L),
                        kind = classifyKind(ext, isDir),
                        ext = ext,
                        rel = rel,
                        isLocal = true,
                    )
                    if (results.size >= maxResults) {
                        truncated = true
                        break
                    }
                }
                if (isDir && visited.add(childCanon)) {
                    queue.add(child)
                }
            }
            if (truncated) break
        }

        val sorted = sortEntries(results, SortField.NAME, desc = false)
        return NasSearchResponse(results = sorted, count = sorted.size, truncated = truncated)
    }

    suspend fun readTextPreview(path: String, maxBytes: Int = MAX_TEXT_PREVIEW_BYTES): Result<NasTextResponse> =
        withContext(Dispatchers.IO) {
            runCatching { readTextPreviewSync(path, maxBytes) }
        }

    internal fun readTextPreviewSync(path: String, maxBytes: Int = MAX_TEXT_PREVIEW_BYTES): NasTextResponse {
        val file = File(path)
        if (!file.exists() || !file.isFile) throw IllegalStateException("本地文件不存在：$path")
        val totalLen = file.length()
        val buf = ByteArray(minOf(totalLen.coerceAtLeast(0L), maxBytes.toLong()).toInt())
        var offset = 0
        FileInputStream(file).use { ins ->
            while (offset < buf.size) {
                val n = ins.read(buf, offset, buf.size - offset)
                if (n <= 0) break
                offset += n
            }
        }
        val text = String(buf, 0, offset, Charsets.UTF_8)
        return NasTextResponse(text = text, truncated = totalLen > maxBytes)
    }

    suspend fun decodeLocalImage(path: String, maxDimension: Int = 3072): Result<Bitmap> =
        withContext(Dispatchers.IO) {
            runCatching {
                val file = File(path)
                if (!file.exists() || !file.isFile) throw IllegalStateException("本地图片不存在")
                decodeFileExifRotated(file.path, maxDimension)
                    ?: throw IllegalStateException("无法解码本地图片格式")
            }
        }

    suspend fun decodeLocalThumbnail(entry: NasEntry, width: Int = 320): Bitmap? =
        withContext(Dispatchers.IO) {
            runCatching {
                val file = File(entry.path)
                if (!file.exists() || !file.isFile) return@runCatching null
                when (entry.kind) {
                    FileKind.IMAGE -> decodeFileExifRotated(file.path, maxDimension = (width * 2).coerceAtLeast(320))
                    FileKind.VIDEO -> {
                        val h = (width * 0.75f).toInt().coerceAtLeast(180)
                        ThumbnailUtils.createVideoThumbnail(file, Size(width, h), null)
                    }
                    else -> null
                }
            }.getOrNull()
        }

    private fun decodeFileExifRotated(path: String, maxDimension: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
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
        val decoded = BitmapFactory.decodeFile(path, opts) ?: return null

        val orientation = runCatching {
            ExifInterface(path).getAttributeInt(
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

    fun classifyKind(ext: String, isDir: Boolean): FileKind {
        if (isDir) return FileKind.FOLDER
        return when (ext.trimStart('.').lowercase(Locale.ROOT)) {
            in IMAGE_EXTS -> FileKind.IMAGE
            in VIDEO_EXTS -> FileKind.VIDEO
            in AUDIO_EXTS -> FileKind.AUDIO
            "pdf" -> FileKind.PDF
            in TEXT_EXTS -> FileKind.TEXT
            in ARCHIVE_EXTS -> FileKind.ARCHIVE
            in DOC_EXTS -> FileKind.DOC
            else -> FileKind.FILE
        }
    }

    internal fun sortEntries(entries: List<NasEntry>, sort: SortField, desc: Boolean): List<NasEntry> {
        val primary = Comparator<NasEntry> { a, b ->
            // Always group folders above files (matching HomeNAS server behavior)
            if (a.isDir != b.isDir) return@Comparator if (a.isDir) -1 else 1
            val cmp = when (sort) {
                SortField.NAME -> a.name.compareTo(b.name, ignoreCase = true)
                SortField.TIME -> a.mtime.compareTo(b.mtime)
                SortField.SIZE -> a.size.compareTo(b.size)
                SortField.TYPE -> {
                    val ec = a.ext.compareTo(b.ext, ignoreCase = true)
                    if (ec != 0) ec else a.kind.label.compareTo(b.kind.label)
                }
            }
            val ordered = if (desc) -cmp else cmp
            if (ordered != 0) ordered else a.name.compareTo(b.name, ignoreCase = true)
        }
        return entries.sortedWith(primary)
    }

    private fun matchRoot(path: String, rootPaths: List<Pair<String, String>>): Pair<String, String> {
        val normPath = trimTrailingSep(path)
        val best = rootPaths
            .map { trimTrailingSep(it.first) to it.second }
            .filter { (r, _) ->
                normPath == r || normPath.startsWith("$r${File.separator}") || normPath.startsWith("$r/")
            }
            .maxByOrNull { it.first.length }
        if (best != null) return best
        val f = File(normPath)
        return normPath to f.name.ifBlank { "本机存储" }
    }

    internal fun buildCrumbs(path: String, rootPath: String, rootLabel: String): List<NasCrumb> {
        val normPath = trimTrailingSep(path)
        val normRoot = trimTrailingSep(rootPath)
        val out = mutableListOf(NasCrumb(name = rootLabel, path = normRoot))
        if (normPath == normRoot) return out
        val rel = when {
            normPath.startsWith("$normRoot${File.separator}") -> normPath.removePrefix("$normRoot${File.separator}")
            normPath.startsWith("$normRoot/") -> normPath.removePrefix("$normRoot/")
            else -> return listOf(NasCrumb(name = File(normPath).name.ifBlank { rootLabel }, path = normPath))
        }
        var acc = normRoot
        for (part in rel.split(File.separatorChar, '/').filter { it.isNotEmpty() }) {
            acc = if (acc.endsWith(File.separator) || acc.endsWith('/')) "$acc$part" else "$acc${File.separator}$part"
            out += NasCrumb(name = part, path = acc)
        }
        return out
    }

    private fun trimTrailingSep(p: String): String {
        if (p.length <= 1) return p
        var end = p.length
        while (end > 1 && (p[end - 1] == '/' || p[end - 1] == '\\')) {
            if (end == 3 && p[1] == ':') break // preserve Windows drive root like C:\ in JVM unit tests
            end--
        }
        return p.substring(0, end)
    }
}
