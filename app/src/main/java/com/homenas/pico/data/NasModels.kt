package com.homenas.pico.data

enum class FileKind(val label: String) {
    FOLDER("文件夹"),
    IMAGE("图片"),
    VIDEO("视频"),
    AUDIO("音频"),
    PDF("PDF"),
    TEXT("文本"),
    ARCHIVE("压缩包"),
    DOC("文档"),
    FILE("文件");

    companion object {
        fun fromApi(raw: String, isDir: Boolean): FileKind {
            if (isDir) return FOLDER
            return when (raw.lowercase()) {
                "folder" -> FOLDER
                "image" -> IMAGE
                "video" -> VIDEO
                "audio" -> AUDIO
                "pdf" -> PDF
                "text" -> TEXT
                "archive" -> ARCHIVE
                "doc" -> DOC
                else -> FILE
            }
        }
    }
}

data class NasDrive(
    val name: String,
    val label: String,
    val path: String,
    val total: Long,
    val free: Long,
) {
    val used: Long get() = (total - free).coerceAtLeast(0L)
    val usedRatio: Float get() = if (total > 0L) (used.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f) else 0f
    val displayTitle: String get() = if (label.isNotBlank()) "$label (${name.trimEnd('\\')})" else "本地磁盘 (${name.trimEnd('\\')})"
}

data class NasQuickLink(
    val name: String,
    val path: String,
)

data class NasRootsResponse(
    val drives: List<NasDrive>,
    val quick: List<NasQuickLink>,
    val host: String,
    val readonly: Boolean,
)

data class NasCrumb(
    val name: String,
    val path: String,
)

enum class BrowseSource(val label: String, val shortLabel: String) {
    NAS("电脑 NAS", "电脑"),
    LOCAL("本机文件", "本机"),
    CLOUD("网盘挂载", "网盘"),
    WEB("空间浏览器", "浏览器"),
}

enum class EntryOrigin {
    NAS,
    LOCAL,
    CLOUD,
    WEB,
}

enum class VrProjectionMode(val label: String, val shortLabel: String, val isVr: Boolean) {
    FLAT("巨幕影院", "影院", false),
    VR_180("VR 180°", "180°", true),
    VR_360("VR 360°", "360°", true),
}

enum class CloudMountType(val label: String, val shortLabel: String, val desc: String) {
    WEBDAV("WebDAV 网盘", "WebDAV", "群晖 / 飞牛 / 极空间 / 坚果云 / 阿里·夸克 WebDAV"),
    ALIST("AList / OpenList", "AList", "聚合阿里云盘 / 夸克 / 115 / 百度 / OneDrive 等"),
    DIRECT_LINK("直链 / 片单 / 目录", "直链", "直链视频·图片 URL、M3U 片单或 HTTP 目录索引"),
}

data class CloudMount(
    val id: String,
    val name: String,
    val type: CloudMountType,
    val url: String,
    val username: String = "",
    val password: String = "",
    val extraHeaders: String = "",
    val createdAtSec: Long = 0L,
)

data class WebBookmark(
    val id: String,
    val title: String,
    val url: String,
    val tag: String = "",
)

data class SniffedWebMedia(
    val url: String,
    val title: String,
    val kind: FileKind,
    val formatTag: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val headers: Map<String, String> = emptyMap(),
    val suggestedProjection: VrProjectionMode = VrProjectionMode.FLAT,
    val suggestedFormat: VideoInputFormat = VideoInputFormat.MONO_2D,
    val isBlobOnly: Boolean = false,
    val detectedAtMs: Long = 0L,
    val audioStreamUrl: String = "",
    val fallbackUrl: String = "",
    val fallbackAudioStreamUrl: String = "",
)

data class NasEntry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long,
    val sizeText: String,
    val mtime: Long,
    val kind: FileKind,
    val ext: String,
    val rel: String = "",
    val isLocal: Boolean = false,
    val origin: EntryOrigin = if (isLocal) EntryOrigin.LOCAL else EntryOrigin.NAS,
    val streamUrl: String = "",
    val audioStreamUrl: String = "",
    val fallbackStreamUrl: String = "",
    val fallbackAudioStreamUrl: String = "",
    val httpHeaders: Map<String, String> = emptyMap(),
    val cloudMountId: String = "",
    val vrHintProjection: VrProjectionMode? = null,
    val vrHintFormat: VideoInputFormat? = null,
) {
    val isPlayableMedia: Boolean get() = kind == FileKind.IMAGE || kind == FileKind.VIDEO
    val isRemoteDirect: Boolean get() = origin == EntryOrigin.CLOUD || origin == EntryOrigin.WEB
}

