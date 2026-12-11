package com.homenas.pico.content

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.homenas.pico.NAS_MAIN_WINDOW
import com.homenas.pico.data.CinemaPreset
import com.homenas.pico.data.FileKind
import com.homenas.pico.data.NasEntry
import com.homenas.pico.data.ThumbnailCache
import com.homenas.pico.data.ViewerPresentation
import com.homenas.pico.spatial.SpatialMediaScene
import com.homenas.pico.spatial.SpatialPlaybackHandle
import com.homenas.pico.state.NasAppStore
import com.homenas.pico.ui.FileKindIcon
import com.homenas.pico.ui.Glasses3DIcon
import com.homenas.pico.ui.kindColor
import com.homenas.pico.ui.theme.NasColors
import com.homenas.pico.ui.theme.NasTechBadge
import com.homenas.pico.ui.theme.NasTextPill
import com.homenas.pico.ui.theme.NasTheme
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.graphics.SpatialHoverStyle
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

private const val CINEMA_DOCK_ID = "NasCinemaDock"
private const val CINEMA_ORB_ID = "NasCinemaOrb"
private const val CINEMA_SUBTITLE_ID = "NasCinemaSubtitle"

/**
 * Full-Space Mixed-Reality **Obsidian Glass** Home 3D Cinema Stage (`StageStyle.Mixed`).
 *
 * - Single seamless dark-glass console (title, hardware badges, inspector drawers, playlist &
 *   transport merged into one panel — ZERO bright passthrough slit!).
 * - 360° darkroom dome sorted behind 2D UI (`SortAsUIElementComponent(-100f)`) switching to pure
 *   opaque black at >=96% dimming.
 * - True zero-UI distraction-free **隐藏** mode: brief 1.6s fading hint, then `dock.enabled = false`
 *   leaving ONLY the giant 3D screen. Tap anywhere on the screen to summon back.
 */
