package com.homenas.pico.content

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.homenas.pico.data.CinemaEnvironment
import com.homenas.pico.data.CinemaPreset
import com.homenas.pico.data.DecoderMode
import com.homenas.pico.data.Display3DMode
import com.homenas.pico.data.FrameInterpMode
import com.homenas.pico.data.HdrMode
import com.homenas.pico.data.PLAYBACK_SPEEDS
import com.homenas.pico.data.PlayLoopMode
import com.homenas.pico.data.SpatialAudioModePref
import com.homenas.pico.data.StereoStyle
import com.homenas.pico.data.SubtitleSizePref
import com.homenas.pico.data.VideoInputFormat
import com.homenas.pico.data.VrProjectionMode
import com.homenas.pico.data.formatDurationMs
import com.homenas.pico.spatial.CinemaSkyboxHelper
import com.homenas.pico.spatial.SpatialPlaybackHandle
import com.homenas.pico.state.NasAppStore
import com.homenas.pico.ui.AudioWaveIcon
import com.homenas.pico.ui.CinemaScreenIcon
import com.homenas.pico.ui.EyeOffIcon
import com.homenas.pico.ui.PlayPauseIcon
import com.homenas.pico.ui.PlaylistIcon
import com.homenas.pico.ui.SkipTrackIcon
import com.homenas.pico.ui.SlidersIcon
import com.homenas.pico.ui.VolumeIcon
import com.homenas.pico.ui.theme.NasCircleButton
import com.homenas.pico.ui.theme.NasColors
import com.homenas.pico.ui.theme.NasLabeledSlider
import com.homenas.pico.ui.theme.NasPill
import com.homenas.pico.ui.theme.NasSeekBar
import com.homenas.pico.ui.theme.NasSegmentedBar
import com.homenas.pico.ui.theme.NasTechBadge
import com.homenas.pico.ui.theme.NasTextPill
import com.pico.spatial.ui.design.Text
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * **Obsidian Glass · Spatial Cinema Pro** unified control deck.
 *
 * Modularized into lean private composables so ART JIT compiles every function smoothly
 * without hitting bytecode limits. All advanced inspector sheets (`3D 参数` / `影音` / `影院` /
 * `片单`) are collapsed by default to keep the resting deck serene, uncluttered, and effortless
 * for eye-tracking + hand pinch.
 */
@Composable
fun StereoControlBar(
    isVideo: Boolean,
    playback: SpatialPlaybackHandle?,
    modifier: Modifier = Modifier,
    allowCurved: Boolean = true,
    showResetAngle: Boolean = false,
    showPrevNext: Boolean = false,
    showImageZoom: Boolean = true,
    showSlideshow: Boolean = false,
    showStageExtras: Boolean = false,
    showPlaylistToggle: Boolean = false,
    onHideHud: (() -> Unit)? = null,
    topDrawer: (@Composable () -> Unit)? = null,
    unifiedHeader: (@Composable () -> Unit)? = null,
    extraTrailingActions: (@Composable () -> Unit)? = null,
) {
    val consoleShape = RoundedCornerShape(28.dp)
    val stereoOn = NasAppStore.display3DMode != Display3DMode.FLAT_2D
    val hasPlaylist = NasAppStore.mediaPlaylist.size > 1

    Column(
        modifier = modifier
            .clip(consoleShape)
            .background(NasColors.consoleGradient, consoleShape)
            .border(1.dp, NasColors.specularRimBrush, consoleShape)
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Optional playlist drawer seated directly inside the unified dark console (zero bright gap!)
        if (topDrawer != null) {
            topDrawer()
        }

        // Optional collapsible pro inspector sheets (mutually exclusive, hidden by default)
        if (NasAppStore.showStereoTunePanel) {
            StereoInspectorDrawer(isVideo = isVideo, showResetAngle = showResetAngle)
        } else if (isVideo && NasAppStore.showMediaTechPanel) {
            MediaInspectorDrawer(playback = playback)
        } else if (showStageExtras && NasAppStore.showStageTunePanel) {
            StageInspectorDrawer()
        }

        // Optional unified title + hardware spec badge strip (used in Cinema3DStage)
        if (unifiedHeader != null) {
            unifiedHeader()
            Box(Modifier.fillMaxWidth().height(0.75.dp).background(NasColors.line))
        }

        // Full-width timeline bar (video) or sleek zoom bar (photo)
        if (isVideo && playback != null) {
            VideoTimelineRow(playback = playback)
        } else if (!isVideo && showImageZoom) {
            ImageZoomRow(showSlideshow = showSlideshow && hasPlaylist)
        }

        // Balanced symmetric Left · Center Hero · Right action row
        PrimaryActionDeck(
            isVideo = isVideo,
            playback = playback,
            allowCurved = allowCurved,
            stereoOn = stereoOn,
            showPrevNext = showPrevNext && hasPlaylist,
            showPlaylistToggle = showPlaylistToggle && hasPlaylist,
            showStageExtras = showStageExtras,
            showResetAngle = showResetAngle && !stereoOn && !showStageExtras,
            onHideHud = onHideHud,
            extraTrailingActions = extraTrailingActions,
        )
    }
}