data class NasListResponse(
    val path: String,
    val parent: String,
    val crumbs: List<NasCrumb>,
    val entries: List<NasEntry>,
    val count: Int,
    val totalSize: Long,
    val totalSizeText: String,
    val readonly: Boolean,
)

data class NasSearchResponse(
    val results: List<NasEntry>,
    val count: Int,
    val truncated: Boolean,
)

data class NasTextResponse(
    val text: String,
    val truncated: Boolean,
)

data class NasMeResponse(
    val authed: Boolean,
    val readonly: Boolean,
)

enum class SortField(val apiValue: String, val label: String) {
    NAME("name", "名称"),
    TIME("time", "时间"),
    SIZE("size", "大小"),
    TYPE("type", "类型"),
}

enum class ViewMode(val label: String) {
    GRID("网格"),
    LIST("列表"),
}

enum class MediaFilter(val label: String) {
    ALL("全部"),
    MEDIA("图/视频"),
    IMAGE("图片"),
    VIDEO("视频"),
    AUDIO("音频"),
    FOLDER("文件夹");

    fun matches(entry: NasEntry): Boolean = when (this) {
        ALL -> true
        MEDIA -> entry.isDir || entry.kind == FileKind.IMAGE || entry.kind == FileKind.VIDEO
        IMAGE -> entry.kind == FileKind.IMAGE
        VIDEO -> entry.kind == FileKind.VIDEO
        AUDIO -> entry.kind == FileKind.AUDIO
        FOLDER -> entry.isDir
    }
}

/**
 * Pure on-device real-time binocular parallax presets (no AI model / zero server latency).
 */
enum class StereoStyle(val id: Int, val label: String, val desc: String) {
    SMART_PARALLAX(0, "智能视差", "边缘清晰度 + 色彩冷暖 + 透视实时分眼"),
    CINEMA_DEPTH(1, "影院景深", "平滑低眩晕透视与主体亮部微突出"),
    SHIFT_ONLY(2, "纯视差偏移", "零畸变左右眼水平偏移与出屏汇聚"),
}

enum class Display3DMode(val label: String, val shortLabel: String) {
    FLAT_2D("2D 原画", "2D"),
    STEREO_FLAT("3D 双眼视差", "3D 立体"),
    STEREO_CURVED("3D 曲面影院", "3D 曲面"),
}

enum class VideoInputFormat(val label: String, val shortLabel: String) {
    MONO_2D("2D→3D", "2D→3D"),
    NATIVE_SBS("左右 3D (SBS)", "左右3D"),
    NATIVE_TB("上下 3D (TB)", "上下3D"),
}

enum class PlayLoopMode(val label: String) {
    LIST_NEXT("列表连播"),
    SINGLE_LOOP("单曲循环"),
    STOP_AT_END("播完暂停"),
}

enum class DecoderMode(val label: String, val shortLabel: String) {
    AUTO("智能硬解", "自动"),
    HARDWARE("强制硬解", "硬解"),
    SOFTWARE("软件解码", "软解"),
}

enum class HdrMode(val label: String, val shortLabel: String) {
    AUTO("HDR 自动", "HDR自动"),
    VIVID_HDR("HDR 影院增强", "HDR增强"),
    SDR_STANDARD("标准 SDR", "SDR"),
}

enum class SpatialAudioModePref(val label: String, val shortLabel: String, val downmixToStereo: Boolean) {
    CINEMA_SURROUND("杜比影院", "杜比影院", downmixToStereo = true),
    STEREO_DIRECT("原声直通", "直通", downmixToStereo = true),
    OBJECT_3D("3D 实体", "3D声场", downmixToStereo = true),
    RAW_MULTICHANNEL("原盘 5.1", "原盘5.1", downmixToStereo = false),
}

enum class FrameInterpMode(val label: String, val shortLabel: String, val targetFps: Int) {
    OFF("原片帧率", "原帧率", 0),
    SMOOTH_60("丝滑补帧 60Hz", "60fps", 60),
    ULTRA_72("影院补帧 72Hz", "72fps", 72),
}

data class AudioTrackOption(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val codecLabel: String,
    val channels: Int,
    val selected: Boolean,
)

data class SubtitleTrackOption(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val codecLabel: String,
    val isBitmap: Boolean,
    val isExternal: Boolean = false,
    val selected: Boolean,
)

