package com.homenas.pico.content

import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.homenas.pico.data.CloudDriveRepository
import com.homenas.pico.data.Display3DMode
import com.homenas.pico.data.FileKind
import com.homenas.pico.data.NasConfigStore
import com.homenas.pico.data.NasEntry
import com.homenas.pico.data.SniffedWebMedia
import com.homenas.pico.data.StereoStyle
import com.homenas.pico.data.VideoInputFormat
import com.homenas.pico.data.VrProjectionMode
import com.homenas.pico.data.formatDurationMs
import com.homenas.pico.spatial.SpatialMediaScene
import com.homenas.pico.spatial.SpatialPlaybackHandle
import com.homenas.pico.spatial.WebLiveSession
import com.homenas.pico.state.NasAppStore
import com.homenas.pico.ui.FileKindIcon
import com.homenas.pico.ui.Glasses3DIcon
import com.homenas.pico.ui.PlayPauseIcon
import com.homenas.pico.ui.VolumeIcon
import com.homenas.pico.ui.theme.NasCircleButton
import com.homenas.pico.ui.theme.NasColors
import com.homenas.pico.ui.theme.NasLabeledSlider
import com.homenas.pico.ui.theme.NasPrimaryButton
import com.homenas.pico.ui.theme.NasSeekBar
import com.homenas.pico.ui.theme.NasSegmentedBar
import com.homenas.pico.ui.theme.NasTechBadge
import com.homenas.pico.ui.theme.NasTextPill
import com.homenas.pico.ui.theme.nasTextFieldColors
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextField
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.graphics.SpatialHoverStyle
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Spatial 3D/VR Web Browser built around Bilibili Desktop PC Web (`www.bilibili.com`) and any
 * HTML5 video/photo website, featuring **in-page hardware-decoded real-time 2D→3D**:
 *
 * - Normal browsing hosts the persistent [WebLiveSession] WebView inside native [AndroidView]
 *   (full PICO soft keyboard, native scrolling, QR login, desktop PC layout).
 * - Tapping **「开启实时 2D→3D」** extracts the currently playing webpage video stream (Bilibili
 *   dual-track DASH 1080P/4K video+audio `.m4s`, Bangumi, Live HLS, or HTML5 MP4/M3U8) at the
 *   exact current timestamp, pauses the 2D `<video>`, and renders our native GPU stereoscopic
 *   [SpatialMediaScene] right inside the browser viewport (ZERO VirtualDisplay mirroring & ZERO
 *   page reload when returning to the webpage!).
 */