@Composable
fun Cinema3DStage() {
    val navigator = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    val entry = NasAppStore.activeMedia

    DisposableEffect(Unit) {
        onDispose {
            NasAppStore.cinemaHudHidden = false
            NasAppStore.collapseAllDrawers()
            if (NasAppStore.viewerPresentation == ViewerPresentation.STAGE_3D) {
                NasAppStore.switchPresentation(ViewerPresentation.INLINE)
            }
            runCatching { navigator.restoreWindowContainer(NAS_MAIN_WINDOW) }
        }
    }

    if (entry == null) return

    val isVideo = entry.kind == FileKind.VIDEO
    val hasPlaylist = NasAppStore.mediaPlaylist.size > 1
    val playback = remember(entry.path) { SpatialPlaybackHandle() }

    LaunchedEffect(isVideo, NasAppStore.slideshowEnabled, entry.path) {
        if (!isVideo && NasAppStore.slideshowEnabled && hasPlaylist) {
            delay(NasAppStore.slideshowIntervalSec * 1000L)
            if (NasAppStore.slideshowEnabled && NasAppStore.viewerPresentation == ViewerPresentation.STAGE_3D) {
                NasAppStore.nextMedia()
            }
        }
    }

    val scale = NasAppStore.cinemaScale
    val distance = NasAppStore.cinemaDistance
    val heightOff = NasAppStore.cinemaHeightOffset
    val tiltDeg = NasAppStore.cinemaTiltDeg
    val isReclined = tiltDeg >= 24f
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

    val subtitleText = playback.activeSubtitleText
    val subtitleBitmaps = playback.activeSubtitleBitmaps
    val hasSubtitle = isVideo && (subtitleText.isNotBlank() || subtitleBitmaps.isNotEmpty())
    val toastText = NasAppStore.toastMessage
    var fittedHeightM by remember { mutableFloatStateOf(1.44f * scale) }

    val stageCenter = Vector3(0f, 1.54f + heightOff, -distance)
    val dockPos = if (isReclined) {
        Vector3(0f, 1.32f, -1.35f)
    } else {
        Vector3(0f, 0.84f, -1.48f)
    }
    val dockPitch = if (isReclined) 10f else -18f

    // Compact floating orb sits quietly below the giant screen when controls are hidden
    val orbPos = if (isReclined) {
        Vector3(0f, 1.20f, -1.36f)
    } else {
        Vector3(0f, 0.72f, -1.48f)
    }

    // Float subtitles cleanly along the lower band of the 3D screen (parallel to tilt, in front of curvature)
    val tiltRad = Math.toRadians(tiltDeg.toDouble())
    val cosT = cos(tiltRad).toFloat()
    val sinT = sin(tiltRad).toFloat()
    val subLocalY = -fittedHeightM * 0.37f
    val subLocalZ = 0.24f
    val subtitlePos = Vector3(
        0f,
        stageCenter.y + subLocalY * cosT - subLocalZ * sinT,
        stageCenter.z + subLocalY * sinT + subLocalZ * cosT,
    )

    SpatialMediaScene(
        entry = entry,
        playback = playback,
        maxWidthMeters = 2.50f * scale,
        maxHeightMeters = 1.44f * scale,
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
        // Tap video screen to HIDE the control dock; ONLY clicking the bottom floating orb restores it!
        onSurfaceTap = {
            if (!NasAppStore.cinemaHudHidden) {
                NasAppStore.hideViewerHud()
            }
        },
        fullHitArea = true,
        isStage = true,
        stageCenter = stageCenter,
        basePitchDeg = tiltDeg,
        stageDimming = NasAppStore.roomDimming,
        stageEnvironment = NasAppStore.cinemaEnvironment,
        dockAttachmentId = CINEMA_DOCK_ID,
        dockVisible = !hudHidden,
        dockPosition = dockPos,
        dockPitchDeg = dockPitch,
        orbAttachmentId = CINEMA_ORB_ID,
        orbVisible = hudHidden,
        orbPosition = orbPos,
        orbPitchDeg = dockPitch,
        subtitleAttachmentId = CINEMA_SUBTITLE_ID,
        subtitleVisible = hasSubtitle,
        subtitlePosition = subtitlePos,
        subtitlePitchDeg = tiltDeg,
        onFittedSizeChanged = { _, h -> fittedHeightM = h },
        attachments = {
            AttachmentPanel(id = CINEMA_SUBTITLE_ID) {
                NasTheme {
                    SubtitleOverlay(
                        text = subtitleText,
                        bitmaps = subtitleBitmaps,
                        baseFontSp = 28f,
                        maxWidth = 960.dp,
                        maxBitmapHeight = 148.dp,
                    )
                }
            }
            AttachmentPanel(id = CINEMA_ORB_ID) {
                NasTheme {
                    val hintMsg = toastText ?: if (showWakeHint) "已隐藏操控台 · 点击悬浮球展开" else null
                    FloatingControlOrb(
                        onRestore = { NasAppStore.cinemaHudHidden = false },
                        size = 58.dp,
                        hintText = hintMsg,
                    )
                }
            }
            AttachmentPanel(id = CINEMA_DOCK_ID) {
                NasTheme {
                    StereoControlBar(
                        isVideo = isVideo,
                        playback = if (isVideo) playback else null,
                        allowCurved = true,
                        showResetAngle = false,
                        showPrevNext = true,
                        showImageZoom = true,
                        showSlideshow = true,
                        showStageExtras = true,
                        showPlaylistToggle = true,
                        onHideHud = { NasAppStore.hideViewerHud() },
                        modifier = Modifier.width(1140.dp),
                        topDrawer = if (NasAppStore.showCinemaPlaylist && hasPlaylist) {
                            {
                                CinemaPlaylistDrawer(
                                    items = NasAppStore.mediaPlaylist,
                                    activeIndex = NasAppStore.currentMediaIndex,
                                    onSelect = { idx -> NasAppStore.jumpToMedia(idx) },
                                    onClose = { NasAppStore.showCinemaPlaylist = false },
                                )
                            }
                        } else null,
                        unifiedHeader = {
                            CinemaUnifiedHeader(
                                entry = entry,
                                isVideo = isVideo,
                                hasPlaylist = hasPlaylist,
                                playback = playback,
                                toastText = toastText,
                            )
                        },
                        extraTrailingActions = {
                            val isVr = NasAppStore.vrProjectionMode.isVr
                            val lying = if (isVr) {
                                NasAppStore.vrPitchOffsetDeg >= 24f
                            } else {
                                NasAppStore.cinemaPreset == CinemaPreset.LIE_DOWN && NasAppStore.cinemaTiltDeg >= 24f
                            }
                            NasTextPill(
                                text = if (lying) "坐姿" else "躺看",
                                selected = lying,
                                accent = NasColors.stereo,
                                height = 46.dp,
                                minWidth = 62.dp,
                                fontSize = 13.5.sp,
                                onClick = {
                                    if (isVr) {
                                        NasAppStore.updateVrPitchOffset(if (lying) 0f else 45f)
                                    } else {
                                        NasAppStore.applyCinemaPreset(
                                            if (lying) CinemaPreset.THEATER else CinemaPreset.LIE_DOWN
                                        )
                                    }
                                },
                            )
                            NasTextPill(
                                text = "退出",
                                height = 46.dp,
                                minWidth = 64.dp,
                                fontSize = 13.5.sp,
                                onClick = {
                                    scope.launch {
                                        NasAppStore.slideshowEnabled = false
                                        NasAppStore.cinemaHudHidden = false
                                        NasAppStore.switchPresentation(ViewerPresentation.INLINE)
                                        navigator.restoreWindowContainer(NAS_MAIN_WINDOW)
                                        navigator.closeStage()
                                    }
                                },
                            )
                        },
                    )
                }
            }
        },
    )
}

