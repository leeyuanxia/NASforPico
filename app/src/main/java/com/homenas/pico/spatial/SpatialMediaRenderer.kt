package com.homenas.pico.spatial

import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Rect
import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.MergingMediaSource
import com.homenas.pico.data.CinemaEnvironment
import com.homenas.pico.data.CloudDriveRepository
import com.homenas.pico.data.DecoderMode
import com.homenas.pico.data.Display3DMode
import com.homenas.pico.data.EntryOrigin
import com.homenas.pico.data.FileKind
import com.homenas.pico.data.FrameInterpMode
import com.homenas.pico.data.HdrMode
import com.homenas.pico.data.LocalFileRepository
import com.homenas.pico.data.NasEntry
import com.homenas.pico.data.PlayLoopMode
import com.homenas.pico.data.SpatialAudioModePref
import com.homenas.pico.data.StereoStyle
import com.homenas.pico.data.VideoBookmark
import com.homenas.pico.data.VideoInputFormat
import com.homenas.pico.data.VrProjectionMode
import com.homenas.pico.state.NasAppStore
import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.InteractableComponent
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.SortAsUIElementComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.VideoComponent
import com.pico.spatial.core.ecs.ViewCoordinateSpace
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.ecs.resource.SurfaceRenderTexture
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.ecs.resource.VideoMaterial
import com.pico.spatial.core.ecs.video.DisplayMode
import com.pico.spatial.core.ecs.video.VideoDimensionMode
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.core.platform.SpatialBuild
import com.pico.spatial.tracking.DataProvider
import com.pico.spatial.tracking.eye.EyeTrackingProvider
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import com.pico.spatial.ui.foundation.content.AttachmentPanelBuilder
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialPointerEvent
import com.pico.spatial.ui.foundation.layout.depth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

private const val TAG = "NasSpatialMedia"
private val ASS_STYLE_TAG_REGEX = Regex("\\{\\\\[^}]*\\}")

/** Single bitmap subtitle cue (HDMV Blu-ray PGS / VobSub / DVB) decoded by Media3. */
@Stable
data class SubtitleBitmapCue(
    val bitmap: ImageBitmap,
    val line: Float,
    val position: Float,
    val size: Float,
    val bitmapHeight: Float,
)

@Stable
class SpatialPlaybackHandle {
    var isLoading by mutableStateOf(true)
    var isBuffering by mutableStateOf(false)
    var isSeeking by mutableStateOf(false)
    var isPlaying by mutableStateOf(false)
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)
    var bufferedFraction by mutableFloatStateOf(0f)
    var videoAspect by mutableFloatStateOf(16f / 9f)
    var rawVideoWidth by mutableIntStateOf(0)
    var rawVideoHeight by mutableIntStateOf(0)
    var errorMessage by mutableStateOf<String?>(null)
    var mediaResolutionText by mutableStateOf("")
    var activeSubtitleText by mutableStateOf("")
    var activeSubtitleBitmaps by mutableStateOf<List<SubtitleBitmapCue>>(emptyList())
    val hasActiveSubtitle: Boolean
        get() = activeSubtitleText.isNotBlank() || activeSubtitleBitmaps.isNotEmpty()
    var audioChannelCount by mutableIntStateOf(0)

    internal var exoPlayer: ExoPlayer? = null
    internal var spatialAudioBridge: NasSpatialAudioBridge? = null
    internal var stereoPipelineRef: StereoSurfacePipeline? = null
    internal var desiredSpeed: Float = 1.0f
    internal var pendingSeekTargetMs: Long = -1L
    internal var pendingSeekStartedNs: Long = 0L
    internal var stallAnchorMs: Long = -1L
    internal var stallAnchorNs: Long = 0L
    internal var lastTrackSwitchNs: Long = 0L
    internal var autoRecoverAttempts: Int = 0
    internal var ioAutoRetries: Int = 0
    internal var preferredAudioGroup: Int = -1
    internal var preferredAudioTrack: Int = -1
    internal var preferredSubtitleGroup: Int = -1
    internal var preferredSubtitleTrack: Int = -1
    internal var preferredSubtitleDisabled: Boolean? = null
    internal var boundMediaPath: String = ""
    internal var onRequestEngineReload: (() -> Unit)? = null

    internal fun hydrateBookmarkIfUnset(path: String) {
        boundMediaPath = path
        val bm = NasAppStore.getVideoBookmark(path) ?: return
        if (preferredAudioGroup < 0 && bm.audioGroup >= 0 && bm.audioTrack >= 0) {
            preferredAudioGroup = bm.audioGroup
            preferredAudioTrack = bm.audioTrack
        }
        if (preferredSubtitleDisabled == null && preferredSubtitleGroup < 0) {
            if (bm.subtitleDisabled == true) {
                preferredSubtitleDisabled = true
            } else if (bm.subtitleGroup >= 0 && bm.subtitleTrack >= 0) {
                preferredSubtitleGroup = bm.subtitleGroup
                preferredSubtitleTrack = bm.subtitleTrack
                preferredSubtitleDisabled = false
            }
        }
    }

    internal fun persistBookmark(overridePosMs: Long? = null) {
        val path = boundMediaPath
        if (path.isBlank()) return
        val pos = (overridePosMs ?: exoPlayer?.currentPosition ?: positionMs).coerceAtLeast(0L)
        val dur = (exoPlayer?.duration?.takeIf { it != C.TIME_UNSET && it > 0L } ?: durationMs).coerceAtLeast(0L)
        NasAppStore.saveVideoBookmark(
            path,
            VideoBookmark(
                positionMs = pos,
                durationMs = dur,
                audioGroup = preferredAudioGroup,
                audioTrack = preferredAudioTrack,
                subtitleGroup = preferredSubtitleGroup,
                subtitleTrack = preferredSubtitleTrack,
                subtitleDisabled = preferredSubtitleDisabled,
                inputFormat = NasAppStore.videoInputFormat,
                vrProjection = NasAppStore.vrProjectionMode,
            ),
        )
    }

    fun updateAspectForFormat(format: VideoInputFormat) {
        val vw = rawVideoWidth
        val vh = rawVideoHeight
        if (vw <= 0 || vh <= 0) return
        val rawAspect = vw.toFloat() / vh.toFloat()
        videoAspect = when (format) {
            VideoInputFormat.NATIVE_SBS -> if (rawAspect > 2.4f) rawAspect * 0.5f else rawAspect
            VideoInputFormat.NATIVE_TB -> if (rawAspect < 1.2f) rawAspect * 2f else rawAspect
            VideoInputFormat.MONO_2D -> rawAspect
        }
    }

    fun togglePlayPause() {
        val p = exoPlayer ?: return
        runCatching {
            val cur = p.currentPosition.coerceAtLeast(0L)
            val nowNs = System.nanoTime()
            val appearsStalled = p.playWhenReady &&
                p.playbackState == Player.STATE_READY &&
                stallAnchorMs >= 0L &&
                abs(cur - stallAnchorMs) < 400L &&
                (nowNs - stallAnchorNs) > 2_500_000_000L

            if (appearsStalled) {
                if (autoRecoverAttempts >= 1 && onRequestEngineReload != null) {
                    Log.w(TAG, "Playback stayed stalled at ${cur}ms; rebuilding ExoPlayer cleanly")
                    NasAppStore.resumePositionMs = cur
                    NasAppStore.videoWantPlaying = true
                    onRequestEngineReload?.invoke()
                } else {
                    autoRecoverAttempts++
                    Log.w(TAG, "Playback appeared stalled at ${cur}ms on play/pause tap; nudging resync")
                    resyncInPlace(p, cur + 350L, keepPlaying = true)
                }
            } else if (p.playWhenReady) {
                p.playWhenReady = false
                isPlaying = false
                NasAppStore.videoWantPlaying = false
                positionMs = cur
                NasAppStore.resumePositionMs = cur
                persistBookmark(cur)
                stereoPipelineRef?.setPlaybackActive(false)
            } else {
                if (p.playbackState == Player.STATE_IDLE) {
                    p.prepare()
                }
                if (p.playbackState == Player.STATE_ENDED) {
                    p.seekTo(0L)
                }
                p.playbackParameters = PlaybackParameters(desiredSpeed)
                p.playWhenReady = true
                isPlaying = true
                NasAppStore.videoWantPlaying = true
                stallAnchorMs = cur
                stallAnchorNs = nowNs
            }
        }
    }

    internal fun resyncInPlace(p: ExoPlayer, targetMs: Long, keepPlaying: Boolean) {
        val clamped = if (durationMs > 0L) targetMs.coerceIn(0L, durationMs) else targetMs.coerceAtLeast(0L)
        pendingSeekTargetMs = clamped
        pendingSeekStartedNs = System.nanoTime()
        isSeeking = true
        positionMs = clamped
        NasAppStore.resumePositionMs = clamped
        stallAnchorMs = clamped
        stallAnchorNs = System.nanoTime()
        stereoPipelineRef?.resetTemporal()
        if (p.playbackState == Player.STATE_IDLE) p.prepare()
        p.seekTo(clamped)
        p.playWhenReady = keepPlaying
        isPlaying = keepPlaying
    }

    fun seekTo(targetMs: Long) {
        val p = exoPlayer ?: return
        val maxPos = if (durationMs > 0L) durationMs else targetMs.coerceAtLeast(0L)
        val clamped = targetMs.coerceIn(0L, maxPos)
        runCatching {
            pendingSeekTargetMs = clamped
            pendingSeekStartedNs = System.nanoTime()
            isSeeking = true
            positionMs = clamped
            NasAppStore.resumePositionMs = clamped
            persistBookmark(clamped)
            stereoPipelineRef?.resetTemporal()
            p.seekTo(clamped)
            Log.i(TAG, "ExoPlayer seekTo targetMs=$clamped / durationMs=$durationMs")
        }.onFailure {
            pendingSeekTargetMs = -1L
            isSeeking = false
        }
    }

    fun clearPendingSeek(actualPosMs: Long? = null) {
        pendingSeekTargetMs = -1L
        isSeeking = false
        if (actualPosMs != null && actualPosMs >= 0L) {
            positionMs = actualPosMs
            NasAppStore.resumePositionMs = actualPosMs
        }
    }

    fun isSeekPending(): Boolean {
        if (pendingSeekTargetMs < 0L) return false
        val elapsedMs = (System.nanoTime() - pendingSeekStartedNs) / 1_000_000L
        // Generous 12s ceiling for HTTP 206 jumps across 80+ GB 4K remux files over Wi-Fi
        if (elapsedMs > 12_000L) {
            pendingSeekTargetMs = -1L
            isSeeking = false
            return false
        }
        return true
    }

    fun seekBy(deltaMs: Long) {
        seekTo(positionMs + deltaMs)
    }

    fun setMuted(muted: Boolean) {
        NasAppStore.updateVideoMuted(muted)
        runCatching { exoPlayer?.volume = if (muted) 0f else 1f }
    }

    /**
     * Switches embedded audio track with duplicate/rapid-pinch debounce (400 ms) and clean
     * ~250 ms keyframe resync. Because [DolbyDownmixAudioProcessor] normalizes 5.1/7.1/2.0 -> 2.0,
     * ExoPlayer reuses the same `AudioTrack` across switches without `AudioFlinger` lockups!
     */
    @OptIn(UnstableApi::class)
    fun selectAudioTrack(groupIndex: Int, trackIndex: Int) {
        val p = exoPlayer ?: return
        val group = p.currentTracks.groups.getOrNull(groupIndex) ?: return
        if (group.type != C.TRACK_TYPE_AUDIO || trackIndex !in 0 until group.length) return
        val nowNs = System.nanoTime()
        // Ignore rapid accidental double-pinch from eye tracking
        if (nowNs - lastTrackSwitchNs < 400_000_000L) return
        // Ignore re-selecting the already active track unless playback is stuck
        val curPos = p.currentPosition.coerceAtLeast(0L)
        val stuck = p.playWhenReady && stallAnchorMs >= 0L && abs(curPos - stallAnchorMs) < 350L &&
            (nowNs - stallAnchorNs) > 2_500_000_000L
        if (group.isTrackSelected(trackIndex) && !stuck) return

        lastTrackSwitchNs = nowNs
        runCatching {
            val wantPlay = p.playWhenReady
            val override = TrackSelectionOverride(group.mediaTrackGroup, listOf(trackIndex))
            p.trackSelectionParameters = p.trackSelectionParameters
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .addOverride(override)
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .build()
            preferredAudioGroup = groupIndex
            preferredAudioTrack = trackIndex
            autoRecoverAttempts = 0
            persistBookmark(curPos)
            resyncInPlace(p, curPos, keepPlaying = wantPlay)
            Log.i(TAG, "Selected audio track group=$groupIndex track=$trackIndex resync@${curPos}ms (wantPlay=$wantPlay)")
        }
    }

    /** Switches embedded or external subtitle track seamlessly without touching the audio pipeline. */
    @OptIn(UnstableApi::class)
    fun selectSubtitleTrack(groupIndex: Int, trackIndex: Int) {
        val p = exoPlayer ?: return
        val group = p.currentTracks.groups.getOrNull(groupIndex) ?: return
        if (group.type != C.TRACK_TYPE_TEXT || trackIndex !in 0 until group.length) return
        runCatching {
            val override = TrackSelectionOverride(group.mediaTrackGroup, listOf(trackIndex))
            p.trackSelectionParameters = p.trackSelectionParameters
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .addOverride(override)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .build()
            preferredSubtitleGroup = groupIndex
            preferredSubtitleTrack = trackIndex
            preferredSubtitleDisabled = false
            activeSubtitleText = ""
            activeSubtitleBitmaps = emptyList()
            NasAppStore.updateSubtitlesEnabled(true)
            persistBookmark()
            Log.i(TAG, "Selected subtitle track group=$groupIndex track=$trackIndex")
        }
    }

    /** Turns off subtitle display without interrupting playback. */
    @OptIn(UnstableApi::class)
    fun disableSubtitles() {
        val p = exoPlayer
        runCatching {
            if (p != null) {
                p.trackSelectionParameters = p.trackSelectionParameters
                    .buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
            }
            preferredSubtitleGroup = -1
            preferredSubtitleTrack = -1
            preferredSubtitleDisabled = true
            activeSubtitleText = ""
            activeSubtitleBitmaps = emptyList()
            NasAppStore.updateSubtitlesEnabled(false)
            persistBookmark()
            Log.i(TAG, "Disabled subtitles")
        }
    }

    internal fun applySpeed(speed: Float) {
        desiredSpeed = speed.coerceIn(0.5f, 2.5f)
        val p = exoPlayer ?: return
        runCatching {
            if (abs(p.playbackParameters.speed - desiredSpeed) > 0.02f) {
                p.playbackParameters = PlaybackParameters(desiredSpeed)
            }
        }
    }
}