@Composable
fun WebBrowserView() {
    val context = LocalContext.current
    val localView = LocalView.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val addressFocusRequester = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    var addressInput by remember { mutableStateOf(WebLiveSession.currentUrl) }
    var isEditingAddress by remember { mutableStateOf(false) }
    var showInlineStereoTune by remember { mutableStateOf(false) }
    var mediaTab by remember { mutableStateOf(FileKind.IMAGE) }

    val inline3DEntry = NasAppStore.webInline3DEntry
    val resolving3D = NasAppStore.webResolving3D
    val inlinePlayback = remember(inline3DEntry?.path, inline3DEntry?.streamUrl) { SpatialPlaybackHandle() }

    val videos = NasAppStore.sniffedWebMedia.filter { it.kind == FileKind.VIDEO && !it.isBlobOnly }
    val images = NasAppStore.sniffedWebMedia.filter { it.kind == FileKind.IMAGE }

    fun dismissKeyboardAndFocus() {
        isEditingAddress = false
        runCatching { focusManager.clearFocus(force = true) }
        runCatching { keyboardController?.hide() }
        WebLiveSession.clearFocusAndHideIme(localView)
        runCatching {
            val imm = context.getSystemService(InputMethodManager::class.java)
            imm?.hideSoftInputFromWindow(localView.windowToken, 0)
        }
    }

    fun closeInline3DAndSync() {
        val syncPos = inlinePlayback.positionMs
        dismissKeyboardAndFocus()
        showInlineStereoTune = false
        NasAppStore.exitWebInline3D()
        if (syncPos > 0L) {
            WebLiveSession.syncVideoPositionBackToPage(syncPos)
        }
    }

    fun launchRealTime3D(
        openDirectlyInStage: Boolean = false,
        stageProjection: VrProjectionMode = VrProjectionMode.FLAT,
        stageFormat: VideoInputFormat = NasAppStore.videoInputFormat,
    ) {
        if (NasAppStore.webResolving3D) return
        // Immediately drop WebView/Compose focus & block URL TextField BEFORE AndroidView unmounts!
        NasAppStore.webResolving3D = true
        dismissKeyboardAndFocus()
        scope.launch {
            val result = WebLiveSession.resolveActiveVideoFor3D(context)
            result.onSuccess { resolved ->
                dismissKeyboardAndFocus()
                if (openDirectlyInStage) {
                    NasAppStore.promoteWebEntryToStage(
                        entry = resolved.entry,
                        currentPosMs = resolved.startPositionMs,
                        projection = stageProjection,
                        format = stageFormat,
                    )
                } else {
                    NasAppStore.enterWebInline3D(resolved.entry, resolved.startPositionMs)
                    val tag = resolved.entry.sizeText.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                    NasAppStore.showToast("已开启页内实时 2D→3D$tag")
                }
                NasAppStore.webResolving3D = false
            }.onFailure { err ->
                NasAppStore.webResolving3D = false
                dismissKeyboardAndFocus()
                NasAppStore.showToast(err.message ?: "请先点开网页视频再开启实时 2D→3D")
            }
        }
    }

    // Never allow focus transfer to the URL TextField when entering 3D, resolving, or fullscreen!
    LaunchedEffect(inline3DEntry != null, resolving3D, WebLiveSession.hasCustomFullscreen) {
        if (inline3DEntry != null || resolving3D || WebLiveSession.hasCustomFullscreen) {
            dismissKeyboardAndFocus()
        }
    }

    // Keep address bar synced when user clicks links inside the webpage (don't overwrite while typing!)
    LaunchedEffect(WebLiveSession.currentUrl) {
        if (!isEditingAddress && WebLiveSession.currentUrl.isNotBlank()) {
            addressInput = WebLiveSession.currentUrl
        }
    }

    LaunchedEffect(NasAppStore.webClickImageFor3D) {
        WebLiveSession.syncClickImageFlag(NasAppStore.webClickImageFor3D)
    }

    LaunchedEffect(NasAppStore.webDesktopMode) {
        WebLiveSession.applyDesktopMode(NasAppStore.webDesktopMode)
    }

    // Sidebar toggle request -> triggers exact same stream extraction flow
    LaunchedEffect(NasAppStore.webInline3DRequestNonce) {
        if (NasAppStore.webInline3DRequestNonce > 0 && NasAppStore.webInline3DEntry == null) {
            launchRealTime3D(openDirectlyInStage = false)
        }
    }

    LaunchedEffect(NasAppStore.webNavigateRequestNonce) {
        val req = NasAppStore.webNavigateRequestUrl
        if (!req.isNullOrBlank()) {
            if (NasAppStore.webInline3DEntry != null) closeInline3DAndSync()
            WebLiveSession.ensureWebView(context)
            WebLiveSession.loadUrl(req)
            NasAppStore.webNavigateRequestUrl = null
        }
    }

    // Pause audio cleanly if the user leaves the browser tab
    DisposableEffect(Unit) {
        WebLiveSession.ensureWebView(context)
        onDispose {
            dismissKeyboardAndFocus()
            WebLiveSession.pausePageMedia()
            NasAppStore.webResolving3D = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        // 1. Top Address & One-Tap In-Page Real-Time 2D->3D Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xDC0C1018))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NasTextPill(
                text = "‹",
                enabled = WebLiveSession.canGoBack && inline3DEntry == null,
                onClick = { WebLiveSession.goBack() },
                height = 46.dp,
                minWidth = 44.dp,
                fontSize = 18.sp,
            )
            NasTextPill(
                text = "›",
                enabled = WebLiveSession.canGoForward && inline3DEntry == null,
                onClick = { WebLiveSession.goForward() },
                height = 46.dp,
                minWidth = 44.dp,
                fontSize = 18.sp,
            )
            NasTextPill(
                text = if (WebLiveSession.isLoadingPage) "✕" else "↻",
                enabled = inline3DEntry == null,
                onClick = { WebLiveSession.reloadOrStop() },
                height = 46.dp,
                minWidth = 44.dp,
                fontSize = 16.sp,
            )
            NasTextPill(
                text = "B站电脑版",
                selected = WebLiveSession.currentUrl.contains("bilibili.com", ignoreCase = true) && inline3DEntry == null,
                accent = NasColors.accentLight,
                onClick = {
                    dismissKeyboardAndFocus()
                    if (inline3DEntry != null) closeInline3DAndSync()
                    WebLiveSession.loadUrl(NasConfigStore.DEFAULT_WEB_HOME_URL)
                },
                height = 46.dp,
                minWidth = 88.dp,
                fontSize = 13.sp,
            )

            // Click-to-Edit Address Bar:
            // - Resting state is a clean clickable glass pill (NO TextField in tree -> 100% impossible for
            //   3D/fullscreen transitions to steal focus or pop up IME, and ALWAYS clickable!).
            // - Tapping activates a focused TextField with 1-tap Clear (✕), Go (前往), and Cancel (取消).
            if (isEditingAddress) {
                LaunchedEffect(Unit) {
                    runCatching { addressFocusRequester.requestFocus() }
                    runCatching { keyboardController?.show() }
                }
                TextField(
                    value = addressInput,
                    onValueChange = { addressInput = it },
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(addressFocusRequester),
                    placeholder = { Text("输入网址或搜索内容...", color = NasColors.muted, fontSize = 14.sp) },
                    singleLine = true,
                    cornerRadius = 14.dp,
                    colors = nasTextFieldColors(),
                    textStyle = TextStyle(color = NasColors.text, fontSize = 14.sp),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Go,
                    ),
                    keyboardActions = KeyboardActions(onGo = {
                        val target = addressInput
                        dismissKeyboardAndFocus()
                        if (inline3DEntry != null) closeInline3DAndSync()
                        WebLiveSession.loadUrl(target)
                    }),
                )
                if (addressInput.isNotEmpty()) {
                    NasTextPill(
                        text = "清空",
                        onClick = { addressInput = "" },
                        height = 46.dp,
                        minWidth = 52.dp,
                        fontSize = 12.5.sp,
                    )
                }
                NasTextPill(
                    text = "前往",
                    selected = true,
                    accent = NasColors.accentLight,
                    onClick = {
                        val target = addressInput
                        dismissKeyboardAndFocus()
                        if (inline3DEntry != null) closeInline3DAndSync()
                        WebLiveSession.loadUrl(target)
                    },
                    height = 46.dp,
                    minWidth = 56.dp,
                    fontSize = 13.5.sp,
                )
                NasTextPill(
                    text = "取消",
                    onClick = {
                        addressInput = WebLiveSession.currentUrl
                        dismissKeyboardAndFocus()
                    },
                    height = 46.dp,
                    minWidth = 52.dp,
                    fontSize = 12.5.sp,
                )
            } else {
                val pillShape = RoundedCornerShape(14.dp)
                val displayUrl = WebLiveSession.currentUrl.ifBlank { addressInput }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                        .clip(pillShape)
                        .background(Color(0x1CFFFFFF), pillShape)
                        .border(1.dp, Color(0x30FFFFFF), pillShape)
                        .spatialHoverEffect(style = SpatialHoverStyle.Highlight)
                        .clickable {
                            addressInput = displayUrl
                            isEditingAddress = true
                        }
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = displayUrl.ifBlank { "点击输入网址或搜索，点开视频即可实时 2D→3D..." },
                        color = if (displayUrl.isNotBlank()) NasColors.text else NasColors.muted,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "编辑",
                        color = NasColors.accentLight,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            // 1-tap bookmark toggle for current webpage
            val isCurrentBookmarked = NasAppStore.isUrlBookmarked(WebLiveSession.currentUrl)
            NasTextPill(
                text = if (isCurrentBookmarked) "★" else "☆",
                selected = isCurrentBookmarked,
                accent = NasColors.hdrGold,
                onClick = {
                    dismissKeyboardAndFocus()
                    NasAppStore.toggleWebBookmarkForCurrent(
                        currentUrlOverride = WebLiveSession.currentUrl,
                        currentTitleOverride = WebLiveSession.currentTitle,
                    )
                },
                height = 46.dp,
                minWidth = 44.dp,
                fontSize = 17.sp,
            )

            // HERO button: Instant hardware-decoded in-page real-time 2D->3D right on the playing video!
            NasPrimaryButton(
                text = when {
                    resolving3D -> "提取流中..."
                    inline3DEntry != null -> "返回网页"
                    else -> "开启实时 2D→3D"
                },
                stereoAccent = true,
                enabled = !resolving3D,
                onClick = {
                    if (inline3DEntry != null) {
                        closeInline3DAndSync()
                    } else {
                        launchRealTime3D(openDirectlyInStage = false)
                    }
                },
                height = 46.dp,
                minWidth = 136.dp,
                fontSize = 13.5.sp,
            )

            NasTextPill(
                text = if (NasAppStore.webClickImageFor3D) "点图3D·开" else "点图3D",
                selected = NasAppStore.webClickImageFor3D,
                accent = NasColors.stereo,
                onClick = { NasAppStore.toggleWebClickImageFor3D() },
                height = 46.dp,
                minWidth = 78.dp,
                fontSize = 12.5.sp,
            )

            NasTextPill(
                text = if (images.size + videos.size > 0) "嗅探(${images.size + videos.size})" else "嗅探",
                selected = NasAppStore.showWebMediaDrawer,
                accent = NasColors.hdrGold,
                onClick = {
                    WebLiveSession.triggerDomScan()
                    if (videos.isNotEmpty() && images.isEmpty()) mediaTab = FileKind.VIDEO
                    NasAppStore.showWebMediaDrawer = !NasAppStore.showWebMediaDrawer
                },
                height = 46.dp,
                minWidth = 72.dp,
                fontSize = 12.5.sp,
            )
        }

        // Thin loading progress bar
        val progress = WebLiveSession.loadProgress
        if (progress in 1..99 && inline3DEntry == null) {
            Box(Modifier.fillMaxWidth().height(2.5.dp).background(Color(0x22FFFFFF))) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .fillMaxWidth((progress / 100f).coerceIn(0.05f, 1f))
                        .background(NasColors.accentLight)
                )
            }
        } else {
            Box(Modifier.fillMaxWidth().height(1.dp).background(NasColors.line))
        }

        // 2. Main Browser Viewport (Native WebView OR In-Page Hardware-Decoded 3D SpatialMediaScene)
        Row(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(Color(0xFF04060A)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (inline3DEntry != null) {
                        SpatialMediaScene(
                            entry = inline3DEntry,
                            playback = inlinePlayback,
                            maxWidthMeters = 0.92f,
                            maxHeightMeters = 0.50f,
                            displayMode = NasAppStore.display3DMode,
                            stereoStyle = NasAppStore.stereoStyle,
                            stereoStrength = NasAppStore.stereoStrength,
                            convergence = NasAppStore.convergence,
                            swapEyes = NasAppStore.swapEyes,
                            videoInputFormat = NasAppStore.videoInputFormat,
                            vrProjectionMode = VrProjectionMode.FLAT,
                            resetAngleNonce = NasAppStore.resetAngleNonce,
                            depthDp = if (NasAppStore.display3DMode == Display3DMode.STEREO_CURVED) 72.dp else 32.dp,
                            playbackSpeed = NasAppStore.playbackSpeed,
                            playLoopMode = NasAppStore.playLoopMode,
                            isStage = false,
                            onSurfaceTap = { inlinePlayback.togglePlayPause() },
                            modifier = Modifier.fillMaxSize(),
                        )

                        // Subtle live 3D telemetry pill in top-right corner
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(10.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xCC0A0E16))
                                .border(0.75.dp, NasColors.stereoBorder, RoundedCornerShape(12.dp))
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Glasses3DIcon(size = 14.dp, color = NasColors.stereoLight)
                            val resPart = inlinePlayback.mediaResolutionText.ifBlank { inline3DEntry.sizeText }
                            Text(
                                text = listOfNotNull(
                                    resPart.takeIf { it.isNotBlank() },
                                    NasAppStore.stereoStatusText,
                                ).joinToString(" · "),
                                color = Color.White,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }

                        // Loading / Buffering / Error overlay
                        val err = inlinePlayback.errorMessage
                        when {
                            err != null -> {
                                Column(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(Color(0xE8101622))
                                        .border(1.dp, NasColors.warn, RoundedCornerShape(18.dp))
                                        .padding(horizontal = 24.dp, vertical = 18.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Text(err, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        NasTextPill(
                                            text = "重新提取",
                                            selected = true,
                                            accent = NasColors.stereo,
                                            onClick = {
                                                NasAppStore.exitWebInline3D()
                                                launchRealTime3D(openDirectlyInStage = false)
                                            },
                                            height = 40.dp,
                                            fontSize = 13.sp,
                                        )
                                        NasTextPill(
                                            text = "返回网页",
                                            onClick = { closeInline3DAndSync() },
                                            height = 40.dp,
                                            fontSize = 13.sp,
                                        )
                                    }
                                }
                            }
                            inlinePlayback.isLoading || inlinePlayback.isBuffering -> {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color(0xCC0A0E16))
                                        .border(0.75.dp, NasColors.stereoBorder, RoundedCornerShape(14.dp))
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                ) {
                                    Text(
                                        text = if (inlinePlayback.isLoading) "正在启动原生 GPU 2D→3D 播放..." else "正在缓冲高清视频流...",
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    } else {
                        // Normal 2D browsing: native AndroidView hosting the persistent WebView
                        var hostContainer by remember { mutableStateOf<FrameLayout?>(null) }
                        DisposableEffect(hostContainer) {
                            val c = hostContainer
                            if (c != null) {
                                WebLiveSession.attachTo2DHost(context, c)
                            }
                            onDispose {
                                if (c != null) WebLiveSession.detach2DHost(c)
                            }
                        }
                        AndroidView(
                            factory = { ctx ->
                                FrameLayout(ctx).apply {
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                    )
                                    setBackgroundColor(android.graphics.Color.parseColor("#0B0F17"))
                                    hostContainer = this
                                }
                            },
                            update = { container ->
                                if (hostContainer !== container) hostContainer = container
                                WebLiveSession.attachTo2DHost(context, container)
                            },
                            modifier = Modifier.fillMaxSize(),
                        )

                        // Brief resolving indicator banner
                        if (resolving3D) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 14.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xE00C1018))
                                    .border(1.dp, NasColors.stereoBorder, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 18.dp, vertical = 10.dp),
                            ) {
                                Text("正在解析当前视频高清音画流，准备切换实时 2D→3D...", color = Color.White, fontSize = 13.sp)
                            }
                        }

                        // When user clicks HTML5 fullscreen inside 2D WebView, offer 1-tap 2D->3D / 左右3D / 上下3D / VR!
                        if (WebLiveSession.hasCustomFullscreen) {
                            Row(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 12.dp, start = 16.dp, end = 16.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(Color(0xDE0C1018))
                                    .border(1.dp, NasColors.specularRimBrush, RoundedCornerShape(20.dp))
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                NasPrimaryButton(
                                    text = "实时 2D→3D",
                                    stereoAccent = true,
                                    enabled = !resolving3D,
                                    onClick = { launchRealTime3D(openDirectlyInStage = false) },
                                    height = 40.dp,
                                    fontSize = 13.sp,
                                )
                                NasTextPill(
                                    text = "左右 3D",
                                    selected = true,
                                    accent = NasColors.stereo,
                                    enabled = !resolving3D,
                                    onClick = {
                                        launchRealTime3D(
                                            openDirectlyInStage = true,
                                            stageProjection = VrProjectionMode.FLAT,
                                            stageFormat = VideoInputFormat.NATIVE_SBS,
                                        )
                                    },
                                    height = 40.dp,
                                    fontSize = 13.sp,
                                )
                                NasTextPill(
                                    text = "上下 3D",
                                    selected = true,
                                    accent = NasColors.stereo,
                                    enabled = !resolving3D,
                                    onClick = {
                                        launchRealTime3D(
                                            openDirectlyInStage = true,
                                            stageProjection = VrProjectionMode.FLAT,
                                            stageFormat = VideoInputFormat.NATIVE_TB,
                                        )
                                    },
                                    height = 40.dp,
                                    fontSize = 13.sp,
                                )
                                NasTextPill(
                                    text = "沉浸影院",
                                    selected = true,
                                    accent = NasColors.accentLight,
                                    enabled = !resolving3D,
                                    onClick = {
                                        launchRealTime3D(
                                            openDirectlyInStage = true,
                                            stageProjection = VrProjectionMode.FLAT,
                                            stageFormat = VideoInputFormat.MONO_2D,
                                        )
                                    },
                                    height = 40.dp,
                                    fontSize = 13.sp,
                                )
                                NasTextPill(
                                    text = "VR 180°",
                                    accent = NasColors.hdrGold,
                                    enabled = !resolving3D,
                                    onClick = {
                                        launchRealTime3D(
                                            openDirectlyInStage = true,
                                            stageProjection = VrProjectionMode.VR_180,
                                            stageFormat = VideoInputFormat.NATIVE_SBS,
                                        )
                                    },
                                    height = 40.dp,
                                    fontSize = 12.5.sp,
                                )
                                NasTextPill(
                                    text = "VR 360°",
                                    accent = NasColors.hdrGold,
                                    enabled = !resolving3D,
                                    onClick = {
                                        launchRealTime3D(
                                            openDirectlyInStage = true,
                                            stageProjection = VrProjectionMode.VR_360,
                                            stageFormat = VideoInputFormat.MONO_2D,
                                        )
                                    },
                                    height = 40.dp,
                                    fontSize = 12.5.sp,
                                )
                                NasTextPill(
                                    text = "退出全屏",
                                    onClick = {
                                        dismissKeyboardAndFocus()
                                        WebLiveSession.exitCustomFullscreen()
                                    },
                                    height = 40.dp,
                                    fontSize = 12.5.sp,
                                )
                            }
                        }
                    }
                }

                // 3. In-Page Real-Time 2D->3D Native Control Deck
                if (inline3DEntry != null) {
                    WebInline3DControlBar(
                        entry = inline3DEntry,
                        playback = inlinePlayback,
                        showTuneDrawer = showInlineStereoTune,
                        onToggleTuneDrawer = { showInlineStereoTune = !showInlineStereoTune },
                        onPromoteToStage = { proj, fmt ->
                            NasAppStore.promoteWebEntryToStage(
                                entry = inline3DEntry,
                                currentPosMs = inlinePlayback.positionMs,
                                projection = proj,
                                format = fmt,
                            )
                        },
                        onReturnToWeb = { closeInline3DAndSync() },
                    )
                }
            }

            // 4. Optional Right-Side Captured Media / Photo Gallery Drawer
            if (NasAppStore.showWebMediaDrawer) {
                Box(Modifier.width(1.dp).fillMaxHeight().background(NasColors.line))
                WebMediaCaptureDrawer(
                    videos = videos,
                    images = images,
                    selectedTab = mediaTab,
                    onSelectTab = { mediaTab = it },
                    onRescan = { WebLiveSession.triggerDomScan() },
                    onClear = { NasAppStore.clearSniffedWebMedia() },
                    onClose = { NasAppStore.showWebMediaDrawer = false },
                    onLaunchMedia = { item, proj, fmt, stage ->
                        WebLiveSession.pausePageMedia()
                        NasAppStore.exitWebInline3D()
                        NasAppStore.openWebMediaItem(
                            item = item,
                            projection = proj,
                            format = fmt,
                            requestStage = stage,
                            includeSiblingImages = item.kind == FileKind.IMAGE,
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun WebInline3DControlBar(
    entry: NasEntry,
    playback: SpatialPlaybackHandle,
    showTuneDrawer: Boolean,
    onToggleTuneDrawer: () -> Unit,
    onPromoteToStage: (VrProjectionMode, VideoInputFormat) -> Unit,
    onReturnToWeb: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xEC0C1018))
            .border(0.75.dp, NasColors.line)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (showTuneDrawer) {
            val strengthPct = (NasAppStore.stereoStrength * 100f).roundToInt().coerceIn(0, 100)
            val convNorm = (NasAppStore.convergence + 0.5f).coerceIn(0f, 1f)
            val convPct = (convNorm * 100f).roundToInt().coerceIn(0, 100)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0x16FFFFFF))
                    .border(0.75.dp, Color(0x22FFFFFF), RoundedCornerShape(16.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("片源格式", color = NasColors.muted, fontSize = 12.5.sp)
                    NasSegmentedBar(
                        options = VideoInputFormat.entries,
                        selected = NasAppStore.videoInputFormat,
                        labelOf = { it.label },
                        onSelect = { NasAppStore.updateVideoInputFormat(it) },
                        height = 38.dp,
                        itemMinWidth = 86.dp,
                        fontSize = 12.5.sp,
                        activeTint = NasColors.accent,
                    )
                    if (NasAppStore.videoInputFormat == VideoInputFormat.MONO_2D) {
                        NasSegmentedBar(
                            options = StereoStyle.entries,
                            selected = NasAppStore.stereoStyle,
                            labelOf = { it.label },
                            onSelect = { NasAppStore.updateStereoStyle(it) },
                            height = 38.dp,
                            itemMinWidth = 76.dp,
                            fontSize = 12.5.sp,
                            activeTint = NasColors.stereo,
                        )
                        NasTextPill(
                            text = if (NasAppStore.stereoSoftEdge) "柔边护眼" else "锐利边框",
                            selected = NasAppStore.stereoSoftEdge,
                            accent = NasColors.accentLight,
                            onClick = { NasAppStore.toggleStereoSoftEdge() },
                            height = 38.dp,
                            fontSize = 12.5.sp,
                        )
                    }
                    NasTextPill(
                        text = if (NasAppStore.swapEyes) "L/R 已反转" else "L/R 正常",
                        selected = NasAppStore.swapEyes,
                        accent = NasColors.warn,
                        onClick = { NasAppStore.toggleSwapEyes() },
                        height = 38.dp,
                        fontSize = 12.5.sp,
                    )
                    NasTextPill(
                        text = "重置 85%",
                        onClick = { NasAppStore.resetStereoDefaults() },
                        height = 38.dp,
                        fontSize = 12.5.sp,
                    )
                }
                if (NasAppStore.videoInputFormat == VideoInputFormat.MONO_2D) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        NasLabeledSlider(
                            label = "视差强度",
                            valueText = "$strengthPct%",
                            value = NasAppStore.stereoStrength,
                            valueRange = 0f..1f,
                            onValueChange = { NasAppStore.updateStereoStrength(it) },
                            accent = NasColors.stereoLight,
                            modifier = Modifier.weight(1f),
                        )
                        NasLabeledSlider(
                            label = "出屏汇聚",
                            valueText = "$convPct%",
                            value = convNorm,
                            valueRange = 0f..1f,
                            onValueChange = { NasAppStore.updateConvergence(it - 0.5f) },
                            accent = NasColors.accentLight,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        // Native ExoPlayer timeline scrubber + video title strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Glasses3DIcon(size = 15.dp, color = NasColors.stereoLight)
            Text(
                text = entry.name,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (entry.sizeText.isNotBlank()) {
                NasTechBadge(entry.sizeText, NasColors.accentLight)
            }
        }
        if (playback.durationMs > 0L) {
            var scrubbing by remember { mutableStateOf(false) }
            var scrubFrac by remember { mutableFloatStateOf(0f) }
            val dur = playback.durationMs.coerceAtLeast(1L)
            val pos = if (scrubbing) (scrubFrac * dur).toLong() else playback.positionMs
            val sliderVal = if (scrubbing) scrubFrac else (playback.positionMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = formatDurationMs(pos),
                    color = if (scrubbing) NasColors.accentLight else NasColors.text,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.End,
                    modifier = Modifier.width(56.dp),
                )
                NasSeekBar(
                    value = sliderVal,
                    bufferedFraction = playback.bufferedFraction,
                    onValueChange = { scrubbing = true; scrubFrac = it },
                    onValueChangeFinished = {
                        scrubbing = false
                        playback.seekTo((it * dur).toLong())
                    },
                    accent = Color.White,
                    height = 36.dp,
                    restingTrackDp = 6.dp,
                    draggingTrackDp = 10.dp,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = formatDurationMs(dur),
                    color = NasColors.muted,
                    fontSize = 12.5.sp,
                    modifier = Modifier.width(56.dp),
                )
            }
        }

        // Primary 2D/3D/Curved + Playback + VR/Cinema row
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            NasSegmentedBar(
                options = Display3DMode.entries,
                selected = NasAppStore.display3DMode,
                labelOf = {
                    when (it) {
                        Display3DMode.FLAT_2D -> "2D"
                        Display3DMode.STEREO_FLAT -> "3D"
                        Display3DMode.STEREO_CURVED -> "曲面"
                    }
                },
                onSelect = { NasAppStore.set3DMode(it) },
                height = 42.dp,
                itemMinWidth = 54.dp,
                fontSize = 13.sp,
                activeTint = if (NasAppStore.display3DMode == Display3DMode.FLAT_2D) Color.White else NasColors.stereo,
            )

            // 1-tap 左右 3D / 上下 3D toggle pills right on the primary bar
            val isSbs = NasAppStore.videoInputFormat == VideoInputFormat.NATIVE_SBS
            val isTb = NasAppStore.videoInputFormat == VideoInputFormat.NATIVE_TB
            NasTextPill(
                text = "左右3D",
                selected = isSbs,
                accent = NasColors.accentLight,
                onClick = {
                    val next = if (isSbs) VideoInputFormat.MONO_2D else VideoInputFormat.NATIVE_SBS
                    NasAppStore.updateVideoInputFormat(next)
                    NasAppStore.showToast(if (next == VideoInputFormat.NATIVE_SBS) "已切换原生左右 3D (SBS)" else "已切回实时 2D→3D")
                },
                height = 42.dp,
                minWidth = 66.dp,
                fontSize = 12.5.sp,
            )
            NasTextPill(
                text = "上下3D",
                selected = isTb,
                accent = NasColors.accentLight,
                onClick = {
                    val next = if (isTb) VideoInputFormat.MONO_2D else VideoInputFormat.NATIVE_TB
                    NasAppStore.updateVideoInputFormat(next)
                    NasAppStore.showToast(if (next == VideoInputFormat.NATIVE_TB) "已切换原生上下 3D (TB)" else "已切回实时 2D→3D")
                },
                height = 42.dp,
                minWidth = 66.dp,
                fontSize = 12.5.sp,
            )

            NasTextPill("−10s", onClick = { playback.seekBy(-10_000L) }, height = 42.dp, minWidth = 56.dp, fontSize = 12.5.sp)
            NasCircleButton(
                onClick = { playback.togglePlayPause() },
                size = 46.dp,
                hero = true,
            ) {
                PlayPauseIcon(playing = playback.isPlaying, size = 18.dp, color = Color(0xFF0A0D12))
            }
            NasTextPill("+10s", onClick = { playback.seekBy(10_000L) }, height = 42.dp, minWidth = 56.dp, fontSize = 12.5.sp)
            NasCircleButton(
                onClick = { playback.setMuted(!NasAppStore.videoMuted) },
                size = 42.dp,
                active = NasAppStore.videoMuted,
            ) {
                VolumeIcon(muted = NasAppStore.videoMuted, size = 17.dp, color = if (NasAppStore.videoMuted) NasColors.warn else Color.White)
            }

            NasTextPill(
                text = "3D 参数",
                selected = showTuneDrawer,
                accent = NasColors.stereo,
                onClick = onToggleTuneDrawer,
                height = 42.dp,
                fontSize = 13.sp,
            )

            NasTextPill(
                text = "VR 180°",
                accent = NasColors.hdrGold,
                onClick = { onPromoteToStage(VrProjectionMode.VR_180, VideoInputFormat.NATIVE_SBS) },
                height = 42.dp,
                fontSize = 12.5.sp,
            )

            NasTextPill(
                text = "VR 360°",
                accent = NasColors.hdrGold,
                onClick = { onPromoteToStage(VrProjectionMode.VR_360, VideoInputFormat.MONO_2D) },
                height = 42.dp,
                fontSize = 12.5.sp,
            )

            NasPrimaryButton(
                text = "沉浸影院",
                stereoAccent = true,
                onClick = { onPromoteToStage(VrProjectionMode.FLAT, NasAppStore.videoInputFormat) },
                height = 42.dp,
                minWidth = 94.dp,
                fontSize = 13.sp,
            )

            NasTextPill(
                text = "返回网页",
                onClick = onReturnToWeb,
                height = 42.dp,
                fontSize = 12.5.sp,
            )
        }
    }
}

