package com.homenas.pico.spatial

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaFormat
import android.media.Spatializer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.audio.DefaultAudioTrackProvider
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.extractor.DefaultExtractorsFactory
import com.homenas.pico.data.AudioTrackOption
import com.homenas.pico.data.DecoderMode
import com.homenas.pico.data.HdrMode
import com.homenas.pico.data.NasApiClient
import com.homenas.pico.data.NasEntry
import com.homenas.pico.data.SpatialAudioModePref
import com.homenas.pico.data.SubtitleTrackOption
import com.pico.spatial.audio.SpatialAudioTrackExtension
import com.pico.spatial.core.ecs.Entity
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

private const val TAG = "NasExoEngine"

/**
 * Studio-grade zero-allocation ITU-R BS.775 / Dolby Cinema multi-channel (`3.0 / 4.0 / 5.0 / 5.1 / 6.1 / 7.1`)
 * -> `2.0` 16-bit PCM downmixer with **full Center (`FC`) vocal preservation** and soft-knee limiter.
 *
 * Fixes two critical PICO B3110 speaker bugs simultaneously:
 * 1. Built-in speakers (`channelMask=0x0C` stereo) dropped channel 2 (`FC` = English movie dialogue!)
 *    when raw 6-channel E-AC-3 5.1 PCM entered the OS spatial object mixer.
 * 2. Normalizing all embedded audio tracks (`5.1`, `7.1`, `2.0`) to consistent `2.0 @ 48 kHz PCM`
 *    lets ExoPlayer **reuse the exact same `AudioTrack`** on track switch with zero `AudioFlinger`
 *    slot churn or `BUFFER TIMEOUT` freeze!
 *
 * Flipping [dialogueBoost] takes effect live on the next audio buffer (~10 ms) with zero seek.
 */
