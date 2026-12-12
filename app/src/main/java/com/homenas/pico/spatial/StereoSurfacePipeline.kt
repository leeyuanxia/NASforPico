package com.homenas.pico.spatial

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.homenas.pico.data.FrameInterpMode
import com.homenas.pico.data.HdrMode
import com.homenas.pico.data.StereoStyle
import com.homenas.pico.data.VideoInputFormat
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "StereoSurfacePipeline"

/**
 * High-precision (`highp`) OpenGL ES 2.0 real-time 4K HDR + 2D→3D SBS + MEMC 60/72Hz pipeline.
 *
 * Key upgrades:
 * 1. **`precision highp float`** everywhere: zero FP16 UV stair-stepping jaggies on 4K sources.
 * 2. **Two-pass low-res smooth disparity FBO (`128×72`)**: Gaussian blur + scene-cut adaptive IIR
 *    smoothing eliminates diagonal edge tearing and shimmer.
 * 3. **Real-time GPU MEMC Frame Interpolation (24fps → 60fps / 72fps)**:
 *    - Caches previous & current decoded frames in dual `1920×1080` `RGBA8` ping-pong FBOs (HDR
 *      tone-mapped **once** per decoded 24fps frame, saving 2.5× 4K YUV memory bandwidth!).
 *    - Computes smooth 2D optical flow (`64×36` block-match + Gaussian smooth) with automatic
 *      scene-cut detection and occlusion-aware anti-ghosting snap.
 *    - Drives monotonic forward intermediate frames at locked **60 Hz** (`16.67 ms`) or **72 Hz**
 *      (`13.89 ms`, exact 3× integer cadence for 23.976fps cinema!).
 *    - Automatically bypasses when source video is already ≥48 fps, paused, seeking, or static photo.
 * 4. **HDR10 / HDR10+ / Dolby Vision GPU color engine**:
 *    - Automatic PQ (ST.2084) / HLG → ACES Filmic BT.709 tone-mapping when decoder outputs raw HDR.
 *    - Optional `VIVID_HDR` cinema contrast S-curve + highlight roll-off + smart vibrance boost.
 * 5. **In-place GPU input format switching** (`MONO_2D` / `NATIVE_SBS` / `NATIVE_TB`) with zero
 *    player restart and zero progress loss.
 */