@Composable
private fun WebMediaCaptureDrawer(
    videos: List<SniffedWebMedia>,
    images: List<SniffedWebMedia>,
    selectedTab: FileKind,
    onSelectTab: (FileKind) -> Unit,
    onRescan: () -> Unit,
    onClear: () -> Unit,
    onClose: () -> Unit,
    onLaunchMedia: (SniffedWebMedia, VrProjectionMode, VideoInputFormat, Boolean) -> Unit,
) {
    val activeList = if (selectedTab == FileKind.VIDEO) videos else images

    Column(
        modifier = Modifier
            .width(370.dp)
            .fillMaxHeight()
            .background(Color(0xF20D121B))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text("网页视频 / 大图嗅探", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text("B站播放视频时点顶部「开启实时 2D→3D」即可页内 3D", color = NasColors.muted, fontSize = 11.5.sp)
            }
            NasTextPill("收起", onClick = onClose, height = 36.dp, minWidth = 54.dp, fontSize = 12.5.sp)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NasSegmentedBar(
                options = listOf(FileKind.IMAGE, FileKind.VIDEO),
                selected = selectedTab,
                labelOf = { k -> if (k == FileKind.VIDEO) "视频流 (${videos.size})" else "高清大图 (${images.size})" },
                onSelect = onSelectTab,
                height = 40.dp,
                itemMinWidth = 96.dp,
                fontSize = 12.5.sp,
                activeTint = NasColors.stereo,
                modifier = Modifier.weight(1f),
            )
            NasTextPill("扫描", onClick = onRescan, height = 40.dp, minWidth = 52.dp, fontSize = 12.5.sp)
            NasTextPill("清空", onClick = onClear, height = 40.dp, minWidth = 52.dp, fontSize = 12.5.sp)
        }

        if (selectedTab == FileKind.IMAGE && images.size >= 2) {
            NasPrimaryButton(
                text = "整页 ${images.size} 张大图 · 3D 沉浸图集",
                stereoAccent = true,
                onClick = { onLaunchMedia(images.first(), VrProjectionMode.FLAT, VideoInputFormat.MONO_2D, false) },
                height = 42.dp,
                fontSize = 13.sp,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (activeList.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(16.dp),
                ) {
                    FileKindIcon(selectedTab, size = 40.dp)
                    Text(
                        text = if (selectedTab == FileKind.VIDEO) "暂未捕获到视频流" else "暂未捕获到网页高清大图",
                        color = NasColors.textSoft,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "提示：点开哔哩哔哩视频播放后，直接点击顶部紫色「开启实时 2D→3D」即可自动解析高清音画流并页内实时转 3D！",
                        color = NasColors.muted,
                        fontSize = 12.sp,
                    )
                    NasTextPill("重新扫描", selected = true, onClick = onRescan, height = 40.dp, fontSize = 13.sp)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(activeList, key = { it.url }) { item ->
                    WebCapturedMediaCard(item = item, onLaunch = onLaunchMedia)
                }
            }
        }
    }
}

