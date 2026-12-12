package com.homenas.pico.state

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.homenas.pico.data.AudioTrackOption
import com.homenas.pico.data.BrowseSource
import com.homenas.pico.data.CinemaEnvironment
import com.homenas.pico.data.CinemaPreset
import com.homenas.pico.data.CloudDriveRepository
import com.homenas.pico.data.CloudMount
import com.homenas.pico.data.DecoderMode
import com.homenas.pico.data.Display3DMode
import com.homenas.pico.data.EntryOrigin
import com.homenas.pico.data.FileKind
import com.homenas.pico.data.FrameInterpMode
import com.homenas.pico.data.HdrMode
import com.homenas.pico.data.LocalFileRepository
import com.homenas.pico.data.MediaFilter
import com.homenas.pico.data.NasApiClient
import com.homenas.pico.data.NasAuthExpiredException
import com.homenas.pico.data.NasConfigStore
import com.homenas.pico.data.NasCrumb
import com.homenas.pico.data.NasDrive
import com.homenas.pico.data.NasEntry
import com.homenas.pico.data.NasQuickLink
import com.homenas.pico.data.PLAYBACK_SPEEDS
import com.homenas.pico.data.PlayLoopMode
import com.homenas.pico.data.SniffedWebMedia
import com.homenas.pico.data.SortField
import com.homenas.pico.data.SpatialAudioModePref
import com.homenas.pico.data.StereoStyle
import com.homenas.pico.data.SubtitleSizePref
import com.homenas.pico.data.SubtitleTrackOption
import com.homenas.pico.data.ThumbnailCache
import com.homenas.pico.data.VideoBookmark
import com.homenas.pico.data.VideoInputFormat
import com.homenas.pico.data.ViewMode
import com.homenas.pico.data.ViewerPresentation
import com.homenas.pico.data.VrProjectionMode
import com.homenas.pico.data.WebBookmark
import com.homenas.pico.data.WebMediaSniffer
import com.homenas.pico.data.detectVrAndStereoHints
import com.homenas.pico.data.formatDurationMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Shared process-wide reactive state coordinating `NasMainWindow` (Planar),
 * `NasMedia3DVolume` (Volumetric), and `NasCinema3DStage` (Immersive Stage).
 * Enforces single-owner video playback so container transitions transfer playback
 * seamlessly without duplicate audio streams.
 */
object NasAppStore {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var appContext: Context
    private lateinit var config: NasConfigStore
    val api: NasApiClient = NasApiClient()
    private var initialized = false

    // -- Connection & Auth ------------------------------------------------
    var serverUrl by mutableStateOf(NasConfigStore.DEFAULT_SERVER_URL)
    var trustSelfSignedLan by mutableStateOf(true)
    var isCheckingAuth by mutableStateOf(true)
    var isAuthed by mutableStateOf(false)
    var isLoggingIn by mutableStateOf(false)
    var loginError by mutableStateOf<String?>(null)
    var pingStatus by mutableStateOf<String?>(null)
    var pingOk by mutableStateOf<Boolean?>(null)
    var hostName by mutableStateOf("HomeNAS")
    var readonly by mutableStateOf(false)

    // -- File Browser & Cloud / Web Modes ---------------------------------
    var browseSource by mutableStateOf(BrowseSource.NAS)
    var localHasAllFilesAccess by mutableStateOf(false)
    var localHasMediaPermission by mutableStateOf(false)
    val isLocalMode: Boolean get() = browseSource == BrowseSource.LOCAL
    val isCloudMode: Boolean get() = browseSource == BrowseSource.CLOUD
    val isWebMode: Boolean get() = browseSource == BrowseSource.WEB
    val canShowBrowser: Boolean get() = isAuthed || browseSource != BrowseSource.NAS

    // Cloud drive mounts (WebDAV / AList / Direct Links)
    var cloudMounts by mutableStateOf<List<CloudMount>>(emptyList())
    var activeCloudMountId by mutableStateOf<String?>(null)
    var showCloudMountModal by mutableStateOf(false)
    var editingCloudMount by mutableStateOf<CloudMount?>(null)

    // Built-in 3D/VR Spatial Web Browser state
    var webCurrentUrl by mutableStateOf(NasConfigStore.DEFAULT_WEB_HOME_URL)
    var webPageTitle by mutableStateOf("哔哩哔哩 (电脑版)")
    var webBookmarks by mutableStateOf(NasConfigStore.DEFAULT_WEB_BOOKMARKS)
    var webDesktopMode by mutableStateOf(true)
    var webClickImageFor3D by mutableStateOf(false)
    /** Active in-page native 3D/VR video stream rendered directly inside WebBrowserView (ZERO VirtualDisplay!). */
    var webInline3DEntry by mutableStateOf<NasEntry?>(null)
    /** True while resolving the playing webpage video's DASH/HLS/MP4 stream URLs. */
    var webResolving3D by mutableStateOf(false)
    /** Signal from sidebar button to trigger in-page 2D->3D resolution inside WebBrowserView. */
    var webInline3DRequestNonce by mutableIntStateOf(0)
    var sniffedWebMedia by mutableStateOf<List<SniffedWebMedia>>(emptyList())
    var showWebMediaDrawer by mutableStateOf(false)
    var showWebBookmarkModal by mutableStateOf(false)
    var editingWebBookmark by mutableStateOf<WebBookmark?>(null)
    var webNavigateRequestUrl by mutableStateOf<String?>(null)
    var webNavigateRequestNonce by mutableIntStateOf(0)

    var drives by mutableStateOf<List<NasDrive>>(emptyList())
    var quickLinks by mutableStateOf<List<NasQuickLink>>(emptyList())
    var currentPath by mutableStateOf("")
    var parentPath by mutableStateOf("")
    var crumbs by mutableStateOf<List<NasCrumb>>(emptyList())
    var rawEntries by mutableStateOf<List<NasEntry>>(emptyList())
    var totalSizeText by mutableStateOf("")
    var isLoadingList by mutableStateOf(false)
    var listError by mutableStateOf<String?>(null)

    var sortField by mutableStateOf(SortField.NAME)
    var sortDesc by mutableStateOf(false)
    var viewMode by mutableStateOf(ViewMode.GRID)
    var mediaFilter by mutableStateOf(MediaFilter.ALL)

    var searchQuery by mutableStateOf("")
    var activeSearchTerm by mutableStateOf("")
    var isSearching by mutableStateOf(false)
    var searchTruncated by mutableStateOf(false)
    private var searchJob: Job? = null
    private var listJob: Job? = null

    val visibleEntries: List<NasEntry>
        get() = if (mediaFilter == MediaFilter.ALL) rawEntries else rawEntries.filter { mediaFilter.matches(it) }

    // -- Text Preview Modal -----------------------------------------------
    var textPreviewEntry by mutableStateOf<NasEntry?>(null)
    var textPreviewContent by mutableStateOf("")
    var textPreviewTruncated by mutableStateOf(false)
    var textPreviewLoading by mutableStateOf(false)
    var textPreviewError by mutableStateOf<String?>(null)

    // -- Inline Audio Player ----------------------------------------------
    var audioEntry by mutableStateOf<NasEntry?>(null)
    var audioPlaying by mutableStateOf(false)
    var audioBuffering by mutableStateOf(false)
    var audioPositionMs by mutableLongStateOf(0L)
    var audioDurationMs by mutableLongStateOf(0L)
    var audioError by mutableStateOf<String?>(null)
    private var audioPlayer: MediaPlayer? = null
    private var audioTickJob: Job? = null

    // -- Media Viewer & On-Device Real-Time Binocular 2D->3D State --------
    var mediaPlaylist by mutableStateOf<List<NasEntry>>(emptyList())
    var currentMediaIndex by mutableIntStateOf(-1)
    var viewerPresentation by mutableStateOf(ViewerPresentation.NONE)

    val activeMedia: NasEntry?
        get() = mediaPlaylist.getOrNull(currentMediaIndex)