@OptIn(UnstableApi::class)
class DolbyDownmixAudioProcessor(
    @Volatile var enabled: Boolean = true,
    @Volatile var dialogueBoost: Boolean = false,
) : BaseAudioProcessor() {

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (!enabled) return AudioProcessor.AudioFormat.NOT_SET
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
        if (inputAudioFormat.channelCount !in 3..8) return AudioProcessor.AudioFormat.NOT_SET
        runCatching {
            Log.i(TAG, "DolbyDownmix active: ${inputAudioFormat.channelCount}ch -> 2ch @ ${inputAudioFormat.sampleRate}Hz (boost=$dialogueBoost)")
        }
        return AudioProcessor.AudioFormat(
            inputAudioFormat.sampleRate,
            /* channelCount= */ 2,
            C.ENCODING_PCM_16BIT,
        )
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val inCh = inputAudioFormat.channelCount
        if (inCh !in 3..8) return
        val bytesPerFrame = inCh * 2
        val frameCount = inputBuffer.remaining() / bytesPerFrame
        if (frameCount <= 0) return

        val out = replaceOutputBuffer(frameCount * 4)
        val boost = dialogueBoost

        // SMPTE / WAVE / FFmpeg channel layout:
        // 3ch: FL FR FC | 4ch: FL FR BL BR | 5ch: FL FR FC BL BR
        // 6ch (5.1): FL FR FC LFE BL BR | 7ch (6.1): FL FR FC LFE BC SL SR
        // 8ch (7.1): FL FR FC LFE BL BR SL SR
        when (inCh) {
            6 -> {
                val fG = if (boost) 0.44f else 0.56f
                val cG = if (boost) 1.12f else 0.80f // Full crystal-clear Front Center (English dialogue!)
                val lfeG = if (boost) 0.14f else 0.20f
                val sNear = if (boost) 0.24f else 0.36f
                val sFar = if (boost) 0.05f else 0.08f
                for (i in 0 until frameCount) {
                    val fl = inputBuffer.short.toFloat()
                    val fr = inputBuffer.short.toFloat()
                    val fc = inputBuffer.short.toFloat()
                    val lfe = inputBuffer.short.toFloat()
                    val bl = inputBuffer.short.toFloat()
                    val br = inputBuffer.short.toFloat()
                    val common = fc * cG + lfe * lfeG
                    out.putShort(softLimit(fl * fG + common + bl * sNear + br * sFar))
                    out.putShort(softLimit(fr * fG + common + br * sNear + bl * sFar))
                }
            }
            8 -> {
                val fG = if (boost) 0.40f else 0.50f
                val cG = if (boost) 1.12f else 0.80f
                val lfeG = if (boost) 0.13f else 0.18f
                val sNear = if (boost) 0.18f else 0.26f
                val sFar = if (boost) 0.04f else 0.05f
                for (i in 0 until frameCount) {
                    val fl = inputBuffer.short.toFloat()
                    val fr = inputBuffer.short.toFloat()
                    val fc = inputBuffer.short.toFloat()
                    val lfe = inputBuffer.short.toFloat()
                    val bl = inputBuffer.short.toFloat()
                    val br = inputBuffer.short.toFloat()
                    val sl = inputBuffer.short.toFloat()
                    val sr = inputBuffer.short.toFloat()
                    val common = fc * cG + lfe * lfeG
                    out.putShort(softLimit(fl * fG + common + (bl + sl) * sNear + (br + sr) * sFar))
                    out.putShort(softLimit(fr * fG + common + (br + sr) * sNear + (bl + sl) * sFar))
                }
            }
            7 -> {
                val fG = if (boost) 0.42f else 0.52f
                val cG = if (boost) 1.10f else 0.80f
                val lfeG = if (boost) 0.14f else 0.18f
                val bcG = if (boost) 0.18f else 0.26f
                val sG = if (boost) 0.22f else 0.34f
                for (i in 0 until frameCount) {
                    val fl = inputBuffer.short.toFloat()
                    val fr = inputBuffer.short.toFloat()
                    val fc = inputBuffer.short.toFloat()
                    val lfe = inputBuffer.short.toFloat()
                    val bc = inputBuffer.short.toFloat()
                    val sl = inputBuffer.short.toFloat()
                    val sr = inputBuffer.short.toFloat()
                    val common = fc * cG + lfe * lfeG + bc * bcG
                    out.putShort(softLimit(fl * fG + common + sl * sG))
                    out.putShort(softLimit(fr * fG + common + sr * sG))
                }
            }
            5 -> {
                val fG = if (boost) 0.46f else 0.58f
                val cG = if (boost) 1.12f else 0.82f
                val sG = if (boost) 0.24f else 0.38f
                for (i in 0 until frameCount) {
                    val fl = inputBuffer.short.toFloat()
                    val fr = inputBuffer.short.toFloat()
                    val fc = inputBuffer.short.toFloat()
                    val bl = inputBuffer.short.toFloat()
                    val br = inputBuffer.short.toFloat()
                    val c = fc * cG
                    out.putShort(softLimit(fl * fG + c + bl * sG))
                    out.putShort(softLimit(fr * fG + c + br * sG))
                }
            }
            4 -> {
                for (i in 0 until frameCount) {
                    val fl = inputBuffer.short.toFloat()
                    val fr = inputBuffer.short.toFloat()
                    val bl = inputBuffer.short.toFloat()
                    val br = inputBuffer.short.toFloat()
                    out.putShort(softLimit(fl * 0.68f + bl * 0.46f))
                    out.putShort(softLimit(fr * 0.68f + br * 0.46f))
                }
            }
            3 -> {
                val cG = if (boost) 1.10f else 0.82f
                for (i in 0 until frameCount) {
                    val fl = inputBuffer.short.toFloat()
                    val fr = inputBuffer.short.toFloat()
                    val fc = inputBuffer.short.toFloat()
                    val c = fc * cG
                    out.putShort(softLimit(fl * 0.64f + c))
                    out.putShort(softLimit(fr * 0.64f + c))
                }
            }
        }
        out.flip()
    }

    companion object {
        /** Smooth soft-knee limiter keeping dialogue loud & crisp while preventing explosion clipping. */
        internal fun softLimit(sample: Float): Short {
            val x = sample / 32768f
            val ax = abs(x)
            if (ax <= 0.82f) return sample.roundToInt().toShort()
            val excess = (ax - 0.82f) / 0.18f
            val shaped = 0.82f + 0.18f * (excess / (1f + excess))
            val signed = if (x >= 0f) shaped else -shaped
            return (signed * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }
}

/**
 * Coordinates Dolby 5.1/7.1 -> 2.0 center-channel downmixing, optional PICO OS 6
 * [SpatialAudioTrackExtension] (when user picks [SpatialAudioModePref.OBJECT_3D]), Android 15
 * [Spatializer] diagnostics, and [LoudnessEnhancer] gain for stereo tracks.
 */
class NasSpatialAudioBridge(
    private val context: Context,
    private val anchorEntity: Entity,
    initialMode: SpatialAudioModePref,
    initialDialogueBoost: Boolean = false,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var extension: SpatialAudioTrackExtension? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var attachedSessionId: Int = C.AUDIO_SESSION_ID_UNSET

    @OptIn(UnstableApi::class)
    internal val downmixProcessor = DolbyDownmixAudioProcessor(
        enabled = initialMode.downmixToStereo,
        dialogueBoost = initialDialogueBoost,
    )

    @Volatile var mode: SpatialAudioModePref = initialMode
        private set

    @Volatile var isPicoExtensionAttached: Boolean = false
        private set

    @Volatile private var released: Boolean = false

    fun markReleasing() {
        released = true
    }

    /**
     * Only attaches PICO [SpatialAudioTrackExtension] (`flags=0x5000A00`) when the user explicitly
     * selects [SpatialAudioModePref.OBJECT_3D]. Default [SpatialAudioModePref.CINEMA_SURROUND]
     * uses a clean native Android `AudioTrack` (which PICO OS auto-attaches to the window cleanly
     * without `thread 261` flag mismatch or `BUFFER TIMEOUT` stalls!).
     */
    fun configureAndAttachBuilder(builder: AudioTrack.Builder) {
        val current = mode
        if (released || current != SpatialAudioModePref.OBJECT_3D) {
            isPicoExtensionAttached = false
            return
        }

        val applyOnMain = {
            if (!released) {
                runCatching {
                    extension?.let { prev -> runCatching { prev.release() } }
                    val ext = SpatialAudioTrackExtension()
                    extension = ext
                    ext.spatialAudioTrackExtensionConfig(
                        mode = SpatialAudioTrackExtension.SpatialAudioMode.OBJECT,
                        isAmbisonic = false,
                        builder = builder,
                    )
                    if (anchorEntity.valid) {
                        ext.attachToEntityWithBuilder(anchorEntity, builder)
                    } else {
                        ext.attachToContainerWithBuilder(context, builder)
                    }
                    isPicoExtensionAttached = true
                }.onFailure {
                    isPicoExtensionAttached = false
                    Log.w(TAG, "SpatialAudioTrackExtension pre-build attach skipped: ${it.message}")
                }
            }
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyOnMain()
        } else {
            val latch = CountDownLatch(1)
            val posted = mainHandler.post {
                try {
                    applyOnMain()
                } finally {
                    latch.countDown()
                }
            }
            if (posted && !latch.await(120, TimeUnit.MILLISECONDS)) {
                isPicoExtensionAttached = false
                Log.w(TAG, "SpatialAudioTrackExtension pre-build attach timed out; using standard AudioTrack")
            }
        }
    }

    fun onAudioTrackCreated(track: AudioTrack) {
        Log.i(
            TAG,
            "AudioTrack created mode=$mode downmix=${mode.downmixToStereo} picoExt=$isPicoExtensionAttached ch=${track.channelCount} sr=${track.sampleRate} bufFrames=${track.bufferSizeInFrames}"
        )
    }

    @OptIn(UnstableApi::class)
    fun updateDialogueBoost(enabled: Boolean, audioSessionId: Int, sourceChannels: Int = 2) {
        // Real-time Center (FC) dialogue boost inside our downmix matrix (0ms latency, zero seek!)
        downmixProcessor.dialogueBoost = enabled
        if (released || audioSessionId == C.AUDIO_SESSION_ID_UNSET || audioSessionId == 0) return
        // Apply gentle LoudnessEnhancer (+4.5 dB on stereo, +2.5 dB on 5.1 since FC is already boosted cleanly)
        val gainMb = when {
            !enabled -> 0
            sourceChannels > 2 && mode.downmixToStereo -> 250
            else -> 500
        }
        runCatching {
            if (loudnessEnhancer == null || attachedSessionId != audioSessionId) {
                runCatching { loudnessEnhancer?.release() }
                loudnessEnhancer = LoudnessEnhancer(audioSessionId)
                attachedSessionId = audioSessionId
            }
            loudnessEnhancer?.apply {
                setTargetGain(gainMb)
                this.enabled = enabled
            }
        }.onFailure {
            Log.w(TAG, "LoudnessEnhancer unavailable: ${it.message}")
        }
    }

    fun statusBadge(sourceChannels: Int): String {
        val am = context.getSystemService(AudioManager::class.java)
        val sp = runCatching { am?.spatializer }.getOrNull()
        val sysSpatialReady = sp != null &&
            sp.immersiveAudioLevel != Spatializer.SPATIALIZER_IMMERSIVE_LEVEL_NONE &&
            sp.isEnabled && sp.isAvailable
        val chTag = when {
            sourceChannels >= 8 && mode.downmixToStereo -> "7.1→2.0"
            sourceChannels >= 6 && mode.downmixToStereo -> "5.1→2.0"
            sourceChannels >= 8 -> "7.1"
            sourceChannels >= 6 -> "5.1"
            sourceChannels == 2 -> "2.0"
            sourceChannels == 1 -> "1.0"
            else -> ""
        }
        val modeTag = when (mode) {
            SpatialAudioModePref.CINEMA_SURROUND -> "杜比影院"
            SpatialAudioModePref.STEREO_DIRECT -> "原声直通"
            SpatialAudioModePref.OBJECT_3D -> if (isPicoExtensionAttached) "3D 实体" else "杜比影院"
            SpatialAudioModePref.RAW_MULTICHANNEL -> if (sysSpatialReady) "空间 5.1" else "原盘多声道"
        }
        return if (chTag.isNotBlank()) "$modeTag · $chTag" else modeTag
    }

    fun release() {
        released = true
        runCatching { loudnessEnhancer?.release() }
        loudnessEnhancer = null
        attachedSessionId = C.AUDIO_SESSION_ID_UNSET
        val ext = extension
        extension = null
        isPicoExtensionAttached = false
        if (ext != null) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                runCatching { ext.release() }
            } else {
                mainHandler.post { runCatching { ext.release() } }
            }
        }
    }
}

