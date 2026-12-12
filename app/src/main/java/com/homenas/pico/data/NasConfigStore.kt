package com.homenas.pico.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

class NasConfigStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    init {
        val ver = prefs.getInt(KEY_DEFAULTS_VERSION, 1)
        if (ver < CURRENT_DEFAULTS_VERSION) {
            val editor = prefs.edit()
            if (ver < 2) {
                // Migrate stereo slider defaults to 85% once.
                editor
                    .putFloat(KEY_STEREO_STRENGTH, DEFAULT_STEREO_STRENGTH)
                    .putFloat(KEY_CONVERGENCE, DEFAULT_CONVERGENCE)
            }
            if (ver < 3) {
                // Migrate audio mode to rock-solid Dolby 5.1->2.0 center-preserving CINEMA_SURROUND
                editor.putString(KEY_SPATIAL_AUDIO_MODE, SpatialAudioModePref.CINEMA_SURROUND.name)
            }
            if (ver < 4) {
                // Keep only Bilibili PC web as default preset site; preserve any user-added custom bookmarks
                val legacyPresetIds = setOf("bm_yt_vr", "bm_vimeo_360", "bm_unsplash", "bm_nasa", "bm_bing")
                val existing = getWebBookmarks().filterNot { it.id in legacyPresetIds }
                val cleaned = if (existing.any { it.id == "bm_bili" }) {
                    existing.map { if (it.id == "bm_bili") DEFAULT_WEB_BOOKMARKS.first() else it }
                } else {
                    DEFAULT_WEB_BOOKMARKS + existing
                }
                val arr = org.json.JSONArray()
                cleaned.forEach { b ->
                    arr.put(
                        JSONObject().apply {
                            put("id", b.id)
                            put("title", b.title)
                            put("url", b.url)
                            put("tag", b.tag)
                        }
                    )
                }
                editor.putString(KEY_WEB_BOOKMARKS, arr.toString())
                editor.putBoolean(KEY_WEB_DESKTOP_MODE, true)
                val last = prefs.getString(KEY_LAST_WEB_URL, "") ?: ""
                if (last.isBlank() || last.contains("m.bilibili.com", true)) {
                    editor.putString(KEY_LAST_WEB_URL, DEFAULT_WEB_HOME_URL)
                }
            }
            if (ver < 6) {
                // Keep only Bilibili PC web as default preset bookmark; remove Hongguo preset while preserving custom bookmarks
                val current = getWebBookmarks().filterNot {
                    it.id == "bm_hongguo" || it.url.contains("hongguoduanju.com", ignoreCase = true)
                }
                val finalList = if (current.any { it.id == "bm_bili" }) {
                    current
                } else {
                    DEFAULT_WEB_BOOKMARKS + current
                }
                val arr = org.json.JSONArray()
                finalList.forEach { b ->
                    arr.put(
                        JSONObject().apply {
                            put("id", b.id)
                            put("title", b.title)
                            put("url", b.url)
                            put("tag", b.tag)
                        }
                    )
                }
                editor.putString(KEY_WEB_BOOKMARKS, arr.toString())
                val last = prefs.getString(KEY_LAST_WEB_URL, "") ?: ""
                if (last.contains("hongguoduanju.com", ignoreCase = true)) {
                    editor.putString(KEY_LAST_WEB_URL, DEFAULT_WEB_HOME_URL)
                }
            }
            editor.putInt(KEY_DEFAULTS_VERSION, CURRENT_DEFAULTS_VERSION).apply()
        }
    }

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL)?.trim().orEmpty()
            .ifBlank { DEFAULT_SERVER_URL }
        set(value) = prefs.edit().putString(KEY_SERVER_URL, normalizeBaseUrl(value)).apply()

    var sessionToken: String
        get() = prefs.getString(KEY_SESSION_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SESSION_TOKEN, value).apply()

    var lastPath: String
        get() = prefs.getString(KEY_LAST_PATH, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_PATH, value).apply()

    var lastLocalPath: String
        get() = prefs.getString(KEY_LAST_LOCAL_PATH, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_LOCAL_PATH, value).apply()

    var trustSelfSignedLan: Boolean
        get() = prefs.getBoolean(KEY_TRUST_SELF_SIGNED, true)
        set(value) = prefs.edit().putBoolean(KEY_TRUST_SELF_SIGNED, value).apply()

    var stereoStrength: Float
        get() = prefs.getFloat(KEY_STEREO_STRENGTH, DEFAULT_STEREO_STRENGTH).coerceIn(0f, 1f)
        set(value) = prefs.edit().putFloat(KEY_STEREO_STRENGTH, value.coerceIn(0f, 1f)).apply()

    var convergence: Float
        get() = prefs.getFloat(KEY_CONVERGENCE, DEFAULT_CONVERGENCE).coerceIn(-0.5f, 0.5f)
        set(value) = prefs.edit().putFloat(KEY_CONVERGENCE, value.coerceIn(-0.5f, 0.5f)).apply()

    var stereoStyle: StereoStyle
        get() = runCatching {
            StereoStyle.valueOf(prefs.getString(KEY_STEREO_STYLE, StereoStyle.SMART_PARALLAX.name)!!)
        }.getOrDefault(StereoStyle.SMART_PARALLAX)
        set(value) = prefs.edit().putString(KEY_STEREO_STYLE, value.name).apply()

    var swapEyes: Boolean
        get() = prefs.getBoolean(KEY_SWAP_EYES, false)
        set(value) = prefs.edit().putBoolean(KEY_SWAP_EYES, value).apply()

    var stereoSoftEdge: Boolean
        get() = prefs.getBoolean(KEY_STEREO_SOFT_EDGE, true)
        set(value) = prefs.edit().putBoolean(KEY_STEREO_SOFT_EDGE, value).apply()

    var viewMode: ViewMode
        get() = when (prefs.getString(KEY_VIEW_MODE, ViewMode.GRID.name)) {
            ViewMode.LIST.name -> ViewMode.LIST
            else -> ViewMode.GRID
        }
        set(value) = prefs.edit().putString(KEY_VIEW_MODE, value.name).apply()

    var roomDimming: Float
        get() = prefs.getFloat(KEY_ROOM_DIMMING, 0.88f).coerceIn(0f, 1.0f)
        set(value) = prefs.edit().putFloat(KEY_ROOM_DIMMING, value.coerceIn(0f, 1.0f)).apply()

    var playLoopMode: PlayLoopMode
        get() = runCatching {
            PlayLoopMode.valueOf(prefs.getString(KEY_PLAY_LOOP_MODE, PlayLoopMode.LIST_NEXT.name)!!)
        }.getOrDefault(PlayLoopMode.LIST_NEXT)
        set(value) = prefs.edit().putString(KEY_PLAY_LOOP_MODE, value.name).apply()

    var cinemaPreset: CinemaPreset
        get() = runCatching {
            CinemaPreset.valueOf(prefs.getString(KEY_CINEMA_PRESET, CinemaPreset.THEATER.name)!!)
        }.getOrDefault(CinemaPreset.THEATER)
        set(value) = prefs.edit().putString(KEY_CINEMA_PRESET, value.name).apply()

    var decoderMode: DecoderMode
        get() = runCatching {
            DecoderMode.valueOf(prefs.getString(KEY_DECODER_MODE, DecoderMode.AUTO.name)!!)
        }.getOrDefault(DecoderMode.AUTO)
        set(value) = prefs.edit().putString(KEY_DECODER_MODE, value.name).apply()

    var hdrMode: HdrMode
        get() = runCatching {
            HdrMode.valueOf(prefs.getString(KEY_HDR_MODE, HdrMode.AUTO.name)!!)
        }.getOrDefault(HdrMode.AUTO)
        set(value) = prefs.edit().putString(KEY_HDR_MODE, value.name).apply()

    var spatialAudioMode: SpatialAudioModePref
        get() = runCatching {
            SpatialAudioModePref.valueOf(prefs.getString(KEY_SPATIAL_AUDIO_MODE, SpatialAudioModePref.CINEMA_SURROUND.name)!!)
        }.getOrDefault(SpatialAudioModePref.CINEMA_SURROUND)
        set(value) = prefs.edit().putString(KEY_SPATIAL_AUDIO_MODE, value.name).apply()

    var frameInterpMode: FrameInterpMode
        get() = runCatching {
            FrameInterpMode.valueOf(prefs.getString(KEY_FRAME_INTERP_MODE, FrameInterpMode.SMOOTH_60.name)!!)
        }.getOrDefault(FrameInterpMode.SMOOTH_60)
        set(value) = prefs.edit().putString(KEY_FRAME_INTERP_MODE, value.name).apply()

    var dialogueBoost: Boolean
        get() = prefs.getBoolean(KEY_DIALOGUE_BOOST, false)
        set(value) = prefs.edit().putBoolean(KEY_DIALOGUE_BOOST, value).apply()

    var cinemaEnvironment: CinemaEnvironment
        get() = runCatching {
            CinemaEnvironment.valueOf(prefs.getString(KEY_CINEMA_ENVIRONMENT, CinemaEnvironment.DARKROOM.name)!!)
        }.getOrDefault(CinemaEnvironment.DARKROOM)
        set(value) = prefs.edit().putString(KEY_CINEMA_ENVIRONMENT, value.name).apply()

    var foveatedSkyEnabled: Boolean
        get() = prefs.getBoolean(KEY_FOVEATED_SKY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_FOVEATED_SKY_ENABLED, value).apply()

    var subtitlesEnabled: Boolean
        get() = prefs.getBoolean(KEY_SUBTITLES_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_SUBTITLES_ENABLED, value).apply()

    var subtitleSize: SubtitleSizePref
        get() = runCatching {
            SubtitleSizePref.valueOf(prefs.getString(KEY_SUBTITLE_SIZE, SubtitleSizePref.MEDIUM.name)!!)
        }.getOrDefault(SubtitleSizePref.MEDIUM)
        set(value) = prefs.edit().putString(KEY_SUBTITLE_SIZE, value.name).apply()

    var display3DMode: Display3DMode
        get() = runCatching {
            Display3DMode.valueOf(prefs.getString(KEY_DISPLAY_3D_MODE, Display3DMode.STEREO_FLAT.name)!!)
        }.getOrDefault(Display3DMode.STEREO_FLAT)
        set(value) = prefs.edit().putString(KEY_DISPLAY_3D_MODE, value.name).apply()

    var playbackSpeed: Float
        get() = prefs.getFloat(KEY_PLAYBACK_SPEED, 1.0f).coerceIn(0.5f, 2.5f)
        set(value) = prefs.edit().putFloat(KEY_PLAYBACK_SPEED, value.coerceIn(0.5f, 2.5f)).apply()

    var videoMuted: Boolean
        get() = prefs.getBoolean(KEY_VIDEO_MUTED, false)
        set(value) = prefs.edit().putBoolean(KEY_VIDEO_MUTED, value).apply()

    var cinemaScale: Float
        get() = prefs.getFloat(KEY_CINEMA_SCALE, cinemaPreset.scale).coerceIn(0.6f, 1.70f)
        set(value) = prefs.edit().putFloat(KEY_CINEMA_SCALE, value.coerceIn(0.6f, 1.70f)).apply()

    var cinemaDistance: Float
        get() = prefs.getFloat(KEY_CINEMA_DISTANCE, cinemaPreset.distance).coerceIn(1.4f, 4.5f)
        set(value) = prefs.edit().putFloat(KEY_CINEMA_DISTANCE, value.coerceIn(1.4f, 4.5f)).apply()

    var cinemaHeightOffset: Float
        get() = prefs.getFloat(KEY_CINEMA_HEIGHT_OFFSET, cinemaPreset.heightOffset).coerceIn(-0.50f, 1.15f)
        set(value) = prefs.edit().putFloat(KEY_CINEMA_HEIGHT_OFFSET, value.coerceIn(-0.50f, 1.15f)).apply()

    var cinemaTiltDeg: Float
        get() = prefs.getFloat(KEY_CINEMA_TILT_DEG, cinemaPreset.tiltDeg).coerceIn(-15f, 55f)
        set(value) = prefs.edit().putFloat(KEY_CINEMA_TILT_DEG, value.coerceIn(-15f, 55f)).apply()

    var slideshowIntervalSec: Int
        get() = prefs.getInt(KEY_SLIDESHOW_INTERVAL, 5).coerceIn(2, 60)
        set(value) = prefs.edit().putInt(KEY_SLIDESHOW_INTERVAL, value.coerceIn(2, 60)).apply()

    var sortField: SortField
        get() = runCatching {
            SortField.valueOf(prefs.getString(KEY_SORT_FIELD, SortField.NAME.name)!!)
        }.getOrDefault(SortField.NAME)
        set(value) = prefs.edit().putString(KEY_SORT_FIELD, value.name).apply()

    var sortDesc: Boolean
        get() = prefs.getBoolean(KEY_SORT_DESC, false)
        set(value) = prefs.edit().putBoolean(KEY_SORT_DESC, value).apply()

    var mediaFilter: MediaFilter
        get() = runCatching {
            MediaFilter.valueOf(prefs.getString(KEY_MEDIA_FILTER, MediaFilter.ALL.name)!!)
        }.getOrDefault(MediaFilter.ALL)
        set(value) = prefs.edit().putString(KEY_MEDIA_FILTER, value.name).apply()

    private val bookmarkLock = Any()

    fun getVideoBookmark(path: String): VideoBookmark? {
        if (path.isBlank()) return null
        return synchronized(bookmarkLock) {
            runCatching {
                val root = JSONObject(prefs.getString(KEY_VIDEO_BOOKMARKS, "{}") ?: "{}")
                val o = root.optJSONObject(path) ?: return@runCatching null
                val subOff = when (o.optInt("so", -1)) {
                    1 -> true
                    0 -> false
                    else -> null
                }
                val fmt = runCatching {
                    VideoInputFormat.valueOf(o.optString("fmt", VideoInputFormat.MONO_2D.name))
                }.getOrDefault(VideoInputFormat.MONO_2D)
                val proj = runCatching {
                    VrProjectionMode.valueOf(o.optString("vr", VrProjectionMode.FLAT.name))
                }.getOrDefault(VrProjectionMode.FLAT)
                VideoBookmark(
                    positionMs = o.optLong("p", 0L).coerceAtLeast(0L),
                    durationMs = o.optLong("d", 0L).coerceAtLeast(0L),
                    audioGroup = o.optInt("ag", -1),
                    audioTrack = o.optInt("at", -1),
                    subtitleGroup = o.optInt("sg", -1),
                    subtitleTrack = o.optInt("st", -1),
                    subtitleDisabled = subOff,
                    inputFormat = fmt,
                    updatedAtSec = o.optLong("t", 0L),
                    vrProjection = proj,
                )
            }.getOrNull()
        }
    }

    fun saveVideoBookmark(path: String, bookmark: VideoBookmark) {
        if (path.isBlank()) return
        synchronized(bookmarkLock) {
            runCatching {
                val root = JSONObject(prefs.getString(KEY_VIDEO_BOOKMARKS, "{}") ?: "{}")
                val nowSec = if (bookmark.updatedAtSec > 0L) bookmark.updatedAtSec else System.currentTimeMillis() / 1000L
                val item = JSONObject().apply {
                    put("p", bookmark.positionMs.coerceAtLeast(0L))
                    put("d", bookmark.durationMs.coerceAtLeast(0L))
                    put("ag", bookmark.audioGroup)
                    put("at", bookmark.audioTrack)
                    put("sg", bookmark.subtitleGroup)
                    put("st", bookmark.subtitleTrack)
                    put("so", when (bookmark.subtitleDisabled) { true -> 1; false -> 0; null -> -1 })
                    put("fmt", bookmark.inputFormat.name)
                    put("vr", bookmark.vrProjection.name)
                    put("t", nowSec)
                }
                root.put(path, item)
                // Trim oldest entries beyond MAX_VIDEO_BOOKMARKS so prefs stay compact
                if (root.length() > MAX_VIDEO_BOOKMARKS) {
                    val keysByAge = mutableListOf<Pair<String, Long>>()
                    val it = root.keys()
                    while (it.hasNext()) {
                        val k = it.next()
                        keysByAge += k to (root.optJSONObject(k)?.optLong("t", 0L) ?: 0L)
                    }
                    keysByAge.sortBy { it.second }
                    val dropCount = root.length() - MAX_VIDEO_BOOKMARKS
                    for (i in 0 until dropCount) {
                        root.remove(keysByAge[i].first)
                    }
                }
                prefs.edit().putString(KEY_VIDEO_BOOKMARKS, root.toString()).apply()
            }
        }
    }

    var webDesktopMode: Boolean
        get() = prefs.getBoolean(KEY_WEB_DESKTOP_MODE, true)
        set(value) = prefs.edit().putBoolean(KEY_WEB_DESKTOP_MODE, value).apply()

    var lastWebUrl: String
        get() = prefs.getString(KEY_LAST_WEB_URL, DEFAULT_WEB_HOME_URL)?.trim().orEmpty()
            .ifBlank { DEFAULT_WEB_HOME_URL }
        set(value) = prefs.edit().putString(KEY_LAST_WEB_URL, value.trim()).apply()

    fun getCloudMounts(): List<CloudMount> = runCatching {
        val raw = prefs.getString(KEY_CLOUD_MOUNTS, "[]") ?: "[]"
        val arr = org.json.JSONArray(raw)
        buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val type = runCatching {
                    CloudMountType.valueOf(o.optString("type", CloudMountType.WEBDAV.name))
                }.getOrDefault(CloudMountType.WEBDAV)
                val id = o.optString("id", "").ifBlank { "mount_$i" }
                val url = o.optString("url", "").trim()
                if (url.isBlank()) continue
                add(
                    CloudMount(
                        id = id,
                        name = o.optString("name", "").ifBlank { url },
                        type = type,
                        url = url,
                        username = o.optString("user", ""),
                        password = o.optString("pass", ""),
                        extraHeaders = o.optString("hdrs", ""),
                        createdAtSec = o.optLong("t", 0L),
                    )
                )
            }
        }
    }.getOrDefault(emptyList())

    fun saveCloudMounts(mounts: List<CloudMount>) {
        runCatching {
            val arr = org.json.JSONArray()
            mounts.forEach { m ->
                arr.put(
                    JSONObject().apply {
                        put("id", m.id)
                        put("name", m.name)
                        put("type", m.type.name)
                        put("url", m.url)
                        put("user", m.username)
                        put("pass", m.password)
                        put("hdrs", m.extraHeaders)
                        put("t", m.createdAtSec)
                    }
                )
            }
            prefs.edit().putString(KEY_CLOUD_MOUNTS, arr.toString()).apply()
        }
    }

    fun getWebBookmarks(): List<WebBookmark> = runCatching {
        val raw = prefs.getString(KEY_WEB_BOOKMARKS, null) ?: return DEFAULT_WEB_BOOKMARKS
        val arr = org.json.JSONArray(raw)
        val parsed = buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("url", "").trim()
                if (url.isBlank()) continue
                add(
                    WebBookmark(
                        id = o.optString("id", "bm_$i"),
                        title = o.optString("title", url),
                        url = url,
                        tag = o.optString("tag", ""),
                    )
                )
            }
        }
        parsed
    }.getOrDefault(DEFAULT_WEB_BOOKMARKS)

    fun saveWebBookmarks(bookmarks: List<WebBookmark>) {
        runCatching {
            val arr = org.json.JSONArray()
            bookmarks.forEach { b ->
                arr.put(
                    JSONObject().apply {
                        put("id", b.id)
                        put("title", b.title)
                        put("url", b.url)
                        put("tag", b.tag)
                    }
                )
            }
            prefs.edit().putString(KEY_WEB_BOOKMARKS, arr.toString()).apply()
        }
    }

    fun clearSession() {
        prefs.edit().remove(KEY_SESSION_TOKEN).apply()
    }

    companion object {
        private const val PREFS_NAME = "homenas_pico_prefs"
        private const val KEY_DEFAULTS_VERSION = "defaults_version"
        private const val CURRENT_DEFAULTS_VERSION = 6
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_SESSION_TOKEN = "session_token"
        private const val KEY_LAST_PATH = "last_path"
        private const val KEY_LAST_LOCAL_PATH = "last_local_path"
        private const val KEY_TRUST_SELF_SIGNED = "trust_self_signed"
        private const val KEY_STEREO_STRENGTH = "stereo_strength"
        private const val KEY_CONVERGENCE = "stereo_convergence"
        private const val KEY_STEREO_STYLE = "stereo_style"
        private const val KEY_SWAP_EYES = "stereo_swap_eyes"
        private const val KEY_STEREO_SOFT_EDGE = "stereo_soft_edge"
        private const val KEY_VIEW_MODE = "view_mode"
        private const val KEY_ROOM_DIMMING = "room_dimming"
        private const val KEY_PLAY_LOOP_MODE = "play_loop_mode"
        private const val KEY_CINEMA_PRESET = "cinema_preset"
        private const val KEY_DECODER_MODE = "video_decoder_mode"
        private const val KEY_HDR_MODE = "video_hdr_mode"
        private const val KEY_SPATIAL_AUDIO_MODE = "spatial_audio_mode"
        private const val KEY_FRAME_INTERP_MODE = "frame_interp_mode"
        private const val KEY_DIALOGUE_BOOST = "audio_dialogue_boost"
        private const val KEY_CINEMA_ENVIRONMENT = "cinema_environment"
        private const val KEY_SUBTITLES_ENABLED = "subtitles_enabled"
        private const val KEY_SUBTITLE_SIZE = "subtitle_size"
        private const val KEY_DISPLAY_3D_MODE = "display_3d_mode"
        private const val KEY_PLAYBACK_SPEED = "playback_speed"
        private const val KEY_VIDEO_MUTED = "video_muted"
        private const val KEY_CINEMA_SCALE = "cinema_scale"
        private const val KEY_CINEMA_DISTANCE = "cinema_distance"
        private const val KEY_CINEMA_HEIGHT_OFFSET = "cinema_height_offset"
        private const val KEY_CINEMA_TILT_DEG = "cinema_tilt_deg"
        private const val KEY_SLIDESHOW_INTERVAL = "slideshow_interval_sec"
        private const val KEY_SORT_FIELD = "browser_sort_field"
        private const val KEY_SORT_DESC = "browser_sort_desc"
        private const val KEY_MEDIA_FILTER = "browser_media_filter"
        private const val KEY_FOVEATED_SKY_ENABLED = "foveated_sky_enabled"
        private const val KEY_VIDEO_BOOKMARKS = "video_bookmarks_v1"
        private const val KEY_CLOUD_MOUNTS = "cloud_mounts_v1"
        private const val KEY_WEB_BOOKMARKS = "web_bookmarks_v1"
        private const val KEY_WEB_DESKTOP_MODE = "web_desktop_mode"
        private const val KEY_LAST_WEB_URL = "last_web_url"
        private const val MAX_VIDEO_BOOKMARKS = 120

        const val DEFAULT_WEB_HOME_URL = "https://www.bilibili.com"

        val DEFAULT_WEB_BOOKMARKS = listOf(
            WebBookmark("bm_bili", "哔哩哔哩", "https://www.bilibili.com", "电脑版"),
        )

        const val DEFAULT_STEREO_STRENGTH = 0.85f
        // -0.5 + 0.85 * 1.0 = +0.35 (places convergence slider at 85%)
        const val DEFAULT_CONVERGENCE = 0.35f

        const val DEFAULT_SERVER_URL = "http://192.168.1.100:8080"

        val PRESET_URLS = listOf(
            "局域网" to "http://192.168.1.100:8080",
            "本机/USB" to "http://127.0.0.1:8080",
            "模拟器" to "http://10.0.2.2:8080",
            "HTTPS" to "https://192.168.1.100:8443",
        )

        fun normalizeBaseUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return DEFAULT_SERVER_URL
            val withScheme = if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
                trimmed
            } else {
                "http://$trimmed"
            }
            return withScheme.trimEnd('/')
        }
    }
}