@Composable
private fun VideoTimelineRow(playback: SpatialPlaybackHandle) {
    var isScrubbing by remember(playback) { mutableStateOf(false) }
    var scrubFrac by remember(playback) { mutableFloatStateOf(0f) }
    val hasDuration = playback.durationMs > 0L
    val duration = playback.durationMs.coerceAtLeast(1L)
    val displayPos = if (isScrubbing) (scrubFrac * duration).toLong() else playback.positionMs
    val sliderVal = if (isScrubbing) scrubFrac else (playback.positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = formatDurationMs(displayPos),
            color = when {
                isScrubbing -> NasColors.accentLight
                playback.isSeeking -> NasColors.warn
                else -> NasColors.text
            },
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.End,
            modifier = Modifier.width(62.dp),
            maxLines = 1,
        )
        NasSeekBar(
            value = sliderVal,
            bufferedFraction = playback.bufferedFraction,
            enabled = hasDuration,
            onValueChange = { f ->
                isScrubbing = true
                scrubFrac = f
            },
            onValueChangeFinished = { f ->
                isScrubbing = false
                scrubFrac = f
                if (hasDuration) playback.seekTo((f * duration).toLong())
            },
            accent = when {
                isScrubbing -> NasColors.accentLight
                playback.isSeeking -> NasColors.warn
                else -> Color.White
            },
            height = 46.dp,
            restingTrackDp = 7.dp,
            draggingTrackDp = 12.dp,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = if (hasDuration) formatDurationMs(playback.durationMs) else "--:--",
            color = NasColors.muted,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.width(62.dp),
            maxLines = 1,
        )
    }
}

@Composable
private fun ImageZoomRow(showSlideshow: Boolean) {
    val z = NasAppStore.imageZoom
    val zoomed = z > 1.01f
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        NasCircleButton(
            onClick = { NasAppStore.zoomBy(-0.40f) },
            enabled = zoomed,
            size = 42.dp,
        ) {
            Text("−", color = if (zoomed) Color.White else NasColors.muted, fontSize = 20.sp, fontWeight = FontWeight.Medium)
        }
        NasSeekBar(
            value = ((z - 1f) / 3f).coerceIn(0f, 1f),
            onValueChange = { f -> NasAppStore.setZoom(1f + f * 3f) },
            accent = Color.White,
            height = 42.dp,
            restingTrackDp = 6.dp,
            draggingTrackDp = 10.dp,
            modifier = Modifier.weight(1f),
        )
        NasCircleButton(
            onClick = { NasAppStore.zoomBy(0.40f) },
            enabled = z < 3.98f,
            size = 42.dp,
        ) {
            Text("+", color = if (z < 3.98f) Color.White else NasColors.muted, fontSize = 20.sp, fontWeight = FontWeight.Medium)
        }
        NasTextPill(
            text = String.format("%.1f×", z),
            selected = zoomed,
            onClick = { if (zoomed) NasAppStore.resetZoom() else NasAppStore.setZoom(2.0f) },
            height = 42.dp,
            minWidth = 66.dp,
            fontSize = 13.5.sp,
        )
        if (showSlideshow) {
            NasTextPill(
                text = if (NasAppStore.slideshowEnabled) "停止轮播" else "幻灯片",
                selected = NasAppStore.slideshowEnabled,
                accent = NasColors.ok,
                onClick = { NasAppStore.slideshowEnabled = !NasAppStore.slideshowEnabled },
                height = 42.dp,
                minWidth = 78.dp,
                fontSize = 13.5.sp,
            )
        }
    }
}