@OptIn(UnstableApi::class)
fun buildExoAudioAttributes(mode: SpatialAudioModePref): AudioAttributes {
    val behavior = if (mode == SpatialAudioModePref.STEREO_DIRECT) {
        C.SPATIALIZATION_BEHAVIOR_NEVER
    } else {
        C.SPATIALIZATION_BEHAVIOR_AUTO
    }
    return AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .setSpatializationBehavior(behavior)
        .build()
}

object NasExoPlayerFactory {

    @Volatile private var ffmpegLogged = false

    @OptIn(UnstableApi::class)
    fun logFfmpegCapabilitiesOnce() {
        if (ffmpegLogged) return
        ffmpegLogged = true
        runCatching {
            val avail = FfmpegLibrary.isAvailable()
            val ver = if (avail) FfmpegLibrary.getVersion() else "n/a"
            val ac3 = avail && FfmpegLibrary.supportsFormat(MimeTypes.AUDIO_AC3)
            val eac3 = avail && FfmpegLibrary.supportsFormat(MimeTypes.AUDIO_E_AC3)
            val joc = avail && FfmpegLibrary.supportsFormat(MimeTypes.AUDIO_E_AC3_JOC)
            val thd = avail && FfmpegLibrary.supportsFormat(MimeTypes.AUDIO_TRUEHD)
            val dts = avail && FfmpegLibrary.supportsFormat(MimeTypes.AUDIO_DTS)
            Log.i(TAG, "FFmpeg audio decoder avail=$avail ver=$ver ac3=$ac3 eac3=$eac3 atmosJoc=$joc truehd=$thd dts=$dts")
        }.onFailure {
            Log.w(TAG, "FFmpeg capability probe failed: ${it.message}")
        }
    }