    var display3DMode by mutableStateOf(Display3DMode.STEREO_FLAT)
    var stereoStyle by mutableStateOf(StereoStyle.SMART_PARALLAX)
    var stereoStrength by mutableFloatStateOf(NasConfigStore.DEFAULT_STEREO_STRENGTH)
    var convergence by mutableFloatStateOf(NasConfigStore.DEFAULT_CONVERGENCE)
    var swapEyes by mutableStateOf(false)
    var stereoSoftEdge by mutableStateOf(true)
    var videoInputFormat by mutableStateOf(VideoInputFormat.MONO_2D)
    var vrProjectionMode by mutableStateOf(VrProjectionMode.FLAT)
    var vrYawOffsetDeg by mutableFloatStateOf(0f)
    var vrPitchOffsetDeg by mutableFloatStateOf(0f)
    var pendingOpenStageNonce by mutableIntStateOf(0)

    // Hidden by default to prevent accidental eye-gaze / pinch touches during viewing
    var showStereoTunePanel by mutableStateOf(false)
    var showStageTunePanel by mutableStateOf(false)
    var showMediaTechPanel by mutableStateOf(false)
    var showCinemaPlaylist by mutableStateOf(false)
    /** Hides ALL control/title UI windows leaving ONLY the video/image screen (tap screen to restore). */
    var cinemaHudHidden by mutableStateOf(false)

    // Pro video/audio playback engine preferences (Media3 ExoPlayer + FFmpeg Dolby + PICO Spatial Audio)
    var decoderMode by mutableStateOf(DecoderMode.AUTO)
    var hdrMode by mutableStateOf(HdrMode.AUTO)
    var spatialAudioMode by mutableStateOf(SpatialAudioModePref.CINEMA_SURROUND)
    var frameInterpMode by mutableStateOf(FrameInterpMode.SMOOTH_60)
    var dialogueBoost by mutableStateOf(false)

    // Live audio/video hardware telemetry badges
    var activeAudioTracks by mutableStateOf<List<AudioTrackOption>>(emptyList())
    var activeSubtitleTracks by mutableStateOf<List<SubtitleTrackOption>>(emptyList())
    var subtitlesEnabled by mutableStateOf(true)
    var subtitleSize by mutableStateOf(SubtitleSizePref.MEDIUM)
    var activeVideoDecoderName by mutableStateOf("")
    var activeAudioDecoderName by mutableStateOf("")
    var activeHdrLabel by mutableStateOf("")
    var activeSpatialAudioLabel by mutableStateOf("")
    var activeSubtitleLabel by mutableStateOf("")

    // Real-time GPU image zoom & pan (1.0x..4.0x)
    var imageZoom by mutableFloatStateOf(1.0f)
    var imagePanX by mutableFloatStateOf(0f)
    var imagePanY by mutableFloatStateOf(0f)

    // Video speed, loop mode & photo slideshow
    var playbackSpeed by mutableFloatStateOf(1.0f)
    var playLoopMode by mutableStateOf(PlayLoopMode.LIST_NEXT)
    var slideshowEnabled by mutableStateOf(false)
    var slideshowIntervalSec by mutableIntStateOf(5)

    // Stage cinema parameters
    var cinemaEnvironment by mutableStateOf(CinemaEnvironment.DARKROOM)
    var foveatedSkyEnabled by mutableStateOf(true)
    var activeSkyTierLabel by mutableStateOf("")
    var eyeTrackingGranted by mutableStateOf(false)
    var eyeTrackingSupported by mutableStateOf(true)
    var eyeTrackingPermNonce by mutableIntStateOf(0)
    var cinemaPreset by mutableStateOf(CinemaPreset.THEATER)
    var cinemaScale by mutableFloatStateOf(CinemaPreset.THEATER.scale)
    var cinemaDistance by mutableFloatStateOf(CinemaPreset.THEATER.distance)
    var cinemaHeightOffset by mutableFloatStateOf(CinemaPreset.THEATER.heightOffset)
    var cinemaTiltDeg by mutableFloatStateOf(CinemaPreset.THEATER.tiltDeg)
    var roomDimming by mutableFloatStateOf(CinemaPreset.THEATER.dimming)

    // Live playback & telemetry shared across container views
    var resumePositionMs by mutableLongStateOf(0L)
    var videoWantPlaying by mutableStateOf(true)
    var videoMuted by mutableStateOf(false)
    var resetAngleNonce by mutableIntStateOf(0)
    var stereoStatusText by mutableStateOf("实时双眼视差")

    var toastMessage by mutableStateOf<String?>(null)
    var showPcDeployGuide by mutableStateOf(false)
    private var toastJob: Job? = null

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        appContext = context.applicationContext
        config = NasConfigStore(appContext)
        serverUrl = config.serverUrl
        trustSelfSignedLan = config.trustSelfSignedLan
        stereoStrength = config.stereoStrength
        convergence = config.convergence
        stereoStyle = config.stereoStyle
        swapEyes = config.swapEyes
        stereoSoftEdge = config.stereoSoftEdge
        display3DMode = config.display3DMode
        viewMode = config.viewMode
        sortField = config.sortField
        sortDesc = config.sortDesc
        mediaFilter = config.mediaFilter
        playLoopMode = config.playLoopMode
        playbackSpeed = config.playbackSpeed
        videoMuted = config.videoMuted
        slideshowIntervalSec = config.slideshowIntervalSec
        val savedPreset = config.cinemaPreset
        cinemaPreset = savedPreset
        cinemaEnvironment = config.cinemaEnvironment
        foveatedSkyEnabled = config.foveatedSkyEnabled
        cinemaScale = config.cinemaScale
        cinemaDistance = config.cinemaDistance
        cinemaHeightOffset = config.cinemaHeightOffset
        cinemaTiltDeg = config.cinemaTiltDeg
        roomDimming = config.roomDimming
        decoderMode = config.decoderMode
        hdrMode = config.hdrMode
        spatialAudioMode = config.spatialAudioMode
        frameInterpMode = config.frameInterpMode
        dialogueBoost = config.dialogueBoost
        subtitlesEnabled = config.subtitlesEnabled
        subtitleSize = config.subtitleSize
        cloudMounts = config.getCloudMounts()
        webBookmarks = config.getWebBookmarks()
        webDesktopMode = config.webDesktopMode
        webCurrentUrl = config.lastWebUrl

        api.baseUrl = serverUrl
        api.sessionToken = config.sessionToken
        api.trustSelfSignedLan = trustSelfSignedLan
        localHasAllFilesAccess = LocalFileRepository.hasAllFilesAccess()
        localHasMediaPermission = LocalFileRepository.hasAnyMediaPermission(appContext)