@Composable
private fun PrimaryActionDeck(
    isVideo: Boolean,
    playback: SpatialPlaybackHandle?,
    allowCurved: Boolean,
    stereoOn: Boolean,
    showPrevNext: Boolean,
    showPlaylistToggle: Boolean,
    showStageExtras: Boolean,
    showResetAngle: Boolean,
    onHideHud: (() -> Unit)?,
    extraTrailingActions: (@Composable () -> Unit)?,
) {
    val modes = if (allowCurved) {
        Display3DMode.entries
    } else {
        listOf(Display3DMode.FLAT_2D, Display3DMode.STEREO_FLAT)
    }
    val effectiveMode = if (!allowCurved && NasAppStore.display3DMode == Display3DMode.STEREO_CURVED) {
        Display3DMode.STEREO_FLAT
    } else {
        NasAppStore.display3DMode
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // LEFT: Clean 2D / 3D / 曲面 segmented capsule
        NasSegmentedBar(
            options = modes,
            selected = effectiveMode,
            labelOf = {
                when (it) {
                    Display3DMode.FLAT_2D -> "2D"
                    Display3DMode.STEREO_FLAT -> "3D"
                    Display3DMode.STEREO_CURVED -> "曲面"
                }
            },
            onSelect = { m ->
                NasAppStore.set3DMode(m)
            },
            height = 48.dp,
            itemMinWidth = 58.dp,
            fontSize = 14.sp,
            activeTint = if (effectiveMode == Display3DMode.FLAT_2D) Color.White else NasColors.stereo,
        )

        // Direct 1-tap 左右 3D (SBS) / 上下 3D (TB) pills when playing fullscreen cinema video!
        if (isVideo && showStageExtras) {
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
                height = 46.dp,
                minWidth = 68.dp,
                fontSize = 13.sp,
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
                height = 46.dp,
                minWidth = 68.dp,
                fontSize = 13.sp,
            )
        }

        Spacer(Modifier.width(4.dp))

        // CENTER: Hero playback / photo transport
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (showPrevNext) {
                NasCircleButton(
                    onClick = { NasAppStore.prevMedia() },
                    size = 46.dp,
                ) {
                    SkipTrackIcon(isNext = false, size = 18.dp, color = NasColors.text)
                }
            }
            if (isVideo && playback != null) {
                NasTextPill(
                    text = "−15s",
                    onClick = { playback.seekBy(-15_000L) },
                    height = 46.dp,
                    minWidth = 64.dp,
                    fontSize = 13.5.sp,
                )
                NasCircleButton(
                    onClick = { playback.togglePlayPause() },
                    size = 56.dp,
                    hero = true,
                ) {
                    PlayPauseIcon(playing = playback.isPlaying, size = 22.dp, color = Color(0xFF0A0D12))
                }
                NasTextPill(
                    text = "+15s",
                    onClick = { playback.seekBy(15_000L) },
                    height = 46.dp,
                    minWidth = 64.dp,
                    fontSize = 13.5.sp,
                )
            } else if (!isVideo && showPrevNext) {
                Text(
                    text = "${NasAppStore.currentMediaIndex + 1} / ${NasAppStore.mediaPlaylist.size}",
                    color = NasColors.textSoft,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
            }
            if (showPrevNext) {
                NasCircleButton(
                    onClick = { NasAppStore.nextMedia() },
                    size = 46.dp,
                ) {
                    SkipTrackIcon(isNext = true, size = 18.dp, color = NasColors.text)
                }
            }
        }

        // Subtle vertical divider
        Box(Modifier.width(1.dp).height(26.dp).background(NasColors.line))

        // RIGHT: Quiet pro inspectors & utility icons
        if (isVideo && playback != null) {
            NasCircleButton(
                onClick = { playback.setMuted(!NasAppStore.videoMuted) },
                size = 46.dp,
                active = NasAppStore.videoMuted,
            ) {
                VolumeIcon(
                    muted = NasAppStore.videoMuted,
                    size = 19.dp,
                    color = if (NasAppStore.videoMuted) NasColors.warn else NasColors.text,
                )
            }
        }

        run {
            val vrMode = NasAppStore.vrProjectionMode
            val fmt = NasAppStore.videoInputFormat
            val stereoBtnLabel = when {
                vrMode.isVr && fmt != VideoInputFormat.MONO_2D -> "${vrMode.shortLabel}·${fmt.shortLabel}"
                vrMode.isVr -> vrMode.label
                fmt != VideoInputFormat.MONO_2D -> fmt.shortLabel
                else -> "3D / VR"
            }
            val vrHighlighted = vrMode.isVr || fmt != VideoInputFormat.MONO_2D
            NasPill(
                onClick = { NasAppStore.toggleStereoTunePanel() },
                selected = NasAppStore.showStereoTunePanel || vrHighlighted,
                accent = if (vrMode.isVr) NasColors.hdrGold else NasColors.stereo,
                height = 46.dp,
                padding = PaddingValues(horizontal = 15.dp),
            ) {
                SlidersIcon(
                    size = 16.dp,
                    color = if (NasAppStore.showStereoTunePanel || vrHighlighted) Color.White else NasColors.stereoLight,
                )
                Text(
                    text = stereoBtnLabel,
                    color = if (NasAppStore.showStereoTunePanel || vrHighlighted) Color.White else NasColors.textSoft,
                    fontSize = 13.5.sp,
                    fontWeight = if (NasAppStore.showStereoTunePanel || vrHighlighted) FontWeight.SemiBold else FontWeight.Medium,
                )
            }
        }

        if (isVideo) {
            val spd = NasAppStore.playbackSpeed
            val spdTag = if (abs(spd - 1.0f) > 0.04f) " · ${String.format("%.2g×", spd)}" else ""
            NasPill(
                onClick = { NasAppStore.toggleMediaTechPanel() },
                selected = NasAppStore.showMediaTechPanel,
                accent = NasColors.accent,
                height = 46.dp,
                padding = PaddingValues(horizontal = 15.dp),
            ) {
                AudioWaveIcon(size = 16.dp, color = if (NasAppStore.showMediaTechPanel) Color.White else NasColors.accentLight)
                Text(
                    text = "影音$spdTag",
                    color = if (NasAppStore.showMediaTechPanel) Color.White else NasColors.textSoft,
                    fontSize = 13.5.sp,
                    fontWeight = if (NasAppStore.showMediaTechPanel) FontWeight.SemiBold else FontWeight.Medium,
                )
            }
        }

        if (showStageExtras) {
            val env = NasAppStore.cinemaEnvironment
            val stageLabel = if (env.isPhotoSky) "场景·${env.shortLabel}" else "影院"
            val envAccent = if (env.isPhotoSky) Color(env.accentHex) else NasColors.accent
            NasPill(
                onClick = { NasAppStore.toggleStageTunePanel() },
                selected = NasAppStore.showStageTunePanel,
                accent = envAccent,
                height = 46.dp,
                padding = PaddingValues(horizontal = 15.dp),
            ) {
                CinemaScreenIcon(size = 16.dp, color = if (env.isPhotoSky && !NasAppStore.showStageTunePanel) envAccent else Color.White)
                Text(
                    text = stageLabel,
                    color = if (NasAppStore.showStageTunePanel) Color.White else NasColors.textSoft,
                    fontSize = 13.5.sp,
                    fontWeight = if (NasAppStore.showStageTunePanel) FontWeight.SemiBold else FontWeight.Medium,
                )
            }
        }

        if (showPlaylistToggle) {
            NasCircleButton(
                onClick = { NasAppStore.toggleCinemaPlaylist() },
                size = 46.dp,
                active = NasAppStore.showCinemaPlaylist,
            ) {
                PlaylistIcon(size = 18.dp, color = Color.White)
            }
        }

        if (showResetAngle) {
            NasTextPill(
                text = "回正",
                onClick = {
                    NasAppStore.triggerResetAngle()
                    if (!isVideo && NasAppStore.imageZoom > 1.01f) NasAppStore.resetZoom()
                },
                height = 46.dp,
                minWidth = 60.dp,
                fontSize = 13.5.sp,
            )
        }

        if (onHideHud != null) {
            NasPill(
                onClick = onHideHud,
                height = 46.dp,
                padding = PaddingValues(horizontal = 14.dp),
            ) {
                EyeOffIcon(size = 16.dp, color = NasColors.textSoft)
                Text("隐藏", color = NasColors.textSoft, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            }
        }

        extraTrailingActions?.invoke()
    }
}