    @OptIn(UnstableApi::class)
    fun createMediaSourceFactory(
        authHeaders: Map<String, String>,
        trustSelfSignedLan: Boolean,
    ): DefaultMediaSourceFactory {
        val dsFactory = DataSource.Factory {
            RoutingLanHttpDataSource(
                authHeaders = authHeaders,
                trustSelfSignedLan = trustSelfSignedLan,
            )
        }
        // Enable full Matroska Cues index seeking for huge (80+ GB) 4K MKV files over HTTP Range!
        val extractorsFactory = DefaultExtractorsFactory()
            .setMatroskaExtractorFlags(0)
            .setConstantBitrateSeekingEnabled(true)
        return DefaultMediaSourceFactory(dsFactory, extractorsFactory)
    }

    @OptIn(UnstableApi::class)
    fun create(
        context: Context,
        authHeaders: Map<String, String>,
        trustSelfSignedLan: Boolean,
        decoderMode: DecoderMode,
        hdrMode: HdrMode,
        spatialBridge: NasSpatialAudioBridge,
        subtitlesEnabled: Boolean = true,
        onOutputColorTransfer: (transferCode: Int, codecToneMapped: Boolean) -> Unit,
    ): ExoPlayer {
        logFfmpegCapabilitiesOnce()

        val mediaSourceFactory = createMediaSourceFactory(authHeaders, trustSelfSignedLan)

        // 96 MB RAM ring buffer with 256 KB segments: holds ~9.5s of 81.5 Mbps 4K remux without stall!
        val allocator = DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 256 * 1024)
        val loadControl = DefaultLoadControl.Builder()
            .setAllocator(allocator)
            .setTargetBufferBytes(96 * 1024 * 1024)
            .setBufferDurationsMs(
                /* minBufferMs= */ 6_000,
                /* maxBufferMs= */ 24_000,
                /* bufferForPlaybackMs= */ 1_200,
                /* bufferForPlaybackAfterRebufferMs= */ 2_000,
            )
            .setBackBuffer(/* backBufferDurationMs= */ 5_000, /* retainBackBufferFromKeyframe= */ true)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()

        val renderersFactory = NasRenderersFactory(
            context = context,
            decoderMode = decoderMode,
            hdrMode = hdrMode,
            spatialBridge = spatialBridge,
            onOutputColorTransfer = onOutputColorTransfer,
        )

