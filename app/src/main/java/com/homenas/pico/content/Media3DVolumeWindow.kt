package com.homenas.pico.content

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.homenas.pico.NAS_MAIN_WINDOW
import com.homenas.pico.NAS_STAGE
import com.homenas.pico.NAS_VOLUME_DEPTH
import com.homenas.pico.NAS_VOLUME_WINDOW
import com.homenas.pico.data.FileKind
import com.homenas.pico.data.ViewerPresentation
import com.homenas.pico.spatial.SpatialMediaScene
import com.homenas.pico.spatial.SpatialPlaybackHandle
import com.homenas.pico.state.NasAppStore
import com.homenas.pico.ui.Glasses3DIcon
import com.homenas.pico.ui.theme.NasColors
import com.homenas.pico.ui.theme.NasPrimaryButton
import com.homenas.pico.ui.theme.NasTechBadge
import com.homenas.pico.ui.theme.NasTextPill
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.geometry.IntOffset3D
import com.pico.spatial.ui.foundation.geometry.NormalizedPoint3D
import com.pico.spatial.ui.foundation.window.Augment
import com.pico.spatial.ui.foundation.window.AugmentContentAlignment
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.OpenStageResult
import com.pico.spatial.ui.platform.containers.StageStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Shared-Space Volumetric (`Form.Volumetric`) 3D media window with Obsidian Glass chrome.
 * Supports 1-tap complete UI hiding (both top & bottom `Augment` windows vanish, leaving pure 3D media).
 */