/**
 * Computes fitted `(widthMeters, heightMeters)` inside `(maxW, maxH)` preserving aspect ratio.
 */
fun fitMeters(aspect: Float, maxW: Float, maxH: Float): Pair<Float, Float> {
    val safeAspect = aspect.coerceIn(0.25f, 4.5f)
    return if (maxW / maxH > safeAspect) {
        (maxH * safeAspect) to maxH
    } else {
        maxW to (maxW / safeAspect)
    }
}

private class ActivePipelineHolder(
    val pipelineKey: String,
    val mediaEntity: Entity,
    val surfaceRenderTexture: SurfaceRenderTexture,
    val outputSurface: Surface?,
    val stereoPipeline: StereoSurfacePipeline?,
    val videoMaterial: VideoMaterial,
    var videoComponent: VideoComponent,
    val usingDirectFallback: Boolean,
    var boundVrProjection: VrProjectionMode = VrProjectionMode.FLAT,
) {
    fun dispose() {
        runCatching { stereoPipeline?.close() }
        runCatching { outputSurface?.release() }
        runCatching { surfaceRenderTexture.close() }
        runCatching { videoMaterial.close() }
        runCatching { if (mediaEntity.valid) mediaEntity.destroy() }
    }
}

/**
 * Native PICO Spatial ECS stereoscopic renderer for BOTH **videos** (powered by Media3 ExoPlayer +
 * Jellyfin FFmpeg Dolby Audio + PICO [SpatialAudioTrackExtension]) and **images** using pure
 * on-device GPU binocular parallax ([StereoSurfacePipeline] -> `SurfaceRenderTexture` ->
 * `VideoMaterial.SIDE_BY_SIDE`).
 *
 * Key engineering invariants:
 * - Zero-restart GPU switching for `2D->3D / Native SBS / Native TB`, HDR mode, MEMC 60/72Hz,
 *   spatial audio mode, audio tracks, and dialogue boost.
 * - Switching Hardware <-> Software video decoder preserves exact playback timestamp seamlessly.
 * - Single persistent [SpatialView] & `hostEntity` across next/prev switches.
 * - `backingEntity` uses [SortAsUIElementComponent] (`distanceBias = -100f`) + opaque pure-black
 *   material at `stageDimming >= 0.96f` so NO passthrough camera bleeds through UI gaps!
 * - `dockVisible = false` completely disables the Stage `AttachmentPanel` entity (`enabled = false`)
 *   for 100% distraction-free video-only viewing; tapping anywhere on the screen brings it back.
 */