@Composable
private fun CinemaUnifiedHeader(
    entry: NasEntry,
    isVideo: Boolean,
    hasPlaylist: Boolean,
    playback: SpatialPlaybackHandle,
    toastText: String?,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Glasses3DIcon(size = 17.dp, color = NasColors.stereoLight)
        Text(
            text = entry.name,
            color = NasColors.text,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )

        if (toastText != null) {
            NasTechBadge(text = toastText, tint = NasColors.warn, filled = true)
        } else if (playback.errorMessage != null) {
            NasTechBadge(text = playback.errorMessage!!, tint = NasColors.danger, filled = true)
        } else {
            if (hasPlaylist) {
                NasTechBadge("${NasAppStore.currentMediaIndex + 1}/${NasAppStore.mediaPlaylist.size}", NasColors.muted)
            }
            val resShort = compactResolutionBadge(playback.rawVideoWidth, playback.rawVideoHeight, playback.mediaResolutionText)
            if (resShort.isNotBlank()) {
                NasTechBadge(resShort, NasColors.textSoft)
            }
            if (isVideo && NasAppStore.activeHdrLabel.isNotBlank()) {
                val hdrShort = when {
                    NasAppStore.activeHdrLabel.contains("Dolby Vision", true) -> "DV · HDR"
                    NasAppStore.activeHdrLabel.contains("HDR10", true) -> "HDR10"
                    NasAppStore.activeHdrLabel.contains("HLG", true) -> "HLG"
                    else -> ""
                }
                if (hdrShort.isNotBlank()) NasTechBadge(hdrShort, NasColors.hdrGold)
            }
            if (isVideo && NasAppStore.activeSpatialAudioLabel.isNotBlank()) {
                NasTechBadge(NasAppStore.activeSpatialAudioLabel, NasColors.accentLight)
            }
            if (NasAppStore.vrProjectionMode.isVr) {
                NasTechBadge(NasAppStore.vrProjectionMode.label, NasColors.hdrGold, filled = true)
            } else if (NasAppStore.cinemaEnvironment.isPhotoSky) {
                val tierTag = NasAppStore.activeSkyTierLabel.ifBlank { "360°" }
                val upgrading = tierTag.contains("加载") || tierTag.contains("→")
                val badgeTint = when {
                    upgrading -> NasColors.warn
                    tierTag.startsWith("16K") || tierTag.startsWith("12K") -> NasColors.hdrGold
                    else -> Color(NasAppStore.cinemaEnvironment.accentHex)
                }
                NasTechBadge("${NasAppStore.cinemaEnvironment.shortLabel} · $tierTag", badgeTint, filled = upgrading)
            }
            if (!isVideo && NasAppStore.imageZoom > 1.01f) {
                NasTechBadge(String.format("%.1f×", NasAppStore.imageZoom), NasColors.imageTint, filled = true)
            }
            val statusTxt = when {
                playback.isLoading -> "加载中"
                playback.isSeeking -> "定位中"
                playback.isBuffering -> "缓冲中"
                else -> NasAppStore.stereoStatusText
            }
            val statusTint = when {
                playback.isSeeking -> NasColors.warn
                playback.isLoading || playback.isBuffering -> NasColors.textSoft
                else -> NasColors.stereoLight
            }
            NasTechBadge(statusTxt, statusTint, filled = playback.isSeeking)
        }
    }
}

