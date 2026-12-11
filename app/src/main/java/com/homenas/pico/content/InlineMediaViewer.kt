package com.homenas.pico.content

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.homenas.pico.data.Display3DMode
import com.homenas.pico.data.FileKind
import com.homenas.pico.data.NasEntry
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
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.layout.zOffset
import com.pico.spatial.ui.graphics.SpatialHoverStyle
import kotlinx.coroutines.delay

/**
 * Full-window **Obsidian Glass** media viewer inside `NasMainWindow`.
 * Supports complete distraction-free UI hiding (`隐藏` -> tap video to restore),
 * forward-elevated frosted side `‹ / ›` eye-tracking paddles, and live pro spec badges.
 */
@Composable
fun InlineMediaViewer(
    entry: NasEntry,
    onOpenVolume3D: () -> Unit,
    onOpenCinemaStage: () -> Unit,
) {
    val isVideo = entry.kind == FileKind.VIDEO
    val presentation = NasAppStore.viewerPresentation
    val playback = remember(entry.path) { SpatialPlaybackHandle() }
    val hasPlaylist = NasAppStore.mediaPlaylist.size > 1

    LaunchedEffect(presentation, isVideo, NasAppStore.slideshowEnabled, entry.path) {
        if (presentation == ViewerPresentation.INLINE && !isVideo && NasAppStore.slideshowEnabled && hasPlaylist) {
            delay(NasAppStore.slideshowIntervalSec * 1000L)
            if (NasAppStore.slideshowEnabled && NasAppStore.viewerPresentation == ViewerPresentation.INLINE) {
                NasAppStore.nextMedia()
            }
        }
    }

    val hudHidden = presentation == ViewerPresentation.INLINE && NasAppStore.cinemaHudHidden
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(if (hudHidden) Color(0xFF020306) else NasColors.bgDeep)
            .padding(if (hudHidden) 0.dp else 18.dp),
        verticalArrangement = Arrangement.spacedBy(if (hudHidden) 0.dp else 12.dp),
    ) {
        if (!hudHidden) {
            InlineHeaderBar(
                entry = entry,
                isVideo = isVideo,
                hasPlaylist = hasPlaylist,
                presentation = presentation,
                playback = playback,
                onOpenVolume3D = onOpenVolume3D,
                onOpenCinemaStage = onOpenCinemaStage,
            )
        }

        // Main viewport with forward-elevated frosted side prev/next paddles
        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (presentation == ViewerPresentation.INLINE && hasPlaylist && !hudHidden) {
                SideNavPaddle(symbol = "‹", onClick = { NasAppStore.prevMedia() })
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(if (hudHidden) 0.dp else 22.dp))
                    .background(Color(0xFF04060A))
                    .let { if (hudHidden) it else it.border(0.75.dp, NasColors.line, RoundedCornerShape(22.dp)) },
                contentAlignment = Alignment.Center,
            ) {
                if (presentation != ViewerPresentation.INLINE) {
                    ExternalPresentationPlaceholder(
                        entry = entry,
                        presentation = presentation,
                        onOpenVolume3D = onOpenVolume3D,
                    )
                } else {
                    SpatialMediaScene(
                        entry = entry,
                        playback = playback,
                        maxWidthMeters = 0.90f,
                        maxHeightMeters = if (hudHidden) 0.56f else 0.45f,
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
                        depthDp = if (NasAppStore.display3DMode == Display3DMode.STEREO_CURVED) 84.dp else 36.dp,
                        modifier = Modifier.fillMaxSize(),
                    )

                    if (isVideo && playback.hasActiveSubtitle) {
                        SubtitleOverlay(
                            text = playback.activeSubtitleText,
                            bitmaps = playback.activeSubtitleBitmaps,
                            baseFontSp = 19f,
                            maxWidth = 840.dp,
                            maxBitmapHeight = 102.dp,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = if (hudHidden) 88.dp else 18.dp)
                                .zOffset { 16.dp.toPx() },
                        )
                    }

                    if (hudHidden) {
                        FloatingControlOrb(
                            onRestore = { NasAppStore.cinemaHudHidden = false },
                            size = 54.dp,
                            hintText = if (showWakeHint) "已隐藏操控台 · 点击悬浮球展开" else null,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 18.dp)
                                .zOffset { 22.dp.toPx() },
                        )
                    }

                    if (playback.isLoading || playback.isBuffering) {
                        Box(
                            modifier = Modifier
                                .zOffset { 14.dp.toPx() }
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color(0xCC0B0F17))
                                .border(0.75.dp, NasColors.glassRim, RoundedCornerShape(18.dp))
                                .padding(horizontal = 22.dp, vertical = 11.dp),
                        ) {
                            Text(
                                text = when {
                                    !isVideo -> "正在加载原图..."
                                    playback.isLoading -> "正在缓冲视频流..."
                                    else -> "缓冲中..."
                                },
                                color = NasColors.text,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }

                    playback.errorMessage?.let { err ->
                        Box(
                            modifier = Modifier
                                .zOffset { 14.dp.toPx() }
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color(0xE8170F14))
                                .border(1.dp, NasColors.danger.copy(alpha = 0.7f), RoundedCornerShape(18.dp))
                                .padding(horizontal = 24.dp, vertical = 14.dp),
                        ) {
                            Text(err, color = NasColors.danger, fontSize = 14.5.sp)
                        }
                    }
                }
            }

            if (presentation == ViewerPresentation.INLINE && hasPlaylist && !hudHidden) {
                SideNavPaddle(symbol = "›", onClick = { NasAppStore.nextMedia() })
            }
        }

        if (presentation == ViewerPresentation.INLINE && !hudHidden) {
            StereoControlBar(
                isVideo = isVideo,
                playback = if (isVideo) playback else null,
                allowCurved = true,
                showResetAngle = false,
                showPrevNext = true,
                showImageZoom = true,
                showSlideshow = true,
                onHideHud = { NasAppStore.hideViewerHud() },
                modifier = Modifier.fillMaxWidth().zOffset { 12.dp.toPx() },
            )
        }
    }
}