/** Per-video saved resume position & track/3D preferences. */
data class VideoBookmark(
    val positionMs: Long,
    val durationMs: Long,
    val audioGroup: Int = -1,
    val audioTrack: Int = -1,
    val subtitleGroup: Int = -1,
    val subtitleTrack: Int = -1,
    val subtitleDisabled: Boolean? = null,
    val inputFormat: VideoInputFormat = VideoInputFormat.MONO_2D,
    val updatedAtSec: Long = 0L,
    val vrProjection: VrProjectionMode = VrProjectionMode.FLAT,
) {
    /** True when meaningful resume point exists (past 5s intro and more than 15s before end). */
    val shouldResume: Boolean
        get() = positionMs >= 5_000L && (durationMs <= 0L || positionMs < (durationMs - 15_000L).coerceAtLeast(10_000L))
}

enum class SubtitleSizePref(val label: String, val scale: Float) {
    SMALL("小", 0.82f),
    MEDIUM("标准", 1.00f),
    LARGE("大", 1.24f),
}

/**
 * 360° immersive viewing environments for `NasCinema3DStage`.
 * Photo environments use high-resolution real equirectangular panoramas bundled under `assets/envs/`.
 */
enum class CinemaEnvironment(
    val label: String,
    val shortLabel: String,
    val storageKey: String?,
    val assetPath: String?,
    val defaultDimming: Float,
    val accentHex: Long,
    val desc: String,
) {
    PASSTHROUGH(
        label = "真实透视",
        shortLabel = "透视",
        storageKey = null,
        assetPath = null,
        defaultDimming = 0.25f,
        accentHex = 0xFF8AA8D6,
        desc = "混合现实透视 · 可调暗场",
    ),
    DARKROOM(
        label = "暗黑影院",
        shortLabel = "暗黑",
        storageKey = null,
        assetPath = null,
        defaultDimming = 1.00f,
        accentHex = 0xFF6B778C,
        desc = "纯净零干扰 IMAX 全黑影厅",
    ),
    BEACH(
        label = "蔚蓝海湾",
        shortLabel = "海边",
        storageKey = "beach",
        assetPath = "envs/cinema_beach.jpg",
        defaultDimming = 0.06f,
        accentHex = 0xFF38A8F5,
        desc = "真 16K 实景 · 南非西蒙镇蔚蓝海湾（4:4:4 无色块精校，CC0）",
    ),
    SNOW_MOUNTAIN(
        label = "梅里金山",
        shortLabel = "雪山",
        storageKey = "snow",
        assetPath = "envs/cinema_snow.jpg",
        defaultDimming = 0.06f,
        accentHex = 0xFFF5A962,
        desc = "真 16K 实景 · 梅里雪山十三峰日照金山（卡瓦格博 6740m 偏侧拔地而起，CC BY-SA 4.0）",
    ),
    GRASSLAND(
        label = "暖阳草原",
        shortLabel = "草原",
        storageKey = "grassland",
        assetPath = "envs/cinema_grassland.jpg",
        defaultDimming = 0.08f,
        accentHex = 0xFF7FD977,
        desc = "真 16K 实景 · 20K 原片阿尔卑斯晴空草甸与群山",
    ),
    STARRY_NIGHT(
        label = "璀璨银河",
        shortLabel = "银河",
        storageKey = "starry",
        assetPath = "envs/cinema_starry.jpg",
        defaultDimming = 0.06f,
        accentHex = 0xFF8B98FF,
        desc = "真 16K 实景 · NOIRLab 29K 安第斯鲁宾天文台银河",
    ),
    AURORA_LAKE(
        label = "静湖星夜",
        shortLabel = "星湖",
        storageKey = "aurora",
        assetPath = "envs/cinema_aurora.jpg",
        defaultDimming = 0.08f,
        accentHex = 0xFF5CE1B8,
        desc = "真 16K 实景 · 24K 原片静谧星夜湖泊与暖暮倒影",
    );

    val isPhotoSky: Boolean get() = assetPath != null
}

/**
 * One-tap ergonomic presets for the Full-Space Mixed-Reality Cinema Stage.
 */