        val trackSelector = DefaultTrackSelector(context).apply {
            parameters = buildUponParameters()
                .setPreferredTextLanguages("zh-Hans", "zh-CN", "zh", "chi", "zho", "zh-Hant", "zh-TW", "en")
                .setSelectUndeterminedTextLanguage(true)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !subtitlesEnabled)
                .build()
        }

        return ExoPlayer.Builder(context, renderersFactory)
            .setTrackSelector(trackSelector)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(buildExoAudioAttributes(spatialBridge.mode), /* handleAudioFocus= */ true)
            .setSeekParameters(SeekParameters.PREVIOUS_SYNC)
            .build()
    }

    /** Formats a user-friendly list of embedded audio tracks from Media3 [Tracks]. */
    @OptIn(UnstableApi::class)
    fun extractAudioTracks(tracks: Tracks): List<AudioTrackOption> {
        val out = mutableListOf<AudioTrackOption>()
        var displayNum = 1
        tracks.groups.forEachIndexed { gIdx, group ->
            if (group.type != C.TRACK_TYPE_AUDIO) return@forEachIndexed
            for (tIdx in 0 until group.length) {
                val fmt = group.getTrackFormat(tIdx)
                val codec = prettyAudioCodec(fmt.sampleMimeType, fmt.codecs)
                val ch = fmt.channelCount.takeIf { it > 0 } ?: 0
                val chLabel = when {
                    ch >= 8 -> "7.1"
                    ch >= 6 -> "5.1"
                    ch == 2 -> "2.0"
                    ch == 1 -> "1.0"
                    ch > 0 -> "${ch}ch"
                    else -> ""
                }
                val lang = prettyLang(fmt.language)
                val customName = fmt.label?.trim().orEmpty()
                val title = buildString {
                    append("#$displayNum ")
                    if (lang.isNotBlank()) append("$lang ")
                    append(codec)
                    if (chLabel.isNotBlank()) append(" $chLabel")
                    if (customName.isNotBlank() && !customName.contains(codec, ignoreCase = true) && customName.length <= 22) {
                        append(" · $customName")
                    }
                }.trim()
                out += AudioTrackOption(
                    groupIndex = gIdx,
                    trackIndex = tIdx,
                    label = title,
                    codecLabel = if (chLabel.isNotBlank()) "$codec $chLabel" else codec,
                    channels = ch,
                    selected = group.isTrackSelected(tIdx),
                )
                displayNum++
            }
        }
        return out
    }

    @OptIn(UnstableApi::class)
    fun isBitmapSubtitleFormat(mime: String?, codecs: String?): Boolean {
        val m = mime.orEmpty().lowercase()
        val c = codecs.orEmpty().lowercase()
        return m == MimeTypes.APPLICATION_PGS || c.contains("pgs") ||
            m == MimeTypes.APPLICATION_DVBSUBS || c.contains("dvbsub") ||
            m == MimeTypes.APPLICATION_VOBSUB || c.contains("vobsub")
    }

    fun prettySubtitleCodec(mime: String?, codecs: String?): String {
        val m = mime.orEmpty().lowercase()
        val c = codecs.orEmpty().lowercase()
        return when {
            m == MimeTypes.APPLICATION_PGS || c.contains("pgs") -> "PGS 图形"
            m == MimeTypes.APPLICATION_VOBSUB || c.contains("vobsub") -> "VobSub"
            m == MimeTypes.APPLICATION_DVBSUBS || c.contains("dvbsub") -> "DVB 图形"
            m == MimeTypes.TEXT_SSA || c.contains("ssa") || c.contains("ass") -> "ASS"
            m == MimeTypes.APPLICATION_SUBRIP || c.contains("subrip") || c.contains("srt") -> "SRT"
            m == MimeTypes.TEXT_VTT || c.contains("vtt") -> "VTT"
            m == MimeTypes.APPLICATION_TTML || c.contains("ttml") -> "TTML"
            m == MimeTypes.APPLICATION_MEDIA3_CUES -> c.substringAfter('/').uppercase().ifBlank { "字幕" }
            else -> m.substringAfter('/').uppercase().ifBlank { "字幕" }
        }
    }

    /** Formats a user-friendly list of embedded & sidecar subtitle tracks from Media3 [Tracks]. */
    @OptIn(UnstableApi::class)
    fun extractSubtitleTracks(tracks: Tracks): List<SubtitleTrackOption> {
        val out = mutableListOf<SubtitleTrackOption>()
        var displayNum = 1
        tracks.groups.forEachIndexed { gIdx, group ->
            if (group.type != C.TRACK_TYPE_TEXT) return@forEachIndexed
            for (tIdx in 0 until group.length) {
                val fmt = group.getTrackFormat(tIdx)
                val isBmp = isBitmapSubtitleFormat(fmt.sampleMimeType, fmt.codecs)
                val codec = prettySubtitleCodec(fmt.sampleMimeType, fmt.codecs)
                val lang = prettyLang(fmt.language)
                val customName = fmt.label?.trim().orEmpty()
                val isExt = fmt.id?.startsWith("ext_sub:") == true
                val title = buildString {
                    append("#$displayNum ")
                    if (isExt) append("[外挂] ")
                    if (lang.isNotBlank()) append("$lang ")
                    append(codec)
                    if (customName.isNotBlank() &&
                        !customName.equals(lang, ignoreCase = true) &&
                        !customName.contains(codec, ignoreCase = true) &&
                        customName.length <= 22
                    ) {
                        append(" · $customName")
                    }
                }.trim()
                out += SubtitleTrackOption(
                    groupIndex = gIdx,
                    trackIndex = tIdx,
                    label = title,
                    codecLabel = codec,
                    isBitmap = isBmp,
                    isExternal = isExt,
                    selected = group.isTrackSelected(tIdx),
                )
                displayNum++
            }
        }
        return out
    }

    @OptIn(UnstableApi::class)
    fun describeSubtitles(tracks: Tracks): String {
        var textCount = 0
        var bmpCount = 0
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until group.length) {
                val fmt = group.getTrackFormat(i)
                if (isBitmapSubtitleFormat(fmt.sampleMimeType, fmt.codecs)) {
                    bmpCount++
                } else {
                    textCount++
                }
            }
        }
        return when {
            textCount > 0 && bmpCount > 0 -> "${textCount} 文本 + ${bmpCount} PGS"
            bmpCount > 0 -> "${bmpCount} 条 PGS 图形字幕"
            textCount > 0 -> "${textCount} 条文本字幕"
            else -> ""
        }
    }

    /** Matches optional external `.srt / .ass / .ssa / .vtt` sidecar subtitles in the same NAS folder. */
    fun findSidecarSubtitles(
        videoEntry: NasEntry,
        folderEntries: List<NasEntry>,
    ): List<Pair<NasEntry, String>> {
        val stem = videoEntry.name.substringBeforeLast('.').lowercase()
        if (stem.isBlank()) return emptyList()
        return folderEntries.mapNotNull { candidate ->
            if (candidate.isDir) return@mapNotNull null
            val ext = candidate.ext.trimStart('.').lowercase()
                .ifBlank { candidate.name.substringAfterLast('.', "").lowercase() }
            val mime = when (ext) {
                "srt" -> MimeTypes.APPLICATION_SUBRIP
                "ass", "ssa" -> MimeTypes.TEXT_SSA
                "vtt" -> MimeTypes.TEXT_VTT
                else -> return@mapNotNull null
            }
            val cStem = candidate.name.substringBeforeLast('.').lowercase()
            if (cStem == stem || cStem.startsWith("$stem.") || cStem.startsWith("${stem}_") || cStem.startsWith("$stem-")) {
                candidate to mime
            } else null
        }.take(6)
    }

    @OptIn(UnstableApi::class)
    fun describeHdrSource(fmt: Format?): String {
        if (fmt == null) return ""
        val mime = fmt.sampleMimeType.orEmpty()
        val ci = fmt.colorInfo
        val isDv = mime == MimeTypes.VIDEO_DOLBY_VISION ||
            fmt.codecs.orEmpty().startsWith("dvhe", true) ||
            fmt.codecs.orEmpty().startsWith("dvh1", true)
        val transfer = when (ci?.colorTransfer) {
            C.COLOR_TRANSFER_ST2084 -> "HDR10 PQ"
            C.COLOR_TRANSFER_HLG -> "HLG"
            C.COLOR_TRANSFER_SDR -> "SDR"
            else -> ""
        }
        val gamut = when (ci?.colorSpace) {
            C.COLOR_SPACE_BT2020 -> "BT.2020"
            C.COLOR_SPACE_BT709 -> "BT.709"
            else -> ""
        }
        val bitDepth = if (ci != null && ci.lumaBitdepth > 8) "${ci.lumaBitdepth}bit" else ""
        return listOfNotNull(
            if (isDv) "Dolby Vision" else null,
            transfer.takeIf { it.isNotBlank() },
            bitDepth.takeIf { it.isNotBlank() },
            gamut.takeIf { it.isNotBlank() && (isDv || transfer == "HDR10 PQ" || transfer == "HLG") },
        ).joinToString(" · ")
    }

    fun prettyAudioCodec(mime: String?, codecs: String?): String = when (mime) {
        MimeTypes.AUDIO_E_AC3_JOC -> "DD+ Atmos"
        MimeTypes.AUDIO_E_AC3 -> if (codecs.orEmpty().contains("joc", true)) "DD+ Atmos" else "Dolby DD+"
        MimeTypes.AUDIO_AC3 -> "Dolby AC-3"
        MimeTypes.AUDIO_AC4 -> "Dolby AC-4"
        MimeTypes.AUDIO_TRUEHD -> "Dolby TrueHD"
        MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
        MimeTypes.AUDIO_DTS_X -> "DTS:X"
        MimeTypes.AUDIO_DTS -> "DTS"
        MimeTypes.AUDIO_AAC -> "AAC"
        MimeTypes.AUDIO_OPUS -> "Opus"
        MimeTypes.AUDIO_FLAC -> "FLAC"
        MimeTypes.AUDIO_ALAC -> "ALAC"
        MimeTypes.AUDIO_VORBIS -> "Vorbis"
        MimeTypes.AUDIO_MPEG -> "MP3"
        MimeTypes.AUDIO_RAW -> "PCM"
        else -> mime?.substringAfter('/')?.uppercase() ?: "Audio"
    }

    private fun prettyLang(raw: String?): String {
        val s = raw?.trim()?.lowercase().orEmpty()
        return when {
            s.isEmpty() || s == "und" -> ""
            s.startsWith("zh") || s == "chi" || s == "zho" -> "中文"
            s.startsWith("en") || s == "eng" -> "英语"
            s.startsWith("ja") || s == "jpn" -> "日语"
            s.startsWith("ko") || s == "kor" -> "韩语"
            s.startsWith("fr") || s == "fra" || s == "fre" -> "法语"
            s.startsWith("de") || s == "deu" || s == "ger" -> "德语"
            s.startsWith("es") || s == "spa" -> "西语"
            s.startsWith("ru") || s == "rus" -> "俄语"
            s == "yue" -> "粤语"
            else -> s.uppercase().take(3)
        }
    }

    fun shortDecoderName(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return when {
            raw.contains("ffmpeg", true) -> "FFmpeg 软解"
            raw.contains("c2.dolby", true) -> "硬解·Dolby ($raw)"
            raw.contains("c2.qti", true) || raw.contains("omx.qcom", true) -> "硬解·QTI (${raw.removePrefix("c2.qti.")})"
            raw.contains("c2.android", true) || raw.contains("omx.google", true) -> "软解 (${raw.removePrefix("c2.android.")})"
            else -> raw
        }
    }
}