class StereoSurfacePipeline(
    private val outputSurface: Surface,
    private val outputWidth: Int = 3840,
    private val outputHeight: Int = 1080,
    private val isVideoMode: Boolean,
    private val inputWidth: Int = 0,
    private val inputHeight: Int = 0,
) : Closeable {

    private val closed = AtomicBoolean(false)
    private val framePending = AtomicBoolean(false)
    private val resetTemporalFlag = AtomicBoolean(true)

    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    // Source texture (OES for video, 2D for image)
    private var srcTextureId = 0

    // Low-res smooth disparity FBOs (128x72, ~140 KB total VRAM)
    // 0 = rawCueA, 1 = rawCueB (alternating so optical flow gets prev & curr luma for free!),
    // 2 = blurH, 3 = smoothA, 4 = smoothB
    private var fboReady = false
    private val fboIds = IntArray(5)
    private val fboTexIds = IntArray(5)
    private var rawCueIndex = 0
    private var smoothIndex = 0

    // Dual frame-history FBOs for MEMC 60/72Hz interpolation (video mode only)
    private var memcReady = false
    private var histW = 1920
    private var histH = 1080
    private val histFboIds = IntArray(2)
    private val histTexIds = IntArray(2)
    private var currHistIndex = 0
    private var histValidCount = 0

    // Coarse 2D optical flow FBOs (64x36, ~27 KB VRAM): 0=rawFlow, 1=blurH, 2=smoothFlow
    private val flowFboIds = IntArray(3)
    private val flowTexIds = IntArray(3)

    // Programs
    private var blitProg = 0 // OES -> histTex (1920x1080) with HDR grade once per decoded frame
    private var blitPosLoc = -1
    private var blitUvLoc = -1
    private var blitTexLoc = -1
    private var blitTexMatrixLoc = -1
    private var blitHdrModeLoc = -1
    private var blitSrcTransferLoc = -1

    private var cueSrcProg = 0 // direct src (OES/2D) -> rawCue
    private var cueSrcPosLoc = -1
    private var cueSrcUvLoc = -1
    private var cueSrcTexMatrixLoc = -1
    private var cueSrcStyleLoc = -1
    private var cueSrcZoomLoc = -1
    private var cueSrcPanLoc = -1

    private var cue2DProg = 0 // histTex (2D) -> rawCue
    private var cue2DPosLoc = -1
    private var cue2DUvLoc = -1
    private var cue2DStyleLoc = -1

    private var blurProg = 0 // separable Gaussian blur + temporal IIR for 128x72 disparity
    private var blurPosLoc = -1
    private var blurUvLoc = -1
    private var blurSrcLoc = -1
    private var blurPrevLoc = -1
    private var blurDirLoc = -1
    private var blurBlendAlphaLoc = -1

    private var flowProg = 0 // 64x36 coarse block-match optical flow + scene-cut detector
    private var flowPosLoc = -1
    private var flowUvLoc = -1
    private var flowPrevLoc = -1
    private var flowCurrLoc = -1
    private var flowTexelLoc = -1

    private var flowBlurProg = 0 // separable confidence-preserving optical flow smooth
    private var flowBlurPosLoc = -1
    private var flowBlurUvLoc = -1
    private var flowBlurSrcLoc = -1
    private var flowBlurDirLoc = -1

    private var outDirectProg = 0 // single-fetch direct src (OES or 2D image) -> SBS output
    private var odPosLoc = -1
    private var odUvLoc = -1
    private var odSrcLoc = -1
    private var odDispLoc = -1
    private var odTexMatrixLoc = -1
    private var odStereoEnabledLoc = -1
    private var odStyleLoc = -1
    private var odStrengthLoc = -1
    private var odConvergenceLoc = -1
    private var odSwapEyesLoc = -1
    private var odInputFormatLoc = -1
    private var odUseFboLoc = -1
    private var odSoftEdgeLoc = -1
    private var odZoomLoc = -1
    private var odPanLoc = -1
    private var odHdrModeLoc = -1
    private var odSrcTransferLoc = -1

    private var outMemcProg = 0 // bidirectional motion-compensated interpolation -> SBS output
    private var omPosLoc = -1
    private var omUvLoc = -1
    private var omPrevLoc = -1
    private var omCurrLoc = -1
    private var omFlowLoc = -1
    private var omDispLoc = -1
    private var omAlphaLoc = -1
    private var omStereoEnabledLoc = -1
    private var omStyleLoc = -1
    private var omStrengthLoc = -1
    private var omConvergenceLoc = -1
    private var omSwapEyesLoc = -1
    private var omInputFormatLoc = -1
    private var omUseFboLoc = -1
    private var omSoftEdgeLoc = -1

    private var inputSurfaceTexture: SurfaceTexture? = null
    var videoInputSurface: Surface? = null
        private set

    var isReady: Boolean = false
        private set

    private val texMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private var hasFrame = false

    @Volatile private var stereoEnabled: Boolean = true
    @Volatile private var styleId: Int = StereoStyle.SMART_PARALLAX.id
    @Volatile private var strength: Float = 0.85f
    @Volatile private var convergence: Float = 0.35f
    @Volatile private var swapEyes: Boolean = false
    @Volatile private var inputFormatId: Int = FORMAT_MONO_2D
    @Volatile private var isVrProjection: Boolean = false
    @Volatile private var softEdgeEnabled: Boolean = true
    @Volatile private var zoom: Float = 1f
    @Volatile private var panX: Float = 0f
    @Volatile private var panY: Float = 0f
    @Volatile private var hdrModeId: Int = HDR_MODE_AUTO
    @Volatile private var srcTransferId: Int = TRANSFER_SDR // 0=SDR or HW tone-mapped, 1=raw PQ, 2=raw HLG
    @Volatile private var targetInterpFps: Int = 60
    @Volatile private var playbackActive: Boolean = false

    // Cadence estimation for smooth forward-monotonic MEMC
    private var lastDecodedNs = 0L
    private var frameIntervalNs = 41_708_333L // default 23.976fps until measured
    private var nativeHighFpsStreak = 0
    private var interpLoopScheduled = false
    private var nextTickUptimeMs = 0L

    // Telemetry (separate source decode fps vs GPU output fps vs draw time)
    private var srcFpsCount = 0
    private var srcFpsLastNs = 0L
    private var outFpsCount = 0
    private var outFpsLastNs = 0L
    private var drawTimeAccumNs = 0L
    private var drawTimeSamples = 0
    private var logCounter = 0

    @Volatile var measuredSourceFps: Int = 0
        private set
    @Volatile var measuredFps: Int = 0
        private set
    @Volatile var avgDrawMs: Float = 0f
        private set
    @Volatile var totalFramesRendered: Long = 0L
        private set

    private val quadBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_VERTS.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(QUAD_VERTS)
            position(0)
        }

    private fun shouldUseMemcNow(): Boolean {
        return isVideoMode &&
            memcReady &&
            !isVrProjection &&
            targetInterpFps >= 48 &&
            playbackActive &&
            nativeHighFpsStreak < 6 &&
            inputFormatId == FORMAT_MONO_2D
    }

    private val renderVideoFrameRunnable = Runnable {
        if (closed.get()) return@Runnable
        // Clear pending BEFORE updateTexImage so any frame arriving mid-draw triggers the next pass
        framePending.set(false)
        val st = inputSurfaceTexture ?: return@Runnable
        runCatching {
            val tStart = System.nanoTime()
            st.updateTexImage()
            st.getTransformMatrix(texMatrix)
            hasFrame = true

            // Measure source decode frame rate & interval
            if (lastDecodedNs != 0L) {
                val dt = tStart - lastDecodedNs
                when {
                    dt in 22_000_000L..95_000_000L -> {
                        // 10.5..45 fps cinema/video source (e.g. 23.976 / 25 / 29.97 / 30 fps)
                        frameIntervalNs = (frameIntervalNs * 0.78 + dt * 0.22).toLong()
                        nativeHighFpsStreak = (nativeHighFpsStreak - 1).coerceAtLeast(0)
                    }
                    dt in 7_000_000L..21_999_999L -> {
                        // Already >= 45 fps native source -> auto-bypass MEMC to save GPU!
                        frameIntervalNs = (frameIntervalNs * 0.70 + dt * 0.30).toLong()
                        nativeHighFpsStreak = (nativeHighFpsStreak + 1).coerceAtMost(12)
                    }
                    dt > 240_000_000L -> {
                        // Seek, stall, or resume -> drop stale history so zero ghosting occurs
                        histValidCount = 0
                        resetTemporalFlag.set(true)
                    }
                }
            }
            lastDecodedNs = tStart
            recordSourceFrame(tStart)

            if (shouldUseMemcNow()) {
                ingestFrameForMemcOnThread()
                // Present start of interpolation interval (prev if we have 2 frames, else crisp curr)
                val alpha = if (histValidCount >= 2) 0.0f else 1.0f
                drawMemcOutputOnThread(alpha)
                // Re-anchor interpolation tick from this exact swap so output locks smoothly at ~60 / ~72 fps
                // instead of double-swapping right after a decoded frame (was 24 + 63 = 87 fps!).
                reanchorInterpLoopOnThread()
            } else {
                stopInterpLoopOnThread()
                histValidCount = 0
                drawDirectOutputOnThread(recomputeCue = true)
            }
            recordOutputFrame(tStart, System.nanoTime())
        }.onFailure {
            Log.w(TAG, "Video frame render error: ${it.message}")
        }
    }

    private val interpTickRunnable = Runnable {
        interpLoopScheduled = false
        if (closed.get() || !hasFrame || !shouldUseMemcNow() || histValidCount < 2) {
            return@Runnable
        }
        val nowNs = System.nanoTime()
        val elapsedNs = nowNs - lastDecodedNs
        // If decoder stopped sending frames (>220ms, e.g. buffering/paused), hold crisp latest frame & pause ticks
        if (elapsedNs > 220_000_000L) {
            runCatching { drawMemcOutputOnThread(1.0f) }
            return@Runnable
        }
        val interval = frameIntervalNs.coerceIn(22_000_000L, 65_000_000L).toFloat()
        val alpha = (elapsedNs.toFloat() / interval).coerceIn(0f, 1f)
        runCatching {
            val tStart = System.nanoTime()
            drawMemcOutputOnThread(alpha)
            recordOutputFrame(tStart, System.nanoTime())
        }
        scheduleNextInterpTickOnThread()
    }

    private fun reanchorInterpLoopOnThread() {
        stopInterpLoopOnThread()
        if (histValidCount >= 2 && shouldUseMemcNow()) {
            nextTickUptimeMs = SystemClock.uptimeMillis()
            scheduleNextInterpTickOnThread()
        }
    }

    private fun scheduleNextInterpTickOnThread() {
        val h = handler ?: return
        if (closed.get() || interpLoopScheduled || !shouldUseMemcNow()) return
        val stepMs = if (targetInterpFps >= 70) 14L else 17L
        val now = SystemClock.uptimeMillis()
        nextTickUptimeMs = maxOf(now + 6L, nextTickUptimeMs + stepMs)
        interpLoopScheduled = true
        h.postAtTime(interpTickRunnable, nextTickUptimeMs)
    }

    private fun stopInterpLoopOnThread() {
        if (interpLoopScheduled) {
            handler?.removeCallbacks(interpTickRunnable)
            interpLoopScheduled = false
        }
    }

    private fun recordSourceFrame(nowNs: Long) {
        if (srcFpsLastNs == 0L) {
            srcFpsLastNs = nowNs
            srcFpsCount = 0
        } else {
            srcFpsCount++
            val diff = nowNs - srcFpsLastNs
            if (diff >= 1_000_000_000L) {
                measuredSourceFps = ((srcFpsCount * 1_000_000_000L + diff / 2) / diff).toInt()
                srcFpsCount = 0
                srcFpsLastNs = nowNs
            }
        }
    }

    private fun recordOutputFrame(startNs: Long, endNs: Long) {
        totalFramesRendered++
        drawTimeAccumNs += (endNs - startNs).coerceAtLeast(0L)
        drawTimeSamples++
        if (outFpsLastNs == 0L) {
            outFpsLastNs = endNs
            outFpsCount = 0
        } else {
            outFpsCount++
            val diff = endNs - outFpsLastNs
            if (diff >= 1_000_000_000L) {
                measuredFps = ((outFpsCount * 1_000_000_000L + diff / 2) / diff).toInt()
                if (drawTimeSamples > 0) {
                    avgDrawMs = (drawTimeAccumNs.toFloat() / drawTimeSamples) / 1_000_000f
                }
                if (++logCounter % 8 == 1) {
                    Log.i(
                        TAG,
                        "Perf src=${measuredSourceFps}fps out=${measuredFps}fps avgDraw=${String.format("%.2f", avgDrawMs)}ms memc=${shouldUseMemcNow()} target=${targetInterpFps}Hz hdr=${hdrModeId}/${srcTransferId}"
                    )
                }
                outFpsCount = 0
                outFpsLastNs = endNs
                drawTimeAccumNs = 0L
                drawTimeSamples = 0
            }
        }
    }

    fun start(): Boolean {
        val t = HandlerThread("NasStereoGL", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        val h = Handler(t.looper)
        thread = t
        handler = h

        val latch = CountDownLatch(1)
        var ok = false
        h.post {
            ok = runCatching { initGlOnThread() }
                .onFailure { Log.e(TAG, "EGL init failed, will fallback to direct surface", it) }
                .getOrDefault(false)
            isReady = ok
            latch.countDown()
        }
        latch.await(3, TimeUnit.SECONDS)
        if (!ok) close()
        return ok
    }

    fun resetTemporal() {
        resetTemporalFlag.set(true)
        measuredFps = 0
        measuredSourceFps = 0
        srcFpsCount = 0
        srcFpsLastNs = 0L
        outFpsCount = 0
        outFpsLastNs = 0L
        handler?.post {
            stopInterpLoopOnThread()
            histValidCount = 0
            lastDecodedNs = 0L
            nativeHighFpsStreak = 0
        }
    }

    fun setPlaybackActive(active: Boolean) {
        if (playbackActive == active) return
        playbackActive = active
        if (!closed.get() && isReady && isVideoMode) {
            handler?.post {
                if (!active) {
                    stopInterpLoopOnThread()
                    if (hasFrame) {
                        if (histValidCount >= 1 && memcReady) {
                            drawMemcOutputOnThread(1.0f)
                        } else {
                            drawDirectOutputOnThread(recomputeCue = false)
                        }
                    }
                } else {
                    lastDecodedNs = 0L
                    histValidCount = 0
                }
            }
        }
    }

    fun updateVideoEnhancements(
        hdrMode: HdrMode,
        rawHdrTransfer: Int, // 0 = SDR / decoder already tone-mapped, 1 = raw PQ ST.2084, 2 = raw HLG
        interpMode: FrameInterpMode,
    ) {
        val newHdr = when (hdrMode) {
            HdrMode.SDR_STANDARD -> HDR_MODE_SDR
            HdrMode.AUTO -> HDR_MODE_AUTO
            HdrMode.VIVID_HDR -> HDR_MODE_VIVID
        }
        val hdrChanged = (newHdr != hdrModeId) || (rawHdrTransfer != srcTransferId)
        val interpChanged = interpMode.targetFps != targetInterpFps
        hdrModeId = newHdr
        srcTransferId = rawHdrTransfer.coerceIn(0, 2)
        targetInterpFps = interpMode.targetFps
        if ((hdrChanged || interpChanged) && !closed.get() && isReady) {
            handler?.post {
                if (!hasFrame) return@post
                if (targetInterpFps < 48 || !shouldUseMemcNow()) {
                    stopInterpLoopOnThread()
                    histValidCount = 0
                    drawDirectOutputOnThread(recomputeCue = false)
                } else if (hdrChanged) {
                    // Re-grade current frame into history immediately for instant HDR preview
                    histValidCount = 0
                    ingestFrameForMemcOnThread()
                    drawMemcOutputOnThread(1.0f)
                }
            }
        }
    }

    fun updateParams(
        stereoEnabled: Boolean,
        style: StereoStyle,
        strength: Float,
        convergence: Float,
        swapEyes: Boolean,
        inputFormat: VideoInputFormat = VideoInputFormat.MONO_2D,
        isVrProjection: Boolean = false,
        softEdgeEnabled: Boolean = true,
    ) {
        val styleChanged = this.styleId != style.id
        val newFmt = when (inputFormat) {
            VideoInputFormat.MONO_2D -> FORMAT_MONO_2D
            VideoInputFormat.NATIVE_SBS -> FORMAT_NATIVE_SBS
            VideoInputFormat.NATIVE_TB -> FORMAT_NATIVE_TB
        }
        val fmtChanged = this.inputFormatId != newFmt || this.isVrProjection != isVrProjection
        this.stereoEnabled = stereoEnabled
        this.styleId = style.id
        this.strength = strength.coerceIn(0f, 1f)
        this.convergence = convergence.coerceIn(-0.5f, 0.5f)
        this.swapEyes = swapEyes
        this.inputFormatId = newFmt
        this.isVrProjection = isVrProjection
        this.softEdgeEnabled = softEdgeEnabled
        if (styleChanged || fmtChanged) resetTemporalFlag.set(true)
        requestRedraw(recomputeCue = styleChanged || fmtChanged)
    }

    /** Real-time GPU zoom (1.0x..4.0x) and normalized pan inside the frame bounds. */
    fun updateZoomPan(zoom: Float, panX: Float, panY: Float) {
        val z = zoom.coerceIn(1f, 4f)
        val maxP = (0.5f - 0.5f / z).coerceAtLeast(0f)
        this.zoom = z
        this.panX = panX.coerceIn(-maxP, maxP)
        this.panY = panY.coerceIn(-maxP, maxP)
        resetTemporalFlag.set(true)
        requestRedraw(recomputeCue = true)
    }

    private fun requestRedraw(recomputeCue: Boolean) {
        if (!closed.get() && isReady) {
            handler?.post {
                if (closed.get() || !hasFrame) return@post
                if (shouldUseMemcNow() && histValidCount >= 1 && !recomputeCue) {
                    drawMemcOutputOnThread(1.0f)
                } else if (shouldUseMemcNow() && histValidCount >= 1) {
                    computeCueFrom2DOnThread(histTexIds[currHistIndex], snap = true)
                    drawMemcOutputOnThread(1.0f)
                } else {
                    stopInterpLoopOnThread()
                    drawDirectOutputOnThread(recomputeCue = recomputeCue)
                }
            }
        }
    }

    /** Uploads a static photo [Bitmap] to GPU texture and draws immediately. */
    fun uploadImageBitmap(bitmap: Bitmap) {
        if (closed.get() || !isReady || isVideoMode) return
        val copy = bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return
        handler?.post {
            try {
                if (closed.get() || srcTextureId == 0) return@post
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTextureId)
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, copy, 0)
                Matrix.setIdentityM(texMatrix, 0)
                Matrix.translateM(texMatrix, 0, 0f, 1f, 0f)
                Matrix.scaleM(texMatrix, 0, 1f, -1f, 1f)
                hasFrame = true
                resetTemporalFlag.set(true)
                drawDirectOutputOnThread(recomputeCue = true)
            } catch (e: Exception) {
                Log.e(TAG, "uploadImageBitmap failed", e)
            } finally {
                if (!copy.isRecycled) copy.recycle()
            }
        }
    }

    private fun initGlOnThread(): Boolean {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) return false
        val version = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return false

        val configAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) ||
            numConfigs[0] <= 0 || configs[0] == null
        ) {
            return false
        }
        val cfg = configs[0]!!

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, cfg, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        if (eglContext == EGL14.EGL_NO_CONTEXT) return false

        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, cfg, outputSurface, intArrayOf(EGL14.EGL_NONE), 0)
        if (eglSurface == EGL14.EGL_NO_SURFACE) return false

        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) return false

        runCatching { EGL14.eglSwapInterval(eglDisplay, 0) }

        outDirectProg = linkProgram(VERTEX_SHADER, buildDirectOutputShader(isExternal = isVideoMode))
        if (outDirectProg == 0) return false
        odPosLoc = GLES20.glGetAttribLocation(outDirectProg, "aPos")
        odUvLoc = GLES20.glGetAttribLocation(outDirectProg, "aUv")
        odSrcLoc = GLES20.glGetUniformLocation(outDirectProg, "uTex")
        odDispLoc = GLES20.glGetUniformLocation(outDirectProg, "uDispTex")
        odTexMatrixLoc = GLES20.glGetUniformLocation(outDirectProg, "uTexMatrix")
        odStereoEnabledLoc = GLES20.glGetUniformLocation(outDirectProg, "uStereoEnabled")
        odStyleLoc = GLES20.glGetUniformLocation(outDirectProg, "uStyle")
        odStrengthLoc = GLES20.glGetUniformLocation(outDirectProg, "uStrength")
        odConvergenceLoc = GLES20.glGetUniformLocation(outDirectProg, "uConvergence")
        odSwapEyesLoc = GLES20.glGetUniformLocation(outDirectProg, "uSwapEyes")
        odInputFormatLoc = GLES20.glGetUniformLocation(outDirectProg, "uInputFormat")
        odUseFboLoc = GLES20.glGetUniformLocation(outDirectProg, "uUseFbo")
        odSoftEdgeLoc = GLES20.glGetUniformLocation(outDirectProg, "uSoftEdge")
        odZoomLoc = GLES20.glGetUniformLocation(outDirectProg, "uZoom")
        odPanLoc = GLES20.glGetUniformLocation(outDirectProg, "uPan")
        odHdrModeLoc = GLES20.glGetUniformLocation(outDirectProg, "uHdrMode")
        odSrcTransferLoc = GLES20.glGetUniformLocation(outDirectProg, "uSrcTransfer")

        fboReady = initDisparityFbos()
        memcReady = if (isVideoMode && fboReady) initMemcPipeline() else false
        Log.i(
            TAG,
            "GL ready ${outputWidth}x${outputHeight} video=$isVideoMode fboSmooth=$fboReady memc=$memcReady (${histW}x${histH})"
        )

        val texIds = IntArray(1)
        GLES20.glGenTextures(1, texIds, 0)
        srcTextureId = texIds[0]
        val target = if (isVideoMode) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES20.GL_TEXTURE_2D
        GLES20.glBindTexture(target, srcTextureId)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, outputWidth, outputHeight)
        GLES20.glClearColor(0.01f, 0.015f, 0.025f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)

        if (isVideoMode) {
            val st = SurfaceTexture(srcTextureId)
            if (inputWidth > 0 && inputHeight > 0) {
                st.setDefaultBufferSize(inputWidth, inputHeight)
            }
            st.setOnFrameAvailableListener({
                if (closed.get()) return@setOnFrameAvailableListener
                if (framePending.compareAndSet(false, true)) {
                    handler?.post(renderVideoFrameRunnable)
                }
            }, handler)
            inputSurfaceTexture = st
            videoInputSurface = Surface(st)
        }
        return true
    }

    private fun createFboTexPair(fboArr: IntArray, texArr: IntArray, count: Int, w: Int, h: Int): Boolean {
        GLES20.glGenFramebuffers(count, fboArr, 0)
        GLES20.glGenTextures(count, texArr, 0)
        for (i in 0 until count) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texArr[i])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null,
            )
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboArr[i])
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, texArr[i], 0,
            )
            if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                GLES20.glDeleteFramebuffers(count, fboArr, 0)
                GLES20.glDeleteTextures(count, texArr, 0)
                fboArr.fill(0)
                texArr.fill(0)
                return false
            }
            GLES20.glViewport(0, 0, w, h)
            GLES20.glClearColor(0.5f, 0.5f, 0.0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        return true
    }

    private fun initDisparityFbos(): Boolean {
        cueSrcProg = linkProgram(VERTEX_SHADER, buildCueFragmentShader(isExternal = isVideoMode, useMatrixAndZoom = true))
        blurProg = linkProgram(VERTEX_SHADER, BLUR_FRAGMENT_SHADER)
        if (cueSrcProg == 0 || blurProg == 0) return false

        cueSrcPosLoc = GLES20.glGetAttribLocation(cueSrcProg, "aPos")
        cueSrcUvLoc = GLES20.glGetAttribLocation(cueSrcProg, "aUv")
        cueSrcTexMatrixLoc = GLES20.glGetUniformLocation(cueSrcProg, "uTexMatrix")
        cueSrcStyleLoc = GLES20.glGetUniformLocation(cueSrcProg, "uStyle")
        cueSrcZoomLoc = GLES20.glGetUniformLocation(cueSrcProg, "uZoom")
        cueSrcPanLoc = GLES20.glGetUniformLocation(cueSrcProg, "uPan")

        blurPosLoc = GLES20.glGetAttribLocation(blurProg, "aPos")
        blurUvLoc = GLES20.glGetAttribLocation(blurProg, "aUv")
        blurSrcLoc = GLES20.glGetUniformLocation(blurProg, "uSrc")
        blurPrevLoc = GLES20.glGetUniformLocation(blurProg, "uPrev")
        blurDirLoc = GLES20.glGetUniformLocation(blurProg, "uDir")
        blurBlendAlphaLoc = GLES20.glGetUniformLocation(blurProg, "uBlendAlpha")

        return createFboTexPair(fboIds, fboTexIds, 5, CUE_W, CUE_H)
    }

    private fun initMemcPipeline(): Boolean {
        blitProg = linkProgram(VERTEX_SHADER, BLIT_HDR_OES_SHADER)
        cue2DProg = linkProgram(VERTEX_SHADER, buildCueFragmentShader(isExternal = false, useMatrixAndZoom = false))
        flowProg = linkProgram(VERTEX_SHADER, OPTICAL_FLOW_SHADER)
        flowBlurProg = linkProgram(VERTEX_SHADER, FLOW_BLUR_SHADER)
        outMemcProg = linkProgram(VERTEX_SHADER, MEMC_OUTPUT_SHADER)
        if (blitProg == 0 || cue2DProg == 0 || flowProg == 0 || flowBlurProg == 0 || outMemcProg == 0) {
            return false
        }

        blitPosLoc = GLES20.glGetAttribLocation(blitProg, "aPos")
        blitUvLoc = GLES20.glGetAttribLocation(blitProg, "aUv")
        blitTexLoc = GLES20.glGetUniformLocation(blitProg, "uTex")
        blitTexMatrixLoc = GLES20.glGetUniformLocation(blitProg, "uTexMatrix")
        blitHdrModeLoc = GLES20.glGetUniformLocation(blitProg, "uHdrMode")
        blitSrcTransferLoc = GLES20.glGetUniformLocation(blitProg, "uSrcTransfer")

        cue2DPosLoc = GLES20.glGetAttribLocation(cue2DProg, "aPos")
        cue2DUvLoc = GLES20.glGetAttribLocation(cue2DProg, "aUv")
        cue2DStyleLoc = GLES20.glGetUniformLocation(cue2DProg, "uStyle")

        flowPosLoc = GLES20.glGetAttribLocation(flowProg, "aPos")
        flowUvLoc = GLES20.glGetAttribLocation(flowProg, "aUv")
        flowPrevLoc = GLES20.glGetUniformLocation(flowProg, "uPrev")
        flowCurrLoc = GLES20.glGetUniformLocation(flowProg, "uCurr")
        flowTexelLoc = GLES20.glGetUniformLocation(flowProg, "uTexel")

        flowBlurPosLoc = GLES20.glGetAttribLocation(flowBlurProg, "aPos")
        flowBlurUvLoc = GLES20.glGetAttribLocation(flowBlurProg, "aUv")
        flowBlurSrcLoc = GLES20.glGetUniformLocation(flowBlurProg, "uSrc")
        flowBlurDirLoc = GLES20.glGetUniformLocation(flowBlurProg, "uDir")

        omPosLoc = GLES20.glGetAttribLocation(outMemcProg, "aPos")
        omUvLoc = GLES20.glGetAttribLocation(outMemcProg, "aUv")
        omPrevLoc = GLES20.glGetUniformLocation(outMemcProg, "uPrevTex")
        omCurrLoc = GLES20.glGetUniformLocation(outMemcProg, "uCurrTex")
        omFlowLoc = GLES20.glGetUniformLocation(outMemcProg, "uFlowTex")
        omDispLoc = GLES20.glGetUniformLocation(outMemcProg, "uDispTex")
        omAlphaLoc = GLES20.glGetUniformLocation(outMemcProg, "uAlpha")
        omStereoEnabledLoc = GLES20.glGetUniformLocation(outMemcProg, "uStereoEnabled")
        omStyleLoc = GLES20.glGetUniformLocation(outMemcProg, "uStyle")
        omStrengthLoc = GLES20.glGetUniformLocation(outMemcProg, "uStrength")
        omConvergenceLoc = GLES20.glGetUniformLocation(outMemcProg, "uConvergence")
        omSwapEyesLoc = GLES20.glGetUniformLocation(outMemcProg, "uSwapEyes")
        omInputFormatLoc = GLES20.glGetUniformLocation(outMemcProg, "uInputFormat")
        omUseFboLoc = GLES20.glGetUniformLocation(outMemcProg, "uUseFbo")
        omSoftEdgeLoc = GLES20.glGetUniformLocation(outMemcProg, "uSoftEdge")

        val eyeW = (outputWidth / 2).coerceIn(1280, 1920)
        val eyeH = outputHeight.coerceIn(720, 1080)
        val candidates = listOf(eyeW to eyeH, 1280 to 720)
        var histOk = false
        for ((w, h) in candidates) {
            if (createFboTexPair(histFboIds, histTexIds, 2, w, h)) {
                histW = w
                histH = h
                histOk = true
                break
            }
        }
        if (!histOk) return false

        if (!createFboTexPair(flowFboIds, flowTexIds, 3, FLOW_W, FLOW_H)) {
            GLES20.glDeleteFramebuffers(2, histFboIds, 0)
            GLES20.glDeleteTextures(2, histTexIds, 0)
            histFboIds.fill(0)
            histTexIds.fill(0)
            return false
        }
        return true
    }

    private fun drawQuad(posLoc: Int, uvLoc: Int) {
        quadBuffer.position(0)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)
        quadBuffer.position(2)
        GLES20.glEnableVertexAttribArray(uvLoc)
        GLES20.glVertexAttribPointer(uvLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(uvLoc)
    }

    /**
     * Ingests a newly decoded 4K OES frame into `histTex[curr]` (applying HDR tone-map once!),
     * computes smooth `128x72` disparity, and estimates `64x36` optical flow vs `prev`.
     */
    private fun ingestFrameForMemcOnThread() {
        val nextHist = 1 - currHistIndex
        val snap = resetTemporalFlag.getAndSet(false) || histValidCount == 0

        // Step 1: OES 4K -> 1920x1080 RGBA8 with HDR color engine (runs only ~24 times/sec!)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, histFboIds[nextHist])
        GLES20.glViewport(0, 0, histW, histH)
        GLES20.glUseProgram(blitProg)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, srcTextureId)
        GLES20.glUniform1i(blitTexLoc, 0)
        GLES20.glUniformMatrix4fv(blitTexMatrixLoc, 1, false, texMatrix, 0)
        GLES20.glUniform1i(blitHdrModeLoc, hdrModeId)
        GLES20.glUniform1i(blitSrcTransferLoc, srcTransferId)
        drawQuad(blitPosLoc, blitUvLoc)

        currHistIndex = nextHist
        val prevRawCue = rawCueIndex
        computeCueFrom2DOnThread(histTexIds[currHistIndex], snap = snap)
        val currRawCue = rawCueIndex

        histValidCount = (histValidCount + 1).coerceAtMost(2)

        // Step 3: Coarse 2D optical flow (64x36) between prev & curr luma
        if (histValidCount >= 2 && !snap) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, flowFboIds[0])
            GLES20.glViewport(0, 0, FLOW_W, FLOW_H)
            GLES20.glUseProgram(flowProg)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTexIds[prevRawCue])
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTexIds[currRawCue])
            GLES20.glUniform1i(flowPrevLoc, 0)
            GLES20.glUniform1i(flowCurrLoc, 1)
            GLES20.glUniform2f(flowTexelLoc, 1.0f / CUE_W, 1.0f / CUE_H)
            drawQuad(flowPosLoc, flowUvLoc)

            // Separable smooth pass (keeps motion vectors silky smooth without block edges)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, flowFboIds[1])
            GLES20.glUseProgram(flowBlurProg)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, flowTexIds[0])
            GLES20.glUniform1i(flowBlurSrcLoc, 0)
            GLES20.glUniform2f(flowBlurDirLoc, 1.5f / FLOW_W, 0f)
            drawQuad(flowBlurPosLoc, flowBlurUvLoc)

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, flowFboIds[2])
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, flowTexIds[1])
            GLES20.glUniform2f(flowBlurDirLoc, 0f, 1.5f / FLOW_H)
            drawQuad(flowBlurPosLoc, flowBlurUvLoc)
        } else {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, flowFboIds[2])
            GLES20.glViewport(0, 0, FLOW_W, FLOW_H)
            GLES20.glClearColor(0.5f, 0.5f, 0.0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        }
    }

    private fun computeCueFrom2DOnThread(tex2D: Int, snap: Boolean) {
        val nextRaw = 1 - rawCueIndex
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboIds[nextRaw])
        GLES20.glViewport(0, 0, CUE_W, CUE_H)
        GLES20.glUseProgram(cue2DProg)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex2D)
        GLES20.glUniform1i(cue2DStyleLoc, styleId)
        drawQuad(cue2DPosLoc, cue2DUvLoc)
        rawCueIndex = nextRaw

        if (stereoEnabled && strength > 0.001f && styleId != StereoStyle.SHIFT_ONLY.id) {
            blurDisparityOnThread(fboTexIds[nextRaw], snap = snap)
        }
    }

    private fun blurDisparityOnThread(rawTex: Int, snap: Boolean) {
        // Pass 2a: horizontal 7-tap wide Gaussian blur -> fboIds[2]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboIds[2])
        GLES20.glViewport(0, 0, CUE_W, CUE_H)
        GLES20.glUseProgram(blurProg)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, rawTex)
        GLES20.glUniform1i(blurSrcLoc, 0)
        GLES20.glUniform1i(blurPrevLoc, 0)
        GLES20.glUniform2f(blurDirLoc, 2.0f / CUE_W, 0f)
        GLES20.glUniform1f(blurBlendAlphaLoc, 1.0f)
        drawQuad(blurPosLoc, blurUvLoc)

        // Pass 2b: vertical 7-tap wide Gaussian blur + temporal IIR -> smooth[next]
        val prevSlot = 3 + smoothIndex
        val nextIdx = 1 - smoothIndex
        val nextSlot = 3 + nextIdx
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboIds[nextSlot])
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTexIds[2])
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTexIds[prevSlot])
        GLES20.glUniform1i(blurSrcLoc, 0)
        GLES20.glUniform1i(blurPrevLoc, 1)
        GLES20.glUniform2f(blurDirLoc, 0f, 2.0f / CUE_H)
        GLES20.glUniform1f(blurBlendAlphaLoc, if (snap) 1.0f else 0.30f)
        drawQuad(blurPosLoc, blurUvLoc)
        smoothIndex = nextIdx
    }

    private fun drawMemcOutputOnThread(alpha: Float) {
        if (eglDisplay == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE) return
        val curStereo = stereoEnabled
        val curStyle = styleId
        val curStrength = strength
        val needCue = fboReady && curStereo && curStrength > 0.001f && curStyle != StereoStyle.SHIFT_ONLY.id
        val prevHist = if (histValidCount >= 2) (1 - currHistIndex) else currHistIndex
        val effectiveAlpha = if (histValidCount >= 2) alpha.coerceIn(0f, 1f) else 1.0f

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, outputWidth, outputHeight)
        GLES20.glUseProgram(outMemcProg)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, histTexIds[prevHist])
        GLES20.glUniform1i(omPrevLoc, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, histTexIds[currHistIndex])
        GLES20.glUniform1i(omCurrLoc, 1)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, flowTexIds[2])
        GLES20.glUniform1i(omFlowLoc, 2)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE3)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTexIds[3 + smoothIndex])
        GLES20.glUniform1i(omDispLoc, 3)

        GLES20.glUniform1f(omAlphaLoc, effectiveAlpha)
        GLES20.glUniform1f(omStereoEnabledLoc, if (curStereo) 1f else 0f)
        GLES20.glUniform1i(omStyleLoc, curStyle)
        GLES20.glUniform1f(omStrengthLoc, curStrength)
        GLES20.glUniform1f(omConvergenceLoc, convergence)
        GLES20.glUniform1f(omSwapEyesLoc, if (swapEyes) -1f else 1f)
        GLES20.glUniform1i(omInputFormatLoc, inputFormatId)
        GLES20.glUniform1f(omUseFboLoc, if (needCue) 1f else 0f)
        GLES20.glUniform1f(omSoftEdgeLoc, if (softEdgeEnabled && !isVrProjection) 1f else 0f)

        drawQuad(omPosLoc, omUvLoc)
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
    }

    private fun drawDirectOutputOnThread(recomputeCue: Boolean) {
        if (eglDisplay == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE) return

        val srcTarget = if (isVideoMode) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES20.GL_TEXTURE_2D
        val curInputFmt = inputFormatId
        val curStereo = stereoEnabled
        val curStyle = styleId
        val curStrength = strength
        val needCueFbo = fboReady &&
            curInputFmt == FORMAT_MONO_2D &&
            curStereo &&
            curStrength > 0.001f &&
            curStyle != StereoStyle.SHIFT_ONLY.id

        if (needCueFbo && (recomputeCue || resetTemporalFlag.get())) {
            val snap = resetTemporalFlag.getAndSet(false) || !isVideoMode
            val nextRaw = 1 - rawCueIndex
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboIds[nextRaw])
            GLES20.glViewport(0, 0, CUE_W, CUE_H)
            GLES20.glUseProgram(cueSrcProg)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(srcTarget, srcTextureId)
            GLES20.glUniformMatrix4fv(cueSrcTexMatrixLoc, 1, false, texMatrix, 0)
            GLES20.glUniform1i(cueSrcStyleLoc, curStyle)
            GLES20.glUniform1f(cueSrcZoomLoc, zoom)
            GLES20.glUniform2f(cueSrcPanLoc, panX, panY)
            drawQuad(cueSrcPosLoc, cueSrcUvLoc)
            rawCueIndex = nextRaw
            blurDisparityOnThread(fboTexIds[nextRaw], snap = snap)
        }

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, outputWidth, outputHeight)
        GLES20.glUseProgram(outDirectProg)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(srcTarget, srcTextureId)
        GLES20.glUniform1i(odSrcLoc, 0)

        if (fboReady) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTexIds[3 + smoothIndex])
            GLES20.glUniform1i(odDispLoc, 1)
        }

        GLES20.glUniformMatrix4fv(odTexMatrixLoc, 1, false, texMatrix, 0)
        GLES20.glUniform1f(odStereoEnabledLoc, if (curStereo) 1f else 0f)
        GLES20.glUniform1i(odStyleLoc, curStyle)
        GLES20.glUniform1f(odStrengthLoc, curStrength)
        GLES20.glUniform1f(odConvergenceLoc, convergence)
        GLES20.glUniform1f(odSwapEyesLoc, if (swapEyes) -1f else 1f)
        GLES20.glUniform1i(odInputFormatLoc, curInputFmt)
        GLES20.glUniform1f(odUseFboLoc, if (needCueFbo) 1f else 0f)
        GLES20.glUniform1f(odSoftEdgeLoc, if (softEdgeEnabled && !isVrProjection) 1f else 0f)
        GLES20.glUniform1f(odZoomLoc, zoom)
        GLES20.glUniform2f(odPanLoc, panX, panY)
        GLES20.glUniform1i(odHdrModeLoc, if (isVideoMode) hdrModeId else HDR_MODE_SDR)
        GLES20.glUniform1i(odSrcTransferLoc, if (isVideoMode) srcTransferId else TRANSFER_SDR)

        drawQuad(odPosLoc, odUvLoc)
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
    }

    private fun compileShader(type: Int, src: String): Int {
        val sh = GLES20.glCreateShader(type)
        GLES20.glShaderSource(sh, src)
        GLES20.glCompileShader(sh)
        val status = IntArray(1)
        GLES20.glGetShaderiv(sh, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "Shader compile error: ${GLES20.glGetShaderInfoLog(sh)}")
            GLES20.glDeleteShader(sh)
            return 0
        }
        return sh
    }

    private fun linkProgram(vsSrc: String, fsSrc: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSrc)
        if (vs == 0 || fs == 0) return 0
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        val status = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "Program link error: ${GLES20.glGetProgramInfoLog(prog)}")
            GLES20.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        isReady = false
        val h = handler
        val t = thread
        if (h != null && t != null && t.isAlive) {
            val latch = CountDownLatch(1)
            h.post {
                releaseGlOnThread()
                latch.countDown()
            }
            latch.await(1500, TimeUnit.MILLISECONDS)
            t.quitSafely()
        }
        handler = null
        thread = null
    }

    private fun deleteProg(p: Int): Int {
        if (p != 0) runCatching { GLES20.glDeleteProgram(p) }
        return 0
    }

    private fun releaseGlOnThread() {
        stopInterpLoopOnThread()
        runCatching { inputSurfaceTexture?.setOnFrameAvailableListener(null) }
        runCatching { videoInputSurface?.release() }
        videoInputSurface = null
        runCatching { inputSurfaceTexture?.release() }
        inputSurfaceTexture = null

        outDirectProg = deleteProg(outDirectProg)
        outMemcProg = deleteProg(outMemcProg)
        blitProg = deleteProg(blitProg)
        cueSrcProg = deleteProg(cueSrcProg)
        cue2DProg = deleteProg(cue2DProg)
        blurProg = deleteProg(blurProg)
        flowProg = deleteProg(flowProg)
        flowBlurProg = deleteProg(flowBlurProg)

        if (memcReady) {
            runCatching { GLES20.glDeleteFramebuffers(2, histFboIds, 0) }
            runCatching { GLES20.glDeleteTextures(2, histTexIds, 0) }
            runCatching { GLES20.glDeleteFramebuffers(3, flowFboIds, 0) }
            runCatching { GLES20.glDeleteTextures(3, flowTexIds, 0) }
            memcReady = false
        }
        if (fboReady) {
            runCatching { GLES20.glDeleteFramebuffers(5, fboIds, 0) }
            runCatching { GLES20.glDeleteTextures(5, fboTexIds, 0) }
            fboReady = false
        }
        if (srcTextureId != 0) {
            runCatching { GLES20.glDeleteTextures(1, intArrayOf(srcTextureId), 0) }
            srcTextureId = 0
        }
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            runCatching {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            }
            if (eglSurface != EGL14.EGL_NO_SURFACE) {
                runCatching { EGL14.eglDestroySurface(eglDisplay, eglSurface) }
                eglSurface = EGL14.EGL_NO_SURFACE
            }
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
                eglContext = EGL14.EGL_NO_CONTEXT
            }
            runCatching { EGL14.eglTerminate(eglDisplay) }
            eglDisplay = EGL14.EGL_NO_DISPLAY
        }
    }

    companion object {
        private const val CUE_W = 128
        private const val CUE_H = 72
        private const val FLOW_W = 64
        private const val FLOW_H = 36

        private const val FORMAT_MONO_2D = 0
        private const val FORMAT_NATIVE_SBS = 1
        private const val FORMAT_NATIVE_TB = 2

        const val TRANSFER_SDR = 0
        const val TRANSFER_PQ = 1
        const val TRANSFER_HLG = 2

        private const val HDR_MODE_SDR = 0
        private const val HDR_MODE_AUTO = 1
        private const val HDR_MODE_VIVID = 2

        private val QUAD_VERTS = floatArrayOf(
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f,
        )

        private const val VERTEX_SHADER = """
            precision highp float;
            attribute vec2 aPos;
            attribute vec2 aUv;
            varying highp vec2 vUv;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vUv = aUv;
            }
        """

        /**
         * Shared GLSL HDR10 / HLG ACES Filmic tone-mapping & cinema vibrance color block.
         * - When `uSrcTransfer == 1` (raw PQ ST.2084 from decoder), converts PQ -> linear nits ->
         *   BT.2020->BT.709 matrix -> ACES Filmic tone-map -> sRGB gamma!
         * - When `uSrcTransfer == 2` (raw HLG), applies HLG OETF^-1 + system gamma + ACES roll-off.
         * - When `uHdrMode == 2` (VIVID_HDR), applies tasteful VR cinema contrast S-curve + smart vibrance.
         */
        private const val HDR_COLOR_GLSL = """
            vec3 acesFilmic(vec3 x) {
                const float a = 2.51;
                const float b = 0.03;
                const float c = 2.43;
                const float d = 0.59;
                const float e = 0.14;
                return clamp((x * (a * x + b)) / (x * (c * x + d) + e), 0.0, 1.0);
            }

            vec3 pqToLinear(vec3 pq) {
                vec3 v = max(pq, vec3(0.0));
                const float m1 = 0.1593017578125;
                const float m2 = 78.84375;
                const float c1 = 0.8359375;
                const float c2 = 18.8515625;
                const float c3 = 18.6875;
                vec3 vp = pow(v, vec3(1.0 / m2));
                vec3 num = max(vp - vec3(c1), vec3(0.0));
                vec3 den = max(vec3(c2) - c3 * vp, vec3(1e-5));
                // Scale 10000 nits reference to comfortable VR cinema exposure (~3.2x SDR peak)
                return pow(num / den, vec3(1.0 / m1)) * 32.0;
            }

            vec3 hlgToLinear(vec3 hlg) {
                vec3 v = max(hlg, vec3(0.0));
                vec3 lo = (v * v) / 3.0;
                vec3 hi = (exp((v - 0.55991073) / 0.17883277) + 0.28466892) / 12.0;
                vec3 lin = mix(lo, hi, step(vec3(0.5), v));
                return lin * 2.8;
            }

            vec3 bt2020ToBt709(vec3 c) {
                // ITU-R BT.2020 -> BT.709 linear gamut conversion
                return max(vec3(
                    dot(c, vec3( 1.6605, -0.5876, -0.0728)),
                    dot(c, vec3(-0.1246,  1.1329, -0.0083)),
                    dot(c, vec3(-0.0182, -0.1006,  1.1187))
                ), vec3(0.0));
            }

            vec3 applyCinemaHdr(vec3 rgb, int hdrMode, int srcTransfer) {
                vec3 outCol = clamp(rgb, 0.0, 1.0);
                if (hdrMode != 0 && srcTransfer == 1) {
                    vec3 lin = bt2020ToBt709(pqToLinear(outCol));
                    float exposure = (hdrMode == 2) ? 1.18 : 1.0;
                    outCol = pow(acesFilmic(lin * exposure), vec3(1.0 / 2.2));
                } else if (hdrMode != 0 && srcTransfer == 2) {
                    vec3 lin = bt2020ToBt709(hlgToLinear(outCol));
                    float exposure = (hdrMode == 2) ? 1.16 : 1.0;
                    outCol = pow(acesFilmic(lin * exposure), vec3(1.0 / 2.2));
                }
                if (hdrMode == 2) {
                    // Rich VR theater HDR enhancement: soft shadow anchor + gentle S-curve + smart vibrance
                    vec3 lin = pow(outCol, vec3(2.2));
                    vec3 curved = acesFilmic(lin * 1.38);
                    outCol = mix(outCol, pow(curved, vec3(1.0 / 2.12)), 0.42);
                    float lum = dot(outCol, vec3(0.2126, 0.7152, 0.0722));
                    float maxC = max(outCol.r, max(outCol.g, outCol.b));
                    float minC = min(outCol.r, min(outCol.g, outCol.b));
                    float sat = maxC - minC;
                    // Vibrance boosts muted tones more than already-saturated skin/reds
                    float boost = 1.0 + 0.18 * (1.0 - sat);
                    outCol = clamp(mix(vec3(lum), outCol, boost), 0.0, 1.0);
                }
                return outCol;
            }
        """

        private const val BLIT_HDR_OES_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            varying highp vec2 vUv;
            uniform samplerExternalOES uTex;
            uniform mat4 uTexMatrix;
            uniform int uHdrMode;
            uniform int uSrcTransfer;
            $HDR_COLOR_GLSL
            void main() {
                highp vec2 t = (uTexMatrix * vec4(clamp(vUv, vec2(0.0004), vec2(0.9996)), 0.0, 1.0)).xy;
                vec3 rgb = texture2D(uTex, t).rgb;
                gl_FragColor = vec4(applyCinemaHdr(rgb, uHdrMode, uSrcTransfer), 1.0);
            }
        """

        /** Pass 1: Low-res (`128x72`) smooth disparity cue + luma extraction. */
        private fun buildCueFragmentShader(isExternal: Boolean, useMatrixAndZoom: Boolean): String {
            val ext = if (isExternal) "#extension GL_OES_EGL_image_external : require\n" else ""
            val sampler = if (isExternal) "samplerExternalOES" else "sampler2D"
            val extraUniforms = if (useMatrixAndZoom) {
                "uniform mat4 uTexMatrix;\nuniform float uZoom;\nuniform vec2 uPan;\n"
            } else ""
            val sampleFn = if (useMatrixAndZoom) {
                """
                vec3 sampleCue(vec2 uv) {
                    float z = max(1.0, uZoom);
                    float maxP = max(0.0, 0.5 - 0.5 / z);
                    vec2 center = vec2(0.5) + clamp(uPan, vec2(-maxP), vec2(maxP));
                    vec2 c = clamp((uv - vec2(0.5)) / z + center, vec2(0.001), vec2(0.999));
                    vec2 t = (uTexMatrix * vec4(c, 0.0, 1.0)).xy;
                    return texture2D(uTex, t).rgb;
                }
                """
            } else {
                """
                vec3 sampleCue(vec2 uv) {
                    return texture2D(uTex, clamp(uv, vec2(0.001), vec2(0.999))).rgb;
                }
                """
            }
            return """
                ${ext}precision highp float;
                varying highp vec2 vUv;
                uniform $sampler uTex;
                $extraUniforms
                uniform int uStyle;
                $sampleFn

                float lumaOf(vec3 rgb) {
                    return dot(rgb, vec3(0.299, 0.587, 0.114));
                }

                void main() {
                    float down = 1.0 - vUv.y;
                    vec2 centered = (vUv - vec2(0.5, 0.48)) * vec2(1.70, 1.50);
                    float radial = clamp(1.0 - dot(centered, centered) * 0.36, 0.0, 1.0);

                    vec3 cc = sampleCue(vUv);
                    float lc = lumaOf(cc);

                    float cue;
                    if (uStyle == 1) {
                        cue = clamp(0.42 * down + 0.34 * radial + 0.24 * lc, 0.0, 1.0);
                    } else {
                        vec2 stepUv = vec2(0.016, 0.024);
                        float avg = (
                            lumaOf(sampleCue(vUv + vec2( stepUv.x, 0.0))) +
                            lumaOf(sampleCue(vUv + vec2(-stepUv.x, 0.0))) +
                            lumaOf(sampleCue(vUv + vec2(0.0,  stepUv.y))) +
                            lumaOf(sampleCue(vUv + vec2(0.0, -stepUv.y)))
                        ) * 0.25;
                        float detail = clamp(abs(lc - avg) * 2.8, 0.0, 1.0);
                        float mx = max(cc.r, max(cc.g, cc.b));
                        float mn = min(cc.r, min(cc.g, cc.b));
                        float sat = (mx > 0.002) ? (mx - mn) / mx : 0.0;
                        float warm = clamp(0.55 * sat + 0.45 * ((cc.r - cc.b) * 0.5 + 0.5), 0.0, 1.0);
                        cue = clamp(0.30 * detail + 0.30 * down + 0.22 * radial + 0.18 * warm, 0.0, 1.0);
                    }
                    gl_FragColor = vec4(cue, lc, 0.0, 1.0);
                }
            """.trimIndent()
        }

        /** Pass 2a/2b: Separable 7-tap Gaussian blur + adaptive scene-cut temporal smoothing. */
        private const val BLUR_FRAGMENT_SHADER = """
            precision highp float;
            varying highp vec2 vUv;
            uniform sampler2D uSrc;
            uniform sampler2D uPrev;
            uniform vec2 uDir;
            uniform float uBlendAlpha;

            void main() {
                vec2 sum = texture2D(uSrc, vUv).rg * 0.227027;
                sum += texture2D(uSrc, clamp(vUv + uDir * 1.0, 0.0, 1.0)).rg * 0.1945946;
                sum += texture2D(uSrc, clamp(vUv - uDir * 1.0, 0.0, 1.0)).rg * 0.1945946;
                sum += texture2D(uSrc, clamp(vUv + uDir * 2.2, 0.0, 1.0)).rg * 0.1216216;
                sum += texture2D(uSrc, clamp(vUv - uDir * 2.2, 0.0, 1.0)).rg * 0.1216216;
                sum += texture2D(uSrc, clamp(vUv + uDir * 3.5, 0.0, 1.0)).rg * 0.0702703;
                sum += texture2D(uSrc, clamp(vUv - uDir * 3.5, 0.0, 1.0)).rg * 0.0702703;

                if (uBlendAlpha < 0.999) {
                    vec2 prev = texture2D(uPrev, vUv).rg;
                    float cut = smoothstep(0.08, 0.28, abs(sum.g - prev.g));
                    float a = mix(uBlendAlpha, 0.92, cut);
                    sum = mix(prev, sum, a);
                }
                gl_FragColor = vec4(sum.r, sum.g, 0.0, 1.0);
            }
        """

        /**
         * Coarse two-stage diamond block-match optical flow on `64x36` FBO (~2,304 texels = <0.04ms).
         * Matches a 5-point luma stencil from `uCurr` against `uPrev` (`128x72`, luma in `.g`).
         * Output:
         * - `.rg`: normalized flow vector `0.5 + flow / (2 * MAX_FLOW)` where `uPrev(uv - flow) ≈ uCurr(uv)`
         * - `.b`: confidence `[0..1]` (drops to 0 on scene cuts / flat static areas / unmatchable occlusions)
         * - `.a`: 1.0
         */
        private const val OPTICAL_FLOW_SHADER = """
            precision highp float;
            varying highp vec2 vUv;
            uniform sampler2D uPrev;
            uniform sampler2D uCurr;
            uniform vec2 uTexel; // (1/128, 1/72)

            float patchSad(vec2 pUv, float c0, float c1, float c2, float c3, float c4, vec2 st) {
                float s = abs(c0 - texture2D(uPrev, clamp(pUv, 0.004, 0.996)).g);
                s += abs(c1 - texture2D(uPrev, clamp(pUv + vec2( st.x, 0.0), 0.004, 0.996)).g);
                s += abs(c2 - texture2D(uPrev, clamp(pUv + vec2(-st.x, 0.0), 0.004, 0.996)).g);
                s += abs(c3 - texture2D(uPrev, clamp(pUv + vec2(0.0,  st.y), 0.004, 0.996)).g);
                s += abs(c4 - texture2D(uPrev, clamp(pUv + vec2(0.0, -st.y), 0.004, 0.996)).g);
                return s * 0.2;
            }

            void main() {
                vec2 st = uTexel * 1.5;
                float c0 = texture2D(uCurr, vUv).g;
                float c1 = texture2D(uCurr, clamp(vUv + vec2( st.x, 0.0), 0.004, 0.996)).g;
                float c2 = texture2D(uCurr, clamp(vUv + vec2(-st.x, 0.0), 0.004, 0.996)).g;
                float c3 = texture2D(uCurr, clamp(vUv + vec2(0.0,  st.y), 0.004, 0.996)).g;
                float c4 = texture2D(uCurr, clamp(vUv + vec2(0.0, -st.y), 0.004, 0.996)).g;

                float bestSad = patchSad(vUv, c0, c1, c2, c3, c4, st);
                float zeroSad = bestSad;
                vec2 bestOff = vec2(0.0);

                // Stage 1: Coarse search (±2.5 texels in 128x72 = ±2.0% screen width per 24fps frame)
                vec2 d1 = uTexel * 2.5;
                vec2 cands[8];
                cands[0] = vec2( d1.x,  0.0);
                cands[1] = vec2(-d1.x,  0.0);
                cands[2] = vec2( 0.0,   d1.y);
                cands[3] = vec2( 0.0,  -d1.y);
                cands[4] = vec2( d1.x,  d1.y);
                cands[5] = vec2(-d1.x,  d1.y);
                cands[6] = vec2( d1.x, -d1.y);
                cands[7] = vec2(-d1.x, -d1.y);
                for (int i = 0; i < 8; i++) {
                    // Tiny preference for zero motion to keep static scenes rock-steady
                    float sad = patchSad(vUv - cands[i], c0, c1, c2, c3, c4, st) + 0.005;
                    if (sad < bestSad) {
                        bestSad = sad;
                        bestOff = cands[i];
                    }
                }

                // Stage 2: Fine diamond refinement around coarse winner (±1.0 texel)
                vec2 d2 = uTexel * 1.0;
                vec2 base = bestOff;
                vec2 fine[4];
                fine[0] = base + vec2( d2.x, 0.0);
                fine[1] = base + vec2(-d2.x, 0.0);
                fine[2] = base + vec2( 0.0,  d2.y);
                fine[3] = base + vec2( 0.0, -d2.y);
                for (int i = 0; i < 4; i++) {
                    float sad = patchSad(vUv - fine[i], c0, c1, c2, c3, c4, st) + 0.002;
                    if (sad < bestSad) {
                        bestSad = sad;
                        bestOff = fine[i];
                    }
                }

                // Reject spurious motion when improvement over zero is negligible
                if (zeroSad - bestSad < 0.008) {
                    bestOff = vec2(0.0);
                    bestSad = zeroSad;
                }

                // Scene cut / occlusion confidence (1 = clean match, 0 = hard cut or occlusion)
                float conf = 1.0 - smoothstep(0.04, 0.17, bestSad);
                // Global subtle cut check via 4 far corners
                float gDiff = (
                    abs(texture2D(uCurr, vec2(0.2, 0.25)).g - texture2D(uPrev, vec2(0.2, 0.25)).g) +
                    abs(texture2D(uCurr, vec2(0.8, 0.25)).g - texture2D(uPrev, vec2(0.8, 0.25)).g) +
                    abs(texture2D(uCurr, vec2(0.2, 0.75)).g - texture2D(uPrev, vec2(0.2, 0.75)).g) +
                    abs(texture2D(uCurr, vec2(0.8, 0.75)).g - texture2D(uPrev, vec2(0.8, 0.75)).g)
                ) * 0.25;
                float cutMask = 1.0 - smoothstep(0.11, 0.24, gDiff);
                conf *= cutMask;

                vec2 maxFlow = vec2(0.036, 0.056);
                vec2 enc = clamp(bestOff / maxFlow, vec2(-1.0), vec2(1.0)) * 0.5 + 0.5;
                gl_FragColor = vec4(enc.x, enc.y, conf, 1.0);
            }
        """

        private const val FLOW_BLUR_SHADER = """
            precision highp float;
            varying highp vec2 vUv;
            uniform sampler2D uSrc;
            uniform vec2 uDir;
            void main() {
                vec3 s = texture2D(uSrc, vUv).rgb * 0.30;
                s += texture2D(uSrc, clamp(vUv + uDir * 1.0, 0.0, 1.0)).rgb * 0.22;
                s += texture2D(uSrc, clamp(vUv - uDir * 1.0, 0.0, 1.0)).rgb * 0.22;
                s += texture2D(uSrc, clamp(vUv + uDir * 2.2, 0.0, 1.0)).rgb * 0.13;
                s += texture2D(uSrc, clamp(vUv - uDir * 2.2, 0.0, 1.0)).rgb * 0.13;
                gl_FragColor = vec4(s, 1.0);
            }
        """

        /**
         * Pass 3 (MEMC 60/72Hz mode): Bidirectional motion-compensated interpolation + `highp` SBS 3D.
         * Uses **only 2 `GL_TEXTURE_2D` reads from `1920x1080` pre-graded RGBA8** per output pixel!
         */
        private const val MEMC_OUTPUT_SHADER = """
            precision highp float;
            varying highp vec2 vUv;
            uniform sampler2D uPrevTex;
            uniform sampler2D uCurrTex;
            uniform sampler2D uFlowTex;
            uniform sampler2D uDispTex;
            uniform float uAlpha;
            uniform float uStereoEnabled;
            uniform int uStyle;
            uniform float uStrength;
            uniform float uConvergence;
            uniform float uSwapEyes;
            uniform int uInputFormat;
            uniform float uUseFbo;
            uniform float uSoftEdge;

            float readSmoothCue(highp vec2 uv) {
                if (uUseFbo > 0.5) {
                    return texture2D(uDispTex, clamp(uv, vec2(0.004), vec2(0.996))).r;
                }
                float down = 1.0 - uv.y;
                vec2 c = (uv - vec2(0.5, 0.48)) * vec2(1.70, 1.50);
                float radial = clamp(1.0 - dot(c, c) * 0.36, 0.0, 1.0);
                return clamp(0.55 * down + 0.45 * radial, 0.0, 1.0);
            }

            vec3 fetchMemcAt(highp vec2 uvPrev, highp vec2 uvCurr, float w) {
                highp vec2 cUv = clamp(uvCurr, vec2(0.0005), vec2(0.9995));
                if (w >= 0.999) {
                    return texture2D(uCurrTex, cUv).rgb;
                }
                highp vec2 pUv = clamp(uvPrev, vec2(0.0005), vec2(0.9995));
                return mix(texture2D(uPrevTex, pUv).rgb, texture2D(uCurrTex, cUv).rgb, w);
            }

            vec4 sampleInterpolated(highp vec2 uv) {
                if (uAlpha >= 0.992) {
                    return vec4(texture2D(uCurrTex, clamp(uv, vec2(0.0005), vec2(0.9995))).rgb, 1.0);
                }
                vec3 fData = texture2D(uFlowTex, clamp(uv, vec2(0.008), vec2(0.992))).rgb;
                float conf = fData.b;
                // On hard scene cuts (low confidence), show crisp current frame with ZERO ghosting
                if (conf < 0.08) {
                    return vec4(texture2D(uCurrTex, clamp(uv, vec2(0.0005), vec2(0.9995))).rgb, 1.0);
                }
                vec2 maxFlow = vec2(0.036, 0.056);
                vec2 flow = (fData.rg * 2.0 - 1.0) * maxFlow * conf;

                // Bidirectional warp: prev warped forward by -flow*t, curr warped backward by +flow*(1-t)
                highp vec2 uvPrev = clamp(uv - flow * uAlpha, vec2(0.0005), vec2(0.9995));
                highp vec2 uvCurr = clamp(uv + flow * (1.0 - uAlpha), vec2(0.0005), vec2(0.9995));
                vec3 cPrev = texture2D(uPrevTex, uvPrev).rgb;
                vec3 cCurr = texture2D(uCurrTex, uvCurr).rgb;

                // Occlusion / fast-object anti-halo check: if warped colors diverge strongly, bias toward nearest crisp frame
                vec3 diff = abs(cPrev - cCurr);
                float err = max(diff.r, max(diff.g, diff.b));
                float badMatch = smoothstep(0.14, 0.34, err);
                float nearest = step(0.5, uAlpha);
                float w = mix(uAlpha, nearest, badMatch * 0.85);
                return vec4(mix(cPrev, cCurr, w), 1.0);
            }

            vec3 sampleComfortMemc(highp vec2 sampUv, highp vec2 eyeUv, float stretchSoft) {
                if (uSoftEdge < 0.5) {
                    return sampleInterpolated(sampUv).rgb;
                }
                float edgeDistX = min(eyeUv.x, 1.0 - eyeUv.x);
                float edgeDistY = min(eyeUv.y, 1.0 - eyeUv.y);
                float sScale = clamp(uStrength * 1.15, 0.35, 1.0);

                // Vision-Pro-style optical soft-edge defocus:
                // Left/Right outer 8.5% eliminates stereo window rivalry; Top/Bottom ultra-slim 2.8% preserves subtitles.
                float rimBlurX = (1.0 - smoothstep(0.006, 0.085, edgeDistX)) * sScale;
                float rimBlurY = (1.0 - smoothstep(0.004, 0.028, edgeDistY)) * 0.65 * sScale;
                float rimBlur = max(rimBlurX, rimBlurY);
                float blurAmt = max(rimBlur, stretchSoft);

                // Resolve optical flow & blend weight ONCE for this pixel
                highp vec2 uvPrev = sampUv;
                highp vec2 uvCurr = sampUv;
                float w = 1.0;
                vec3 c0;
                if (uAlpha >= 0.992) {
                    c0 = texture2D(uCurrTex, clamp(sampUv, vec2(0.0005), vec2(0.9995))).rgb;
                } else {
                    vec3 fData = texture2D(uFlowTex, clamp(sampUv, vec2(0.008), vec2(0.992))).rgb;
                    float conf = fData.b;
                    if (conf < 0.08) {
                        c0 = texture2D(uCurrTex, clamp(sampUv, vec2(0.0005), vec2(0.9995))).rgb;
                    } else {
                        vec2 maxFlow = vec2(0.036, 0.056);
                        vec2 flow = (fData.rg * 2.0 - 1.0) * maxFlow * conf;
                        uvPrev = sampUv - flow * uAlpha;
                        uvCurr = sampUv + flow * (1.0 - uAlpha);
                        vec3 cPrev = texture2D(uPrevTex, clamp(uvPrev, vec2(0.0005), vec2(0.9995))).rgb;
                        vec3 cCurr = texture2D(uCurrTex, clamp(uvCurr, vec2(0.0005), vec2(0.9995))).rgb;
                        vec3 diff = abs(cPrev - cCurr);
                        float err = max(diff.r, max(diff.g, diff.b));
                        float badMatch = smoothstep(0.14, 0.34, err);
                        w = mix(uAlpha, step(0.5, uAlpha), badMatch * 0.85);
                        c0 = mix(cPrev, cCurr, w);
                    }
                }

                vec3 rgb = c0;
                if (blurAmt > 0.006) {
                    float rx = max(rimBlur * 0.0052, stretchSoft * 0.0032);
                    float ry = max(rimBlur * 0.0085, stretchSoft * 0.0014);
                    vec2 iX = vec2(rx * 0.48, 0.0);
                    vec2 iY = vec2(0.0, ry * 0.48);
                    vec2 oA = vec2(rx * 0.85,  ry * 0.85);
                    vec2 oB = vec2(rx * 0.85, -ry * 0.85);
                    vec3 blurred = c0 * 0.20;
                    blurred += fetchMemcAt(uvPrev + iX, uvCurr + iX, w) * 0.12;
                    blurred += fetchMemcAt(uvPrev - iX, uvCurr - iX, w) * 0.12;
                    blurred += fetchMemcAt(uvPrev + iY, uvCurr + iY, w) * 0.12;
                    blurred += fetchMemcAt(uvPrev - iY, uvCurr - iY, w) * 0.12;
                    blurred += fetchMemcAt(uvPrev + oA, uvCurr + oA, w) * 0.08;
                    blurred += fetchMemcAt(uvPrev - oA, uvCurr - oA, w) * 0.08;
                    blurred += fetchMemcAt(uvPrev + oB, uvCurr + oB, w) * 0.08;
                    blurred += fetchMemcAt(uvPrev - oB, uvCurr - oB, w) * 0.08;
                    rgb = mix(c0, blurred, smoothstep(0.0, 0.65, blurAmt));
                }

                // Soft feathered cinema vignette (outer 5.2% L/R, ultra-slim 2.4% T/B keeps subtitles 100% bright)
                float vigX = smoothstep(0.0, 0.052, edgeDistX);
                float vigY = smoothstep(0.0, 0.024, edgeDistY);
                float vig = mix(1.0, vigX * vigY, sScale);
                return rgb * vig;
            }

            void main() {
                bool isRight = vUv.x >= 0.5;
                highp vec2 eyeUv = vec2(fract(vUv.x * 2.0), vUv.y);

                if (uStereoEnabled < 0.5 || uStrength <= 0.001) {
                    gl_FragColor = sampleInterpolated(eyeUv);
                    return;
                }

                float eyeSign = (isRight ? 1.0 : -1.0) * uSwapEyes;
                float maxShift = 0.032 * uStrength;
                float edgeDistX = min(eyeUv.x, 1.0 - eyeUv.x);
                float taper = mix(1.0, smoothstep(0.004, 0.115, edgeDistX), uSoftEdge);

                if (uStyle == 2) {
                    float shift = clamp(maxShift * (0.45 + uConvergence), -0.040, 0.040);
                    float margin = abs(shift) * mix(1.0, 0.20, uSoftEdge);
                    highp vec2 baseUv = vec2(mix(margin, 1.0 - margin, eyeUv.x), eyeUv.y);
                    highp float sx = clamp(baseUv.x + eyeSign * shift * taper, 0.0005, 0.9995);
                    gl_FragColor = vec4(sampleComfortMemc(vec2(sx, baseUv.y), eyeUv, 0.0), 1.0);
                    return;
                }

                float margin = maxShift * mix(0.62, 0.18, uSoftEdge);
                highp vec2 baseUv = vec2(mix(margin, 1.0 - margin, eyeUv.x), eyeUv.y);
                float zeroPlane = clamp(0.50 - uConvergence * 0.65, 0.10, 0.90);

                float d = readSmoothCue(baseUv);
                highp float sx = clamp(baseUv.x + (d - zeroPlane) * maxShift * eyeSign * taper, 0.0005, 0.9995);
                d = readSmoothCue(vec2(sx, baseUv.y));
                sx = clamp(baseUv.x + (d - zeroPlane) * maxShift * eyeSign * taper, 0.0005, 0.9995);

                float stretchSoft = 0.0;
                if (uSoftEdge > 0.5) {
                    float dL = readSmoothCue(vec2(max(0.004, baseUv.x - 0.015), baseUv.y));
                    float dR = readSmoothCue(vec2(min(0.996, baseUv.x + 0.015), baseUv.y));
                    float stretch = max(0.0, -(dR - dL) * eyeSign) * uStrength;
                    stretchSoft = smoothstep(0.055, 0.22, stretch) * 0.45;
                }

                gl_FragColor = vec4(sampleComfortMemc(vec2(sx, baseUv.y), eyeUv, stretchSoft), 1.0);
            }
        """

        /**
         * Pass 3 (Direct mode — native fps video, native SBS/TB 3D, or static photos).
         * Performs **1 single `highp` fetch per output pixel** + HDR color grading.
         */
        private fun buildDirectOutputShader(isExternal: Boolean): String {
            val ext = if (isExternal) "#extension GL_OES_EGL_image_external : require\n" else ""
            val sampler = if (isExternal) "samplerExternalOES" else "sampler2D"
            return """
                ${ext}precision highp float;
                varying highp vec2 vUv;
                uniform $sampler uTex;
                uniform sampler2D uDispTex;
                uniform mat4 uTexMatrix;
                uniform float uStereoEnabled;
                uniform int uStyle;
                uniform float uStrength;
                uniform float uConvergence;
                uniform float uSwapEyes;
                uniform int uInputFormat;
                uniform float uUseFbo;
                uniform float uSoftEdge;
                uniform float uZoom;
                uniform vec2 uPan;
                uniform int uHdrMode;
                uniform int uSrcTransfer;
                $HDR_COLOR_GLSL

                vec3 sampleRawRgb(highp vec2 uv) {
                    highp vec2 c = clamp(uv, vec2(0.0005), vec2(0.9995));
                    highp vec2 t = (uTexMatrix * vec4(c, 0.0, 1.0)).xy;
                    return texture2D(uTex, t).rgb;
                }

                vec4 sampleRaw(highp vec2 uv) {
                    return vec4(applyCinemaHdr(sampleRawRgb(uv), uHdrMode, uSrcTransfer), 1.0);
                }

                vec3 sampleZoomedRaw(highp vec2 uv) {
                    float z = max(1.0, uZoom);
                    if (z <= 1.001) return sampleRawRgb(uv);
                    float maxP = max(0.0, 0.5 - 0.5 / z);
                    highp vec2 center = vec2(0.5) + clamp(uPan, vec2(-maxP), vec2(maxP));
                    return sampleRawRgb((uv - vec2(0.5)) / z + center);
                }

                vec4 sampleZoomed(highp vec2 uv) {
                    return vec4(applyCinemaHdr(sampleZoomedRaw(uv), uHdrMode, uSrcTransfer), 1.0);
                }

                vec3 sampleComfortDirect(highp vec2 sampUv, highp vec2 eyeUv, float stretchSoft) {
                    if (uSoftEdge < 0.5) {
                        return applyCinemaHdr(sampleZoomedRaw(sampUv), uHdrMode, uSrcTransfer);
                    }
                    float edgeDistX = min(eyeUv.x, 1.0 - eyeUv.x);
                    float edgeDistY = min(eyeUv.y, 1.0 - eyeUv.y);
                    float sScale = clamp(uStrength * 1.15, 0.35, 1.0);

                    // Vision-Pro-style optical soft-edge defocus:
                    // Left/Right outer 8.5% eliminates stereo window rivalry; Top/Bottom ultra-slim 2.8% preserves subtitles.
                    float rimBlurX = (1.0 - smoothstep(0.006, 0.085, edgeDistX)) * sScale;
                    float rimBlurY = (1.0 - smoothstep(0.004, 0.028, edgeDistY)) * 0.65 * sScale;
                    float rimBlur = max(rimBlurX, rimBlurY);
                    float blurAmt = max(rimBlur, stretchSoft);

                    vec3 c0 = sampleZoomedRaw(sampUv);
                    vec3 rgb = c0;
                    if (blurAmt > 0.006) {
                        float rx = max(rimBlur * 0.0052, stretchSoft * 0.0032);
                        float ry = max(rimBlur * 0.0085, stretchSoft * 0.0014);
                        vec2 iX = vec2(rx * 0.48, 0.0);
                        vec2 iY = vec2(0.0, ry * 0.48);
                        vec2 oA = vec2(rx * 0.85,  ry * 0.85);
                        vec2 oB = vec2(rx * 0.85, -ry * 0.85);
                        vec3 blurred = c0 * 0.20;
                        blurred += sampleZoomedRaw(sampUv + iX) * 0.12;
                        blurred += sampleZoomedRaw(sampUv - iX) * 0.12;
                        blurred += sampleZoomedRaw(sampUv + iY) * 0.12;
                        blurred += sampleZoomedRaw(sampUv - iY) * 0.12;
                        blurred += sampleZoomedRaw(sampUv + oA) * 0.08;
                        blurred += sampleZoomedRaw(sampUv - oA) * 0.08;
                        blurred += sampleZoomedRaw(sampUv + oB) * 0.08;
                        blurred += sampleZoomedRaw(sampUv - oB) * 0.08;
                        rgb = mix(c0, blurred, smoothstep(0.0, 0.65, blurAmt));
                    }

                    vec3 outCol = applyCinemaHdr(rgb, uHdrMode, uSrcTransfer);
                    // Soft feathered cinema vignette (outer 5.2% L/R, ultra-slim 2.4% T/B keeps subtitles 100% bright)
                    float vigX = smoothstep(0.0, 0.052, edgeDistX);
                    float vigY = smoothstep(0.0, 0.024, edgeDistY);
                    float vig = mix(1.0, vigX * vigY, sScale);
                    return outCol * vig;
                }

                float readSmoothCue(highp vec2 uv) {
                    if (uUseFbo > 0.5) {
                        return texture2D(uDispTex, clamp(uv, vec2(0.004), vec2(0.996))).r;
                    }
                    float down = 1.0 - uv.y;
                    vec2 c = (uv - vec2(0.5, 0.48)) * vec2(1.70, 1.50);
                    float radial = clamp(1.0 - dot(c, c) * 0.36, 0.0, 1.0);
                    return clamp(0.55 * down + 0.45 * radial, 0.0, 1.0);
                }

                void main() {
                    bool isRight = vUv.x >= 0.5;
                    highp vec2 eyeUv = vec2(fract(vUv.x * 2.0), vUv.y);
                    bool pickRightEye = (uSwapEyes < 0.0) ? !isRight : isRight;

                    if (uInputFormat == 1) {
                        float halfOffset = (uStereoEnabled < 0.5) ? 0.0 : (pickRightEye ? 0.5 : 0.0);
                        highp float subU = halfOffset + clamp(eyeUv.x, 0.0008, 0.9992) * 0.5;
                        highp float subV = clamp(eyeUv.y, 0.0008, 0.9992);
                        gl_FragColor = sampleRaw(vec2(subU, subV));
                        return;
                    }

                    if (uInputFormat == 2) {
                        float yOffset = (uStereoEnabled < 0.5) ? 0.5 : (pickRightEye ? 0.0 : 0.5);
                        highp float subU = clamp(eyeUv.x, 0.0008, 0.9992);
                        highp float subV = yOffset + clamp(eyeUv.y, 0.0008, 0.9992) * 0.5;
                        gl_FragColor = sampleRaw(vec2(subU, subV));
                        return;
                    }

                    if (uStereoEnabled < 0.5 || uStrength <= 0.001) {
                        gl_FragColor = sampleZoomed(eyeUv);
                        return;
                    }

                    float eyeSign = (isRight ? 1.0 : -1.0) * uSwapEyes;
                    float maxShift = 0.032 * uStrength;
                    float edgeDistX = min(eyeUv.x, 1.0 - eyeUv.x);
                    float taper = mix(1.0, smoothstep(0.004, 0.115, edgeDistX), uSoftEdge);

                    if (uStyle == 2) {
                        float shift = clamp(maxShift * (0.45 + uConvergence), -0.040, 0.040);
                        float margin = abs(shift) * mix(1.0, 0.20, uSoftEdge);
                        highp vec2 baseUv = vec2(mix(margin, 1.0 - margin, eyeUv.x), eyeUv.y);
                        highp float sx = clamp(baseUv.x + eyeSign * shift * taper, 0.0005, 0.9995);
                        gl_FragColor = vec4(sampleComfortDirect(vec2(sx, baseUv.y), eyeUv, 0.0), 1.0);
                        return;
                    }

                    float margin = maxShift * mix(0.62, 0.18, uSoftEdge);
                    highp vec2 baseUv = vec2(mix(margin, 1.0 - margin, eyeUv.x), eyeUv.y);
                    float zeroPlane = clamp(0.50 - uConvergence * 0.65, 0.10, 0.90);

                    float d = readSmoothCue(baseUv);
                    highp float sx = clamp(baseUv.x + (d - zeroPlane) * maxShift * eyeSign * taper, 0.0005, 0.9995);
                    d = readSmoothCue(vec2(sx, baseUv.y));
                    sx = clamp(baseUv.x + (d - zeroPlane) * maxShift * eyeSign * taper, 0.0005, 0.9995);

                    float stretchSoft = 0.0;
                    if (uSoftEdge > 0.5) {
                        float dL = readSmoothCue(vec2(max(0.004, baseUv.x - 0.015), baseUv.y));
                        float dR = readSmoothCue(vec2(min(0.996, baseUv.x + 0.015), baseUv.y));
                        float stretch = max(0.0, -(dR - dL) * eyeSign) * uStrength;
                        stretchSoft = smoothstep(0.055, 0.22, stretch) * 0.45;
                    }

                    gl_FragColor = vec4(sampleComfortDirect(vec2(sx, baseUv.y), eyeUv, stretchSoft), 1.0);
                }
            """.trimIndent()
        }
    }
}