enum class CinemaPreset(
    val label: String,
    val scale: Float,
    val distance: Float,
    val heightOffset: Float,
    val tiltDeg: Float,
    val dimming: Float,
    val mode: Display3DMode,
) {
    LIVING_ROOM(
        label = "客厅透视",
        scale = 0.96f,
        distance = 2.30f,
        heightOffset = 0.0f,
        tiltDeg = 0f,
        dimming = 0.25f,
        mode = Display3DMode.STEREO_FLAT,
    ),
    THEATER(
        label = "私享影厅",
        scale = 1.18f,
        distance = 2.55f,
        heightOffset = 0.04f,
        tiltDeg = 0f,
        dimming = 0.88f,
        mode = Display3DMode.STEREO_CURVED,
    ),
    IMAX(
        label = "巨幕 IMAX",
        scale = 1.50f,
        distance = 2.85f,
        heightOffset = 0.08f,
        tiltDeg = 0f,
        dimming = 1.00f,
        mode = Display3DMode.STEREO_CURVED,
    ),
    LIE_DOWN(
        label = "躺看模式",
        scale = 1.24f,
        distance = 1.85f,
        heightOffset = 0.92f,
        tiltDeg = 42f,
        dimming = 0.92f,
        mode = Display3DMode.STEREO_CURVED,
    ),
}

val PLAYBACK_SPEEDS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

enum class ViewerPresentation {
    NONE,
    INLINE,
    VOLUME_3D,
    STAGE_3D,
}

class NasAuthExpiredException(message: String = "登录状态已失效，请重新登录") : Exception(message)

class NasApiException(val code: Int, message: String) : Exception(message)

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var idx = 0
    while (value >= 1024.0 && idx < units.lastIndex) {
        value /= 1024.0
        idx++
    }
    return if (idx == 0) "$bytes B" else String.format("%.1f %s", value, units[idx])
}

fun formatDurationMs(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L).toInt()
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
}

fun formatMtime(epochSec: Long): String {
    if (epochSec <= 0L) return ""
    val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
    return sdf.format(java.util.Date(epochSec * 1000L))
}

private val VR360_REGEX = Regex("(?i)(^|[^0-9a-z])(360|360deg|360vr|vr360|equirect|360p?[_-](?:lr|rl|sbs|tb|ou|mono))([^0-9a-z]|$)|360度|全景")
private val VR180_REGEX = Regex("(?i)(^|[^0-9a-z])(180|180deg|180vr|vr180|180x180|180[_-](?:lr|rl|sbs|tb|ou|180)|fisheye180|mkx200)([^0-9a-z]|$)|180度")
private val SBS_REGEX = Regex("(?i)(^|[^0-9a-z])(sbs|hsbs|fsbs|3dh|lr|rl|left[_-]?right|side[_-]?by[_-]?side|180[_-]?lr|360[_-]?lr|180x180[_-]?3dh)([^0-9a-z]|$)|左右3d|左右立体|左右分屏")
private val TB_REGEX = Regex("(?i)(^|[^0-9a-z])(tb|ou|htb|hou|ftb|fou|3dv|top[_-]?bottom|over[_-]?under|180[_-]?tb|360[_-]?tb|360[_-]?ou)([^0-9a-z]|$)|上下3d|上下立体|上下分屏")

/**
 * Infers default VR projection (`360°` / `180°` / `FLAT`) and stereo packing (`SBS` / `TB` / `MONO_2D`)
 * from filenames, titles, URLs, and optional decoded dimensions. Users can always override in 1 tap.
 */
fun detectVrAndStereoHints(
    nameOrUrl: String,
    width: Int = 0,
    height: Int = 0,
): Pair<VrProjectionMode, VideoInputFormat> {
    val text = nameOrUrl.trim()
    val proj = when {
        VR180_REGEX.containsMatchIn(text) -> VrProjectionMode.VR_180
        VR360_REGEX.containsMatchIn(text) -> VrProjectionMode.VR_360
        else -> VrProjectionMode.FLAT
    }
    var fmt = when {
        SBS_REGEX.containsMatchIn(text) -> VideoInputFormat.NATIVE_SBS
        TB_REGEX.containsMatchIn(text) -> VideoInputFormat.NATIVE_TB
        else -> VideoInputFormat.MONO_2D
    }
    if (fmt == VideoInputFormat.MONO_2D && width > 0 && height > 0) {
        val aspect = width.toFloat() / height.toFloat()
        if (proj == VrProjectionMode.VR_180 && aspect in 1.85f..2.25f) {
            // Standard VR180 2:1 (e.g. 5760x2880, 4096x2048, 7680x3840) is Left/Right SBS hemispheres
            fmt = VideoInputFormat.NATIVE_SBS
        } else if (proj == VrProjectionMode.VR_360 && aspect in 0.90f..1.12f) {
            // Standard VR360 1:1 (e.g. 4096x4096) is Over/Under TB equirectangular spheres
            fmt = VideoInputFormat.NATIVE_TB
        }
    }
    return proj to fmt
}