/**
 * Custom Media3 [DefaultRenderersFactory] providing:
 * - HW / SW video codec selection ([DecoderMode]) with Dolby Vision -> HEVC HDR10 base-layer fallback
 * - Jellyfin FFmpeg extension audio decoding (`EXTENSION_RENDERER_MODE_ON`) for AC-3 / E-AC-3 / Atmos / TrueHD / DTS
 * - Hardware Dolby Vision / HDR10+ tone-mapping (`KEY_COLOR_TRANSFER_REQUEST`) + exact output transfer reporting
 * - PICO [SpatialAudioTrackExtension] wired straight into [DefaultAudioSink]'s [AudioTrack] creation
 */
@OptIn(UnstableApi::class)
private class NasRenderersFactory(
    context: Context,
    private val decoderMode: DecoderMode,
    private val hdrMode: HdrMode,
    private val spatialBridge: NasSpatialAudioBridge,
    private val onOutputColorTransfer: (transferCode: Int, codecToneMapped: Boolean) -> Unit,
) : DefaultRenderersFactory(context) {

    init {
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
        setEnableDecoderFallback(true)
        setMediaCodecSelector(NasMediaCodecSelector(decoderMode))
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        val videoRenderer = object : MediaCodecVideoRenderer(
            context,
            codecAdapterFactory,
            mediaCodecSelector,
            allowedVideoJoiningTimeMs,
            enableDecoderFallback,
            eventHandler,
            eventListener,
            MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY,
        ) {
            private var requestedSdrToneMap = false

            @SuppressLint("InlinedApi")
            override fun getMediaFormat(
                format: Format,
                codecMimeType: String,
                codecMaxValues: CodecMaxValues,
                codecOperatingRate: Float,
                deviceNeedsNoPostProcessWorkaround: Boolean,
                tunnelingAudioSessionId: Int,
            ): MediaFormat {
                val mf = super.getMediaFormat(
                    format,
                    codecMimeType,
                    codecMaxValues,
                    codecOperatingRate,
                    deviceNeedsNoPostProcessWorkaround,
                    tunnelingAudioSessionId,
                )
                val info = codecInfo
                val isSw = info?.softwareOnly == true
                val ct = format.colorInfo?.colorTransfer ?: Format.NO_VALUE
                val isHdr = ct == C.COLOR_TRANSFER_ST2084 || ct == C.COLOR_TRANSFER_HLG ||
                    format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
                // On hardware decoders (Qualcomm Venus / Dolby Vision), request reference SDR tone-mapping
                // so official Dolby Vision RPU & HDR10+ dynamic metadata are rendered accurately into the 8-bit
                // SurfaceRenderTexture without green/magenta shift or washed-out grey shadows!
                requestedSdrToneMap = false
                if (isHdr && !isSw) {
                    runCatching {
                        mf.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                        requestedSdrToneMap = true
                    }
                }
                // Keep full operating rate hint high so hardware decoder sustains 4K 60fps when available
                runCatching {
                    if (!isSw && codecOperatingRate > 0f && codecOperatingRate < 60f) {
                        mf.setFloat(MediaFormat.KEY_OPERATING_RATE, 60f)
                    }
                }
                return mf
            }

            override fun onOutputFormatChanged(format: Format, mediaFormat: MediaFormat?) {
                super.onOutputFormatChanged(format, mediaFormat)
                val actualTransfer = runCatching {
                    if (mediaFormat != null && mediaFormat.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                        mediaFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER)
                    } else -1
                }.getOrDefault(-1)

                val mappedTransfer = when (actualTransfer) {
                    MediaFormat.COLOR_TRANSFER_ST2084 -> StereoSurfacePipeline.TRANSFER_PQ
                    MediaFormat.COLOR_TRANSFER_HLG -> StereoSurfacePipeline.TRANSFER_HLG
                    MediaFormat.COLOR_TRANSFER_SDR_VIDEO -> StereoSurfacePipeline.TRANSFER_SDR
                    else -> {
                        if (requestedSdrToneMap) StereoSurfacePipeline.TRANSFER_SDR
                        else when (format.colorInfo?.colorTransfer) {
                            C.COLOR_TRANSFER_ST2084 -> StereoSurfacePipeline.TRANSFER_PQ
                            C.COLOR_TRANSFER_HLG -> StereoSurfacePipeline.TRANSFER_HLG
                            else -> StereoSurfacePipeline.TRANSFER_SDR
                        }
                    }
                }
                val toneMappedByCodec = (mappedTransfer == StereoSurfacePipeline.TRANSFER_SDR) && requestedSdrToneMap
                Log.i(
                    TAG,
                    "Video output format ${format.width}x${format.height} actualTransfer=$actualTransfer -> pipelineTransfer=$mappedTransfer hwToneMap=$toneMappedByCodec hdrMode=$hdrMode"
                )
                onOutputColorTransfer(mappedTransfer, toneMappedByCodec)
            }
        }
        out.add(videoRenderer)
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink {
        val spatialDelegate = object : DefaultAudioTrackProvider() {
            override fun customizeAudioTrackBuilder(audioTrackBuilder: AudioTrack.Builder): AudioTrack.Builder {
                spatialBridge.configureAndAttachBuilder(audioTrackBuilder)
                return audioTrackBuilder
            }
        }
        val fallbackDelegate = DefaultAudioTrackProvider()
        val provider = DefaultAudioSink.AudioTrackProvider { audioTrackConfig, audioAttributes, audioSessionId ->
            val track = runCatching {
                spatialDelegate.getAudioTrack(audioTrackConfig, audioAttributes, audioSessionId)
            }.getOrElse { err ->
                // Safety net: if spatialized AudioTrack.Builder fails on a specific channel mask/route,
                // fall back cleanly to default unmodified AudioTrack so sound NEVER stays silent!
                Log.w(TAG, "Spatial AudioTrack build failed (${err.message}); retrying standard AudioTrack")
                fallbackDelegate.getAudioTrack(audioTrackConfig, audioAttributes, audioSessionId)
            }
            spatialBridge.onAudioTrackCreated(track)
            track
        }

        // Balanced PCM ring buffer (150ms..400ms, 2x factor) avoids huge 3.2s stalls on PICO AudioFlinger!
        val bufferSizeProvider = DefaultAudioTrackBufferSizeProvider.Builder()
            .setMinPcmBufferDurationUs(150_000)
            .setMaxPcmBufferDurationUs(400_000)
            .setPcmBufferMultiplicationFactor(2)
            .build()

        return DefaultAudioSink.Builder(context)
            .setAudioProcessors(arrayOf(spatialBridge.downmixProcessor))
            // Consistent 16-bit PCM: 5.1/7.1 tracks downmix to 2.0 preserving 100% Center (FC) dialogue,
            // allowing ExoPlayer to REUSE the same AudioTrack across all track switches!
            .setEnableFloatOutput(false)
            .setEnableAudioTrackPlaybackParams(true)
            .setAudioTrackBufferSizeProvider(bufferSizeProvider)
            .setAudioTrackProvider(provider)
            .build()
    }
}