@Composable
private fun InlineHeaderBar(
    entry: NasEntry,
    isVideo: Boolean,
    hasPlaylist: Boolean,
    presentation: ViewerPresentation,
    playback: SpatialPlaybackHandle,
    onOpenVolume3D: () -> Unit,
    onOpenCinemaStage: () -> Unit,
) {
    val barShape = RoundedCornerShape(22.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .zOffset { 12.dp.toPx() }
            .clip(barShape)
            .background(NasColors.consoleGradient, barShape)
            .border(0.85.dp, NasColors.specularRimBrush, barShape)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NasTextPill(
            text = "‹ 返回",
            onClick = { NasAppStore.closeViewer() },
            height = 46.dp,
            minWidth = 84.dp,
            fontSize = 14.5.sp,
        )

        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = entry.name,
                color = NasColors.text,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val sub = buildList {
                if (hasPlaylist) add("${NasAppStore.currentMediaIndex + 1} / ${NasAppStore.mediaPlaylist.size}")
                entry.sizeText.takeIf { it.isNotBlank() }?.let { add(it) }
                if (!isVideo && NasAppStore.imageZoom > 1.01f) {
                    add(String.format("缩放 %.1f× · 拖拽画面平移", NasAppStore.imageZoom))
                }
            }.joinToString(" · ")
            if (sub.isNotBlank()) {
                Text(
                    text = sub,
                    color = NasColors.muted,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Crisp pro spec badges
        val resShort = compactResolutionBadge(playback.rawVideoWidth, playback.rawVideoHeight, playback.mediaResolutionText)
        if (resShort.isNotBlank()) NasTechBadge(resShort, NasColors.textSoft)
        if (isVideo && NasAppStore.activeHdrLabel.isNotBlank()) {
            val hdrShort = when {
                NasAppStore.activeHdrLabel.contains("Dolby Vision", true) -> "DV · HDR"
                NasAppStore.activeHdrLabel.contains("HDR10", true) -> "HDR10"
                NasAppStore.activeHdrLabel.contains("HLG", true) -> "HLG"
                else -> ""
            }
            if (hdrShort.isNotBlank()) NasTechBadge(hdrShort, NasColors.hdrGold)
        }
        NasTechBadge(
            text = NasAppStore.stereoStatusText,
            tint = if (NasAppStore.display3DMode != Display3DMode.FLAT_2D) NasColors.stereoLight else NasColors.muted,
        )

        NasTextPill(
            text = "3D 浮窗",
            onClick = onOpenVolume3D,
            selected = presentation == ViewerPresentation.VOLUME_3D,
            accent = NasColors.stereo,
            height = 46.dp,
            minWidth = 92.dp,
            fontSize = 14.sp,
        )

        NasPrimaryButton(
            text = if (NasAppStore.vrProjectionMode.isVr) "进入 VR 球幕" else "沉浸影院",
            onClick = onOpenCinemaStage,
            stereoAccent = true,
            height = 46.dp,
            minWidth = 114.dp,
            fontSize = 14.sp,
        )
    }
}

@Composable
private fun ExternalPresentationPlaceholder(
    entry: NasEntry,
    presentation: ViewerPresentation,
    onOpenVolume3D: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Glasses3DIcon(size = 48.dp, color = NasColors.stereoLight)
        Text(
            text = if (presentation == ViewerPresentation.STAGE_3D) "正在沉浸式影院中播放" else "正在独立 3D 浮窗中播放",
            color = NasColors.text,
            fontSize = 19.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(entry.name, color = NasColors.muted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NasPrimaryButton(
                text = "切回此窗口",
                onClick = { NasAppStore.switchPresentation(ViewerPresentation.INLINE) },
                height = 48.dp,
                fontSize = 14.5.sp,
            )
            if (presentation == ViewerPresentation.VOLUME_3D) {
                NasTextPill("聚焦 3D 浮窗", onClick = onOpenVolume3D, height = 48.dp, fontSize = 14.5.sp)
            }
            NasTextPill("返回文件列表", onClick = { NasAppStore.closeViewer() }, height = 48.dp, fontSize = 14.5.sp)
        }
    }
}

@Composable
private fun SideNavPaddle(symbol: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(26.dp)
    Box(
        modifier = Modifier
            .zOffset { 18.dp.toPx() }
            .width(66.dp)
            .height(176.dp)
            .clip(shape)
            .background(Color(0x14FFFFFF), shape)
            .border(0.75.dp, Color(0x22FFFFFF), shape)
            .spatialHoverEffect(style = SpatialHoverStyle.Highlight)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(symbol, color = NasColors.text, fontSize = 40.sp, fontWeight = FontWeight.Light)
    }
}