@Composable
private fun InspectorContainer(
    title: String,
    subtitle: String,
    onClose: () -> Unit,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(NasColors.drawerGradient, shape)
            .border(0.75.dp, Color(0x24FFFFFF), shape)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(title, color = Color.White, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                Text(subtitle, color = NasColors.muted, fontSize = 12.sp)
            }
            NasTextPill(
                text = "完成",
                onClick = onClose,
                height = 36.dp,
                minWidth = 60.dp,
                fontSize = 13.sp,
            )
        }
        Box(Modifier.fillMaxWidth().height(0.75.dp).background(NasColors.line))
        content()
    }
}

@Composable
private fun InspectorRailRow(
    label: String,
    content: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = label,
            color = NasColors.muted,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.width(68.dp),
            maxLines = 1,
        )
        content()
    }
}

@Composable
private fun StereoInspectorDrawer(isVideo: Boolean, showResetAngle: Boolean) {
    val isNative3D = NasAppStore.videoInputFormat != VideoInputFormat.MONO_2D
    val vrMode = NasAppStore.vrProjectionMode
    val stereoOn = NasAppStore.display3DMode != Display3DMode.FLAT_2D
    InspectorContainer(
        title = "3D 立体与 VR 全景模式",
        subtitle = "支持巨幕 / VR 180° / VR 360° 与 左右3D / 上下3D 无缝切换",
        onClose = { NasAppStore.showStereoTunePanel = false },
    ) {
        InspectorRailRow("放映模式") {
            NasSegmentedBar(
                options = VrProjectionMode.entries,
                selected = vrMode,
                labelOf = { it.label },
                onSelect = { proj -> NasAppStore.updateVrProjectionMode(proj) },
                height = 42.dp,
                itemMinWidth = 96.dp,
                fontSize = 13.sp,
                activeTint = NasColors.hdrGold,
            )
            if (vrMode.isVr) {
                NasTextPill(
                    text = "回正 VR 朝向",
                    onClick = { NasAppStore.resetVrOrientation() },
                    height = 42.dp,
                    fontSize = 13.sp,
                )
            }
        }

        InspectorRailRow("片源格式") {
            NasSegmentedBar(
                options = VideoInputFormat.entries,
                selected = NasAppStore.videoInputFormat,
                labelOf = { it.label },
                onSelect = { fmt -> NasAppStore.updateVideoInputFormat(fmt) },
                height = 42.dp,
                itemMinWidth = 94.dp,
                fontSize = 13.sp,
                activeTint = NasColors.accent,
            )
            NasTextPill(
                text = if (NasAppStore.swapEyes) "左右眼已反转" else "L / R 正常",
                selected = NasAppStore.swapEyes,
                accent = NasColors.warn,
                onClick = { NasAppStore.toggleSwapEyes() },
                height = 42.dp,
                fontSize = 13.sp,
            )
        }

        if (vrMode.isVr) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(28.dp),
            ) {
                NasLabeledSlider(
                    label = "水平朝向",
                    valueText = "${NasAppStore.vrYawOffsetDeg.roundToInt()}°",
                    value = NasAppStore.vrYawOffsetDeg,
                    valueRange = -180f..180f,
                    onValueChange = { NasAppStore.updateVrYawOffset(it) },
                    accent = NasColors.hdrGold,
                    modifier = Modifier.weight(1f),
                )
                NasLabeledSlider(
                    label = "VR 仰角/躺看",
                    valueText = "${NasAppStore.vrPitchOffsetDeg.roundToInt()}°",
                    value = NasAppStore.vrPitchOffsetDeg,
                    valueRange = -45f..75f,
                    onValueChange = { NasAppStore.updateVrPitchOffset(it) },
                    accent = NasColors.stereoLight,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (!isNative3D && stereoOn) {
            InspectorRailRow("2D→3D") {
                NasSegmentedBar(
                    options = StereoStyle.entries,
                    selected = NasAppStore.stereoStyle,
                    labelOf = { it.label },
                    onSelect = { NasAppStore.updateStereoStyle(it) },
                    height = 42.dp,
                    itemMinWidth = 82.dp,
                    fontSize = 13.sp,
                    activeTint = NasColors.stereo,
                )
                if (!NasAppStore.vrProjectionMode.isVr) {
                    NasTextPill(
                        text = if (NasAppStore.stereoSoftEdge) "柔边护眼" else "锐利边框",
                        selected = NasAppStore.stereoSoftEdge,
                        accent = NasColors.accentLight,
                        onClick = { NasAppStore.toggleStereoSoftEdge() },
                        height = 42.dp,
                        fontSize = 13.sp,
                    )
                }
                NasTextPill(
                    text = "重置 85%",
                    onClick = { NasAppStore.resetStereoDefaults() },
                    height = 42.dp,
                    fontSize = 13.sp,
                )
                if (showResetAngle) {
                    NasTextPill(
                        text = "回正视角",
                        onClick = {
                            NasAppStore.triggerResetAngle()
                            if (!isVideo && NasAppStore.imageZoom > 1.01f) NasAppStore.resetZoom()
                        },
                        height = 42.dp,
                        fontSize = 13.sp,
                    )
                }
            }

            val strengthPct = (NasAppStore.stereoStrength * 100f).roundToInt().coerceIn(0, 100)
            val convNorm = (NasAppStore.convergence + 0.5f).coerceIn(0f, 1f)
            val convPct = (convNorm * 100f).roundToInt().coerceIn(0, 100)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(28.dp),
            ) {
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

@Composable
private fun MediaInspectorDrawer(playback: SpatialPlaybackHandle?) {
    InspectorContainer(
        title = "影音引擎 · 杜比 / HDR",
        subtitle = "5.1 / 7.1 自动保留中置对白人声",
        onClose = { NasAppStore.showMediaTechPanel = false },
    ) {
        val tracks = NasAppStore.activeAudioTracks
        if (tracks.isNotEmpty()) {
            InspectorRailRow("音轨") {
                tracks.forEach { opt ->
                    NasTextPill(
                        text = opt.label,
                        selected = opt.selected,
                        accent = if (opt.selected) Color.White else NasColors.accent,
                        onClick = { playback?.selectAudioTrack(opt.groupIndex, opt.trackIndex) },
                        height = 42.dp,
                        fontSize = 13.sp,
                    )
                }
            }
        }

        val subTracks = NasAppStore.activeSubtitleTracks
        InspectorRailRow("字幕") {
            if (subTracks.isEmpty()) {
                Text(
                    text = "无内嵌或同目录外挂字幕（支持 PGS / SRT / ASS / VTT）",
                    color = NasColors.muted,
                    fontSize = 12.5.sp,
                )
            } else {
                val anySelected = subTracks.any { it.selected } && NasAppStore.subtitlesEnabled
                NasTextPill(
                    text = "关闭",
                    selected = !anySelected,
                    accent = NasColors.textSoft,
                    onClick = { playback?.disableSubtitles() },
                    height = 42.dp,
                    minWidth = 60.dp,
                    fontSize = 13.sp,
                )
                subTracks.forEach { opt ->
                    NasTextPill(
                        text = opt.label,
                        selected = opt.selected && NasAppStore.subtitlesEnabled,
                        accent = if (opt.isBitmap) NasColors.hdrGold else NasColors.stereoLight,
                        onClick = { playback?.selectSubtitleTrack(opt.groupIndex, opt.trackIndex) },
                        height = 42.dp,
                        fontSize = 13.sp,
                    )
                }
                if (anySelected) {
                    Spacer(Modifier.width(4.dp))
                    NasSegmentedBar(
                        options = SubtitleSizePref.entries,
                        selected = NasAppStore.subtitleSize,
                        labelOf = { "字·${it.label}" },
                        onSelect = { NasAppStore.updateSubtitleSize(it) },
                        height = 40.dp,
                        itemMinWidth = 56.dp,
                        fontSize = 12.sp,
                    )
                }
            }
        }

        InspectorRailRow("声场混音") {
            NasSegmentedBar(
                options = SpatialAudioModePref.entries,
                selected = NasAppStore.spatialAudioMode,
                labelOf = { it.label },
                onSelect = { NasAppStore.updateSpatialAudioMode(it) },
                height = 42.dp,
                itemMinWidth = 78.dp,
                fontSize = 13.sp,
                activeTint = NasColors.accent,
            )
            NasTextPill(
                text = if (NasAppStore.dialogueBoost) "人声增强 · 开" else "人声增强",
                selected = NasAppStore.dialogueBoost,
                accent = NasColors.hdrGold,
                onClick = { NasAppStore.toggleDialogueBoost() },
                height = 42.dp,
                fontSize = 13.sp,
            )
        }

        InspectorRailRow("画质解码") {
            NasSegmentedBar(
                options = DecoderMode.entries,
                selected = NasAppStore.decoderMode,
                labelOf = { it.shortLabel },
                onSelect = { NasAppStore.updateDecoderMode(it) },
                height = 42.dp,
                itemMinWidth = 58.dp,
                fontSize = 13.sp,
            )
            NasSegmentedBar(
                options = HdrMode.entries,
                selected = NasAppStore.hdrMode,
                labelOf = { it.shortLabel },
                onSelect = { NasAppStore.updateHdrMode(it) },
                height = 42.dp,
                itemMinWidth = 68.dp,
                fontSize = 13.sp,
                activeTint = NasColors.hdrGold,
            )
            NasSegmentedBar(
                options = FrameInterpMode.entries,
                selected = NasAppStore.frameInterpMode,
                labelOf = { it.shortLabel },
                onSelect = { NasAppStore.updateFrameInterpMode(it) },
                height = 42.dp,
                itemMinWidth = 62.dp,
                fontSize = 13.sp,
                activeTint = NasColors.ok,
            )
        }

        InspectorRailRow("播放倍速") {
            NasSegmentedBar(
                options = PLAYBACK_SPEEDS,
                selected = PLAYBACK_SPEEDS.minByOrNull { abs(it - NasAppStore.playbackSpeed) } ?: 1.0f,
                labelOf = { s -> if (abs(s - s.roundToInt()) < 0.01f) "${s.roundToInt()}.0×" else String.format("%.2g×", s) },
                onSelect = { NasAppStore.updatePlaybackSpeed(it) },
                height = 40.dp,
                itemMinWidth = 56.dp,
                fontSize = 12.5.sp,
            )
            NasSegmentedBar(
                options = PlayLoopMode.entries,
                selected = NasAppStore.playLoopMode,
                labelOf = { it.label },
                onSelect = { NasAppStore.updatePlayLoopMode(it) },
                height = 40.dp,
                itemMinWidth = 74.dp,
                fontSize = 12.5.sp,
            )
        }

        // Pro hardware signal readout strip
        val badges = buildList {
            NasAppStore.activeVideoDecoderName.takeIf { it.isNotBlank() }?.let { add(it to NasColors.textSoft) }
            NasAppStore.activeHdrLabel.takeIf { it.isNotBlank() }?.let { add(it to NasColors.hdrGold) }
            NasAppStore.activeAudioDecoderName.takeIf { it.isNotBlank() }?.let { add(it to NasColors.textSoft) }
            NasAppStore.activeSpatialAudioLabel.takeIf { it.isNotBlank() }?.let { add(it to NasColors.accentLight) }
            NasAppStore.activeSubtitleLabel.takeIf { it.isNotBlank() }?.let { add(it to NasColors.muted) }
        }
        if (badges.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("SIGNAL", color = NasColors.muted.copy(alpha = 0.72f), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                badges.forEach { (txt, tint) ->
                    NasTechBadge(text = txt, tint = tint)
                }
            }
        }
    }
}

@Composable
private fun StageInspectorDrawer() {
    val activeEnv = NasAppStore.cinemaEnvironment
    InspectorContainer(
        title = "影院空间 · ${activeEnv.label}",
        subtitle = activeEnv.desc,
        onClose = { NasAppStore.showStageTunePanel = false },
    ) {
        InspectorRailRow("沉浸场景") {
            CinemaEnvironment.entries.forEach { env ->
                CinemaEnvironmentCard(
                    env = env,
                    selected = env == activeEnv,
                    onClick = { NasAppStore.updateCinemaEnvironment(env) },
                )
            }
        }

        if (activeEnv.isPhotoSky) {
            val ctx = LocalContext.current
            val fovOn = NasAppStore.foveatedSkyEnabled
            val eyeGranted = NasAppStore.eyeTrackingGranted
            val eyeSupported = NasAppStore.eyeTrackingSupported
            InspectorRailRow("显存优化") {
                NasTextPill(
                    text = if (fovOn) "注视点流式 · 省显存" else "全静态 16K/8K",
                    selected = fovOn,
                    accent = NasColors.hdrGold,
                    onClick = { NasAppStore.updateFoveatedSkyEnabled(!fovOn) },
                    height = 38.dp,
                    fontSize = 12.5.sp,
                )
                if (fovOn) {
                    val eyeLabel = when {
                        eyeGranted && eyeSupported -> "眼动追踪 · 已启用"
                        !eyeSupported -> "头追回退 · 生效中"
                        else -> "授权眼动追踪（当前头追）"
                    }
                    NasTextPill(
                        text = eyeLabel,
                        selected = eyeGranted && eyeSupported,
                        accent = NasColors.stereoLight,
                        onClick = {
                            if (!eyeGranted && eyeSupported) {
                                val act = ctx.findHostActivity()
                                if (act != null) {
                                    runCatching {
                                        act.requestPermissions(
                                            arrayOf(CinemaSkyboxHelper.EYE_TRACKING_PERMISSION),
                                            1002,
                                        )
                                    }
                                    NasAppStore.eyeTrackingPermNonce++
                                } else {
                                    NasAppStore.showToast("请在系统权限设置中授予眼动追踪权限")
                                }
                            } else if (eyeGranted && eyeSupported) {
                                NasAppStore.showToast("已结合 PICO 眼动追踪动态加载 16K 局部视野")
                            } else {
                                NasAppStore.showToast("当前使用头戴朝向追踪，已节省约 75% 场景显存")
                            }
                        },
                        height = 38.dp,
                        fontSize = 12.5.sp,
                    )
                }
                NasTechBadge(
                    text = if (fovOn) "约 56–80 MB" else "约 288 MB",
                    tint = if (fovOn) NasColors.hdrGold else NasColors.muted,
                )
            }
        }

        InspectorRailRow("观影姿态") {
            NasSegmentedBar(
                options = CinemaPreset.entries,
                selected = NasAppStore.cinemaPreset,
                labelOf = { it.label },
                onSelect = { NasAppStore.applyCinemaPreset(it) },
                height = 42.dp,
                itemMinWidth = 86.dp,
                fontSize = 13.sp,
                activeTint = NasColors.accent,
            )
            NasTextPill(
                text = "恢复预设",
                onClick = { NasAppStore.applyCinemaPreset(NasAppStore.cinemaPreset) },
                height = 42.dp,
                fontSize = 13.sp,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            NasLabeledSlider(
                label = "巨幕尺寸",
                valueText = "${(NasAppStore.cinemaScale * 100).roundToInt()}%",
                value = NasAppStore.cinemaScale,
                valueRange = 0.6f..1.70f,
                onValueChange = { NasAppStore.updateCinemaScale(it) },
                modifier = Modifier.weight(1f),
            )
            NasLabeledSlider(
                label = "观看距离",
                valueText = String.format("%.1fm", NasAppStore.cinemaDistance),
                value = NasAppStore.cinemaDistance,
                valueRange = 1.4f..4.5f,
                onValueChange = { NasAppStore.updateCinemaDistance(it) },
                modifier = Modifier.weight(1f),
            )
            val dimPct = (NasAppStore.roomDimming * 100).roundToInt()
            val isPhoto = activeEnv.isPhotoSky
            NasLabeledSlider(
                label = if (isPhoto) "场景暗度" else "环境暗场",
                valueText = when {
                    isPhoto && dimPct <= 10 -> "原景"
                    isPhoto && dimPct >= 88 -> "夜景"
                    !isPhoto && (activeEnv == CinemaEnvironment.DARKROOM || dimPct >= 96) -> "纯黑"
                    else -> "$dimPct%"
                },
                value = if (activeEnv == CinemaEnvironment.DARKROOM) 1f else NasAppStore.roomDimming,
                valueRange = 0f..1.0f,
                onValueChange = { v ->
                    if (activeEnv == CinemaEnvironment.DARKROOM && v < 0.95f) {
                        NasAppStore.updateCinemaEnvironment(CinemaEnvironment.PASSTHROUGH)
                    }
                    NasAppStore.updateRoomDimming(v)
                },
                accent = if (isPhoto) Color(activeEnv.accentHex) else NasColors.accentLight,
                modifier = Modifier.weight(1f),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            val hSign = if (NasAppStore.cinemaHeightOffset >= 0f) "+" else ""
            NasLabeledSlider(
                label = "屏幕高度",
                valueText = String.format("%s%.2fm", hSign, NasAppStore.cinemaHeightOffset),
                value = NasAppStore.cinemaHeightOffset,
                valueRange = -0.50f..1.15f,
                onValueChange = { NasAppStore.updateCinemaHeightOffset(it) },
                modifier = Modifier.weight(1f),
            )
            NasLabeledSlider(
                label = "俯仰角度",
                valueText = "${NasAppStore.cinemaTiltDeg.roundToInt()}°",
                value = NasAppStore.cinemaTiltDeg,
                valueRange = -15f..55f,
                onValueChange = { NasAppStore.updateCinemaTiltDeg(it) },
                accent = NasColors.stereoLight,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}