        checkExistingSession()
    }

    fun showToast(msg: String) {
        toastJob?.cancel()
        toastMessage = msg
        toastJob = scope.launch {
            delay(2800)
            if (toastMessage == msg) toastMessage = null
        }
    }

    fun updateServerUrl(raw: String) {
        serverUrl = raw
        pingStatus = null
        pingOk = null
        loginError = null
    }

    fun updateTrustSelfSigned(enabled: Boolean) {
        trustSelfSignedLan = enabled
        config.trustSelfSignedLan = enabled
        api.trustSelfSignedLan = enabled
    }

    fun testConnection() {
        val normalized = NasConfigStore.normalizeBaseUrl(serverUrl)
        serverUrl = normalized
        api.baseUrl = normalized
        pingStatus = "正在连接 $normalized ..."
        pingOk = null
        scope.launch {
            val res = api.ping(normalized)
            res.onSuccess { (ver, ms) ->
                pingOk = true
                pingStatus = "连接成功 · HomeNAS v$ver (${ms}ms)"
            }.onFailure { err ->
                pingOk = false
                pingStatus = "连接失败：${friendlyNetworkError(err)}"
            }
        }
    }

    fun checkExistingSession() {
        isCheckingAuth = true
        loginError = null
        val token = config.sessionToken
        if (token.isBlank()) {
            isAuthed = false
            isCheckingAuth = false
            return
        }
        api.baseUrl = NasConfigStore.normalizeBaseUrl(serverUrl)
        api.sessionToken = token
        scope.launch {
            val res = api.me()
            res.onSuccess { me ->
                readonly = me.readonly
                if (me.authed) {
                    isAuthed = true
                    if (browseSource == BrowseSource.NAS) {
                        loadRootsAndInitialFolder()
                    }
                } else {
                    config.clearSession()
                    api.sessionToken = ""
                    isAuthed = false
                }
            }.onFailure {
                isAuthed = false
                pingOk = false
                pingStatus = "未能自动连接：${friendlyNetworkError(it)}"
            }
            isCheckingAuth = false
        }
    }

    fun login(password: String) {
        val pw = password.trim()
        if (pw.isEmpty()) {
            loginError = "请输入访问密码"
            return
        }
        val normalized = NasConfigStore.normalizeBaseUrl(serverUrl)
        serverUrl = normalized
        config.serverUrl = normalized
        api.baseUrl = normalized
        api.trustSelfSignedLan = trustSelfSignedLan

        isLoggingIn = true
        loginError = null
        scope.launch {
            val res = api.login(pw)
            res.onSuccess { token ->
                config.sessionToken = token
                ThumbnailCache.clear()
                browseSource = BrowseSource.NAS
                isAuthed = true
                loginError = null
                pingOk = true
                pingStatus = "已连接"
                loadRootsAndInitialFolder()
            }.onFailure { err ->
                loginError = friendlyNetworkError(err)
            }
            isLoggingIn = false
        }
    }

    fun logout() {
        stopAudio()
        closeViewer()
        textPreviewEntry = null
        scope.launch {
            api.logout()
            config.clearSession()
            ThumbnailCache.clear()
            isAuthed = false
            browseSource = BrowseSource.NAS
            drives = emptyList()
            quickLinks = emptyList()
            rawEntries = emptyList()
            crumbs = emptyList()
            currentPath = ""
            activeSearchTerm = ""
            searchQuery = ""
        }
    }

    private fun handleAuthExpired(msg: String? = null) {
        stopAudio()
        closeViewer()
        config.clearSession()
        api.sessionToken = ""
        isAuthed = false
        loginError = msg ?: "登录状态已失效，请重新输入密码"
    }

    fun switchBrowseSource(source: BrowseSource) {
        if (source == browseSource) {
            when (source) {
                BrowseSource.LOCAL -> if (drives.isEmpty()) loadLocalRootsAndInitialFolder()
                BrowseSource.CLOUD -> if (activeCloudMountId == null && cloudMounts.isNotEmpty()) openCloudMount(cloudMounts.first())
                else -> Unit
            }
            return
        }
        searchJob?.cancel()
        listJob?.cancel()
        textPreviewEntry = null
        if (browseSource == BrowseSource.WEB && source != BrowseSource.WEB) {
            webInline3DEntry = null
            webResolving3D = false
        }
        activeSearchTerm = ""
        searchQuery = ""
        searchTruncated = false
        isSearching = false
        listError = null

        if (initialized && currentPath.isNotBlank()) {
            when (browseSource) {
                BrowseSource.NAS -> config.lastPath = currentPath
                BrowseSource.LOCAL -> config.lastLocalPath = currentPath
                else -> Unit
            }
        }

        browseSource = source
        drives = emptyList()
        quickLinks = emptyList()
        rawEntries = emptyList()
        crumbs = emptyList()
        currentPath = ""
        parentPath = ""
        totalSizeText = ""
        isLoadingList = false

        when (source) {
            BrowseSource.LOCAL -> loadLocalRootsAndInitialFolder()
            BrowseSource.NAS -> if (isAuthed) loadRootsAndInitialFolder()
            BrowseSource.CLOUD -> {
                val targetMount = activeCloudMountId?.let { findCloudMount(it) } ?: cloudMounts.firstOrNull()
                if (targetMount != null) {
                    openCloudMount(targetMount)
                }
            }
            BrowseSource.WEB -> Unit
        }
    }

    fun openLocalModeFromLogin() {
        switchBrowseSource(BrowseSource.LOCAL)
    }

    fun openCloudModeFromLogin() {
        switchBrowseSource(BrowseSource.CLOUD)
    }

    fun openWebBrowserFromLogin() {
        switchBrowseSource(BrowseSource.WEB)
    }

    fun returnToLoginFromLocal() {
        searchJob?.cancel()
        listJob?.cancel()
        textPreviewEntry = null
        if (initialized && browseSource == BrowseSource.LOCAL && currentPath.isNotBlank()) {
            config.lastLocalPath = currentPath
        }
        browseSource = BrowseSource.NAS
        activeSearchTerm = ""
        searchQuery = ""
        listError = null
        isLoadingList = false
        if (isAuthed) {
            loadRootsAndInitialFolder()
        }
    }

    // -- Cloud Drive Mount Management -------------------------------------

    fun findCloudMount(id: String): CloudMount? = cloudMounts.firstOrNull { it.id == id }

    fun openAddCloudMountDialog(editTarget: CloudMount? = null) {
        editingCloudMount = editTarget
        showCloudMountModal = true
    }

    fun closeCloudMountDialog() {
        showCloudMountModal = false
        editingCloudMount = null
    }

    fun saveCloudMount(mount: CloudMount, openAfterSave: Boolean = true) {
        val list = cloudMounts.toMutableList()
        val idx = list.indexOfFirst { it.id == mount.id }
        if (idx >= 0) {
            list[idx] = mount
        } else {
            list.add(0, mount)
        }
        CloudDriveRepository.clearTokenCache(mount.id)
        cloudMounts = list
        if (initialized) config.saveCloudMounts(list)
        closeCloudMountDialog()
        showToast("已保存网盘「${mount.name}」")
        if (openAfterSave) {
            if (browseSource != BrowseSource.CLOUD) browseSource = BrowseSource.CLOUD
            openCloudMount(mount)
        }
    }

    fun deleteCloudMount(mountId: String) {
        CloudDriveRepository.clearTokenCache(mountId)
        val next = cloudMounts.filterNot { it.id == mountId }
        cloudMounts = next
        if (initialized) config.saveCloudMounts(next)
        if (activeCloudMountId == mountId) {
            activeCloudMountId = null
            rawEntries = emptyList()
            crumbs = emptyList()
            currentPath = ""
            parentPath = ""
            totalSizeText = ""
            listError = null
            next.firstOrNull()?.let { openCloudMount(it) }
        }
        showToast("已移除网盘挂载")
    }

    fun openCloudMount(mount: CloudMount) {
        if (browseSource != BrowseSource.CLOUD) {
            browseSource = BrowseSource.CLOUD
        }
        activeCloudMountId = mount.id
        hostName = mount.name
        readonly = true
        openFolder(CloudDriveRepository.buildCloudPath(mount.id, "/"))
    }

    fun playDirectLinkImmediately(
        url: String,
        title: String = "",
        headers: Map<String, String> = emptyMap(),
        projection: VrProjectionMode = VrProjectionMode.FLAT,
        format: VideoInputFormat = VideoInputFormat.MONO_2D,
        openStage: Boolean = projection.isVr,
    ) {
        val entry = CloudDriveRepository.buildQuickSingleMediaEntry(
            url = url,
            title = title,
            extraHeaders = headers,
            forcedProjection = projection.takeIf { it != VrProjectionMode.FLAT },
            forcedFormat = format.takeIf { it != VideoInputFormat.MONO_2D },
        )
        openAdHocMediaEntries(
            entries = listOf(entry),
            startIndex = 0,
            forcedProjection = projection,
            forcedFormat = format,
            requestStage = openStage,
        )
    }

    // -- Built-in Spatial Web Browser State -------------------------------

    fun requestWebNavigate(rawUrl: String) {
        val url = rawUrl.trim()
        if (url.isEmpty()) return
        webCurrentUrl = url
        webNavigateRequestUrl = url
        webNavigateRequestNonce++
        if (initialized) config.lastWebUrl = url
    }

    fun updateWebLocation(url: String, title: String?) {
        if (url.isNotBlank()) {
            webCurrentUrl = url
            if (initialized && (url.startsWith("http://", true) || url.startsWith("https://", true))) {
                config.lastWebUrl = url
            }
        }
        if (!title.isNullOrBlank()) {
            webPageTitle = title
        }
    }

    fun toggleWebDesktopMode() {
        webDesktopMode = !webDesktopMode
        if (initialized) config.webDesktopMode = webDesktopMode
        showToast(if (webDesktopMode) "已切换电脑版网页模式" else "已切换移动版网页模式")
    }

    fun requestToggleWebInline3D() {
        if (webInline3DEntry != null) {
            exitWebInline3D()
        } else if (!webResolving3D) {
            webInline3DRequestNonce++
        }
    }

    fun enterWebInline3D(entry: NasEntry, startPosMs: Long) {
        stopAudio()
        webInline3DEntry = entry
        resumePositionMs = startPosMs.coerceAtLeast(0L)
        videoWantPlaying = true
        vrProjectionMode = entry.vrHintProjection ?: VrProjectionMode.FLAT
        videoInputFormat = entry.vrHintFormat ?: VideoInputFormat.MONO_2D
        if (display3DMode == Display3DMode.FLAT_2D) {
            set3DMode(Display3DMode.STEREO_FLAT)
        }
        resetVrOrientation()
        refreshStereoStatusLabel()
    }

    fun exitWebInline3D() {
        webInline3DEntry = null
        vrProjectionMode = VrProjectionMode.FLAT
        refreshStereoStatusLabel()
    }

    fun promoteWebEntryToStage(
        entry: NasEntry,
        currentPosMs: Long,
        projection: VrProjectionMode = vrProjectionMode,
        format: VideoInputFormat = videoInputFormat,
    ) {
        webInline3DEntry = null
        openAdHocMediaEntries(
            entries = listOf(entry),
            startIndex = 0,
            forcedProjection = projection,
            forcedFormat = format,
            requestStage = true,
            initialPositionMs = currentPosMs.coerceAtLeast(0L),
        )
    }

    fun toggleWebClickImageFor3D() {
        webClickImageFor3D = !webClickImageFor3D
        showToast(if (webClickImageFor3D) "已开启「点图看 3D」：点击网页大图直接进入 3D 影院" else "已恢复普通网页点击")
    }

    fun normalizeBookmarkUrlKey(rawUrl: String): String =
        rawUrl.trim().trimEnd('/').lowercase()

    fun isUrlBookmarked(rawUrl: String): Boolean {
        val key = normalizeBookmarkUrlKey(rawUrl)
        if (key.isBlank()) return false
        return webBookmarks.any { normalizeBookmarkUrlKey(it.url) == key }
    }

    fun openAddWebBookmarkDialog(editTarget: WebBookmark? = null) {
        editingWebBookmark = editTarget
        showWebBookmarkModal = true
    }

    fun closeWebBookmarkDialog() {
        showWebBookmarkModal = false
        editingWebBookmark = null
    }

    fun saveWebBookmark(
        rawTitle: String,
        rawUrl: String,
        rawTag: String = "",
        editId: String? = null,
    ): Boolean {
        val normalizedUrl = WebMediaSniffer.normalizeAddressInput(rawUrl)
        if (!normalizedUrl.startsWith("http://", true) && !normalizedUrl.startsWith("https://", true)) {
            showToast("请输入有效的网址")
            return false
        }
        val cleanTitle = rawTitle.trim().ifBlank {
            normalizedUrl.removePrefix("https://").removePrefix("http://").substringBefore('/').take(24)
        }.take(28)
        val cleanTag = rawTag.trim().take(8)
        val list = webBookmarks.toMutableList()
        val existingIdx = if (!editId.isNullOrBlank()) {
            list.indexOfFirst { it.id == editId }
        } else {
            list.indexOfFirst { normalizeBookmarkUrlKey(it.url) == normalizeBookmarkUrlKey(normalizedUrl) }
        }
        if (existingIdx >= 0) {
            val prev = list[existingIdx]
            list[existingIdx] = prev.copy(title = cleanTitle, url = normalizedUrl, tag = cleanTag)
            showToast("已更新书签「$cleanTitle」")
        } else {
            list.add(
                0,
                WebBookmark(
                    id = "bm_${System.currentTimeMillis()}",
                    title = cleanTitle,
                    url = normalizedUrl,
                    tag = cleanTag.ifBlank { "书签" },
                ),
            )
            showToast("已添加书签「$cleanTitle」")
        }
        webBookmarks = list
        if (initialized) config.saveWebBookmarks(list)
        closeWebBookmarkDialog()
        return true
    }

    fun deleteWebBookmark(bookmarkId: String) {
        val target = webBookmarks.firstOrNull { it.id == bookmarkId }
        val updated = webBookmarks.filterNot { it.id == bookmarkId }
        webBookmarks = updated
        if (initialized) config.saveWebBookmarks(updated)
        if (target != null) showToast("已删除书签「${target.title}」")
    }

    fun restoreDefaultWebBookmarks() {
        val existingKeys = webBookmarks.map { normalizeBookmarkUrlKey(it.url) }.toSet()
        val missing = NasConfigStore.DEFAULT_WEB_BOOKMARKS.filterNot { normalizeBookmarkUrlKey(it.url) in existingKeys }
        val updated = missing + webBookmarks
        webBookmarks = updated
        if (initialized) config.saveWebBookmarks(updated)
        showToast("已恢复默认书签（哔哩哔哩）")
    }

    fun toggleWebBookmarkForCurrent(currentUrlOverride: String = webCurrentUrl, currentTitleOverride: String = webPageTitle) {
        val url = currentUrlOverride.trim()
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return
        val key = normalizeBookmarkUrlKey(url)
        val existing = webBookmarks.indexOfFirst { normalizeBookmarkUrlKey(it.url) == key }
        val updated = if (existing >= 0) {
            val removed = webBookmarks[existing]
            showToast("已取消收藏「${removed.title}」")
            webBookmarks.filterIndexed { i, _ -> i != existing }
        } else {
            val title = currentTitleOverride.trim()
                .replace("_哔哩哔哩_bilibili", "")
                .replace("| 在线免费观看 | 红果短剧", "")
                .replace("_高清免费观看_红果短剧", "")
                .trim()
                .ifBlank { url.removePrefix("https://").removePrefix("http://").substringBefore('/') }
                .take(24)
            showToast("已添加书签「$title」")
            listOf(WebBookmark("bm_${System.currentTimeMillis()}", title, url, "收藏")) + webBookmarks
        }
        webBookmarks = updated
        if (initialized) config.saveWebBookmarks(updated)
    }

    fun clearSniffedWebMedia() {
        sniffedWebMedia = emptyList()
    }

    fun recordSniffedWebMedia(item: SniffedWebMedia) {
        val current = sniffedWebMedia
        val idx = current.indexOfFirst { it.url == item.url }
        val updated = if (idx >= 0) {
            val prev = current[idx]
            val merged = prev.copy(
                title = if (item.title.length > prev.title.length && !item.title.startsWith("http")) item.title else prev.title,
                width = maxOf(prev.width, item.width),
                height = maxOf(prev.height, item.height),
                headers = if (item.headers.isNotEmpty()) prev.headers + item.headers else prev.headers,
                formatTag = item.formatTag.ifBlank { prev.formatTag },
                suggestedProjection = if (item.suggestedProjection.isVr) item.suggestedProjection else prev.suggestedProjection,
                suggestedFormat = if (item.suggestedFormat != VideoInputFormat.MONO_2D) item.suggestedFormat else prev.suggestedFormat,
                isBlobOnly = prev.isBlobOnly && item.isBlobOnly,
                detectedAtMs = item.detectedAtMs,
            )
            current.toMutableList().apply { this[idx] = merged }
        } else {
            (listOf(item) + current).take(60)
        }
        sniffedWebMedia = updated
    }

    fun openWebMediaItem(
        item: SniffedWebMedia,
        projection: VrProjectionMode = item.suggestedProjection,
        format: VideoInputFormat = item.suggestedFormat,
        requestStage: Boolean = projection.isVr,
        includeSiblingImages: Boolean = item.kind == FileKind.IMAGE,
    ) {
        if (item.isBlobOnly || item.url.startsWith("blob:", true)) {
            showToast("该视频为加密/Blob 分片流，暂不支持直链导出，请在网页内全屏播放")
            return
        }
        val toEntry: (SniffedWebMedia) -> NasEntry = { m ->
            NasEntry(
                name = m.title.ifBlank { "网页${m.kind.label}" },
                path = "webmedia://${m.url}",
                isDir = false,
                size = 0L,
                sizeText = buildList {
                    if (m.width > 0 && m.height > 0) add("${m.width}×${m.height}")
                    if (m.formatTag.isNotBlank()) add(m.formatTag)
                }.joinToString(" · ").ifBlank { "网页媒体" },
                mtime = m.detectedAtMs / 1000L,
                kind = m.kind,
                ext = m.formatTag.lowercase(),
                isLocal = false,
                origin = EntryOrigin.WEB,
                streamUrl = m.url,
                audioStreamUrl = m.audioStreamUrl,
                fallbackStreamUrl = m.fallbackUrl,
                fallbackAudioStreamUrl = m.fallbackAudioStreamUrl,
                httpHeaders = m.headers,
                vrHintProjection = m.suggestedProjection.takeIf { it != VrProjectionMode.FLAT },
                vrHintFormat = m.suggestedFormat.takeIf { it != VideoInputFormat.MONO_2D },
            )
        }
        val entries = if (includeSiblingImages && item.kind == FileKind.IMAGE) {
            val imgs = sniffedWebMedia.filter { it.kind == FileKind.IMAGE && !it.isBlobOnly }
            if (imgs.any { it.url == item.url }) imgs.map(toEntry) else listOf(toEntry(item))
        } else {
            listOf(toEntry(item))
        }
        val startIdx = entries.indexOfFirst { it.streamUrl == item.url }.coerceAtLeast(0)
        openAdHocMediaEntries(
            entries = entries,
            startIndex = startIdx,
            forcedProjection = projection,
            forcedFormat = format,
            requestStage = requestStage,
        )
    }

    private fun openAdHocMediaEntries(
        entries: List<NasEntry>,
        startIndex: Int,
        forcedProjection: VrProjectionMode? = null,
        forcedFormat: VideoInputFormat? = null,
        requestStage: Boolean = false,
        initialPositionMs: Long? = null,
    ) {
        if (entries.isEmpty()) return
        stopAudio()
        mediaPlaylist = entries
        currentMediaIndex = startIndex.coerceIn(entries.indices)
        val target = mediaPlaylist[currentMediaIndex]
        restoreVideoBookmarkState(target)
        if (initialPositionMs != null && initialPositionMs > 0L) {
            resumePositionMs = initialPositionMs
        }
        if (forcedProjection != null) {
            vrProjectionMode = forcedProjection
        }
        if (forcedFormat != null) {
            videoInputFormat = forcedFormat
            if (forcedFormat != VideoInputFormat.MONO_2D && display3DMode == Display3DMode.FLAT_2D) {
                set3DMode(Display3DMode.STEREO_FLAT)
            }
        }
        resetVrOrientation()
        videoWantPlaying = true
        slideshowEnabled = false
        resetZoom()
        showStereoTunePanel = false
        showStageTunePanel = false
        showMediaTechPanel = false
        showCinemaPlaylist = false
        cinemaHudHidden = false
        refreshStereoStatusLabel()
        viewerPresentation = ViewerPresentation.INLINE
        if (requestStage) {
            pendingOpenStageNonce++
        }
    }

    fun refreshLocalPermissionState(reloadIfChanged: Boolean = false) {
        if (!initialized) return
        val newAll = LocalFileRepository.hasAllFilesAccess()
        val newMedia = LocalFileRepository.hasAnyMediaPermission(appContext)
        val changed = newAll != localHasAllFilesAccess || newMedia != localHasMediaPermission
        localHasAllFilesAccess = newAll
        localHasMediaPermission = newMedia
        if (reloadIfChanged && changed && isLocalMode) {
            loadLocalRootsAndInitialFolder(keepCurrentPath = true)
        }
    }

    fun loadLocalRootsAndInitialFolder(keepCurrentPath: Boolean = false) {
        if (!initialized) return
        listJob?.cancel()
        searchJob?.cancel()
        localHasAllFilesAccess = LocalFileRepository.hasAllFilesAccess()
        localHasMediaPermission = LocalFileRepository.hasAnyMediaPermission(appContext)
        isLoadingList = true
        listError = null
        val prevPath = if (keepCurrentPath) currentPath else ""
        listJob = scope.launch {
            val r = LocalFileRepository.loadRoots(appContext)
            if (browseSource != BrowseSource.LOCAL) return@launch
            drives = r.drives
            quickLinks = r.quick
            hostName = r.host
            readonly = true

            val saved = config.lastLocalPath
            val target = when {
                prevPath.isNotBlank() && java.io.File(prevPath).isDirectory -> prevPath
                saved.isNotBlank() && java.io.File(saved).isDirectory -> saved
                r.drives.isNotEmpty() -> r.drives.first().path
                r.quick.isNotEmpty() -> r.quick.first().path
                else -> ""
            }
            if (target.isNotBlank()) {
                openFolder(target, fallbackOnMissing = true)
            } else {
                isLoadingList = false
                listError = "未检测到可用的头显本地存储目录"
            }
        }
    }

    fun loadRootsAndInitialFolder() {
        val expectedSource = BrowseSource.NAS
        scope.launch {
            val res = api.roots()
            if (browseSource != expectedSource) return@launch
            res.onSuccess { r ->
                drives = r.drives
                quickLinks = r.quick
                hostName = r.host.ifBlank { "HomeNAS" }
                readonly = r.readonly

                val saved = config.lastPath
                val target = when {
                    saved.isNotBlank() -> saved
                    r.quick.isNotEmpty() -> r.quick.first().path
                    r.drives.isNotEmpty() -> r.drives.first().path
                    else -> ""
                }
                if (target.isNotBlank()) {
                    openFolder(target, fallbackOnMissing = true)
                }
            }.onFailure { err ->
                if (err is NasAuthExpiredException) {
                    handleAuthExpired(err.message)
                } else {
                    listError = "加载磁盘列表失败：${friendlyNetworkError(err)}"
                }
            }
        }
    }

    fun openFolder(path: String, fallbackOnMissing: Boolean = false) {
        if (path.isBlank()) return
        val expectedSource = browseSource
        searchJob?.cancel()
        listJob?.cancel()
        activeSearchTerm = ""
        searchQuery = ""
        searchTruncated = false
        isSearching = false
        isLoadingList = true
        listError = null

        listJob = scope.launch {
            val res = when (expectedSource) {
                BrowseSource.LOCAL -> {
                    val rootPairs = drives.map { it.path to it.label.ifBlank { it.name } }
                        .ifEmpty { listOf(LocalFileRepository.primaryStoragePath() to "头显内置存储") }
                    LocalFileRepository.list(
                        path = path,
                        rootPaths = rootPairs,
                        sort = sortField,
                        desc = sortDesc,
                    )
                }
                BrowseSource.CLOUD -> {
                    val parsed = CloudDriveRepository.parseCloudPath(path)
                    val mount = parsed?.first?.let { findCloudMount(it) }
                        ?: activeCloudMountId?.let { findCloudMount(it) }
                    if (mount == null) {
                        Result.failure(IllegalStateException("请先在左侧添加或选择一个网盘挂载"))
                    } else {
                        activeCloudMountId = mount.id
                        CloudDriveRepository.list(
                            mount = mount,
                            relPath = parsed?.second ?: "/",
                            sort = sortField,
                            desc = sortDesc,
                            trustSelfSignedLan = trustSelfSignedLan,
                        )
                    }
                }
                else -> api.list(path, sort = sortField, desc = sortDesc)
            }
            if (browseSource != expectedSource) return@launch
            res.onSuccess { data ->
                currentPath = data.path
                parentPath = data.parent
                crumbs = data.crumbs
                rawEntries = data.entries
                totalSizeText = data.totalSizeText
                readonly = data.readonly
                when (expectedSource) {
                    BrowseSource.LOCAL -> config.lastLocalPath = data.path
                    BrowseSource.NAS -> config.lastPath = data.path
                    else -> Unit
                }
                isLoadingList = false
            }.onFailure { err ->
                isLoadingList = false
                if (err is NasAuthExpiredException && expectedSource == BrowseSource.NAS) {
                    handleAuthExpired(err.message)
                } else if (fallbackOnMissing && expectedSource != BrowseSource.CLOUD) {
                    val fb = if (expectedSource == BrowseSource.LOCAL) {
                        quickLinks.lastOrNull()?.path ?: drives.firstOrNull()?.path
                    } else {
                        quickLinks.firstOrNull()?.path ?: drives.firstOrNull()?.path
                    }
                    if (fb != null && !fb.equals(path, ignoreCase = true)) {
                        openFolder(fb, fallbackOnMissing = false)
                    } else {
                        listError = friendlyNetworkError(err)
                    }
                } else {
                    listError = friendlyNetworkError(err)
                }
            }
        }
    }

    fun refreshCurrentFolder() {
        if (isLocalMode) {
            refreshLocalPermissionState(reloadIfChanged = false)
        }
        if (activeSearchTerm.isNotBlank()) {
            submitSearch(activeSearchTerm)
        } else if (currentPath.isNotBlank()) {
            openFolder(currentPath)
        } else if (isLocalMode) {
            loadLocalRootsAndInitialFolder()
        } else if (isCloudMode) {
            val mount = activeCloudMountId?.let { findCloudMount(it) } ?: cloudMounts.firstOrNull()
            if (mount != null) openCloudMount(mount)
        } else {
            loadRootsAndInitialFolder()
        }
    }

    fun goUp() {
        if (activeSearchTerm.isNotBlank()) {
            clearSearch()
        } else if (parentPath.isNotBlank()) {
            openFolder(parentPath)
        }
    }

    fun updateSort(field: SortField) {
        if (sortField == field) {
            sortDesc = !sortDesc
        } else {
            sortField = field
            sortDesc = field == SortField.TIME || field == SortField.SIZE
        }
        config.sortField = sortField
        config.sortDesc = sortDesc
        if (activeSearchTerm.isBlank() && currentPath.isNotBlank()) {
            openFolder(currentPath)
        }
    }

    fun toggleSortOrder() {
        sortDesc = !sortDesc
        config.sortDesc = sortDesc
        if (activeSearchTerm.isBlank() && currentPath.isNotBlank()) {
            openFolder(currentPath)
        }
    }

    fun updateMediaFilter(filter: MediaFilter) {
        mediaFilter = filter
        config.mediaFilter = filter
    }

    fun toggleViewMode() {
        viewMode = if (viewMode == ViewMode.GRID) ViewMode.LIST else ViewMode.GRID
        config.viewMode = viewMode
    }

    fun updateSearchInput(text: String) {
        searchQuery = text
        if (text.isBlank() && activeSearchTerm.isNotBlank()) {
            clearSearch()
        }
    }

    fun submitSearch(query: String = searchQuery) {
        val q = query.trim()
        if (q.isEmpty()) {
            clearSearch()
            return
        }
        val base = currentPath.ifBlank {
            if (browseSource == BrowseSource.CLOUD) {
                activeCloudMountId?.let { CloudDriveRepository.buildCloudPath(it, "/") } ?: return
            } else {
                drives.firstOrNull()?.path ?: return
            }
        }
        val expectedSource = browseSource
        searchJob?.cancel()
        listJob?.cancel()
        activeSearchTerm = q
        isSearching = true
        isLoadingList = true
        listError = null
        searchJob = scope.launch {
            val res = when (expectedSource) {
                BrowseSource.LOCAL -> LocalFileRepository.search(base, q, ownPackageName = appContext.packageName)
                BrowseSource.CLOUD -> {
                    val parsed = CloudDriveRepository.parseCloudPath(base)
                    val mount = parsed?.first?.let { findCloudMount(it) } ?: activeCloudMountId?.let { findCloudMount(it) }
                    if (mount == null) Result.failure(IllegalStateException("请先选择一个网盘挂载"))
                    else CloudDriveRepository.search(mount, parsed?.second ?: "/", q, trustSelfSignedLan)
                }
                else -> api.search(base, q)
            }
            if (browseSource != expectedSource) return@launch
            res.onSuccess { data ->
                rawEntries = data.results
                searchTruncated = data.truncated
                totalSizeText = "找到 ${data.count} 项" + if (data.truncated) " (已截断)" else ""
                isLoadingList = false
                isSearching = false
            }.onFailure { err ->
                isLoadingList = false
                isSearching = false
                if (err is NasAuthExpiredException && expectedSource == BrowseSource.NAS) {
                    handleAuthExpired(err.message)
                } else {
                    listError = "搜索失败：${friendlyNetworkError(err)}"
                }
            }
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        searchQuery = ""
        activeSearchTerm = ""
        searchTruncated = false
        isSearching = false
        if (currentPath.isNotBlank()) {
            openFolder(currentPath)
        }
    }

    // -- Opening Files ----------------------------------------------------

    fun onEntryClicked(
        entry: NasEntry,
        launchDirect3DMode: Display3DMode? = null,
        presentation: ViewerPresentation = ViewerPresentation.INLINE,
    ) {
        when {
            entry.isDir -> openFolder(entry.path)
            entry.kind == FileKind.IMAGE || entry.kind == FileKind.VIDEO -> {
                stopAudio()
                val playlist = visibleEntries.filter { it.isPlayableMedia }.ifEmpty {
                    rawEntries.filter { it.isPlayableMedia }
                }
                val idx = playlist.indexOfFirst { it.path == entry.path }
                if (idx >= 0) {
                    mediaPlaylist = playlist
                    currentMediaIndex = idx
                } else {
                    mediaPlaylist = listOf(entry)
                    currentMediaIndex = 0
                }
                restoreVideoBookmarkState(entry)
                resetVrOrientation()
                videoWantPlaying = true
                slideshowEnabled = false
                resetZoom()
                showStereoTunePanel = false
                showStageTunePanel = false
                showMediaTechPanel = false
                showCinemaPlaylist = false
                cinemaHudHidden = false
                if (launchDirect3DMode != null) {
                    set3DMode(launchDirect3DMode)
                }
                refreshStereoStatusLabel()
                viewerPresentation = presentation
                if (vrProjectionMode.isVr && presentation == ViewerPresentation.INLINE) {
                    pendingOpenStageNonce++
                }
            }
            entry.kind == FileKind.AUDIO -> playAudio(entry)
            entry.kind == FileKind.TEXT -> openTextPreview(entry)
            else -> showToast("暂不支持直接预览 .${entry.ext.ifBlank { "file" }}，支持图片、视频、音频与文本")
        }
    }

    fun prevMedia() {
        if (mediaPlaylist.size <= 1) return
        jumpToMedia((currentMediaIndex - 1 + mediaPlaylist.size) % mediaPlaylist.size)
    }

    fun nextMedia() {
        if (mediaPlaylist.size <= 1) return
        jumpToMedia((currentMediaIndex + 1) % mediaPlaylist.size)
    }

    fun jumpToMedia(index: Int) {
        if (index !in mediaPlaylist.indices) return
        currentMediaIndex = index
        val target = mediaPlaylist[index]
        restoreVideoBookmarkState(target)
        videoWantPlaying = true
        resetZoom()
        refreshStereoStatusLabel()
    }

    private fun restoreVideoBookmarkState(entry: NasEntry) {
        val (autoProj, autoFmt) = detectVrAndStereoHints("${entry.name} ${entry.streamUrl}")
        val hintProj = entry.vrHintProjection ?: autoProj
        val hintFmt = entry.vrHintFormat ?: autoFmt

        if (!initialized) {
            resumePositionMs = 0L
            vrProjectionMode = hintProj
            videoInputFormat = hintFmt
            return
        }
        val bm = if (entry.kind == FileKind.VIDEO) config.getVideoBookmark(entry.path) else null
        if (bm != null && bm.shouldResume) {
            resumePositionMs = bm.positionMs
            showToast("已续播至 ${formatDurationMs(bm.positionMs)}")
        } else {
            resumePositionMs = 0L
        }
        vrProjectionMode = bm?.vrProjection ?: hintProj
        videoInputFormat = bm?.inputFormat ?: hintFmt
        if (videoInputFormat != VideoInputFormat.MONO_2D && display3DMode == Display3DMode.FLAT_2D) {
            set3DMode(Display3DMode.STEREO_FLAT)
        }
    }

    fun getVideoBookmark(path: String): VideoBookmark? =
        if (initialized) config.getVideoBookmark(path) else null

    fun saveVideoBookmark(path: String, bookmark: VideoBookmark) {
        if (initialized) config.saveVideoBookmark(path, bookmark)
    }

    fun updateVideoInputFormat(format: VideoInputFormat) {
        videoInputFormat = format
        if (format != VideoInputFormat.MONO_2D && display3DMode == Display3DMode.FLAT_2D) {
            set3DMode(Display3DMode.STEREO_FLAT)
        }
        refreshStereoStatusLabel()
        val cur = activeMedia
        if (initialized && cur != null && cur.kind == FileKind.VIDEO) {
            val prev = config.getVideoBookmark(cur.path)
            config.saveVideoBookmark(
                cur.path,
                (prev ?: VideoBookmark(resumePositionMs, 0L)).copy(
                    positionMs = resumePositionMs.coerceAtLeast(prev?.positionMs ?: 0L),
                    inputFormat = format,
                    vrProjection = vrProjectionMode,
                ),
            )
        }
    }

    fun updateVrProjectionMode(mode: VrProjectionMode, autoOpenStageIfInline: Boolean = true) {
        vrProjectionMode = mode
        resetVrOrientation()
        refreshStereoStatusLabel()
        val cur = activeMedia
        if (initialized && cur != null && cur.kind == FileKind.VIDEO) {
            val prev = config.getVideoBookmark(cur.path)
            config.saveVideoBookmark(
                cur.path,
                (prev ?: VideoBookmark(resumePositionMs, 0L)).copy(
                    positionMs = resumePositionMs.coerceAtLeast(prev?.positionMs ?: 0L),
                    inputFormat = videoInputFormat,
                    vrProjection = mode,
                ),
            )
        }
        if (mode.isVr) {
            showToast("已切换 ${mode.label} 全景球幕 · 自由转头观看")
            if (autoOpenStageIfInline && viewerPresentation != ViewerPresentation.STAGE_3D) {
                pendingOpenStageNonce++
            }
        }
    }

    fun updateVrYawOffset(deg: Float) {
        vrYawOffsetDeg = deg.coerceIn(-180f, 180f)
    }

    fun updateVrPitchOffset(deg: Float) {
        vrPitchOffsetDeg = deg.coerceIn(-45f, 75f)
    }

    fun resetVrOrientation() {
        vrYawOffsetDeg = 0f
        vrPitchOffsetDeg = 0f
    }

    fun updatePlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.5f)
        playbackSpeed = clamped
        if (initialized) config.playbackSpeed = clamped
    }

    fun updateVideoMuted(muted: Boolean) {
        videoMuted = muted
        if (initialized) config.videoMuted = muted
    }

    fun updateCinemaScale(value: Float) {
        val c = value.coerceIn(0.6f, 1.70f)
        cinemaScale = c
        if (initialized) config.cinemaScale = c
    }

    fun updateCinemaDistance(value: Float) {
        val c = value.coerceIn(1.4f, 4.5f)
        cinemaDistance = c
        if (initialized) config.cinemaDistance = c
    }

    fun updateCinemaHeightOffset(value: Float) {
        val c = value.coerceIn(-0.50f, 1.15f)
        cinemaHeightOffset = c
        if (initialized) config.cinemaHeightOffset = c
    }

    fun updateCinemaTiltDeg(value: Float) {
        val c = value.coerceIn(-15f, 55f)
        cinemaTiltDeg = c
        if (initialized) config.cinemaTiltDeg = c
    }

    fun setZoom(target: Float) {
        val z = target.coerceIn(1.0f, 4.0f)
        imageZoom = if (z < 1.03f) 1.0f else z
        val maxP = (0.5f - 0.5f / imageZoom).coerceAtLeast(0f)
        imagePanX = imagePanX.coerceIn(-maxP, maxP)
        imagePanY = imagePanY.coerceIn(-maxP, maxP)
    }

    fun zoomBy(delta: Float) = setZoom(imageZoom + delta)

    fun zoomMultiply(factor: Float) = setZoom(imageZoom * factor)

    fun panBy(dx: Float, dy: Float) {
        if (imageZoom <= 1.01f) return
        val maxP = (0.5f - 0.5f / imageZoom).coerceAtLeast(0f)
        imagePanX = (imagePanX + dx).coerceIn(-maxP, maxP)
        imagePanY = (imagePanY + dy).coerceIn(-maxP, maxP)
    }

    fun resetZoom() {
        imageZoom = 1.0f
        imagePanX = 0f
        imagePanY = 0f
    }

    fun cyclePlaybackSpeed() {
        val idx = PLAYBACK_SPEEDS.indexOfFirst { kotlin.math.abs(it - playbackSpeed) < 0.05f }
        updatePlaybackSpeed(PLAYBACK_SPEEDS[(idx + 1) % PLAYBACK_SPEEDS.size])
    }

    fun updatePlayLoopMode(mode: PlayLoopMode) {
        playLoopMode = mode
        config.playLoopMode = mode
    }

    fun cyclePlayLoopMode() {
        val all = PlayLoopMode.entries
        updatePlayLoopMode(all[(playLoopMode.ordinal + 1) % all.size])
    }

    fun applyCinemaPreset(preset: CinemaPreset) {
        cinemaPreset = preset
        config.cinemaPreset = preset
        updateCinemaScale(preset.scale)
        updateCinemaDistance(preset.distance)
        updateCinemaHeightOffset(preset.heightOffset)
        updateCinemaTiltDeg(preset.tiltDeg)
        // Preserve active photorealistic 360° scenery when switching seat/IMAX/lie-down ergonomics
        if (!cinemaEnvironment.isPhotoSky) {
            if (preset == CinemaPreset.LIVING_ROOM) {
                cinemaEnvironment = CinemaEnvironment.PASSTHROUGH
                config.cinemaEnvironment = cinemaEnvironment
            } else if (preset == CinemaPreset.IMAX) {
                cinemaEnvironment = CinemaEnvironment.DARKROOM
                config.cinemaEnvironment = cinemaEnvironment
            }
            updateRoomDimming(preset.dimming)
        }
        set3DMode(preset.mode)
        triggerResetAngle()
    }

    fun updateCinemaEnvironment(env: CinemaEnvironment) {
        cinemaEnvironment = env
        config.cinemaEnvironment = env
        updateRoomDimming(env.defaultDimming)
    }

    fun updateFoveatedSkyEnabled(enabled: Boolean) {
        if (foveatedSkyEnabled == enabled) return
        foveatedSkyEnabled = enabled
        if (initialized) config.foveatedSkyEnabled = enabled
        showToast(if (enabled) "已开启注视点 16K 省显存模式（节省 ~75% 显存）" else "已切换全静态 16K/8K 场景模式")
    }

    fun updateSubtitlesEnabled(enabled: Boolean) {
        subtitlesEnabled = enabled
        config.subtitlesEnabled = enabled
    }

    fun updateSubtitleSize(size: SubtitleSizePref) {
        subtitleSize = size
        config.subtitleSize = size
    }

    fun toggleStereoTunePanel() {
        val next = !showStereoTunePanel
        showStereoTunePanel = next
        if (next) {
            showStageTunePanel = false
            showMediaTechPanel = false
            showCinemaPlaylist = false
        }
    }

    fun toggleStageTunePanel() {
        val next = !showStageTunePanel
        showStageTunePanel = next
        if (next) {
            showStereoTunePanel = false
            showMediaTechPanel = false
            showCinemaPlaylist = false
        }
    }

    fun toggleMediaTechPanel() {
        val next = !showMediaTechPanel
        showMediaTechPanel = next
        if (next) {
            showStereoTunePanel = false
            showStageTunePanel = false
            showCinemaPlaylist = false
        }
    }

    fun toggleCinemaPlaylist() {
        val next = !showCinemaPlaylist
        showCinemaPlaylist = next
        if (next) {
            showStereoTunePanel = false
            showStageTunePanel = false
            showMediaTechPanel = false
        }
    }

    fun collapseAllDrawers() {
        showStereoTunePanel = false
        showStageTunePanel = false
        showMediaTechPanel = false
        showCinemaPlaylist = false
    }

    fun hideViewerHud() {
        collapseAllDrawers()
        cinemaHudHidden = true
    }

    fun updateDecoderMode(mode: DecoderMode) {
        if (decoderMode == mode) return
        decoderMode = mode
        config.decoderMode = mode
    }

    fun updateHdrMode(mode: HdrMode) {
        hdrMode = mode
        config.hdrMode = mode
    }

    fun updateSpatialAudioMode(mode: SpatialAudioModePref) {
        spatialAudioMode = mode
        config.spatialAudioMode = mode
    }

    fun updateFrameInterpMode(mode: FrameInterpMode) {
        frameInterpMode = mode
        config.frameInterpMode = mode
        refreshStereoStatusLabel()
    }

    fun toggleDialogueBoost() {
        dialogueBoost = !dialogueBoost
        config.dialogueBoost = dialogueBoost
    }

    fun clearMediaTelemetry() {
        activeAudioTracks = emptyList()
        activeSubtitleTracks = emptyList()
        activeVideoDecoderName = ""
        activeAudioDecoderName = ""
        activeHdrLabel = ""
        activeSpatialAudioLabel = ""
        activeSubtitleLabel = ""
    }

    fun set3DMode(mode: Display3DMode) {
        display3DMode = mode
        if (initialized) config.display3DMode = mode
        refreshStereoStatusLabel()
    }

    fun updateStereoStyle(style: StereoStyle) {
        stereoStyle = style
        config.stereoStyle = style
        refreshStereoStatusLabel()
    }

    fun updateStereoStrength(value: Float) {
        stereoStrength = value.coerceIn(0f, 1f)
        config.stereoStrength = stereoStrength
    }

    fun updateConvergence(value: Float) {
        convergence = value.coerceIn(-0.5f, 0.5f)
        config.convergence = convergence
    }

    fun resetStereoDefaults() {
        updateStereoStrength(NasConfigStore.DEFAULT_STEREO_STRENGTH)
        updateConvergence(NasConfigStore.DEFAULT_CONVERGENCE)
        swapEyes = false
        config.swapEyes = false
        stereoSoftEdge = true
        config.stereoSoftEdge = true
    }

    fun toggleSwapEyes() {
        swapEyes = !swapEyes
        config.swapEyes = swapEyes
    }

    fun toggleStereoSoftEdge() {
        stereoSoftEdge = !stereoSoftEdge
        config.stereoSoftEdge = stereoSoftEdge
    }

    fun updateRoomDimming(value: Float) {
        roomDimming = value.coerceIn(0f, 1.0f)
        config.roomDimming = roomDimming
    }

    fun triggerResetAngle() {
        resetAngleNonce++
    }

    fun refreshStereoStatusLabel(fps: Int = 0, sourceFps: Int = 0) {
        val fpsSuffix = when {
            activeMedia?.kind == FileKind.VIDEO && fps > 0 && sourceFps > 0 && fps > sourceFps + 6 ->
                " (${sourceFps}→${fps}fps)"
            activeMedia?.kind == FileKind.VIDEO && fps > 0 ->
                " (${fps}fps)"
            else -> ""
        }
        val vrPrefix = if (vrProjectionMode.isVr) "${vrProjectionMode.label} · " else ""
        stereoStatusText = when {
            videoInputFormat != VideoInputFormat.MONO_2D && display3DMode != Display3DMode.FLAT_2D ->
                "$vrPrefix${videoInputFormat.shortLabel}$fpsSuffix"
            display3DMode == Display3DMode.FLAT_2D ->
                if (vrProjectionMode.isVr) "${vrProjectionMode.label} 2D$fpsSuffix" else "2D 原画$fpsSuffix"
            else -> "${vrPrefix}3D ${stereoStyle.label}$fpsSuffix"
        }
    }

    fun switchPresentation(target: ViewerPresentation) {
        cinemaHudHidden = false
        viewerPresentation = target
    }

    fun closeViewer() {
        viewerPresentation = ViewerPresentation.NONE
        collapseAllDrawers()
        cinemaHudHidden = false
        slideshowEnabled = false
        clearMediaTelemetry()
        resetZoom()
        resumePositionMs = 0L
    }

    // -- Text Preview -----------------------------------------------------

    fun openTextPreview(entry: NasEntry) {
        textPreviewEntry = entry
        textPreviewContent = ""
        textPreviewTruncated = false
        textPreviewError = null
        textPreviewLoading = true
        scope.launch {
            val res = when (entry.origin) {
                EntryOrigin.LOCAL -> LocalFileRepository.readTextPreview(entry.path)
                EntryOrigin.CLOUD, EntryOrigin.WEB -> {
                    val mount = if (entry.cloudMountId.isNotBlank()) findCloudMount(entry.cloudMountId) else null
                    CloudDriveRepository.resolveMediaStream(entry, mount, trustSelfSignedLan).mapCatching { src ->
                        CloudDriveRepository.fetchTextPreview(src.url, src.headers, trustSelfSignedLan = trustSelfSignedLan).getOrThrow()
                    }
                }
                EntryOrigin.NAS -> api.text(entry.path)
            }
            res.onSuccess { data ->
                textPreviewContent = data.text
                textPreviewTruncated = data.truncated
                textPreviewLoading = false
            }.onFailure { err ->
                textPreviewLoading = false
                if (err is NasAuthExpiredException && entry.origin == EntryOrigin.NAS) {
                    handleAuthExpired(err.message)
                } else {
                    textPreviewError = friendlyNetworkError(err)
                }
            }
        }
    }

    fun closeTextPreview() {
        textPreviewEntry = null
        textPreviewContent = ""
        textPreviewError = null
    }

    // -- Audio Mini-Player ------------------------------------------------

    fun playAudio(entry: NasEntry) {
        stopAudio()
        audioEntry = entry
        audioBuffering = true
        audioError = null
        audioPositionMs = 0L
        audioDurationMs = 0L
        scope.launch {
            try {
                val mp = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .build()
                    )
                    when (entry.origin) {
                        EntryOrigin.LOCAL -> {
                            val file = java.io.File(entry.path)
                            if (!file.exists() || !file.canRead()) {
                                throw IllegalStateException("无法读取本地音频文件")
                            }
                            setDataSource(file.path)
                        }
                        EntryOrigin.CLOUD, EntryOrigin.WEB -> {
                            val mount = if (entry.cloudMountId.isNotBlank()) findCloudMount(entry.cloudMountId) else null
                            val src = CloudDriveRepository.resolveMediaStream(entry, mount, trustSelfSignedLan).getOrThrow()
                            setDataSource(appContext, Uri.parse(src.url), src.headers)
                        }
                        EntryOrigin.NAS -> {
                            val sig = api.shareSig(entry.path).getOrNull()
                            val url = api.rawUrl(entry.path, sig = sig)
                            setDataSource(appContext, Uri.parse(url), api.authHeaders())
                        }
                    }
                    setOnPreparedListener { p ->
                        audioBuffering = false
                        audioDurationMs = p.duration.toLong().coerceAtLeast(0L)
                        p.start()
                        audioPlaying = true
                    }
                    setOnCompletionListener {
                        audioPlaying = false
                        audioPositionMs = audioDurationMs
                    }
                    setOnErrorListener { _, what, extra ->
                        audioBuffering = false
                        audioPlaying = false
                        audioError = "音频播放失败 ($what/$extra)"
                        true
                    }
                    prepareAsync()
                }
                audioPlayer = mp
                audioTickJob = scope.launch {
                    while (isActive) {
                        val p = audioPlayer
                        if (p != null && audioPlaying) {
                            runCatching { audioPositionMs = p.currentPosition.toLong() }
                        }
                        delay(350)
                    }
                }
            } catch (e: Exception) {
                audioBuffering = false
                audioError = "无法加载音频：${e.message}"
            }
        }
    }

    fun toggleAudioPlayPause() {
        val p = audioPlayer ?: return
        runCatching {
            if (p.isPlaying) {
                p.pause()
                audioPlaying = false
            } else {
                p.start()
                audioPlaying = true
            }
        }
    }

    fun seekAudio(positionMs: Long) {
        val p = audioPlayer ?: return
        runCatching {
            p.seekTo(positionMs.toInt().coerceAtLeast(0))
            audioPositionMs = positionMs
        }
    }

    fun stopAudio() {
        audioTickJob?.cancel()
        audioTickJob = null
        audioPlayer?.let { p ->
            runCatching { p.stop() }
            runCatching { p.release() }
        }
        audioPlayer = null
        audioEntry = null
        audioPlaying = false
        audioBuffering = false
        audioPositionMs = 0L
        audioDurationMs = 0L
        audioError = null
    }

    fun friendlyNetworkError(err: Throwable): String {
        val msg = err.message.orEmpty()
        return when {
            err is java.net.SocketTimeoutException -> "连接超时，请确认电脑开机且与头显在同一局域网"
            err is java.net.ConnectException -> "无法连接到 HomeNAS 服务，请检查 IP/端口 (8080) 与防火墙"
            err is java.net.UnknownHostException -> "无法解析服务器地址"
            err is javax.net.ssl.SSLException -> "HTTPS 证书校验失败，建议改用 HTTP 8080 或开启信任局域网证书"
            msg.isNotBlank() -> msg
            else -> err.javaClass.simpleName
        }
    }
}