internal fun compactResolutionBadge(w: Int, h: Int, fallback: String): String = when {
    w >= 3800 || h >= 2100 -> "4K"
    w >= 2500 || h >= 1400 -> "2.5K"
    w >= 1900 || h >= 1060 -> "1080P"
    w >= 1260 || h >= 700 -> "720P"
    fallback.isNotBlank() -> fallback.substringBefore(" · ")
    else -> ""
}

@Composable
private fun CinemaPlaylistDrawer(
    items: List<NasEntry>,
    activeIndex: Int,
    onSelect: (Int) -> Unit,
    onClose: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(NasColors.drawerGradient, shape)
            .border(0.75.dp, Color(0x24FFFFFF), shape)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("片单", color = Color.White, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                Text("${activeIndex + 1} / ${items.size}", color = NasColors.muted, fontSize = 12.5.sp)
            }
            NasTextPill("完成", onClick = onClose, height = 36.dp, minWidth = 60.dp, fontSize = 13.sp)
        }
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(items, key = { _, e -> e.path }) { idx, item ->
                CinemaPlaylistCard(
                    entry = item,
                    selected = idx == activeIndex,
                    onClick = { onSelect(idx) },
                )
            }
        }
    }
}

@Composable
private fun CinemaPlaylistCard(
    entry: NasEntry,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val canThumb = ThumbnailCache.supportsThumbnail(entry)
    val key = ThumbnailCache.cacheKey(NasAppStore.api, entry, 240)
    var thumb by remember(key) {
        mutableStateOf<ImageBitmap?>(if (canThumb) ThumbnailCache.get(key) else null)
    }
    LaunchedEffect(key) {
        if (canThumb && thumb == null) {
            thumb = ThumbnailCache.getOrLoad(NasAppStore.api, entry, 240)
        }
    }

    val shape = RoundedCornerShape(14.dp)
    val tint = kindColor(entry.kind)
    Column(
        modifier = Modifier
            .width(164.dp)
            .clip(shape)
            .background(if (selected) Color(0x28FFFFFF) else Color(0x10FFFFFF), shape)
            .border(if (selected) 1.25.dp else 0.75.dp, if (selected) Color(0x88FFFFFF) else Color(0x1AFFFFFF), shape)
            .spatialHoverEffect(style = SpatialHoverStyle.Highlight)
            .clickable(onClick = onClick)
            .padding(7.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(86.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (thumb != null) Color(0xFF07090D) else tint.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) {
                Image(
                    bitmap = thumb!!,
                    contentDescription = entry.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                FileKindIcon(entry.kind, size = 34.dp)
            }
        }
        Text(
            text = entry.name,
            color = if (selected) Color.White else NasColors.textSoft,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}