@OptIn(UnstableApi::class)
private class NasMediaCodecSelector(
    private val mode: DecoderMode,
) : MediaCodecSelector {
    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean,
    ): List<MediaCodecInfo> {
        val base = MediaCodecSelector.DEFAULT
            .getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
            .toMutableList()

        if (!MimeTypes.isVideo(mimeType)) return base

        // For Dolby Vision MKV (Profile 7/8 with HDR10/HEVC base layer), append HEVC fallback decoders
        // so software mode OR unsupported DV profiles still play smoothly without a black screen!
        if (mimeType == MimeTypes.VIDEO_DOLBY_VISION) {
            runCatching {
                val hevc = MediaCodecUtil.getDecoderInfos(MimeTypes.VIDEO_H265, requiresSecureDecoder, requiresTunnelingDecoder)
                for (c in hevc) {
                    if (base.none { it.name == c.name }) base.add(c)
                }
            }
        }

        val hw = base.filter { !it.softwareOnly }
            // Prefer standard high-throughput decoders over low_latency for smooth 4K cinema buffering
            .sortedBy { if (it.name.contains("low_latency", true)) 1 else 0 }
        val sw = base.filter { it.softwareOnly }

        return when (mode) {
            DecoderMode.AUTO -> hw + sw
            DecoderMode.HARDWARE -> if (hw.isNotEmpty()) hw else base
            DecoderMode.SOFTWARE -> if (sw.isNotEmpty()) sw + hw else base
        }
    }
}