@Composable
private fun WebCapturedMediaCard(
    item: SniffedWebMedia,
    onLaunch: (SniffedWebMedia, VrProjectionMode, VideoInputFormat, Boolean) -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    var thumb by remember(item.url) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(item.url) {
        if (item.kind == FileKind.IMAGE && thumb == null) {
            val bmp = CloudDriveRepository.fetchImageBitmap(
                url = item.url,
                headers = item.headers,
                maxDimension = 360,
                trustSelfSignedLan = NasAppStore.trustSelfSignedLan,
            ).getOrNull()
            if (bmp != null) thumb = bmp.asImageBitmap()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color(0x16FFFFFF), shape)
            .border(0.85.dp, Color(0x28FFFFFF), shape)
            .spatialHoverEffect(style = SpatialHoverStyle.Highlight)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(width = 72.dp, height = 50.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF0A0D13)),
                contentAlignment = Alignment.Center,
            ) {
                if (thumb != null) {
                    Image(
                        bitmap = thumb!!,
                        contentDescription = item.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    FileKindIcon(item.kind, size = 26.dp)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = item.title,
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (item.formatTag.isNotBlank()) NasTechBadge(item.formatTag, NasColors.accentLight)
                    if (item.width > 0 && item.height > 0) NasTechBadge("${item.width}×${item.height}", NasColors.textSoft)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            NasTextPill(
                text = if (item.kind == FileKind.IMAGE) "3D 看图" else "3D 影院",
                selected = true,
                accent = NasColors.stereo,
                onClick = { onLaunch(item, VrProjectionMode.FLAT, item.suggestedFormat, item.kind == FileKind.VIDEO) },
                height = 36.dp,
                fontSize = 12.sp,
            )
            NasTextPill(
                text = "VR 180°",
                accent = NasColors.accentLight,
                onClick = { onLaunch(item, VrProjectionMode.VR_180, VideoInputFormat.NATIVE_SBS, true) },
                height = 36.dp,
                fontSize = 12.sp,
            )
            NasTextPill(
                text = "VR 360°",
                accent = NasColors.hdrGold,
                onClick = { onLaunch(item, VrProjectionMode.VR_360, item.suggestedFormat, true) },
                height = 36.dp,
                fontSize = 12.sp,
            )
        }
    }
}