@Composable
fun Media3DVolumeWindow() {
    val navigator = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val entry = NasAppStore.activeMedia

    DisposableEffect(Unit) {
        onDispose {
            NasAppStore.cinemaHudHidden = false
            if (NasAppStore.viewerPresentation == ViewerPresentation.VOLUME_3D) {
                NasAppStore.switchPresentation(ViewerPresentation.INLINE)
            }
        }
    }

    if (entry == null || NasAppStore.viewerPresentation != ViewerPresentation.VOLUME_3D) {
        val emptyShape = RoundedCornerShape(28.dp)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(emptyShape)
                .background(NasColors.consoleGradient, emptyShape)
                .border(1.dp, NasColors.specularRimBrush, emptyShape),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("当前没有在 3D 窗中播放的媒体", color = NasColors.textSoft, fontSize = 16.sp)
                NasTextPill(
                    text = "关闭窗口",
                    onClick = { navigator.closeWindowContainer(NAS_VOLUME_WINDOW) },
                    height = 48.dp,
                    minWidth = 116.dp,
                )
            }
        }
        return
    }

    val isVideo = entry.kind == FileKind.VIDEO
    val playback = remember(entry.path) { SpatialPlaybackHandle() }
    val hasPlaylist = NasAppStore.mediaPlaylist.size > 1

    LaunchedEffect(isVideo, NasAppStore.slideshowEnabled, entry.path) {
        if (!isVideo && NasAppStore.slideshowEnabled && hasPlaylist) {
            delay(NasAppStore.slideshowIntervalSec * 1000L)
            if (NasAppStore.slideshowEnabled && NasAppStore.viewerPresentation == ViewerPresentation.VOLUME_3D) {
                NasAppStore.nextMedia()
            }
        }
    }

    val hudHidden = NasAppStore.cinemaHudHidden
    var showWakeHint by remember { mutableStateOf(false) }
    LaunchedEffect(hudHidden) {
        if (hudHidden) {
            showWakeHint = true
            delay(1600L)
            showWakeHint = false
        } else {
            showWakeHint = false
        }
    }

    val defaultTopPx = with(density) { 46.dp.roundToPx() }
    val defaultBottomPx = with(density) { 144.dp.roundToPx() }
    val topGapPx = with(density) { 28.dp.roundToPx() }
    val bottomGapPx = with(density) { 96.dp.roundToPx() }

    var measuredTopBarPx by remember { mutableIntStateOf(0) }
    var measuredBottomBarPx by remember { mutableIntStateOf(0) }

    val safeTopInsetPx = if (hudHidden) 0 else (if (measuredTopBarPx > 0) measuredTopBarPx else defaultTopPx) + topGapPx
    val safeBottomInsetPx = if (hudHidden) 0 else (if (measuredBottomBarPx > 0) measuredBottomBarPx else defaultBottomPx) + bottomGapPx

    Box(Modifier.fillMaxSize()) {
        SpatialMediaScene(
            entry = entry,
            playback = playback,
            maxWidthMeters = 0.92f,
            maxHeightMeters = if (hudHidden) 0.58f else 0.45f,
            displayMode = NasAppStore.display3DMode,
            stereoStyle = NasAppStore.stereoStyle,
            stereoStrength = NasAppStore.stereoStrength,
            convergence = NasAppStore.convergence,
            swapEyes = NasAppStore.swapEyes,
            videoInputFormat = NasAppStore.videoInputFormat,
            vrProjectionMode = NasAppStore.vrProjectionMode,
            vrYawOffsetDeg = NasAppStore.vrYawOffsetDeg,
            vrPitchOffsetDeg = NasAppStore.vrPitchOffsetDeg,
            resetAngleNonce = NasAppStore.resetAngleNonce,
            decoderMode = NasAppStore.decoderMode,
            hdrMode = NasAppStore.hdrMode,
            spatialAudioMode = NasAppStore.spatialAudioMode,
            frameInterpMode = NasAppStore.frameInterpMode,
            dialogueBoost = NasAppStore.dialogueBoost,
            imageZoom = NasAppStore.imageZoom,
            imagePanX = NasAppStore.imagePanX,
            imagePanY = NasAppStore.imagePanY,
            onPanBy = { dx, dy -> NasAppStore.panBy(dx, dy) },
            onZoomMultiply = { f -> NasAppStore.zoomMultiply(f) },
            playbackSpeed = NasAppStore.playbackSpeed,
            playLoopMode = NasAppStore.playLoopMode,
            onMediaEnded = { NasAppStore.nextMedia() },
            // Tap video to hide controls; ONLY the bottom floating orb restores them!
            onSurfaceTap = {
                if (!NasAppStore.cinemaHudHidden) NasAppStore.hideViewerHud()
            },
            fullHitArea = false,
            depthDp = NAS_VOLUME_DEPTH,
            topInsetPx = safeTopInsetPx,
            bottomInsetPx = safeBottomInsetPx,
            modifier = Modifier.fillMaxSize(),
        )

        if (!hudHidden) {
            Augment(
                anchor = NormalizedPoint3D.TopFront,
                alignment = AugmentContentAlignment.TopCenter,
                offset = IntOffset3D(0, 0, 0),
                enableMaterialBackground = false,
            ) {
                val pillShape = RoundedCornerShape(22.dp)
                Row(
                    modifier = Modifier
                        .onSizeChanged { measuredTopBarPx = it.height }
                        .clip(pillShape)
                        .background(NasColors.consoleGradient, pillShape)
                        .border(0.85.dp, NasColors.specularRimBrush, pillShape)
                        .padding(horizontal = 18.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Glasses3DIcon(size = 16.dp, color = NasColors.stereoLight)
                    Text(
                        text = entry.name,
                        color = NasColors.text,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val resShort = compactResolutionBadge(playback.rawVideoWidth, playback.rawVideoHeight, playback.mediaResolutionText)
                    if (resShort.isNotBlank()) NasTechBadge(resShort, NasColors.textSoft)
                    if (isVideo && NasAppStore.activeSpatialAudioLabel.isNotBlank()) {
                        NasTechBadge(NasAppStore.activeSpatialAudioLabel, NasColors.accentLight)
                    }
                    NasTechBadge(
                        text = when {
                            playback.errorMessage != null -> playback.errorMessage!!
                            playback.isLoading -> "加载中"
                            playback.isSeeking -> "定位中"
                            playback.isBuffering -> "缓冲中"
                            else -> NasAppStore.stereoStatusText
                        },
                        tint = when {
                            playback.errorMessage != null -> NasColors.danger
                            playback.isSeeking -> NasColors.warn
                            else -> NasColors.stereoLight
                        },
                        filled = playback.errorMessage != null || playback.isSeeking,
                    )
                }
            }
        }

        Augment(
            anchor = NormalizedPoint3D.BottomFront,
            alignment = AugmentContentAlignment.BottomCenter,
            offset = IntOffset3D(0, 0, 0),
            enableMaterialBackground = false,
        ) {
            if (hudHidden) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (isVideo && playback.hasActiveSubtitle) {
                        SubtitleOverlay(
                            text = playback.activeSubtitleText,
                            bitmaps = playback.activeSubtitleBitmaps,
                            baseFontSp = 19f,
                            maxWidth = 860.dp,
                            maxBitmapHeight = 104.dp,
                        )
                    }
                    FloatingControlOrb(
                        onRestore = { NasAppStore.cinemaHudHidden = false },
                        size = 54.dp,
                        hintText = if (showWakeHint) "已隐藏窗口 · 点击悬浮球展开" else null,
                    )
                }
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (isVideo && playback.hasActiveSubtitle) {
                        SubtitleOverlay(
                            text = playback.activeSubtitleText,
                            bitmaps = playback.activeSubtitleBitmaps,
                            baseFontSp = 18f,
                            maxWidth = 840.dp,
                            maxBitmapHeight = 96.dp,
                        )
                    }
                    Box(Modifier.onSizeChanged { measuredBottomBarPx = it.height }) {
                        StereoControlBar(
                            isVideo = isVideo,
                            playback = if (isVideo) playback else null,
                            allowCurved = true,
                            showResetAngle = false,
                            showPrevNext = true,
                            showImageZoom = true,
                            showSlideshow = true,
                            onHideHud = { NasAppStore.hideViewerHud() },
                            modifier = Modifier.width(1120.dp),
                            extraTrailingActions = {
                                NasPrimaryButton(
                                    text = "沉浸影院",
                                    stereoAccent = true,
                                    height = 46.dp,
                                    minWidth = 104.dp,
                                    fontSize = 14.sp,
                                    onClick = {
                                        scope.launch {
                                            NasAppStore.cinemaHudHidden = false
                                            NasAppStore.switchPresentation(ViewerPresentation.STAGE_3D)
                                            val res = navigator.openStage(NAS_STAGE, style = StageStyle.Mixed)
                                            if (res == OpenStageResult.Allowed) {
                                                navigator.minimizeWindowContainer(NAS_MAIN_WINDOW)
                                                navigator.closeWindowContainer(NAS_VOLUME_WINDOW)
                                            } else {
                                                NasAppStore.switchPresentation(ViewerPresentation.VOLUME_3D)
                                                NasAppStore.showToast("无法打开沉浸影院 ($res)")
                                            }
                                        }
                                    },
                                )
                                NasTextPill(
                                    text = "收回",
                                    height = 46.dp,
                                    minWidth = 66.dp,
                                    fontSize = 13.5.sp,
                                    onClick = {
                                        NasAppStore.switchPresentation(ViewerPresentation.INLINE)
                                        navigator.closeWindowContainer(NAS_VOLUME_WINDOW)
                                    },
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}