/**
 * Uses standard fast [DefaultHttpDataSource] for HTTP, and seamlessly switches to a self-signed
 * LAN-trusting [HttpURLConnection] reader for `https://` when [trustSelfSignedLan] is enabled.
 * Fully supports 64-bit `Range: bytes=start-end` seeking on 80+ GB 4K MKV streams.
 */
@OptIn(UnstableApi::class)
private class RoutingLanHttpDataSource(
    private val authHeaders: Map<String, String>,
    private val trustSelfSignedLan: Boolean,
) : BaseDataSource(/* isNetwork= */ true) {

    private val effectiveUserAgent: String = authHeaders.entries
        .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
        ?.value?.takeIf { it.isNotBlank() }
        ?: "HomeNAS-PicoSpatial/2.1"

    private val filteredHeaders: Map<String, String> = authHeaders
        .filterKeys { !it.equals("User-Agent", ignoreCase = true) }

    private val defaultHttp: HttpDataSource = DefaultHttpDataSource.Factory()
        .setConnectTimeoutMs(20_000)
        .setReadTimeoutMs(30_000)
        .setAllowCrossProtocolRedirects(true)
        .setKeepPostFor302Redirects(true)
        .setUserAgent(effectiveUserAgent)
        .setDefaultRequestProperties(filteredHeaders)
        .createDataSource()

    private val localFileSource = FileDataSource()
    private var usingLocalFile = false
    private var usingCustomHttps = false
    private var conn: HttpURLConnection? = null
    private var input: InputStream? = null
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var openedUri: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        val scheme = dataSpec.uri.scheme?.lowercase()
        if (scheme == null || scheme == "file") {
            usingLocalFile = true
            usingCustomHttps = false
            openedUri = dataSpec.uri
            return localFileSource.open(dataSpec)
        }
        usingLocalFile = false
        val isHttps = scheme == "https"
        val host = dataSpec.uri.host.orEmpty()
        // Only bypass TLS cert checks on private LAN/loopback hosts; public cloud/web HTTPS uses full system TLS!
        if (!isHttps || !trustSelfSignedLan || !NasApiClient.isPrivateOrLoopbackHost(host)) {
            usingCustomHttps = false
            openedUri = dataSpec.uri
            return defaultHttp.open(dataSpec)
        }

        usingCustomHttps = true
        openedUri = dataSpec.uri
        transferInitializing(dataSpec)
        try {
            val url = URL(dataSpec.uri.toString())
            val c = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                requestMethod = "GET"
                setRequestProperty("Accept-Encoding", "identity")
                setRequestProperty("User-Agent", "HomeNAS-PicoSpatial/2.0")
                authHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
                dataSpec.httpRequestHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
                if (dataSpec.position > 0L || dataSpec.length != C.LENGTH_UNSET.toLong()) {
                    val rangeVal = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                        "bytes=${dataSpec.position}-${dataSpec.position + dataSpec.length - 1L}"
                    } else {
                        "bytes=${dataSpec.position}-"
                    }
                    setRequestProperty("Range", rangeVal)
                }
                if (this is HttpsURLConnection) {
                    sslSocketFactory = TRUST_ALL_SSL_FACTORY
                    hostnameVerifier = TRUST_ALL_HOST_VERIFIER
                }
            }
            c.connect()
            val code = c.responseCode
            if (code !in 200..299) {
                c.disconnect()
                throw IOException("HTTPS HTTP $code for ${dataSpec.uri}")
            }
            val contentLen = c.contentLengthLong
            bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                dataSpec.length
            } else if (contentLen >= 0L) {
                contentLen
            } else {
                C.LENGTH_UNSET.toLong()
            }
            conn = c
            input = c.inputStream
            transferStarted(dataSpec)
            return bytesRemaining
        } catch (e: IOException) {
            close()
            throw e
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (usingLocalFile) return localFileSource.read(buffer, offset, length)
        if (!usingCustomHttps) return defaultHttp.read(buffer, offset, length)
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(length.toLong(), bytesRemaining).toInt()
        }
        val r = input?.read(buffer, offset, toRead) ?: C.RESULT_END_OF_INPUT
        if (r == -1) {
            if (bytesRemaining != C.LENGTH_UNSET.toLong() && bytesRemaining > 0L) {
                throw EOFException("Unexpected EOF with $bytesRemaining bytes left")
            }
            return C.RESULT_END_OF_INPUT
        }
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= r.toLong()
        }
        bytesTransferred(r)
        return r
    }

    override fun getUri(): Uri? = when {
        usingLocalFile -> localFileSource.uri
        !usingCustomHttps -> defaultHttp.uri
        else -> openedUri
    }

    override fun close() {
        if (usingLocalFile) {
            runCatching { localFileSource.close() }
            usingLocalFile = false
            return
        }
        if (!usingCustomHttps) {
            runCatching { defaultHttp.close() }
            return
        }
        val wasOpen = input != null || conn != null
        runCatching { input?.close() }
        runCatching { conn?.disconnect() }
        input = null
        conn = null
        bytesRemaining = C.LENGTH_UNSET.toLong()
        if (wasOpen) transferEnded()
    }

    companion object {
        @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
        private fun buildTrustAllSslFactory(): javax.net.ssl.SSLSocketFactory {
            val tm = arrayOf<TrustManager>(object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) = Unit
                override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            })
            return SSLContext.getInstance("TLS").apply { init(null, tm, SecureRandom()) }.socketFactory
        }

        private val TRUST_ALL_SSL_FACTORY by lazy { buildTrustAllSslFactory() }

        private val TRUST_ALL_HOST_VERIFIER = HostnameVerifier { _, _ -> true }
    }
}