@OptIn(UnstableApi::class)
@Composable
fun SpatialMediaScene(
    entry: NasEntry,
    playback: SpatialPlaybackHandle,
    maxWidthMeters: Float,
    maxHeightMeters: Float,
    displayMode: Display3DMode,
    stereoStyle: StereoStyle,
    stereoStrength: Float,
    convergence: Float,
    swapEyes: Boolean,
    videoInputFormat: VideoInputFormat,
    resetAngleNonce: Int,
    modifier: Modifier = Modifier,
    softEdgeEnabled: Boolean = NasAppStore.stereoSoftEdge,
    vrProjectionMode: VrProjectionMode = NasAppStore.vrProjectionMode,
    vrYawOffsetDeg: Float = NasAppStore.vrYawOffsetDeg,
    vrPitchOffsetDeg: Float = NasAppStore.vrPitchOffsetDeg,
    decoderMode: DecoderMode = NasAppStore.decoderMode,
    hdrMode: HdrMode = NasAppStore.hdrMode,
    spatialAudioMode: SpatialAudioModePref = NasAppStore.spatialAudioMode,
    frameInterpMode: FrameInterpMode = NasAppStore.frameInterpMode,
    dialogueBoost: Boolean = NasAppStore.dialogueBoost,
    depthDp: Dp = 0.dp,
    topInsetPx: Int = 0,
    bottomInsetPx: Int = 0,
    imageZoom: Float = 1.0f,
    imagePanX: Float = 0f,
    imagePanY: Float = 0f,
    onPanBy: ((dx: Float, dy: Float) -> Unit)? = null,
    onZoomMultiply: ((factor: Float) -> Unit)? = null,
    playbackSpeed: Float = 1.0f,
    playLoopMode: PlayLoopMode = PlayLoopMode.LIST_NEXT,
    onMediaEnded: (() -> Unit)? = null,
    onSurfaceTap: (() -> Unit)? = null,
    fullHitArea: Boolean = false,
    enablePointerInteraction: Boolean = true,
    isStage: Boolean = false,
    stageCenter: Vector3 = Vector3(0f, 1.56f, -2.55f),
    basePitchDeg: Float = 0f,
    stageDimming: Float = 0f,
    stageEnvironment: CinemaEnvironment = CinemaEnvironment.DARKROOM,
    dockAttachmentId: String? = null,
    dockVisible: Boolean = true,
    dockPosition: Vector3 = Vector3(0f, 0.88f, -1.42f),
    dockPitchDeg: Float = -18f,
    orbAttachmentId: String? = null,
    orbVisible: Boolean = false,
    orbPosition: Vector3 = Vector3(0f, 0.72f, -1.48f),
    orbPitchDeg: Float = -18f,
    subtitleAttachmentId: String? = null,
    subtitleVisible: Boolean = false,
    subtitlePosition: Vector3 = Vector3(0f, 1.02f, -2.30f),
    subtitlePitchDeg: Float = 0f,
    onFittedSizeChanged: ((widthM: Float, heightM: Float) -> Unit)? = null,
    attachments: (AttachmentPanelBuilder.() -> Unit)? = null,
) {
    if (!SpatialBuild.isSpatialPlatform()) {
        Box(modifier.fillMaxSize().background(Color(0xFF0A0D12)))
        return
    }

    val context = LocalContext.current
    val isVideo = entry.kind == FileKind.VIDEO
    val activeVrInStage = isStage && vrProjectionMode.isVr
    // Pipeline key separates Video vs Image and VR Dome (3840x1920) vs Flat/Curved Cinema (3840x1080).
    // Switching 2D->3D / Native SBS / Native TB and VR 180° <-> VR 360° runs in-place with ZERO restart!
    val pipelineKey = "${if (isVideo) "VID" else "IMG"}_${if (activeVrInStage) "VR" else "FLAT"}"

    val latestIsVideo by rememberUpdatedState(isVideo)
    val latestZoom by rememberUpdatedState(imageZoom)
    val latestOnPanBy by rememberUpdatedState(onPanBy)
    val latestOnZoomMultiply by rememberUpdatedState(onZoomMultiply)
    val latestOnSurfaceTap by rememberUpdatedState(onSurfaceTap)
    val latestLoopMode by rememberUpdatedState(playLoopMode)
    val latestOnMediaEnded by rememberUpdatedState(onMediaEnded)
    val latestSpeed by rememberUpdatedState(playbackSpeed)
    val latestVideoInputFormat by rememberUpdatedState(videoInputFormat)
    val latestHdrMode by rememberUpdatedState(hdrMode)
    val latestFrameInterpMode by rememberUpdatedState(frameInterpMode)
    val latestSpatialAudioMode by rememberUpdatedState(spatialAudioMode)
    val latestDialogueBoost by rememberUpdatedState(dialogueBoost)
    val latestOnFittedSizeChanged by rememberUpdatedState(onFittedSizeChanged)

    // Persistent scene-level entities & dynamic mesh live for the lifetime of this SpatialView
    val hostEntity = remember { Entity() }
    val hitEntity = remember { Entity() }
    val skyEntity = remember(isStage) { if (isStage) Entity() else null }
    val skyFrontEntity = remember(isStage) { if (isStage) Entity() else null }
    val backingEntity = remember(isStage) { if (isStage) Entity() else null }
    val floorEntity = remember(isStage) { if (isStage) Entity() else null }
    var dockEntityRef by remember { mutableStateOf<Entity?>(null) }
    var orbEntityRef by remember { mutableStateOf<Entity?>(null) }
    var subtitleEntityRef by remember { mutableStateOf<Entity?>(null) }

    // 96×48 world-fixed inverted 360°×180° dome (r = 18 m for ultra-low head-translation parallax)
    // + seamless carved-out 16K front 180°×112.5° patch. Rendered via VideoMaterial + SurfaceRenderTexture
    // (same BufferQueue/UBWC path as our 4K movie screen — zero vkutils DMABUFHEAPS rainbow glare!).
    val skyMeshes = remember(isStage) {
        if (isStage) CinemaDomeMeshes(radiusMeters = CinemaSkyboxHelper.DEFAULT_DOME_RADIUS_M) else null
    }
    val vrDomeMeshes = remember(isStage) {
        if (isStage) VrDomeMeshes(radiusMeters = 8.0f) else null
    }
    var activeBaseSkySlot by remember(isStage) { mutableStateOf<SkySurfaceSlot?>(null) }
    var activeFrontSkySlot by remember(isStage) { mutableStateOf<SkySurfaceSlot?>(null) }
    var activeFoveatedMesh by remember(isStage) { mutableStateOf<MeshResource?>(null) }
    var activeFoveatedSpec by remember(isStage) { mutableStateOf<SkyPatchSpec?>(null) }
    val pendingRetireSkySlots = remember(isStage) { mutableListOf<SkySurfaceSlot>() }
    val pendingRetireSkyMeshes = remember(isStage) { mutableListOf<MeshResource>() }
    val stageDisposed = remember(isStage) { AtomicBoolean(false) }
    var usingCutoutDome by remember(isStage) { mutableStateOf(false) }
    var usingFoveatedPatch by remember(isStage) { mutableStateOf(false) }
    var loadedSkyAsset by remember(isStage) { mutableStateOf<String?>(null) }
    var skySlotGen by remember(isStage) { mutableIntStateOf(0) }
    val foveatedSkyEnabled = NasAppStore.foveatedSkyEnabled
    val eyePermNonce = NasAppStore.eyeTrackingPermNonce
    val latestStageDimming by rememberUpdatedState(stageDimming)
    val latestVideoPlaying by rememberUpdatedState(playback.isPlaying)

    // PICO OS 6.3 tracking providers for dynamic world-fixed foveated 16K skybox streaming.
    // EyeTrackingProvider requires runtime permission `com.picovr.permission.EYE_TRACKING`;
    // HMDTrackingProvider requires zero permission and serves as an automatic seamless fallback.
    val hmdTracker = remember(isStage) {
        if (isStage) runCatching { HMDTrackingProvider() }.getOrNull() else null
    }
    val eyeTracker = remember(isStage) {
        if (isStage) runCatching { EyeTrackingProvider() }.getOrNull() else null
    }
    var eyeTrackerStarted by remember(isStage) { mutableStateOf(false) }
    val skyLifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(isStage, skyLifecycleOwner) {
        if (!isStage) return@DisposableEffect onDispose {}
        val obs = LifecycleEventObserver { _, ev ->
            if (ev == Lifecycle.Event.ON_RESUME) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    CinemaSkyboxHelper.EYE_TRACKING_PERMISSION,
                ) == PackageManager.PERMISSION_GRANTED
                if (granted != NasAppStore.eyeTrackingGranted) {
                    NasAppStore.eyeTrackingGranted = granted
                    NasAppStore.eyeTrackingPermNonce++
                }
            }
        }
        skyLifecycleOwner.lifecycle.addObserver(obs)
        onDispose { skyLifecycleOwner.lifecycle.removeObserver(obs) }
    }

    // Transparent dimming dome (0%..95%) + pure OPAQUE theater black dome (96%..100%)
    val backdropMat = remember(isStage) {
        if (isStage) {
            UnlitMaterial.create(BlendingMode.TRANSPARENT).apply {
                toGlobal()
                setBaseColor(Color4(0.008f, 0.011f, 0.018f, 1f))
                setOpacity(stageDimming.coerceIn(0f, 0.96f))
                setApplyToneMapping(false)
                setCullingMode(MaterialCullingMode.NONE)
                setDepthWrite(false)
            }
        } else null
    }
    val backdropOpaqueMat = remember(isStage) {
        if (isStage) {
            UnlitMaterial.create(BlendingMode.OPAQUE).apply {
                toGlobal()
                setBaseColor(Color4(0.004f, 0.006f, 0.010f, 1f))
                setApplyToneMapping(false)
                setCullingMode(MaterialCullingMode.NONE)
                setDepthWrite(true)
            }
        } else null
    }
    val backdropMesh = remember(isStage) {
        if (isStage) MeshResource.createSphere(12.0f).apply { toGlobal() } else null
    }
    var usingOpaqueBackdrop by remember(isStage) { mutableStateOf(stageDimming >= 0.96f) }

    val floorMat = remember(isStage) {
        if (isStage) {
            UnlitMaterial.create(BlendingMode.TRANSPARENT).apply {
                toGlobal()
                setBaseColor(Color4(0.06f, 0.09f, 0.17f, 1f))
                setOpacity((stageDimming * 0.16f).coerceIn(0f, 0.16f))
                setApplyToneMapping(false)
                setCullingMode(MaterialCullingMode.NONE)
                setDepthWrite(false)
            }
        } else null
    }
    val floorMesh = remember(isStage) {
        if (isStage) MeshResource.createPlane(4.8f, 4.8f, 1.8f).apply { toGlobal() } else null
    }

    val meshController = remember {
        DepthMeshController(
            cols = 48,
            rows = 4,
            flipV = true, // VideoMaterial external SurfaceTexture uses OpenGL bottom-up V
            initialWidthMeters = maxWidthMeters * 0.85f,
            initialHeightMeters = maxHeightMeters * 0.85f,
            maxHalfExtentMeters = if (isStage) 5.0f else 2.2f,
        )
    }
    val hitShape = remember {
        ShapeResource.createBox(Vector3(1f, 1f, 0.014f)).apply { toGlobal() }
    }
    val hitPhysics = remember { PhysicsMaterialResource().apply { toGlobal() } }

    var spatialAttached by remember { mutableStateOf(false) }

    val wantSkyTracking = isStage && spatialAttached && !activeVrInStage && stageEnvironment.isPhotoSky && foveatedSkyEnabled
    DisposableEffect(wantSkyTracking, hmdTracker) {
        if (wantSkyTracking && hmdTracker != null) {
            runCatching { hmdTracker.start() }
                .onFailure { Log.w(TAG, "HMDTrackingProvider.start() failed: ${it.message}") }
        }
        onDispose {
            if (wantSkyTracking && hmdTracker != null) {
                runCatching { hmdTracker.stop() }
            }
        }
    }

    DisposableEffect(wantSkyTracking, eyeTracker, eyePermNonce) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            CinemaSkyboxHelper.EYE_TRACKING_PERMISSION,
        ) == PackageManager.PERMISSION_GRANTED
        NasAppStore.eyeTrackingGranted = granted
        var started = false
        if (wantSkyTracking && eyeTracker != null && granted) {
            runCatching {
                val support = eyeTracker.supportState
                val unsupported = support == DataProvider.SupportState.DEVICE_NOT_SUPPORTED
                NasAppStore.eyeTrackingSupported = !unsupported
                if (!unsupported) {
                    eyeTracker.start()
                    started = true
                    Log.i("NasCinemaSky", "EyeTrackingProvider started (support=$support)")
                }
            }.onFailure {
                Log.w("NasCinemaSky", "EyeTrackingProvider.start() failed: ${it.message}")
            }
        }
        eyeTrackerStarted = started
        onDispose {
            eyeTrackerStarted = false
            if (started && eyeTracker != null) {
                runCatching { eyeTracker.stop() }
            }
        }
    }

    var activePipeline by remember { mutableStateOf<ActivePipelineHolder?>(null) }
    var pipelineGen by remember { mutableIntStateOf(0) }
    var engineReloadNonce by remember { mutableIntStateOf(0) }
    var rawHdrTransfer by remember { mutableIntStateOf(StereoSurfacePipeline.TRANSFER_SDR) }

    var viewSizePx by remember { mutableStateOf(IntSize.Zero) }
    var measuredWidthM by remember { mutableFloatStateOf(maxWidthMeters) }
    var measuredHeightM by remember { mutableFloatStateOf(maxHeightMeters) }
    var measuredCenterY by remember { mutableFloatStateOf(0f) }

    DisposableEffect(Unit) {
        DepthMeshSystemHost.retainSystem()
        onDispose {
            stageDisposed.set(true)
            activePipeline?.dispose()
            activePipeline = null
            playback.stereoPipelineRef = null
            runCatching { if (hitEntity.valid) hitEntity.destroy() }
            runCatching { if (floorEntity != null && floorEntity.valid) floorEntity.destroy() }
            runCatching { if (backingEntity != null && backingEntity.valid) backingEntity.destroy() }
            runCatching { if (skyFrontEntity != null && skyFrontEntity.valid) skyFrontEntity.destroy() }
            runCatching { if (skyEntity != null && skyEntity.valid) skyEntity.destroy() }
            runCatching { if (hostEntity.valid) hostEntity.destroy() }
            runCatching { activeFrontSkySlot?.close() }
            activeFrontSkySlot = null
            runCatching { activeBaseSkySlot?.close() }
            activeBaseSkySlot = null
            runCatching { activeFoveatedMesh?.close() }
            activeFoveatedMesh = null
            activeFoveatedSpec = null
            synchronized(pendingRetireSkySlots) {
                pendingRetireSkySlots.forEach { runCatching { it.close() } }
                pendingRetireSkySlots.clear()
            }
            synchronized(pendingRetireSkyMeshes) {
                pendingRetireSkyMeshes.forEach { runCatching { it.close() } }
                pendingRetireSkyMeshes.clear()
            }
            runCatching { skyMeshes?.close() }
            runCatching { vrDomeMeshes?.close() }
            runCatching { floorMat?.close() }
            runCatching { floorMesh?.close() }
            runCatching { backdropMat?.close() }
            runCatching { backdropOpaqueMat?.close() }
            runCatching { backdropMesh?.close() }
            runCatching { hitShape.close() }
            runCatching { hitPhysics.close() }
            meshController.close()
            DepthMeshSystemHost.releaseSystem()
        }
    }

    @Suppress("UNUSED_EXPRESSION")
    resetAngleNonce

    val stereoActive = displayMode != Display3DMode.FLAT_2D
    val targetMaxW = if (isStage) maxWidthMeters else measuredWidthM
    val targetMaxH = if (isStage) maxHeightMeters else measuredHeightM
    val (fitW, fitH) = fitMeters(playback.videoAspect, targetMaxW, targetMaxH)
    val effectiveCurvature = when (displayMode) {
        Display3DMode.STEREO_CURVED -> if (isStage) 0.72f else 0.40f
        else -> 0f
    }

    LaunchedEffect(fitW, fitH, effectiveCurvature) {
        meshController.setParameters(
            widthMeters = fitW,
            heightMeters = fitH,
            strengthMeters = 0f,
            curvature = effectiveCurvature,
        )
        latestOnFittedSizeChanged?.invoke(fitW, fitH)
    }

    // Progressive 360° panorama loader + Dynamic Foveated 16K Patch streamer:
    // - Foveated mode (default, saves ~72–81% VRAM: 56–80 MB vs 288 MB static!):
    //   Stage 1: bundled 4K full dome (`4096×2048` = 32 MB, unbroken — zero cutout hole!).
    //   Stage 2: single reusable `3072×2048` (`67.5°×45°`, 24 MB initial / 48 MB double-buffered)
    //            world-fixed patch streaming exact 1:1 native 16K crops centered on the user's
    //            real-time eye gaze (`EyeTrackingProvider`) or head direction (`HMDTrackingProvider`).
    //            The panorama itself NEVER moves with the head — only the high-res tile window slides!
    // - Static mode (`foveatedSkyEnabled == false`): full `8192×5120` 16K front + `8192×4096` 8K rear (288 MB).
    LaunchedEffect(spatialAttached, stageEnvironment, foveatedSkyEnabled, activeVrInStage) {
        if (!isStage || !spatialAttached) return@LaunchedEffect
        if (activeVrInStage) {
            skyEntity?.let { if (it.valid) it.enabled = false }
            skyFrontEntity?.let { if (it.valid) it.enabled = false }
            return@LaunchedEffect
        }
        val meshes = skyMeshes ?: return@LaunchedEffect
        val targetAsset = stageEnvironment.assetPath

        suspend fun retireLater(vararg oldSlots: SkySurfaceSlot?) {
            val validOld = oldSlots.filterNotNull()
            if (validOld.isEmpty()) return
            synchronized(pendingRetireSkySlots) { pendingRetireSkySlots.addAll(validOld) }
            try {
                delay(120L)
            } finally {
                synchronized(pendingRetireSkySlots) { pendingRetireSkySlots.removeAll(validOld.toSet()) }
                validOld.forEach { runCatching { it.close() } }
            }
        }

        suspend fun retireMeshLater(oldMesh: MeshResource?) {
            if (oldMesh == null) return
            synchronized(pendingRetireSkyMeshes) { pendingRetireSkyMeshes.add(oldMesh) }
            try {
                delay(120L)
            } finally {
                synchronized(pendingRetireSkyMeshes) { pendingRetireSkyMeshes.remove(oldMesh) }
                runCatching { oldMesh.close() }
            }
        }

        fun bindSkyVideo(entity: Entity, mesh: MeshResource, slot: SkySurfaceSlot) {
            val vc = VideoComponent(mesh, slot.videoMaterial)
            entity.components.set(vc)
            runCatching { vc.setDisplayMode(DisplayMode.MONO) }
            entity.components[TransformComponent::class.java]?.apply {
                position = Vector3(0f, 1.5f, 0f)
                setEulerAngles(EulerAngles(0f, 0f, 0f))
            }
        }

        fun sampleGazeUvAndMode(): Triple<Float, Float, String> {
            val refEntity = skyEntity?.takeIf { it.valid }
            if (eyeTracker != null && eyeTrackerStarted) {
                val eyeData = runCatching {
                    if (eyeTracker.supportState == DataProvider.SupportState.DEVICE_NOT_SUPPORTED) {
                        NasAppStore.eyeTrackingSupported = false
                        null
                    } else {
                        eyeTracker.latestData
                    }
                }.getOrNull()
                if (eyeData != null && eyeData.timestamp > 0L) {
                    val rot = runCatching {
                        refEntity?.convertRotationFrom(eyeData.eyePose.rotation, null) ?: eyeData.eyePose.rotation
                    }.getOrDefault(eyeData.eyePose.rotation)
                    val (dx, dy, dz) = FoveatedSkyMath.forwardFromQuat(rot.x, rot.y, rot.z, rot.w)
                    val (u, v) = FoveatedSkyMath.directionToEquirectUv(dx, dy, dz)
                    return Triple(u, v, "眼动")
                }
            }
            if (hmdTracker != null) {
                val hmdData = runCatching { hmdTracker.latestData }.getOrNull()
                if (hmdData != null) {
                    val poseRot = hmdData.hmdPose.rotation
                    val isIdentity = poseRot.x == 0f && poseRot.y == 0f && poseRot.z == 0f && poseRot.w == 1f
                    val hasRealPose = !isIdentity ||
                        hmdData.hmdPose.position.x != 0f ||
                        hmdData.hmdPose.position.y != 0f ||
                        hmdData.hmdPose.position.z != 0f
                    if (hasRealPose) {
                        val rot = runCatching {
                            refEntity?.convertRotationFrom(poseRot, null) ?: poseRot
                        }.getOrDefault(poseRot)
                        val (dx, dy, dz) = FoveatedSkyMath.forwardFromQuat(rot.x, rot.y, rot.z, rot.w)
                        val (u, v) = FoveatedSkyMath.directionToEquirectUv(dx, dy, dz)
                        return Triple(u, v, "头追")
                    }
                }
            }
            return Triple(FoveatedSkyMath.DEFAULT_GAZE_U, FoveatedSkyMath.DEFAULT_GAZE_VTOP, "注视")
        }

        if (targetAsset == null) {
            NasAppStore.activeSkyTierLabel = ""
            skyEntity?.let { if (it.valid) it.enabled = false }
            skyFrontEntity?.let { if (it.valid) it.enabled = false }
            val oldFront = activeFrontSkySlot
            val oldBase = activeBaseSkySlot
            val oldMesh = activeFoveatedMesh
            activeFrontSkySlot = null
            activeBaseSkySlot = null
            activeFoveatedMesh = null
            activeFoveatedSpec = null
            usingCutoutDome = false
            usingFoveatedPatch = false
            loadedSkyAsset = null
            skySlotGen++
            retireLater(oldFront, oldBase)
            retireMeshLater(oldMesh)
            return@LaunchedEffect
        }

        val key = stageEnvironment.storageKey ?: stageEnvironment.name.lowercase()
        val full16kFile = CinemaSkyboxHelper.findExternal16kFullFile(context, stageEnvironment)
        val front16kFile = CinemaSkyboxHelper.findExternal16kFrontFile(context, stageEnvironment)
        val full8kFile = CinemaSkyboxHelper.findExternal8kFile(context, stageEnvironment)
        val hasAnyHiRes = full16kFile != null || front16kFile != null || full8kFile != null
        val jobCancelled = { !isActive || stageDisposed.get() }

        // Stage 1: Instant bundled 4K base (`4096×2048` = 32 MB).
        // Also step down an existing 8K base back to 4K when toggling Static -> Foveated to immediately reclaim 96 MB!
        val needBase = targetAsset != loadedSkyAsset ||
            activeBaseSkySlot?.isValid != true ||
            (foveatedSkyEnabled && (activeBaseSkySlot?.width ?: 0) > 4096)
        if (needBase) {
            NasAppStore.activeSkyTierLabel = "加载中"
            var newBaseSlot: SkySurfaceSlot? = null
            for ((w, h) in CinemaSkyboxHelper.BASE_4K_LADDER) {
                if (jobCancelled()) return@LaunchedEffect
                val candidate = CinemaSkyboxHelper.createSurfaceSlot(w, h, "sky_${key}_base") ?: continue
                var adopted = false
                try {
                    val ok = withContext(Dispatchers.IO) {
                        CinemaSkyboxHelper.uploadAssetToSlot(context, targetAsset, candidate, jobCancelled)
                    }
                    if (ok && !jobCancelled() && candidate.isValid) {
                        newBaseSlot = candidate
                        adopted = true
                        break
                    }
                } finally {
                    if (!adopted) candidate.close()
                }
            }

            if (jobCancelled()) {
                newBaseSlot?.close()
                return@LaunchedEffect
            }
            val adoptedBase = newBaseSlot
            if (adoptedBase != null && skyEntity != null && skyEntity.valid) {
                val prevFront = activeFrontSkySlot
                val prevBase = activeBaseSkySlot
                val prevMesh = activeFoveatedMesh
                skyFrontEntity?.let { if (it.valid) it.enabled = false }
                bindSkyVideo(skyEntity, meshes.fullDome, adoptedBase)
                skyEntity.enabled = true
                activeFrontSkySlot = null
                activeBaseSkySlot = adoptedBase
                activeFoveatedMesh = null
                activeFoveatedSpec = null
                usingCutoutDome = false
                usingFoveatedPatch = false
                loadedSkyAsset = targetAsset
                skySlotGen++
                val baseTier = CinemaSkyboxHelper.formatFullDomeTier(adoptedBase.width)
                NasAppStore.activeSkyTierLabel = when {
                    full16kFile != null || front16kFile != null -> "${baseTier}→16K"
                    full8kFile != null -> "${baseTier}→8K"
                    else -> baseTier
                }
                retireLater(prevFront, prevBase)
                retireMeshLater(prevMesh)
            } else {
                adoptedBase?.close()
                val fallbackTier = when {
                    usingFoveatedPatch && activeFoveatedSpec != null && activeFrontSkySlot?.isValid == true ->
                        CinemaSkyboxHelper.formatFoveatedTier(activeFoveatedSpec!!, activeFrontSkySlot!!.width, "注视")
                    usingCutoutDome && activeFrontSkySlot?.isValid == true ->
                        CinemaSkyboxHelper.formatFrontPatchTier(activeFrontSkySlot!!.width)
                    activeBaseSkySlot?.isValid == true ->
                        CinemaSkyboxHelper.formatFullDomeTier(activeBaseSkySlot!!.width)
                    else -> ""
                }
                NasAppStore.activeSkyTierLabel = fallbackTier
                NasAppStore.showToast("场景贴图加载失败，已保留当前背景")
                return@LaunchedEffect
            }
        } else {
            val baseSlot = activeBaseSkySlot
            if (foveatedSkyEnabled && usingCutoutDome && baseSlot != null && baseSlot.isValid && skyEntity != null && skyEntity.valid) {
                // Switching from static cutout mode back into foveated unbroken-4K dome mode
                val prevFront = activeFrontSkySlot
                skyFrontEntity?.let { if (it.valid) it.enabled = false }
                bindSkyVideo(skyEntity, meshes.fullDome, baseSlot)
                activeFrontSkySlot = null
                usingCutoutDome = false
                usingFoveatedPatch = false
                retireLater(prevFront)
            } else if (!foveatedSkyEnabled && usingFoveatedPatch && baseSlot != null && baseSlot.isValid && skyEntity != null && skyEntity.valid) {
                val prevFront = activeFrontSkySlot
                val prevMesh = activeFoveatedMesh
                skyFrontEntity?.let { if (it.valid) it.enabled = false }
                activeFrontSkySlot = null
                activeFoveatedMesh = null
                activeFoveatedSpec = null
                usingFoveatedPatch = false
                retireLater(prevFront)
                retireMeshLater(prevMesh)
            }
            skyEntity?.let { if (it.valid) it.enabled = true }
            skyFrontEntity?.let {
                if (it.valid) it.enabled = (usingFoveatedPatch || usingCutoutDome) && activeFrontSkySlot?.isValid == true
            }
        }

        // === FOVEATED PATH (DEFAULT): 4K full dome (32 MB) + single dynamic 3072×2048 patch (24–48 MB) ===
        if (foveatedSkyEnabled && hasAnyHiRes && skyEntity != null && skyEntity.valid &&
            skyFrontEntity != null && skyFrontEntity.valid
        ) {
            fun fileForSource(src: SkyPatchSource): java.io.File? = when (src) {
                SkyPatchSource.FULL_16K -> full16kFile
                SkyPatchSource.FRONT_16K -> front16kFile
                SkyPatchSource.FULL_8K -> full8kFile
            }

            // Allocate initial compact foveated patch slot (3072×2048 = 24 MB initial / 48 MB double-buffered!)
            val (initU, initV, initMode) = sampleGazeUvAndMode()
            val initSpec = FoveatedSkyMath.selectPatchSpec(
                gazeU = initU,
                gazeVTop = initV,
                hasFull16k = full16kFile != null,
                hasFront16k = front16kFile != null,
                hasFull8k = full8kFile != null,
            )
            val initFile = initSpec?.let { fileForSource(it.source) }
            if (initSpec != null && initFile != null && (!usingFoveatedPatch || activeFrontSkySlot?.isValid != true)) {
                var newFovSlot: SkySurfaceSlot? = null
                for ((w, h) in CinemaSkyboxHelper.FOVEATED_PATCH_LADDER) {
                    if (jobCancelled()) return@LaunchedEffect
                    val candidate = CinemaSkyboxHelper.createSurfaceSlot(w, h, "sky_${key}_fov") ?: continue
                    var adopted = false
                    try {
                        val t0 = System.nanoTime()
                        val ok = withContext(Dispatchers.IO) {
                            val decoded = CinemaSkyboxHelper.decodeFoveatedPatchSlices(initFile, initSpec, w, h, jobCancelled)
                                ?: return@withContext false
                            try {
                                CinemaSkyboxHelper.blitFoveatedPatchSlicesToSlot(candidate, decoded, jobCancelled)
                            } finally {
                                decoded.recycle()
                            }
                        }
                        if (ok && !jobCancelled() && candidate.isValid) {
                            val ms = (System.nanoTime() - t0) / 1_000_000L
                            Log.i(
                                "NasCinemaSky",
                                "Foveated init [${candidate.tag}] ${w}x${h} c=${initSpec.c0} r=${initSpec.r0} " +
                                    "src=${initSpec.source} mode=$initMode in ${ms}ms",
                            )
                            newFovSlot = candidate
                            adopted = true
                            break
                        }
                    } finally {
                        if (!adopted) candidate.close()
                    }
                }
                if (jobCancelled()) {
                    newFovSlot?.close()
                    return@LaunchedEffect
                }
                val adoptedSlot = newFovSlot
                if (adoptedSlot != null && skyFrontEntity.valid) {
                    val prevFront = activeFrontSkySlot
                    val prevMesh = activeFoveatedMesh
                    val initMesh = CinemaSkyboxHelper.createFoveatedPatchMesh(initSpec)
                    bindSkyVideo(skyFrontEntity, initMesh, adoptedSlot)
                    skyFrontEntity.enabled = true
                    activeFrontSkySlot = adoptedSlot
                    activeFoveatedMesh = initMesh
                    activeFoveatedSpec = initSpec
                    usingCutoutDome = false
                    usingFoveatedPatch = true
                    skySlotGen++
                    NasAppStore.activeSkyTierLabel = CinemaSkyboxHelper.formatFoveatedTier(initSpec, adoptedSlot.width, initMode)
                    retireLater(prevFront)
                    retireMeshLater(prevMesh)
                } else {
                    adoptedSlot?.close()
                }
            }

            // Continuous 10 Hz world-fixed gaze/head-tracked tile streaming loop (zero head-lock wobble!)
            var pendingSpec: SkyPatchSpec? = null
            var lastMode = initMode
            var lastUpdateMs = 0L
            while (!jobCancelled()) {
                delay(100L)
                val slot = activeFrontSkySlot?.takeIf { it.isValid } ?: break
                if (!skyFrontEntity.valid || !usingFoveatedPatch) break

                val (gazeU, gazeV, mode) = sampleGazeUvAndMode()
                val curSpec = activeFoveatedSpec
                if (mode != lastMode && curSpec != null) {
                    lastMode = mode
                    NasAppStore.activeSkyTierLabel = CinemaSkyboxHelper.formatFoveatedTier(curSpec, slot.width, mode)
                }

                val candidate = FoveatedSkyMath.selectPatchSpec(
                    gazeU = gazeU,
                    gazeVTop = gazeV,
                    hasFull16k = full16kFile != null,
                    hasFront16k = front16kFile != null,
                    hasFull8k = full8kFile != null,
                )
                val movieDimmed = latestVideoPlaying && latestStageDimming >= 0.55f
                if (!FoveatedSkyMath.shouldUpdatePatch(curSpec, candidate, gazeU, gazeV, movieDimmed)) {
                    pendingSpec = null
                    continue
                }
                // 1-sample (~100 ms) dwell confirmation prevents rapid eye saccades/blinks from thrashing I/O
                if (candidate != pendingSpec) {
                    pendingSpec = candidate
                    continue
                }
                val nowMs = android.os.SystemClock.elapsedRealtime()
                if (nowMs - lastUpdateMs < 180L) continue

                val targetSpec = candidate ?: continue
                val targetFile = fileForSource(targetSpec.source) ?: continue
                pendingSpec = null

                // Step A: Decode compact region bitmap on IO while previous 16K patch stays visible on screen!
                val t0 = System.nanoTime()
                val decoded = withContext(Dispatchers.IO) {
                    CinemaSkyboxHelper.decodeFoveatedPatchSlices(targetFile, targetSpec, slot.width, slot.height, jobCancelled)
                } ?: continue
                val decodeMs = (System.nanoTime() - t0) / 1_000_000L

                try {
                    if (jobCancelled() || !slot.isValid || !skyFrontEntity.valid) break
                    // Step B: Hide patch briefly (~10 ms GPU blit) — unbroken 4K full dome shows seamlessly underneath!
                    skyFrontEntity.enabled = false
                    val tBlit = System.nanoTime()
                    val reusedOk = withContext(Dispatchers.IO) {
                        CinemaSkyboxHelper.blitFoveatedPatchSlicesToSlot(slot, decoded, jobCancelled)
                    }
                    var activeSlotNow = slot
                    var retiredOldSlot: SkySurfaceSlot? = null
                    var uploadOk = reusedOk
                    if (!reusedOk && !jobCancelled()) {
                        // Safe driver fallback: allocate fresh compact slot if EGLSurface reuse ever rejects
                        val fresh = CinemaSkyboxHelper.createSurfaceSlot(slot.width, slot.height, "sky_${key}_fov")
                        if (fresh != null) {
                            val freshOk = withContext(Dispatchers.IO) {
                                CinemaSkyboxHelper.blitFoveatedPatchSlicesToSlot(fresh, decoded, jobCancelled)
                            }
                            if (freshOk && !jobCancelled() && fresh.isValid) {
                                retiredOldSlot = slot
                                activeSlotNow = fresh
                                activeFrontSkySlot = fresh
                                uploadOk = true
                            } else {
                                fresh.close()
                            }
                        }
                    }
                    val blitMs = (System.nanoTime() - tBlit) / 1_000_000L
                    if (uploadOk && !jobCancelled() && skyFrontEntity.valid && activeSlotNow.isValid) {
                        val oldMesh = activeFoveatedMesh
                        val newMesh = CinemaSkyboxHelper.createFoveatedPatchMesh(targetSpec)
                        bindSkyVideo(skyFrontEntity, newMesh, activeSlotNow)
                        skyFrontEntity.enabled = true
                        activeFoveatedMesh = newMesh
                        activeFoveatedSpec = targetSpec
                        lastUpdateMs = android.os.SystemClock.elapsedRealtime()
                        NasAppStore.activeSkyTierLabel =
                            CinemaSkyboxHelper.formatFoveatedTier(targetSpec, activeSlotNow.width, mode)
                        Log.i(
                            "NasCinemaSky",
                            "Foveated shift -> c=${targetSpec.c0} r=${targetSpec.r0} src=${targetSpec.source} " +
                                "mode=$mode reuse=$reusedOk dec=${decodeMs}ms blit=${blitMs}ms",
                        )
                        if (retiredOldSlot != null) retireLater(retiredOldSlot)
                        retireMeshLater(oldMesh)
                    } else if (skyFrontEntity.valid && activeFrontSkySlot?.isValid == true) {
                        skyFrontEntity.enabled = true
                    }
                } finally {
                    decoded.recycle()
                }
            }
            return@LaunchedEffect
        }

        // === STATIC FALLBACK PATH (`foveatedSkyEnabled == false`): full 16K front (160 MB) + 8K rear (128 MB) ===
        if (front16kFile != null && (!usingCutoutDome || activeFrontSkySlot?.isValid != true)) {
            val baseSlot = activeBaseSkySlot
            if (baseSlot != null && baseSlot.isValid && skyEntity != null && skyEntity.valid &&
                skyFrontEntity != null && skyFrontEntity.valid
            ) {
                var newFrontSlot: SkySurfaceSlot? = null
                for ((w, h) in CinemaSkyboxHelper.FRONT_16K_LADDER) {
                    if (jobCancelled()) return@LaunchedEffect
                    val candidate = CinemaSkyboxHelper.createSurfaceSlot(w, h, "sky_${key}_front16k") ?: continue
                    var adopted = false
                    try {
                        val ok = withContext(Dispatchers.IO) {
                            CinemaSkyboxHelper.uploadFileToSlot(front16kFile, candidate, jobCancelled)
                        }
                        if (ok && !jobCancelled() && candidate.isValid) {
                            newFrontSlot = candidate
                            adopted = true
                            break
                        }
                    } finally {
                        if (!adopted) candidate.close()
                    }
                }
                if (jobCancelled()) {
                    newFrontSlot?.close()
                    return@LaunchedEffect
                }
                val adoptedFront = newFrontSlot
                if (adoptedFront != null && baseSlot.isValid && skyEntity.valid && skyFrontEntity.valid) {
                    val prevFront = activeFrontSkySlot
                    bindSkyVideo(skyEntity, meshes.outerDomeWithCutout, baseSlot)
                    bindSkyVideo(skyFrontEntity, meshes.front16kPatch, adoptedFront)
                    skyEntity.enabled = true
                    skyFrontEntity.enabled = true
                    usingCutoutDome = true
                    usingFoveatedPatch = false
                    activeFrontSkySlot = adoptedFront
                    skySlotGen++
                    NasAppStore.activeSkyTierLabel = CinemaSkyboxHelper.formatFrontPatchTier(adoptedFront.width)
                    retireLater(prevFront)
                } else {
                    adoptedFront?.close()
                    Log.w(TAG, "16K front patch upgrade failed for $key; trying 8K fallback if present")
                }
            }
        }

        if (full8kFile != null && (activeBaseSkySlot?.width ?: 0) < 5760) {
            if (skyEntity != null && skyEntity.valid) {
                var new8kSlot: SkySurfaceSlot? = null
                for ((w, h) in CinemaSkyboxHelper.UPGRADE_8K_LADDER) {
                    if (jobCancelled()) return@LaunchedEffect
                    val candidate = CinemaSkyboxHelper.createSurfaceSlot(w, h, "sky_${key}_8k") ?: continue
                    var adopted = false
                    try {
                        val ok = withContext(Dispatchers.IO) {
                            CinemaSkyboxHelper.uploadFileToSlot(full8kFile, candidate, jobCancelled)
                        }
                        if (ok && !jobCancelled() && candidate.isValid) {
                            new8kSlot = candidate
                            adopted = true
                            break
                        }
                    } finally {
                        if (!adopted) candidate.close()
                    }
                }
                if (jobCancelled()) {
                    new8kSlot?.close()
                    return@LaunchedEffect
                }
                val adopted8k = new8kSlot
                if (adopted8k != null && skyEntity.valid) {
                    val prevBase = activeBaseSkySlot
                    val keepFront16k = usingCutoutDome && activeFrontSkySlot?.isValid == true &&
                        skyFrontEntity?.valid == true
                    bindSkyVideo(
                        skyEntity,
                        if (keepFront16k) meshes.outerDomeWithCutout else meshes.fullDome,
                        adopted8k,
                    )
                    skyEntity.enabled = true
                    if (!keepFront16k) {
                        skyFrontEntity?.let { if (it.valid) it.enabled = false }
                        usingCutoutDome = false
                        NasAppStore.activeSkyTierLabel = CinemaSkyboxHelper.formatFullDomeTier(adopted8k.width)
                    } else {
                        activeFrontSkySlot?.let {
                            NasAppStore.activeSkyTierLabel = CinemaSkyboxHelper.formatFrontPatchTier(it.width)
                        }
                    }
                    activeBaseSkySlot = adopted8k
                    skySlotGen++
                    retireLater(prevBase)
                    return@LaunchedEffect
                } else {
                    adopted8k?.close()
                }
            }
        }

        if (!jobCancelled()) {
            NasAppStore.activeSkyTierLabel = when {
                usingCutoutDome && activeFrontSkySlot?.isValid == true ->
                    CinemaSkyboxHelper.formatFrontPatchTier(activeFrontSkySlot!!.width)
                activeBaseSkySlot?.isValid == true ->
                    CinemaSkyboxHelper.formatFullDomeTier(activeBaseSkySlot!!.width)
                else -> ""
            }
        }
    }

    // Coordinate 360° cinema skybox dimming veil (r = 12 m inside r = 18 m sky) vs passthrough/darkroom.
    // NEVER drop to transparent passthrough while a photo skybox is loading or switching!
    LaunchedEffect(spatialAttached, backdropMat, backdropOpaqueMat, floorMat, stageDimming, stageEnvironment, loadedSkyAsset, skySlotGen, activeVrInStage) {
        if (!isStage || !spatialAttached) return@LaunchedEffect
        if (activeVrInStage) {
            // In VR 180° / VR 360° dome playback, surround the exterior with pure black so rear hemisphere has zero passthrough bleed!
            skyEntity?.let { if (it.valid) it.enabled = false }
            skyFrontEntity?.let { if (it.valid) it.enabled = false }
            floorEntity?.let { if (it.valid) it.enabled = false }
            if (backingEntity != null && backingEntity.valid && backdropMesh != null) {
                if (!usingOpaqueBackdrop && backdropOpaqueMat != null) {
                    usingOpaqueBackdrop = true
                    backingEntity.components.set(ModelComponent(backdropMesh, backdropOpaqueMat))
                }
                backingEntity.enabled = true
            }
            return@LaunchedEffect
        }
        val dim = stageDimming.coerceIn(0f, 1.0f)
        val hasAnyPhotoSky = activeBaseSkySlot?.isValid == true && loadedSkyAsset != null
        val isSwitchingPhotoSky = stageEnvironment.isPhotoSky && loadedSkyAsset != stageEnvironment.assetPath

        if (stageEnvironment.isPhotoSky && hasAnyPhotoSky) {
            skyEntity?.let { if (it.valid) it.enabled = true }
            skyFrontEntity?.let {
                if (it.valid) it.enabled = (usingFoveatedPatch || usingCutoutDome) && activeFrontSkySlot?.isValid == true
            }
            // Smooth 90fps darkening via inner transparent black sphere (zero skybox texture re-upload!)
            val baseVeil = (dim * 0.84f).coerceIn(0f, 0.84f)
            val veilAlpha = if (isSwitchingPhotoSky) maxOf(baseVeil, 0.45f) else baseVeil
            if (backingEntity != null && backingEntity.valid && backdropMesh != null) {
                if (usingOpaqueBackdrop && backdropMat != null) {
                    usingOpaqueBackdrop = false
                    backingEntity.components.set(ModelComponent(backdropMesh, backdropMat))
                }
                backdropMat?.setOpacity(veilAlpha)
                backingEntity.enabled = veilAlpha > 0.015f
            }
            floorEntity?.let { if (it.valid) it.enabled = false }
        } else if (stageEnvironment.isPhotoSky) {
            // Very first ~150 ms while initial 4K panorama decodes: hold sleek opaque darkroom, NEVER passthrough!
            skyEntity?.let { if (it.valid) it.enabled = false }
            skyFrontEntity?.let { if (it.valid) it.enabled = false }
            if (backingEntity != null && backingEntity.valid && backdropMesh != null) {
                if (!usingOpaqueBackdrop && backdropOpaqueMat != null) {
                    usingOpaqueBackdrop = true
                    backingEntity.components.set(ModelComponent(backdropMesh, backdropOpaqueMat))
                }
                backingEntity.enabled = true
            }
            floorEntity?.let { if (it.valid) it.enabled = false }
        } else {
            skyEntity?.let { if (it.valid) it.enabled = false }
            skyFrontEntity?.let { if (it.valid) it.enabled = false }
            val effectiveDim = if (stageEnvironment == CinemaEnvironment.DARKROOM) 1.0f else dim
            val wantOpaque = stageEnvironment == CinemaEnvironment.DARKROOM || effectiveDim >= 0.96f
            if (backingEntity != null && backingEntity.valid && backdropMesh != null) {
                if (wantOpaque != usingOpaqueBackdrop) {
                    usingOpaqueBackdrop = wantOpaque
                    val chosenMat = if (wantOpaque) backdropOpaqueMat else backdropMat
                    if (chosenMat != null) {
                        backingEntity.components.set(ModelComponent(backdropMesh, chosenMat))
                    }
                }
                if (!wantOpaque) {
                    backdropMat?.setOpacity(effectiveDim)
                }
                backingEntity.enabled = effectiveDim > 0.01f
            }
            floorMat?.setOpacity(((effectiveDim - 0.35f).coerceAtLeast(0f) * 0.18f).coerceIn(0f, 0.12f))
            floorEntity?.enabled = effectiveDim > 0.38f && effectiveDim < 0.98f
        }
    }

    // Toggle Stage AttachmentPanel entities cleanly (separate dock, orb & subtitle panels avoid SPR resize churn!)
    LaunchedEffect(spatialAttached, dockEntityRef, dockVisible) {
        dockEntityRef?.let { d -> if (d.valid) d.enabled = dockVisible }
    }
    LaunchedEffect(spatialAttached, orbEntityRef, orbVisible) {
        orbEntityRef?.let { o -> if (o.valid) o.enabled = orbVisible }
    }
    LaunchedEffect(spatialAttached, subtitleEntityRef, subtitleVisible) {
        subtitleEntityRef?.let { s -> if (s.valid) s.enabled = subtitleVisible }
    }

    // Apply live playback speed, loop mode, aspect, HDR, MEMC 60/72Hz, spatial audio & dialogue boost (ZERO restart!)
    LaunchedEffect(playback, playbackSpeed, isVideo) {
        if (isVideo) playback.applySpeed(playbackSpeed)
    }
    LaunchedEffect(playback, playLoopMode, isVideo) {
        if (isVideo) {
            runCatching {
                playback.exoPlayer?.repeatMode = if (playLoopMode == PlayLoopMode.SINGLE_LOOP) {
                    Player.REPEAT_MODE_ONE
                } else {
                    Player.REPEAT_MODE_OFF
                }
            }
        }
    }
    LaunchedEffect(playback, videoInputFormat, isVideo) {
        playback.updateAspectForFormat(videoInputFormat)
    }
    LaunchedEffect(pipelineGen, isVideo, hdrMode, rawHdrTransfer, frameInterpMode) {
        if (isVideo) {
            activePipeline?.stereoPipeline?.updateVideoEnhancements(
                hdrMode = hdrMode,
                rawHdrTransfer = rawHdrTransfer,
                interpMode = frameInterpMode,
            )
        }
    }
    LaunchedEffect(playback, dialogueBoost, isVideo) {
        if (isVideo) {
            val p = playback.exoPlayer
            if (p != null) {
                playback.spatialAudioBridge?.updateDialogueBoost(
                    enabled = dialogueBoost,
                    audioSessionId = p.audioSessionId,
                    sourceChannels = playback.audioChannelCount,
                )
            }
        }
    }

    // Pause ExoPlayer cleanly when headset is removed / container goes to background so CPU/audio don't spin idle
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, playback, isVideo) {
        var pausedByBackground = false
        val obs = LifecycleEventObserver { _, event ->
            val p = playback.exoPlayer ?: return@LifecycleEventObserver
            if (!isVideo) return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    val curPos = p.currentPosition.coerceAtLeast(0L)
                    NasAppStore.resumePositionMs = curPos
                    playback.persistBookmark(curPos)
                    if (p.playWhenReady) {
                        pausedByBackground = true
                        p.playWhenReady = false
                        playback.isPlaying = false
                        playback.stereoPipelineRef?.setPlaybackActive(false)
                        Log.i(TAG, "Auto-paused video on background @ ${NasAppStore.resumePositionMs}ms")
                    }
                }
                Lifecycle.Event.ON_START -> {
                    if (pausedByBackground && NasAppStore.videoWantPlaying) {
                        pausedByBackground = false
                        val resumeAt = p.currentPosition.coerceAtLeast(NasAppStore.resumePositionMs)
                        playback.resyncInPlace(p, resumeAt, keepPlaying = true)
                        Log.i(TAG, "Auto-resumed video on foreground @ ${resumeAt}ms")
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    // Rebuild GPU stereo pipeline ONLY when switching between Image and Video
    DisposableEffect(spatialAttached, pipelineKey) {
        if (!spatialAttached || !hostEntity.valid) {
            return@DisposableEffect onDispose {}
        }

        val sizeLadder = when {
            activeVrInStage -> listOf(3840 to 1920, 3840 to 1440, 2560 to 1280, 1920 to 1080)
            isVideo -> listOf(3840 to 1080, 2560 to 1080, 1920 to 1080)
            else -> listOf(3840 to 1440, 2560 to 1440, 1920 to 1080)
        }
        val bufCount = if (isVideo && !activeVrInStage) 4 else 3

        var chosenSrt: SurfaceRenderTexture? = null
        var chosenSurf: Surface? = null
        var srtW = 1920
        var srtH = 1080
        for ((w, h) in sizeLadder) {
            val candidateSrt = runCatching {
                SurfaceRenderTexture(width = w, height = h, maxBufferCount = bufCount).apply { toGlobal() }
            }.getOrNull()
            val candidateSurf = runCatching { candidateSrt?.acquireSurface() }.getOrNull()
            if (candidateSrt != null && candidateSrt.valid && candidateSurf != null) {
                chosenSrt = candidateSrt
                chosenSurf = candidateSurf
                srtW = w
                srtH = h
                break
            } else {
                runCatching { candidateSurf?.release() }
                runCatching { candidateSrt?.close() }
            }
        }

        val finalSrt = chosenSrt ?: SurfaceRenderTexture(width = 1920, height = 1080, maxBufferCount = 3).apply { toGlobal() }
        val acquiredSurf = chosenSurf ?: finalSrt.acquireSurface()

        var pipe: StereoSurfacePipeline? = null
        var fallback = false
        if (acquiredSurf == null) {
            fallback = true
        } else {
            val candidate = StereoSurfacePipeline(
                outputSurface = acquiredSurf,
                outputWidth = srtW,
                outputHeight = srtH,
                isVideoMode = isVideo,
            )
            if (candidate.start()) {
                candidate.updateParams(
                    stereoEnabled = displayMode != Display3DMode.FLAT_2D,
                    style = stereoStyle,
                    strength = stereoStrength,
                    convergence = convergence,
                    swapEyes = swapEyes,
                    inputFormat = videoInputFormat,
                    isVrProjection = activeVrInStage,
                    softEdgeEnabled = softEdgeEnabled,
                )
                if (isVideo) {
                    candidate.updateVideoEnhancements(
                        hdrMode = hdrMode,
                        rawHdrTransfer = rawHdrTransfer,
                        interpMode = frameInterpMode,
                    )
                } else {
                    candidate.updateZoomPan(imageZoom, imagePanX, imagePanY)
                }
                pipe = candidate
            } else {
                Log.w(TAG, "StereoSurfacePipeline failed to start; falling back to direct surface")
                fallback = true
            }
        }

        val dimMode = if (isVideo && fallback) VideoDimensionMode.MONO else VideoDimensionMode.SIDE_BY_SIDE
        val vMat = VideoMaterial(
            BlendingMode.OPAQUE,
            dimMode,
            MaterialCullingMode.NONE,
            Color4.BLACK,
        ).apply { toGlobal() }
        if (finalSrt.valid) {
            vMat.bindSurfaceRenderTexture(finalSrt)
        }

        val initialMesh = if (activeVrInStage) {
            vrDomeMeshes?.meshFor(vrProjectionMode) ?: meshController.meshResource
        } else {
            meshController.meshResource
        }
        val vc = VideoComponent(initialMesh, vMat)
        runCatching {
            vc.setDisplayMode(
                if (dimMode == VideoDimensionMode.MONO) DisplayMode.MONO
                else if (displayMode != Display3DMode.FLAT_2D) DisplayMode.STEREO
                else DisplayMode.MONO
            )
        }

        val mediaEntity = Entity().apply {
            components.set(vc)
            components.set(TransformComponent())
            enabled = false
        }
        hostEntity.addChild(mediaEntity)

        val holder = ActivePipelineHolder(
            pipelineKey = pipelineKey,
            mediaEntity = mediaEntity,
            surfaceRenderTexture = finalSrt,
            outputSurface = acquiredSurf,
            stereoPipeline = pipe,
            videoMaterial = vMat,
            videoComponent = vc,
            usingDirectFallback = fallback,
            boundVrProjection = if (activeVrInStage) vrProjectionMode else VrProjectionMode.FLAT,
        )
        activePipeline = holder
        playback.stereoPipelineRef = pipe
        pipelineGen++
        Log.i(TAG, "Pipeline ready key=$pipelineKey size=${srtW}x${srtH} fallback=$fallback gen=$pipelineGen")

        onDispose {
            releaseExoPlayer(playback, saveResume = true)
            if (playback.stereoPipelineRef === pipe) playback.stereoPipelineRef = null
            if (activePipeline === holder) activePipeline = null
            holder.dispose()
        }
    }

    // Instant in-place VR 180° <-> VR 360° dome mesh swap with ZERO player restart!
    LaunchedEffect(pipelineGen, vrProjectionMode, activeVrInStage) {
        val holder = activePipeline ?: return@LaunchedEffect
        if (!activeVrInStage || holder.boundVrProjection == vrProjectionMode) return@LaunchedEffect
        val nextMesh = vrDomeMeshes?.meshFor(vrProjectionMode) ?: return@LaunchedEffect
        if (holder.mediaEntity.valid && holder.videoMaterial.valid) {
            val newVc = VideoComponent(nextMesh, holder.videoMaterial)
            runCatching {
                newVc.setDisplayMode(
                    if (holder.usingDirectFallback) DisplayMode.MONO
                    else if (stereoActive) DisplayMode.STEREO
                    else DisplayMode.MONO
                )
            }
            holder.mediaEntity.components.set(newVc)
            holder.videoComponent = newVc
            holder.boundVrProjection = vrProjectionMode
            Log.i(TAG, "Swapped VR dome mesh live -> $vrProjectionMode (zero restart)")
        }
    }

    // Push real-time stereo & source format params straight to the GPU shader (<0.5 ms, zero restart!)
    LaunchedEffect(
        pipelineGen,
        stereoActive,
        stereoStyle,
        stereoStrength,
        convergence,
        swapEyes,
        videoInputFormat,
        isVideo,
        activeVrInStage,
        softEdgeEnabled,
    ) {
        val holder = activePipeline ?: return@LaunchedEffect
        runCatching {
            holder.videoComponent.setDisplayMode(
                if (holder.usingDirectFallback) DisplayMode.MONO
                else if (stereoActive) DisplayMode.STEREO
                else DisplayMode.MONO
            )
        }
        holder.stereoPipeline?.updateParams(
            stereoEnabled = stereoActive,
            style = stereoStyle,
            strength = stereoStrength,
            convergence = convergence,
            swapEyes = swapEyes,
            inputFormat = videoInputFormat,
            isVrProjection = activeVrInStage,
            softEdgeEnabled = softEdgeEnabled,
        )
        val pipe = holder.stereoPipeline
        NasAppStore.refreshStereoStatusLabel(
            fps = if (isVideo) (pipe?.measuredFps ?: 0) else 0,
            sourceFps = if (isVideo) (pipe?.measuredSourceFps ?: 0) else 0,
        )
    }

    // Push real-time GPU image zoom & pan (<0.5 ms re-render)
    LaunchedEffect(pipelineGen, isVideo, imageZoom, imagePanX, imagePanY) {
        val pipe = activePipeline?.stereoPipeline ?: return@LaunchedEffect
        if (isVideo) {
            pipe.updateZoomPan(1f, 0f, 0f)
        } else {
            pipe.updateZoomPan(imageZoom, imagePanX, imagePanY)
        }
    }

    // Save exact playback position when switching entry, HW<->SW decoder, spatial audio mode, or stall recovery
    val videoEngineKey = if (isVideo) "${decoderMode.name}|${spatialAudioMode.name}|$engineReloadNonce" else "IMG"
    val mediaIdentityKey = "${entry.path}|${entry.streamUrl}|${entry.audioStreamUrl}"
    LaunchedEffect(mediaIdentityKey) {
        playback.ioAutoRetries = 0
    }
    DisposableEffect(mediaIdentityKey, pipelineKey, playback, videoEngineKey) {
        playback.onRequestEngineReload = { engineReloadNonce++ }
        onDispose {
            playback.onRequestEngineReload = null
            releaseExoPlayer(playback, saveResume = true)
        }
    }

    // Load media (Image or Streaming Video via Media3 ExoPlayer + FFmpeg Dolby Audio)
    LaunchedEffect(mediaIdentityKey, pipelineKey, pipelineGen, playback, videoEngineKey) {
        val holder = activePipeline ?: return@LaunchedEffect
        if (holder.pipelineKey != pipelineKey) return@LaunchedEffect

        playback.isLoading = true
        playback.isBuffering = false
        playback.isSeeking = false
        playback.pendingSeekTargetMs = -1L
        playback.bufferedFraction = 0f
        playback.errorMessage = null
        playback.mediaResolutionText = ""
        playback.activeSubtitleText = ""
        playback.activeSubtitleBitmaps = emptyList()
        playback.audioChannelCount = 0
        rawHdrTransfer = StereoSurfacePipeline.TRANSFER_SDR
        NasAppStore.clearMediaTelemetry()
        Log.i(TAG, "Loading media path=${entry.path} isVideo=$isVideo decoder=$decoderMode gen=$pipelineGen")

        if (!isVideo) {
            val imgMaxDim = if (activeVrInStage) 4096 else 3072
            val res = when (entry.origin) {
                EntryOrigin.LOCAL -> LocalFileRepository.decodeLocalImage(entry.path, maxDimension = imgMaxDim)
                EntryOrigin.CLOUD, EntryOrigin.WEB -> {
                    val mount = if (entry.cloudMountId.isNotBlank()) NasAppStore.findCloudMount(entry.cloudMountId) else null
                    CloudDriveRepository.resolveMediaStream(entry, mount, NasAppStore.trustSelfSignedLan)
                        .mapCatching { src ->
                            CloudDriveRepository.fetchImageBitmap(
                                url = src.url,
                                headers = src.headers,
                                maxDimension = imgMaxDim,
                                trustSelfSignedLan = NasAppStore.trustSelfSignedLan,
                            ).getOrThrow()
                        }
                }
                EntryOrigin.NAS -> NasAppStore.api.fetchImageBitmap(entry.path, maxDimension = imgMaxDim)
            }
            res.onSuccess { bmp ->
                try {
                    if (activePipeline !== holder || !holder.mediaEntity.valid) return@onSuccess
                    playback.rawVideoWidth = bmp.width
                    playback.rawVideoHeight = bmp.height
                    playback.updateAspectForFormat(latestVideoInputFormat)
                    val aspect = playback.videoAspect
                    playback.mediaResolutionText = "${bmp.width}×${bmp.height}"
                    val (w, h) = fitMeters(
                        aspect,
                        if (isStage) maxWidthMeters else measuredWidthM,
                        if (isStage) maxHeightMeters else measuredHeightM,
                    )
                    meshController.setParameters(
                        widthMeters = w,
                        heightMeters = h,
                        strengthMeters = 0f,
                        curvature = effectiveCurvature,
                        immediate = !holder.mediaEntity.selfEnabled,
                    )

                    val pipe = holder.stereoPipeline
                    if (pipe != null && pipe.isReady) {
                        pipe.updateParams(
                            stereoEnabled = displayMode != Display3DMode.FLAT_2D,
                            style = stereoStyle,
                            strength = stereoStrength,
                            convergence = convergence,
                            swapEyes = swapEyes,
                            inputFormat = latestVideoInputFormat,
                            isVrProjection = activeVrInStage,
                            softEdgeEnabled = softEdgeEnabled,
                        )
                        pipe.updateZoomPan(if (activeVrInStage) 1f else imageZoom, if (activeVrInStage) 0f else imagePanX, if (activeVrInStage) 0f else imagePanY)
                        pipe.uploadImageBitmap(bmp)
                    } else {
                        holder.outputSurface?.let { surf ->
                            val grid = DepthProcessor.computeDisparityGrid(bmp, stereoStyle)
                            val sbs = DepthProcessor.synthesizeSbsStereoBitmap(
                                bmp, grid, stereoStyle,
                                if (displayMode != Display3DMode.FLAT_2D) stereoStrength else 0f,
                                convergence, swapEyes,
                            )
                            drawBitmapToSurface(surf, sbs)
                            sbs.recycle()
                        }
                    }
                    holder.mediaEntity.enabled = true
                    playback.isLoading = false
                    NasAppStore.refreshStereoStatusLabel()
                    Log.i(TAG, "Loaded image ${entry.name} (${bmp.width}x${bmp.height})")
                } finally {
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                playback.isLoading = false
                playback.errorMessage = "图片加载失败：${NasAppStore.friendlyNetworkError(err)}"
                Log.w(TAG, "Image load failed: ${entry.path}", err)
            }
        } else {
            val targetSurface = holder.stereoPipeline?.videoInputSurface ?: holder.outputSurface
            if (targetSurface == null) {
                playback.isLoading = false
                playback.errorMessage = "无法创建视频渲染表面"
                return@LaunchedEffect
            }
            holder.stereoPipeline?.resetTemporal()
            holder.stereoPipeline?.updateVideoEnhancements(
                hdrMode = latestHdrMode,
                rawHdrTransfer = StereoSurfacePipeline.TRANSFER_SDR,
                interpMode = latestFrameInterpMode,
            )

            val streamUri: android.net.Uri
            val headers: Map<String, String>
            when (entry.origin) {
                EntryOrigin.LOCAL -> {
                    val localFile = java.io.File(entry.path)
                    if (!localFile.exists() || !localFile.canRead()) {
                        playback.isLoading = false
                        playback.errorMessage = "无法读取本地视频文件，请确认文件存在且已授予存储权限"
                        return@LaunchedEffect
                    }
                    streamUri = android.net.Uri.fromFile(localFile)
                    headers = emptyMap()
                }
                EntryOrigin.CLOUD, EntryOrigin.WEB -> {
                    val useFallbackVideo = entry.origin == EntryOrigin.WEB &&
                        playback.ioAutoRetries > 0 &&
                        entry.fallbackStreamUrl.isNotBlank()
                    val effectiveEntry = if (useFallbackVideo) {
                        entry.copy(streamUrl = entry.fallbackStreamUrl)
                    } else {
                        entry
                    }
                    val mount = if (effectiveEntry.cloudMountId.isNotBlank()) NasAppStore.findCloudMount(effectiveEntry.cloudMountId) else null
                    val resolved = CloudDriveRepository.resolveMediaStream(effectiveEntry, mount, NasAppStore.trustSelfSignedLan)
                    val src = resolved.getOrElse { err ->
                        playback.isLoading = false
                        playback.errorMessage = "解析在线视频地址失败：${NasAppStore.friendlyNetworkError(err)}"
                        return@LaunchedEffect
                    }
                    streamUri = android.net.Uri.parse(src.url)
                    headers = src.headers
                }
                EntryOrigin.NAS -> {
                    val sig = NasAppStore.api.shareSig(entry.path).getOrNull()
                    streamUri = android.net.Uri.parse(NasAppStore.api.rawUrl(entry.path, sig = sig))
                    headers = NasAppStore.api.authHeaders()
                }
            }
            val startPos = NasAppStore.resumePositionMs.coerceAtLeast(0L)
            val wantPlay = NasAppStore.videoWantPlaying
            val muted = NasAppStore.videoMuted
            playback.hydrateBookmarkIfUnset(entry.path)

            var createdPlayer: ExoPlayer? = null
            var createdBridge: NasSpatialAudioBridge? = null
            try {
                val bridge = NasSpatialAudioBridge(
                    context = context,
                    anchorEntity = hostEntity,
                    initialMode = latestSpatialAudioMode,
                    initialDialogueBoost = latestDialogueBoost,
                )
                createdBridge = bridge

                val player = NasExoPlayerFactory.create(
                    context = context,
                    authHeaders = headers,
                    trustSelfSignedLan = NasAppStore.trustSelfSignedLan,
                    decoderMode = decoderMode,
                    hdrMode = latestHdrMode,
                    spatialBridge = bridge,
                    subtitlesEnabled = playback.preferredSubtitleDisabled?.not() ?: NasAppStore.subtitlesEnabled,
                    onOutputColorTransfer = { transferCode, hwToneMapped ->
                        rawHdrTransfer = transferCode
                        holder.stereoPipeline?.updateVideoEnhancements(
                            hdrMode = latestHdrMode,
                            rawHdrTransfer = transferCode,
                            interpMode = latestFrameInterpMode,
                        )
                        if (hwToneMapped && NasAppStore.activeHdrLabel.isNotBlank() && !NasAppStore.activeHdrLabel.contains("映射")) {
                            NasAppStore.activeHdrLabel = "${NasAppStore.activeHdrLabel} (硬件映射)"
                        }
                    },
                )
                createdPlayer = player

                player.addAnalyticsListener(object : AnalyticsListener {
                    override fun onVideoDecoderInitialized(
                        eventTime: AnalyticsListener.EventTime,
                        decoderName: String,
                        initializedTimestampMs: Long,
                        initializationDurationMs: Long,
                    ) {
                        if (activePipeline !== holder) return
                        NasAppStore.activeVideoDecoderName = NasExoPlayerFactory.shortDecoderName(decoderName)
                        Log.i(TAG, "Video decoder initialized: $decoderName (${initializationDurationMs}ms)")
                    }

                    override fun onAudioDecoderInitialized(
                        eventTime: AnalyticsListener.EventTime,
                        decoderName: String,
                        initializedTimestampMs: Long,
                        initializationDurationMs: Long,
                    ) {
                        if (activePipeline !== holder) return
                        NasAppStore.activeAudioDecoderName = NasExoPlayerFactory.shortDecoderName(decoderName)
                        Log.i(TAG, "Audio decoder initialized: $decoderName (${initializationDurationMs}ms)")
                    }

                    override fun onAudioSessionIdChanged(
                        eventTime: AnalyticsListener.EventTime,
                        audioSessionId: Int,
                    ) {
                        bridge.updateDialogueBoost(latestDialogueBoost, audioSessionId, playback.audioChannelCount)
                    }
                })

                player.addListener(object : Player.Listener {
                    override fun onVideoSizeChanged(videoSize: VideoSize) {
                        if (activePipeline !== holder) return
                        if (videoSize.width > 0 && videoSize.height > 0) {
                            playback.rawVideoWidth = videoSize.width
                            playback.rawVideoHeight = videoSize.height
                            playback.updateAspectForFormat(latestVideoInputFormat)
                            val fpsTag = player.videoFormat?.frameRate?.takeIf { it > 1f }
                                ?.let { String.format(" · %.2gfps", it) }.orEmpty()
                            playback.mediaResolutionText = "${videoSize.width}×${videoSize.height}$fpsTag"
                            val hdrDesc = NasExoPlayerFactory.describeHdrSource(player.videoFormat)
                            if (hdrDesc.isNotBlank()) NasAppStore.activeHdrLabel = hdrDesc
                        }
                    }

                    private var restoredPreferredTrack = false
                    private var restoredPreferredSub = false
                    private var loggedFirstBitmapCue = false

                    override fun onTracksChanged(tracks: Tracks) {
                        if (activePipeline !== holder) return
                        // Preserve user's previously chosen audio track across HW<->SW or spatial mode reload
                        if (!restoredPreferredTrack && playback.preferredAudioGroup >= 0 && playback.preferredAudioTrack >= 0) {
                            val prefGroup = tracks.groups.getOrNull(playback.preferredAudioGroup)
                            if (prefGroup != null && prefGroup.type == C.TRACK_TYPE_AUDIO &&
                                playback.preferredAudioTrack in 0 until prefGroup.length
                            ) {
                                restoredPreferredTrack = true
                                if (!prefGroup.isTrackSelected(playback.preferredAudioTrack)) {
                                    val ov = TrackSelectionOverride(
                                        prefGroup.mediaTrackGroup,
                                        listOf(playback.preferredAudioTrack),
                                    )
                                    player.trackSelectionParameters = player.trackSelectionParameters
                                        .buildUpon()
                                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                                        .addOverride(ov)
                                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                                        .build()
                                    return
                                }
                            }
                        }
                        // Preserve user's chosen subtitle track (or explicit OFF state) across reloads
                        if (!restoredPreferredSub) {
                            val prefOff = playback.preferredSubtitleDisabled
                            if (prefOff == true) {
                                restoredPreferredSub = true
                                if (!player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) {
                                    player.trackSelectionParameters = player.trackSelectionParameters
                                        .buildUpon()
                                        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                        .build()
                                    return
                                }
                            } else if (playback.preferredSubtitleGroup >= 0 && playback.preferredSubtitleTrack >= 0) {
                                val sg = tracks.groups.getOrNull(playback.preferredSubtitleGroup)
                                if (sg != null && sg.type == C.TRACK_TYPE_TEXT &&
                                    playback.preferredSubtitleTrack in 0 until sg.length
                                ) {
                                    restoredPreferredSub = true
                                    if (!sg.isTrackSelected(playback.preferredSubtitleTrack)) {
                                        val ov = TrackSelectionOverride(
                                            sg.mediaTrackGroup,
                                            listOf(playback.preferredSubtitleTrack),
                                        )
                                        player.trackSelectionParameters = player.trackSelectionParameters
                                            .buildUpon()
                                            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                                            .addOverride(ov)
                                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                            .build()
                                        return
                                    }
                                }
                            }
                        }

                        val audioOpts = NasExoPlayerFactory.extractAudioTracks(tracks)
                        NasAppStore.activeAudioTracks = audioOpts
                        val subOpts = NasExoPlayerFactory.extractSubtitleTracks(tracks)
                        NasAppStore.activeSubtitleTracks = subOpts
                        val selectedCh = audioOpts.firstOrNull { it.selected }?.channels ?: 0
                        playback.audioChannelCount = selectedCh
                        NasAppStore.activeSpatialAudioLabel = bridge.statusBadge(selectedCh)
                        NasAppStore.activeSubtitleLabel = NasExoPlayerFactory.describeSubtitles(tracks)
                        val hdrDesc = NasExoPlayerFactory.describeHdrSource(player.videoFormat)
                        if (hdrDesc.isNotBlank()) NasAppStore.activeHdrLabel = hdrDesc
                        Log.i(
                            TAG,
                            "Tracks updated: audio=${audioOpts.size} (selected=${audioOpts.firstOrNull { it.selected }?.label}) hdr='$hdrDesc' sub='${NasAppStore.activeSubtitleLabel}' (selectedSub=${subOpts.firstOrNull { it.selected }?.label ?: "OFF"})"
                        )
                    }

                    override fun onCues(cueGroup: CueGroup) {
                        val txt = cueGroup.cues.mapNotNull { c ->
                            c.text?.toString()?.replace(ASS_STYLE_TAG_REGEX, "")?.trim()
                        }.filter { it.isNotEmpty() }.joinToString("\n")
                        val bmps = cueGroup.cues.mapNotNull { c ->
                            val b = c.bitmap ?: return@mapNotNull null
                            if (b.isRecycled || b.width <= 0 || b.height <= 0) return@mapNotNull null
                            runCatching {
                                if (!loggedFirstBitmapCue) {
                                    loggedFirstBitmapCue = true
                                    Log.i(TAG, "First bitmap subtitle cue rendered: ${b.width}x${b.height} line=${c.line} h=${c.bitmapHeight}")
                                }
                                SubtitleBitmapCue(
                                    bitmap = b.asImageBitmap(),
                                    line = c.line,
                                    position = c.position,
                                    size = c.size,
                                    bitmapHeight = c.bitmapHeight,
                                )
                            }.getOrNull()
                        }
                        playback.activeSubtitleText = txt
                        playback.activeSubtitleBitmaps = bmps
                    }

                    override fun onRenderedFirstFrame() {
                        if (activePipeline !== holder) return
                        if (holder.mediaEntity.valid && !holder.mediaEntity.selfEnabled) {
                            holder.mediaEntity.enabled = true
                        }
                        playback.isLoading = false
                        val actual = player.currentPosition.coerceAtLeast(0L)
                        // Reset stall clock once first frame renders so initial buffering never triggers a false nudge!
                        playback.stallAnchorMs = actual
                        playback.stallAnchorNs = System.nanoTime()
                        if (playback.pendingSeekTargetMs >= 0L) {
                            Log.i(TAG, "Seek rendered first frame actualMs=$actual (target=${playback.pendingSeekTargetMs})")
                            playback.clearPendingSeek(actual)
                        }
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (activePipeline !== holder) return
                        when (playbackState) {
                            Player.STATE_BUFFERING -> {
                                playback.isBuffering = !playback.isLoading
                                holder.stereoPipeline?.setPlaybackActive(false)
                            }
                            Player.STATE_READY -> {
                                val dur = player.duration
                                if (dur != C.TIME_UNSET && dur > 0L) playback.durationMs = dur
                                if (holder.mediaEntity.valid) holder.mediaEntity.enabled = true
                                playback.isLoading = false
                                playback.isBuffering = false
                                val actual = player.currentPosition.coerceAtLeast(0L)
                                playback.stallAnchorMs = actual
                                playback.stallAnchorNs = System.nanoTime()
                                if (playback.pendingSeekTargetMs >= 0L) {
                                    Log.i(TAG, "Seek STATE_READY actualMs=$actual (target=${playback.pendingSeekTargetMs})")
                                    playback.clearPendingSeek(actual)
                                }
                                bridge.updateDialogueBoost(latestDialogueBoost, player.audioSessionId, playback.audioChannelCount)
                                NasAppStore.activeSpatialAudioLabel = bridge.statusBadge(playback.audioChannelCount)
                                holder.stereoPipeline?.setPlaybackActive(player.isPlaying)
                            }
                            Player.STATE_ENDED -> {
                                playback.isBuffering = false
                                playback.isSeeking = false
                                playback.persistBookmark(overridePosMs = 0L)
                                holder.stereoPipeline?.setPlaybackActive(false)
                                when (latestLoopMode) {
                                    PlayLoopMode.SINGLE_LOOP -> {
                                        player.seekTo(0L)
                                        player.playWhenReady = true
                                    }
                                    PlayLoopMode.LIST_NEXT -> {
                                        playback.isPlaying = false
                                        latestOnMediaEnded?.invoke()
                                    }
                                    PlayLoopMode.STOP_AT_END -> {
                                        playback.isPlaying = false
                                        NasAppStore.videoWantPlaying = false
                                    }
                                }
                            }
                            Player.STATE_IDLE -> Unit
                        }
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (activePipeline !== holder) return
                        playback.isPlaying = isPlaying || (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING)
                        holder.stereoPipeline?.setPlaybackActive(isPlaying)
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (activePipeline !== holder) return
                        val isTransientIo = error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
                            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                            error.errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
                            error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                        if ((entry.origin == EntryOrigin.WEB || entry.origin == EntryOrigin.CLOUD) &&
                            isTransientIo &&
                            playback.ioAutoRetries < 2
                        ) {
                            playback.ioAutoRetries++
                            val keepPos = player.currentPosition.takeIf { it > 0L } ?: startPos
                            NasAppStore.resumePositionMs = keepPos
                            NasAppStore.videoWantPlaying = true
                            Log.w(
                                TAG,
                                "Transient web IO error (${error.errorCodeName}) -> silent CDN failover retry #${playback.ioAutoRetries} @ ${keepPos}ms",
                            )
                            playback.isBuffering = true
                            engineReloadNonce++
                            return
                        }
                        Log.e(TAG, "ExoPlayer error code=${error.errorCodeName} msg=${error.message}", error)
                        playback.isLoading = false
                        playback.isBuffering = false
                        playback.isSeeking = false
                        playback.isPlaying = false
                        holder.stereoPipeline?.setPlaybackActive(false)
                        val hint = when {
                            decoderMode == DecoderMode.HARDWARE -> "（可尝试在「影音设置」切到「智能硬解」或「软件解码」）"
                            decoderMode == DecoderMode.SOFTWARE -> "（可尝试在「影音设置」切回「智能硬解」）"
                            else -> ""
                        }
                        playback.errorMessage = "播放出错 (${error.errorCodeName})$hint"
                    }
                })

                player.setVideoSurface(targetSurface)
                player.volume = if (muted) 0f else 1f
                player.repeatMode = if (latestLoopMode == PlayLoopMode.SINGLE_LOOP) {
                    Player.REPEAT_MODE_ONE
                } else {
                    Player.REPEAT_MODE_OFF
                }
                playback.desiredSpeed = latestSpeed
                player.playbackParameters = PlaybackParameters(latestSpeed)
                // Attach matching external sidecar subtitles (.srt / .ass / .ssa / .vtt) from same folder
                val sidecars = if (entry.origin == EntryOrigin.WEB) {
                    emptyList()
                } else {
                    NasExoPlayerFactory.findSidecarSubtitles(entry, NasAppStore.rawEntries)
                }
                val mediaItem = if (sidecars.isEmpty()) {
                    MediaItem.fromUri(streamUri)
                } else {
                    val subConfigs = sidecars.mapIndexedNotNull { idx, (subEntry, mime) ->
                        val subUri = when (subEntry.origin) {
                            EntryOrigin.LOCAL -> android.net.Uri.fromFile(java.io.File(subEntry.path))
                            EntryOrigin.CLOUD -> {
                                val subMount = if (subEntry.cloudMountId.isNotBlank()) NasAppStore.findCloudMount(subEntry.cloudMountId) else null
                                val r = CloudDriveRepository.resolveMediaStream(subEntry, subMount, NasAppStore.trustSelfSignedLan).getOrNull()
                                r?.url?.takeIf { it.isNotBlank() }?.let { android.net.Uri.parse(it) } ?: return@mapIndexedNotNull null
                            }
                            EntryOrigin.WEB -> subEntry.streamUrl.takeIf { it.isNotBlank() }?.let { android.net.Uri.parse(it) } ?: return@mapIndexedNotNull null
                            EntryOrigin.NAS -> {
                                val subSig = NasAppStore.api.shareSig(subEntry.path).getOrNull()
                                android.net.Uri.parse(NasAppStore.api.rawUrl(subEntry.path, sig = subSig))
                            }
                        }
                        val stem = entry.name.substringBeforeLast('.')
                        val suffix = subEntry.name.substringBeforeLast('.').removePrefix(stem).trim('.', '_', '-', ' ')
                        MediaItem.SubtitleConfiguration.Builder(subUri)
                            .setId("ext_sub:$idx")
                            .setMimeType(mime)
                            .setLabel(suffix.ifBlank { subEntry.name })
                            .setSelectionFlags(if (idx == 0) C.SELECTION_FLAG_DEFAULT else 0)
                            .build()
                    }
                    if (subConfigs.isEmpty()) {
                        MediaItem.fromUri(streamUri)
                    } else {
                        MediaItem.Builder()
                            .setUri(streamUri)
                            .setSubtitleConfigurations(subConfigs)
                            .build()
                    }
                }
                val separateAudioUrl = if (entry.origin == EntryOrigin.WEB &&
                    playback.ioAutoRetries > 0 &&
                    entry.fallbackAudioStreamUrl.isNotBlank()
                ) {
                    entry.fallbackAudioStreamUrl.trim()
                } else {
                    entry.audioStreamUrl.trim()
                }
                if (separateAudioUrl.isNotEmpty()) {
                    val msFactory = NasExoPlayerFactory.createMediaSourceFactory(
                        authHeaders = headers,
                        trustSelfSignedLan = NasAppStore.trustSelfSignedLan,
                    )
                    val videoSource = msFactory.createMediaSource(mediaItem)
                    val audioSource = msFactory.createMediaSource(
                        MediaItem.fromUri(android.net.Uri.parse(separateAudioUrl))
                    )
                    val merged = MergingMediaSource(
                        /* adjustPeriodTimeOffsets= */ true,
                        /* clipDurations= */ true,
                        videoSource,
                        audioSource,
                    )
                    player.setMediaSource(merged, startPos)
                    Log.i(TAG, "Prepared dual-track MergingMediaSource (video+audio) startPos=${startPos}ms")
                } else {
                    player.setMediaItem(mediaItem, startPos)
                }
                if (startPos > 500L) {
                    playback.positionMs = startPos
                }
                player.playWhenReady = wantPlay
                player.prepare()

                playback.exoPlayer = player
                playback.spatialAudioBridge = bridge

                var tick = 0
                playback.autoRecoverAttempts = 0
                playback.stallAnchorMs = startPos
                playback.stallAnchorNs = System.nanoTime()
                while (isActive) {
                    val p = playback.exoPlayer
                    if (p != null) {
                        val dur = p.duration
                        if (dur != C.TIME_UNSET && dur > 0L) {
                            playback.durationMs = dur
                            val bufPos = p.bufferedPosition.coerceAtLeast(0L)
                            playback.bufferedFraction = (bufPos.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                        }
                        if (!playback.isSeekPending() && p.playbackState != Player.STATE_IDLE) {
                            val pos = p.currentPosition.coerceAtLeast(0L)
                            playback.positionMs = pos
                            val nowNs = System.nanoTime()
                            if (p.playbackState == Player.STATE_READY) {
                                NasAppStore.resumePositionMs = pos
                                if (p.playWhenReady) {
                                    // Require >= 1.5s continuous advance before resetting recovery counter
                                    // (prevents 12ms keyframe jitter from looping resync #1 forever!)
                                    if (playback.stallAnchorMs < 0L || abs(pos - playback.stallAnchorMs) >= 1_500L) {
                                        playback.stallAnchorMs = pos
                                        playback.stallAnchorNs = nowNs
                                        playback.autoRecoverAttempts = 0
                                    } else if ((nowNs - playback.stallAnchorNs) > 3_800_000_000L) {
                                        playback.autoRecoverAttempts++
                                        if (playback.autoRecoverAttempts == 1) {
                                            Log.w(TAG, "Clock stall @ ${pos}ms; escalating #1 nudge +450ms")
                                            playback.resyncInPlace(p, pos + 450L, keepPlaying = true)
                                        } else if (playback.autoRecoverAttempts == 2) {
                                            NasAppStore.resumePositionMs = pos
                                            NasAppStore.videoWantPlaying = true
                                            if (latestSpatialAudioMode == SpatialAudioModePref.OBJECT_3D) {
                                                Log.w(TAG, "Clock stall persisted in OBJECT_3D; auto-falling back to CINEMA_SURROUND")
                                                NasAppStore.showToast("3D 实体音频阻塞，已自动切至杜比影院稳定模式")
                                                NasAppStore.updateSpatialAudioMode(SpatialAudioModePref.CINEMA_SURROUND)
                                            } else {
                                                Log.w(TAG, "Clock stall persisted @ ${pos}ms; escalating #2 full ExoPlayer rebuild")
                                                engineReloadNonce++
                                            }
                                            break
                                        }
                                    }
                                } else {
                                    playback.stallAnchorMs = pos
                                    playback.stallAnchorNs = nowNs
                                }
                            }
                        }
                    }
                    if (++tick % 4 == 0 && !holder.usingDirectFallback) {
                        val pipe = holder.stereoPipeline
                        NasAppStore.refreshStereoStatusLabel(
                            fps = pipe?.measuredFps ?: 0,
                            sourceFps = pipe?.measuredSourceFps ?: 0,
                        )
                    }
                    // Periodically save per-video resume bookmark every 5 seconds during active playback
                    if (tick % 20 == 0) {
                        val pSave = playback.exoPlayer
                        if (pSave != null && pSave.playbackState == Player.STATE_READY && !playback.isSeekPending()) {
                            playback.persistBookmark(pSave.currentPosition.coerceAtLeast(0L))
                        }
                    }
                    delay(250)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.e(TAG, "ExoPlayer init failed", e)
                playback.isLoading = false
                playback.errorMessage = "视频初始化失败：${e.message}"
            } finally {
                if (createdPlayer != null && playback.exoPlayer === createdPlayer) {
                    releaseExoPlayer(playback, saveResume = false)
                } else {
                    runCatching { createdPlayer?.release() }
                    runCatching { createdBridge?.release() }
                }
            }
        }
    }

    val baseModifier = modifier
        .fillMaxSize()
        .onSizeChanged { viewSizePx = it }
        .let { if (depthDp > 0.dp) it.depth(depthDp) else it }

    val spatialModifier = if (enablePointerInteraction) {
        baseModifier.pointerInput(Unit) {
            val previous = mutableMapOf<Long, Vector3>()
            val downPos = mutableMapOf<Long, Vector3>()
            var totalDragDist = 0f
            detectSpatialPointerEvent(
                context,
                TargetEntity.any { it == hitEntity },
            ) { events ->
                val before = previous.toMap()
                var releasedTap = false
                for (ev in events) {
                    val id = ev.pointerId.value
                    val pt = Vector3(ev.x, ev.y, ev.z)
                    if (ev.pressed) {
                        if (id !in downPos) {
                            downPos[id] = pt
                            if (downPos.size == 1) totalDragDist = 0f
                        }
                        previous[id] = pt
                    } else {
                        val start = downPos.remove(id)
                        previous.remove(id)
                        // Generous tap tolerance for eye-tracking + hand pinch to hide controls cleanly
                        if (start != null && downPos.isEmpty() && totalDragDist < 36f) {
                            releasedTap = true
                        }
                    }
                }
                if (before.keys == previous.keys && previous.isNotEmpty()) {
                    val ids = previous.keys.toList()
                    if (ids.size >= 2 && !latestIsVideo) {
                        val prevDist = (before.getValue(ids[1]) - before.getValue(ids[0])).length()
                        val curDist = (previous.getValue(ids[1]) - previous.getValue(ids[0])).length()
                        if (prevDist > 1e-3f && curDist > 1e-3f) {
                            val ratio = (curDist / prevDist).coerceIn(0.85f, 1.18f)
                            if (abs(ratio - 1f) > 0.004f) {
                                totalDragDist += 40f
                                latestOnZoomMultiply?.invoke(ratio)
                            }
                        }
                    } else if (!latestIsVideo && latestZoom > 1.02f) {
                        // Pan inside zoomed-in image only; never drag-rotate video or image angle!
                        val id = ids.first()
                        val delta = previous.getValue(id) - before.getValue(id)
                        totalDragDist += delta.length()
                        val scale = 0.0022f / latestZoom
                        latestOnPanBy?.invoke(
                            (-delta.x * scale).coerceIn(-0.08f, 0.08f),
                            (-delta.y * scale).coerceIn(-0.08f, 0.08f),
                        )
                    } else {
                        val id = ids.first()
                        val delta = previous.getValue(id) - before.getValue(id)
                        totalDragDist += delta.length()
                    }
                }
                if (releasedTap) {
                    latestOnSurfaceTap?.invoke()
                }
                events.isNotEmpty()
            }
        }
    } else baseModifier

    SpatialView(
        modifier = spatialModifier,
        initial = { content, panels ->
            // World-fixed 360° panorama entities (never parented to head, no collision/interactable so never dragged!)
            if (isStage && skyEntity != null) {
                usingCutoutDome = false
                skyEntity.components.set(TransformComponent().apply {
                    position = Vector3(0f, 1.5f, 0f)
                    setEulerAngles(EulerAngles(0f, 0f, 0f))
                })
                skyEntity.components.set(SortAsUIElementComponent(distanceBias = -140f))
                skyEntity.enabled = false
                content.addEntity(skyEntity)
            }
            if (isStage && skyFrontEntity != null) {
                skyFrontEntity.components.set(TransformComponent().apply {
                    position = Vector3(0f, 1.5f, 0f)
                    setEulerAngles(EulerAngles(0f, 0f, 0f))
                })
                // Sort strictly IN FRONT of 4K base dome (-140f) and strictly BEHIND dimming veil (-100f)
                skyFrontEntity.components.set(SortAsUIElementComponent(distanceBias = -135f))
                skyFrontEntity.enabled = false
                content.addEntity(skyFrontEntity)
            }
            if (isStage && backingEntity != null && backdropMesh != null) {
                // Start with opaque black when booting directly into a photo sky so initial ~150 ms decode never flashes passthrough
                val initOpaque = stageEnvironment == CinemaEnvironment.DARKROOM ||
                    stageEnvironment.isPhotoSky ||
                    stageDimming >= 0.96f
                usingOpaqueBackdrop = initOpaque
                val initMat = if (initOpaque) backdropOpaqueMat else backdropMat
                if (initMat != null) {
                    backingEntity.components.set(ModelComponent(backdropMesh, initMat))
                }
                backingEntity.components.set(TransformComponent().apply {
                    position = Vector3(0f, 1.5f, 0f)
                })
                // Sort strictly IN FRONT of skyEntity (-140f) and strictly BEHIND 2D AttachmentPanels (0f)
                backingEntity.components.set(SortAsUIElementComponent(distanceBias = -100f))
                backingEntity.enabled = stageEnvironment == CinemaEnvironment.DARKROOM ||
                    stageEnvironment.isPhotoSky ||
                    stageDimming > 0.01f
                content.addEntity(backingEntity)
            }
            if (isStage && floorEntity != null && floorMesh != null && floorMat != null) {
                floorEntity.components.set(ModelComponent(floorMesh, floorMat))
                floorEntity.components.set(TransformComponent().apply {
                    position = Vector3(0f, 0.02f, -2.0f)
                    setEulerAngles(EulerAngles(-90f, 0f, 0f))
                })
                floorEntity.components.set(SortAsUIElementComponent(distanceBias = -60f))
                floorEntity.enabled = stageDimming > 0.38f && stageDimming < 0.98f
                content.addEntity(floorEntity)
            }

            hostEntity.components.set(TransformComponent().apply {
                position = if (isStage) stageCenter else Vector3.ZERO
            })
            if (enablePointerInteraction) {
                val factor = if (isStage || fullHitArea) 1.00f else 0.84f
                hitEntity.components.set(TransformComponent().apply {
                    position = Vector3(0f, 0f, if (isStage) 0f else -0.015f)
                    scaleVector = Vector3(fitW * factor, fitH * factor, 1f)
                })
                hitEntity.components.set(CollisionComponent(listOf(hitShape), hitPhysics))
                hitEntity.components.set(InteractableComponent())
                hostEntity.addChild(hitEntity)
            }
            content.addEntity(hostEntity)

            if (dockAttachmentId != null) {
                panels.entity(dockAttachmentId)?.let { dock ->
                    dock.setName(dockAttachmentId)
                    dock.components[TransformComponent::class.java]?.apply {
                        position = dockPosition
                        setEulerAngles(EulerAngles(dockPitchDeg, 0f, 0f))
                    }
                    dock.enabled = dockVisible
                    dockEntityRef = dock
                    content.addEntity(dock)
                }
            }
            if (orbAttachmentId != null) {
                panels.entity(orbAttachmentId)?.let { orb ->
                    orb.setName(orbAttachmentId)
                    orb.components[TransformComponent::class.java]?.apply {
                        position = orbPosition
                        setEulerAngles(EulerAngles(orbPitchDeg, 0f, 0f))
                    }
                    orb.enabled = orbVisible
                    orbEntityRef = orb
                    content.addEntity(orb)
                }
            }
            if (subtitleAttachmentId != null) {
                panels.entity(subtitleAttachmentId)?.let { sub ->
                    sub.setName(subtitleAttachmentId)
                    sub.components[TransformComponent::class.java]?.apply {
                        position = subtitlePosition
                        setEulerAngles(EulerAngles(subtitlePitchDeg, 0f, 0f))
                    }
                    sub.enabled = subtitleVisible
                    subtitleEntityRef = sub
                    content.addEntity(sub)
                }
            }

            spatialAttached = true
        },
        update = { content, panels ->
            if (!isStage && viewSizePx.width > 0 && viewSizePx.height > 0) {
                runCatching {
                    val vh = viewSizePx.height.toFloat()
                    val topY = topInsetPx.toFloat().coerceIn(0f, vh * 0.42f)
                    val botY = (vh - bottomInsetPx.toFloat()).coerceIn(topY + 80f, vh)
                    val local = content.localSpatialCoordinateSpace
                    val topLeft = content.convertPosition(Vector3(0f, topY, 0f), ViewCoordinateSpace.Local, local)
                    val botRight = content.convertPosition(
                        Vector3(viewSizePx.width.toFloat(), botY, 0f),
                        ViewCoordinateSpace.Local,
                        local,
                    )
                    val marginScale = if (fullHitArea) 0.98f else 0.94f
                    val mw = abs(botRight.x - topLeft.x) * marginScale
                    val mh = abs(topLeft.y - botRight.y) * marginScale
                    val cy = (topLeft.y + botRight.y) * 0.5f
                    if (mw.isFinite() && mh.isFinite() && cy.isFinite() && mw > 0.08f && mh > 0.08f) {
                        if (abs(mw - measuredWidthM) > 0.004f) measuredWidthM = mw
                        if (abs(mh - measuredHeightM) > 0.004f) measuredHeightM = mh
                        if (abs(cy - measuredCenterY) > 0.002f) measuredCenterY = cy
                    }
                }
            }

            hostEntity.components[TransformComponent::class.java]?.apply {
                if (activeVrInStage) {
                    position = Vector3(0f, 1.54f, 0f)
                    setEulerAngles(EulerAngles(vrPitchOffsetDeg, vrYawOffsetDeg, 0f))
                } else {
                    position = if (isStage) stageCenter else Vector3(0f, measuredCenterY, 0f)
                    setEulerAngles(EulerAngles(basePitchDeg, 0f, 0f))
                }
            }
            if (enablePointerInteraction && hitEntity.valid) {
                if (activeVrInStage) {
                    hitEntity.components[TransformComponent::class.java]?.apply {
                        position = Vector3(0f, 0f, -2.6f)
                        scaleVector = Vector3(3.4f, 2.2f, 1f)
                    }
                } else {
                    val marginFactor = if (isStage || fullHitArea) 1.00f else 0.82f
                    hitEntity.components[TransformComponent::class.java]?.apply {
                        position = Vector3(0f, 0f, if (isStage) 0f else -0.015f)
                        scaleVector = Vector3(
                            (fitW * marginFactor).coerceAtLeast(0.08f),
                            (fitH * marginFactor).coerceAtLeast(0.08f),
                            1f,
                        )
                    }
                }
            }
            if (dockAttachmentId != null) {
                panels.entity(dockAttachmentId)?.let { dock ->
                    dock.components[TransformComponent::class.java]?.apply {
                        position = dockPosition
                        setEulerAngles(EulerAngles(dockPitchDeg, 0f, 0f))
                    }
                    if (dock.selfEnabled != dockVisible) {
                        dock.enabled = dockVisible
                    }
                }
            }
            if (orbAttachmentId != null) {
                panels.entity(orbAttachmentId)?.let { orb ->
                    orb.components[TransformComponent::class.java]?.apply {
                        position = orbPosition
                        setEulerAngles(EulerAngles(orbPitchDeg, 0f, 0f))
                    }
                    if (orb.selfEnabled != orbVisible) {
                        orb.enabled = orbVisible
                    }
                }
            }
            if (subtitleAttachmentId != null) {
                panels.entity(subtitleAttachmentId)?.let { sub ->
                    sub.components[TransformComponent::class.java]?.apply {
                        position = subtitlePosition
                        setEulerAngles(EulerAngles(subtitlePitchDeg, 0f, 0f))
                    }
                    if (sub.selfEnabled != subtitleVisible) {
                        sub.enabled = subtitleVisible
                    }
                }
            }
        },
        attachments = attachments ?: {},
    )
}

private fun releaseExoPlayer(playback: SpatialPlaybackHandle, saveResume: Boolean) {
    // Mark bridge releasing BEFORE p.release() so any concurrent AudioTrack creation returns immediately
    playback.spatialAudioBridge?.markReleasing()
    val p = playback.exoPlayer
    if (p != null) {
        if (saveResume) {
            runCatching {
                val cur = p.currentPosition
                if (cur > 0L || playback.durationMs > 0L) {
                    val safeCur = cur.coerceAtLeast(0L)
                    NasAppStore.resumePositionMs = safeCur
                    playback.persistBookmark(safeCur)
                }
            }
        }
        runCatching { p.stop() }
        runCatching { p.clearVideoSurface() }
        runCatching { p.release() }
        playback.exoPlayer = null
    }
    playback.stereoPipelineRef?.setPlaybackActive(false)
    playback.spatialAudioBridge?.let { b ->
        runCatching { b.release() }
        playback.spatialAudioBridge = null
    }
    playback.isPlaying = false
    playback.isBuffering = false
    playback.isSeeking = false
    playback.pendingSeekTargetMs = -1L
}

private fun drawBitmapToSurface(surface: Surface, bitmap: Bitmap) {
    runCatching {
        val canvas: Canvas = surface.lockCanvas(null)
        try {
            canvas.drawColor(AndroidColor.BLACK)
            val dst = Rect(0, 0, canvas.width, canvas.height)
            canvas.drawBitmap(bitmap, null, dst, null)
        } finally {
            surface.unlockCanvasAndPost(canvas)
        }
    }
}
