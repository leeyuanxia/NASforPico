package com.homenas.pico

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import com.homenas.pico.data.CinemaPreset
import com.homenas.pico.data.DecoderMode
import com.homenas.pico.data.FileKind
import com.homenas.pico.data.FrameInterpMode
import com.homenas.pico.data.HdrMode
import com.homenas.pico.data.MediaFilter
import com.homenas.pico.data.NasApiClient
import com.homenas.pico.data.NasConfigStore
import com.homenas.pico.data.NasEntry
import com.homenas.pico.data.PLAYBACK_SPEEDS
import com.homenas.pico.data.SpatialAudioModePref
import com.homenas.pico.data.formatBytes
import com.homenas.pico.data.formatDurationMs
import com.homenas.pico.spatial.DolbyDownmixAudioProcessor
import com.homenas.pico.spatial.NasExoPlayerFactory
import com.homenas.pico.spatial.fitMeters
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NasModelsTest {
    @Test
    fun normalizeBaseUrl_addsSchemeAndTrimsTrailingSlash() {
        assertEquals("http://192.168.1.100:8080", NasConfigStore.normalizeBaseUrl("192.168.1.100:8080/"))
        assertEquals("https://192.168.1.100:8443", NasConfigStore.normalizeBaseUrl("  https://192.168.1.100:8443/// "))
        assertEquals(NasConfigStore.DEFAULT_SERVER_URL, NasConfigStore.normalizeBaseUrl(""))
    }

    @Test
    fun isPrivateOrLoopbackHost_matchesOnlyLocalAddresses() {
        assertTrue(NasApiClient.isPrivateOrLoopbackHost("192.168.1.100"))
        assertTrue(NasApiClient.isPrivateOrLoopbackHost("10.0.2.2"))
        assertTrue(NasApiClient.isPrivateOrLoopbackHost("172.27.160.1"))
        assertTrue(NasApiClient.isPrivateOrLoopbackHost("127.0.0.1"))
        assertTrue(NasApiClient.isPrivateOrLoopbackHost("localhost"))
        assertFalse(NasApiClient.isPrivateOrLoopbackHost("8.8.8.8"))
        assertFalse(NasApiClient.isPrivateOrLoopbackHost("example.com"))
    }

    @Test
    fun rawUrl_encodesSpacesAndIncludesSig() {
        val api = NasApiClient(baseUrl = "http://192.168.1.100:8080")
        val url = api.rawUrl("media/资料/my video.mp4", sig = "123.abc")
        assertTrue(url.startsWith("http://192.168.1.100:8080/api/raw?path="))
        assertTrue(url.contains("my%20video.mp4"))
        assertTrue(url.endsWith("&sig=123.abc"))
    }

    @Test
    fun formatHelpers_returnReadableStrings() {
        assertEquals("0 B", formatBytes(0L))
        assertEquals("1.5 KB", formatBytes(1536L))
        assertEquals("01:05", formatDurationMs(65_000L))
        assertEquals("1:01:01", formatDurationMs(3_661_000L))
    }

    @Test
    fun mediaFilter_filtersEntriesProperly() {
        val img = NasEntry("a.jpg", "media/a.jpg", false, 10, "10 B", 0, FileKind.IMAGE, "jpg")
        val vid = NasEntry("b.mp4", "media/b.mp4", false, 20, "20 B", 0, FileKind.VIDEO, "mp4")
        val dir = NasEntry("sub", "media/sub", true, 0, "", 0, FileKind.FOLDER, "")
        assertTrue(MediaFilter.MEDIA.matches(img))
        assertTrue(MediaFilter.MEDIA.matches(vid))
        assertTrue(MediaFilter.MEDIA.matches(dir))
        assertTrue(MediaFilter.IMAGE.matches(img))
        assertFalse(MediaFilter.IMAGE.matches(vid))
        assertTrue(MediaFilter.VIDEO.matches(vid))
    }

    @Test
    fun fitMeters_preservesAspectWithinBounds() {
        val (w, h) = fitMeters(16f / 9f, 2.0f, 2.0f)
        assertEquals(2.0f, w, 0.001f)
        assertEquals(1.125f, h, 0.001f)

        val (pw, ph) = fitMeters(0.5f, 2.0f, 1.0f)
        assertEquals(0.5f, pw, 0.001f)
        assertEquals(1.0f, ph, 0.001f)
    }

    @Test
    fun stereoDefaults_bothStartAt85Percent() {
        assertEquals(0.85f, NasConfigStore.DEFAULT_STEREO_STRENGTH, 0.0001f)
        assertEquals(0.85f, NasConfigStore.DEFAULT_CONVERGENCE + 0.5f, 0.0001f)
    }

    @Test
    fun cinemaPresets_andPlaybackSpeeds_withinValidRanges() {
        assertTrue(PLAYBACK_SPEEDS.contains(1.0f))
        assertEquals(4, CinemaPreset.entries.size)
        for (p in CinemaPreset.entries) {
            assertTrue(p.scale in 0.6f..1.7f)
            assertTrue(p.distance in 1.4f..4.5f)
            assertTrue(p.dimming in 0f..1.0f)
            assertTrue(p.tiltDeg in -15f..55f)
        }
        assertEquals(1.0f, CinemaPreset.IMAX.dimming, 0.001f)
        assertTrue(CinemaPreset.LIE_DOWN.tiltDeg >= 30f)
    }

    @Test
    fun proMediaModes_andDolbyCodecLabels_areValid() {
        assertEquals(3, DecoderMode.entries.size)
        assertEquals(3, HdrMode.entries.size)
        assertEquals(4, SpatialAudioModePref.entries.size)
        assertTrue(SpatialAudioModePref.CINEMA_SURROUND.downmixToStereo)
        assertTrue(SpatialAudioModePref.OBJECT_3D.downmixToStereo)
        assertFalse(SpatialAudioModePref.RAW_MULTICHANNEL.downmixToStereo)
        assertEquals(60, FrameInterpMode.SMOOTH_60.targetFps)
        assertEquals(72, FrameInterpMode.ULTRA_72.targetFps)
        assertEquals("DD+ Atmos", NasExoPlayerFactory.prettyAudioCodec(MimeTypes.AUDIO_E_AC3_JOC, null))
        assertEquals("DD+ Atmos", NasExoPlayerFactory.prettyAudioCodec(MimeTypes.AUDIO_E_AC3, "ec+3.joc"))
        assertEquals("Dolby DD+", NasExoPlayerFactory.prettyAudioCodec(MimeTypes.AUDIO_E_AC3, "ec-3"))
        assertEquals("Dolby AC-3", NasExoPlayerFactory.prettyAudioCodec(MimeTypes.AUDIO_AC3, null))
        assertEquals("Dolby TrueHD", NasExoPlayerFactory.prettyAudioCodec(MimeTypes.AUDIO_TRUEHD, null))
        assertEquals("DTS-HD", NasExoPlayerFactory.prettyAudioCodec(MimeTypes.AUDIO_DTS_HD, null))
    }

    @Test
    fun dolbyDownmix_preservesCenterDialogueChannel_andSoftLimitsPeaks() {
        val proc = DolbyDownmixAudioProcessor(enabled = true, dialogueBoost = false)
        val outFmt = proc.configure(AudioProcessor.AudioFormat(48_000, 6, C.ENCODING_PCM_16BIT))
        assertEquals(2, outFmt.channelCount)
        assertEquals(48_000, outFmt.sampleRate)
        proc.flush()

        // 1 frame of pure Center (FC) dialogue = 10000, all other 5 channels silent
        val buf = ByteBuffer.allocateDirect(12).order(ByteOrder.nativeOrder())
        buf.putShort(0)      // FL
        buf.putShort(0)      // FR
        buf.putShort(10_000) // FC (dialogue)
        buf.putShort(0)      // LFE
        buf.putShort(0)      // BL
        buf.putShort(0)      // BR
        buf.flip()

        proc.queueInput(buf)
        val out = proc.output
        assertEquals(4, out.remaining())
        val left = out.short.toInt()
        val right = out.short.toInt()
        assertEquals(left, right)
        assertTrue("Center dialogue must be strongly preserved (got $left)", left in 7500..8500)

        // With dialogueBoost enabled, center dialogue rises above normal level
        proc.dialogueBoost = true
        buf.rewind()
        proc.queueInput(buf)
        val boostedL = proc.output.short.toInt()
        assertTrue("Boosted center ($boostedL) must exceed normal ($left)", boostedL > left + 2000)

        // Huge transient explosion does not wrap or overflow Short
        val limited = DolbyDownmixAudioProcessor.softLimit(90_000f).toInt()
        assertTrue("Soft limiter must clamp smoothly below 32768 (got $limited)", limited in 28_000..32_767)
    }

    @Test
    fun subtitleFormatDetection_handlesTranscodedPgsAndSidecars() {
        // Media3 1.7.1 MatroskaExtractor transcodes S_HDMV/PGS to application/x-media3-cues + codecs=application/pgs
        assertTrue(NasExoPlayerFactory.isBitmapSubtitleFormat(MimeTypes.APPLICATION_MEDIA3_CUES, MimeTypes.APPLICATION_PGS))
        assertTrue(NasExoPlayerFactory.isBitmapSubtitleFormat(MimeTypes.APPLICATION_PGS, null))
        assertFalse(NasExoPlayerFactory.isBitmapSubtitleFormat(MimeTypes.APPLICATION_MEDIA3_CUES, MimeTypes.APPLICATION_SUBRIP))
        assertEquals("PGS 图形", NasExoPlayerFactory.prettySubtitleCodec(MimeTypes.APPLICATION_MEDIA3_CUES, "application/pgs"))
        assertEquals("ASS", NasExoPlayerFactory.prettySubtitleCodec(MimeTypes.APPLICATION_MEDIA3_CUES, "text/x-ssa"))
        assertEquals("SRT", NasExoPlayerFactory.prettySubtitleCodec(MimeTypes.APPLICATION_SUBRIP, null))

        val video = NasEntry("Movie.2026.mkv", "media/movie/Movie.2026.mkv", false, 100L, "100 B", 0L, FileKind.VIDEO, "mkv")
        val srt = NasEntry("Movie.2026.chs.srt", "media/movie/Movie.2026.chs.srt", false, 10L, "10 B", 0L, FileKind.TEXT, "srt")
        val other = NasEntry("Other.srt", "media/movie/Other.srt", false, 10L, "10 B", 0L, FileKind.TEXT, "srt")
        val matched = NasExoPlayerFactory.findSidecarSubtitles(video, listOf(video, srt, other))
        assertEquals(1, matched.size)
        assertEquals(MimeTypes.APPLICATION_SUBRIP, matched.first().second)
    }

    @Test
    fun cinemaEnvironments_defineAllScenic360Panoramas() {
        assertEquals(7, com.homenas.pico.data.CinemaEnvironment.entries.size)
        assertFalse(com.homenas.pico.data.CinemaEnvironment.PASSTHROUGH.isPhotoSky)
        assertFalse(com.homenas.pico.data.CinemaEnvironment.DARKROOM.isPhotoSky)
        val photoEnvs = com.homenas.pico.data.CinemaEnvironment.entries.filter { it.isPhotoSky }
        assertEquals(5, photoEnvs.size)
        photoEnvs.forEach { env ->
            assertTrue("${env.name} must define storageKey for 8K/16K lookup", !env.storageKey.isNullOrBlank())
            assertTrue("${env.name} must point to assets/envs/*.jpg", env.assetPath!!.startsWith("envs/") && env.assetPath!!.endsWith(".jpg"))
            assertTrue("${env.name} default dimming should reveal scenery", env.defaultDimming in 0f..0.4f)
        }
    }

    @Test
    fun videoBookmark_shouldResumeOnlyWithinMeaningfulRange() {
        assertFalse(com.homenas.pico.data.VideoBookmark(positionMs = 2_000L, durationMs = 600_000L).shouldResume)
        assertTrue(com.homenas.pico.data.VideoBookmark(positionMs = 45_000L, durationMs = 600_000L).shouldResume)
        assertFalse(com.homenas.pico.data.VideoBookmark(positionMs = 590_000L, durationMs = 600_000L).shouldResume)
        assertTrue(com.homenas.pico.data.VideoBookmark(positionMs = 30_000L, durationMs = 0L).shouldResume)
    }

    @Test
    fun localFileRepository_listsSortsSearchesReadsAndBuildsCrumbs() {
        val repo = com.homenas.pico.data.LocalFileRepository
        assertEquals(FileKind.VIDEO, repo.classifyKind("MKV", isDir = false))
        assertEquals(FileKind.IMAGE, repo.classifyKind(".heic", isDir = false))
        assertEquals(FileKind.AUDIO, repo.classifyKind("flac", isDir = false))
        assertEquals(FileKind.TEXT, repo.classifyKind("srt", isDir = false))
        assertEquals(FileKind.PDF, repo.classifyKind("pdf", isDir = false))
        assertEquals(FileKind.FOLDER, repo.classifyKind("mp4", isDir = true))

        val tmpRoot = java.nio.file.Files.createTempDirectory("homenas_local_test").toFile()
        try {
            val sub = java.io.File(tmpRoot, "Movies").apply { mkdirs() }
            val hidden = java.io.File(tmpRoot, ".secret.txt").apply { writeText("hidden") }
            val alpha = java.io.File(tmpRoot, "alpha.txt").apply { writeText("hello world 0123456789") }
            val movie = java.io.File(sub, "Gongga_4K.mkv").apply { writeBytes(ByteArray(32)) }
            val srt = java.io.File(sub, "Gongga_4K.zh.srt").apply { writeText("1\n00:00:01,000 --> 00:00:02,000\nHi") }

            val rootCanon = tmpRoot.canonicalPath
            val listed = repo.listDirectorySync(
                path = rootCanon,
                rootPaths = listOf(rootCanon to "头显内置存储"),
                sort = com.homenas.pico.data.SortField.NAME,
                desc = false,
                showHidden = false,
            )
            assertEquals("", listed.parent)
            assertEquals(1, listed.crumbs.size)
            assertEquals("头显内置存储", listed.crumbs.first().name)
            // Hidden file skipped; folder comes before file
            assertEquals(listOf("Movies", "alpha.txt"), listed.entries.map { it.name })
            assertTrue(listed.entries.all { it.isLocal })
            assertTrue(listed.readonly)
            assertTrue(hidden.exists())

            val subListed = repo.listDirectorySync(
                path = sub.canonicalPath,
                rootPaths = listOf(rootCanon to "头显内置存储"),
                sort = com.homenas.pico.data.SortField.SIZE,
                desc = true,
            )
            assertEquals(rootCanon, subListed.parent)
            assertEquals(listOf("头显内置存储", "Movies"), subListed.crumbs.map { it.name })
            assertEquals(listOf(srt.name, movie.name), subListed.entries.map { it.name })

            // Search finds nested local media with relative path
            val found = repo.searchDirectorySync(rootCanon, "gongga")
            assertEquals(2, found.count)
            assertFalse(found.truncated)
            assertTrue(found.results.all { it.isLocal && it.rel.contains("Movies") })

            // Text preview truncates accurately when exceeding maxBytes
            val preview = repo.readTextPreviewSync(alpha.canonicalPath, maxBytes = 5)
            assertEquals("hello", preview.text)
            assertTrue(preview.truncated)
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun foveatedSkyMath_mapsQuaternionDirectionsToEquirectUv() {
        val math = com.homenas.pico.spatial.FoveatedSkyMath
        // Identity quaternion looks straight ahead (-Z) -> u=0.5, vTop=0.5
        val (fx, fy, fz) = math.forwardFromQuat(0f, 0f, 0f, 1f)
        assertEquals(0f, fx, 1e-4f)
        assertEquals(0f, fy, 1e-4f)
        assertEquals(-1f, fz, 1e-4f)
        val (u0, v0) = math.directionToEquirectUv(fx, fy, fz)
        assertEquals(0.5f, u0, 1e-4f)
        assertEquals(0.5f, v0, 1e-4f)

        // -90 deg around +Y turns right (+X) -> u=0.75, vTop=0.5
        val s45 = kotlin.math.sin(Math.PI / 4.0).toFloat()
        val (rx, ry, rz) = math.forwardFromQuat(0f, -s45, 0f, s45)
        assertEquals(1f, rx, 1e-4f)
        assertEquals(0f, ry, 1e-4f)
        assertEquals(0f, rz, 1e-4f)
        val (ur, vr) = math.directionToEquirectUv(rx, ry, rz)
        assertEquals(0.75f, ur, 1e-4f)
        assertEquals(0.5f, vr, 1e-4f)

        // +90 deg around +Y turns left (-X) -> u=0.25
        val (lx, ly, lz) = math.forwardFromQuat(0f, s45, 0f, s45)
        val (ul, _) = math.directionToEquirectUv(lx, ly, lz)
        assertEquals(0.25f, ul, 1e-4f)

        // +90 deg around +X pitches up (+Y zenith) -> vTop=0.0
        val (ux, uy, uz) = math.forwardFromQuat(s45, 0f, 0f, s45)
        val (_, vu) = math.directionToEquirectUv(ux, uy, uz)
        assertEquals(0f, vu, 1e-4f)

        // Zero/degenerate quaternion safely returns forward (-Z)
        assertEquals(Triple(0f, 0f, -1f), math.forwardFromQuat(0f, 0f, 0f, 0f))

        // Shortest signed wrap across +-180 deg
        assertEquals(20f, math.angularDeltaLonDeg(-170f, 170f), 1e-3f)
        assertEquals(-20f, math.angularDeltaLonDeg(170f, -170f), 1e-3f)
    }

    @Test
    fun foveatedSkyMath_selectsPatchesClampsWrapsAndAppliesHysteresis() {
        val math = com.homenas.pico.spatial.FoveatedSkyMath

        // Looking straight ahead uses exact 3072x2048 native crop out of 8192x5120 front16k
        val front = math.selectPatchSpec(0.5f, 0.5f, hasFull16k = false, hasFront16k = true, hasFull8k = true)!!
        assertEquals(com.homenas.pico.spatial.SkyPatchSource.FRONT_16K, front.source)
        assertEquals(39, front.c0)
        assertEquals(18, front.r0)
        val frontSlices = front.computeSrcSlices(8192, 5120)
        assertEquals(1, frontSlices.size)
        assertEquals(3072, frontSlices[0].rightPx - frontSlices[0].leftPx)
        assertEquals(2048, frontSlices[0].bottomPx - frontSlices[0].topPx)

        // Small 5 deg eye tremor stays inside hysteresis deadzone (no needless tile decode!)
        val tinyShiftU = 0.5f + 5f / 360f
        val sameCand = math.selectPatchSpec(tinyShiftU, 0.5f, hasFull16k = false, hasFront16k = true, hasFull8k = true)
        assertFalse(math.shouldUpdatePatch(front, sameCand, tinyShiftU, 0.5f, movieDimmed = false))

        // Looking +45 deg right at Kawagarbo peak triggers shift inside FRONT_16K!
        val peakU = 0.5f + 45f / 360f
        val peakCand = math.selectPatchSpec(peakU, 0.36f, hasFull16k = false, hasFront16k = true, hasFull8k = true)!!
        assertEquals(com.homenas.pico.spatial.SkyPatchSource.FRONT_16K, peakCand.source)
        assertTrue(math.shouldUpdatePatch(front, peakCand, peakU, 0.36f, movieDimmed = false))

        // Looking straight backward (u=0.0) switches to FULL_8K and splits cleanly into 2 wrapped slices
        val rear = math.selectPatchSpec(0.0f, 0.5f, hasFull16k = false, hasFront16k = true, hasFull8k = true)!!
        assertEquals(com.homenas.pico.spatial.SkyPatchSource.FULL_8K, rear.source)
        assertEquals(87, rear.c0) // 87..105 wraps across 96!
        val rearSlices = rear.computeSrcSlices(8192, 4096)
        assertEquals(2, rearSlices.size)
        assertEquals(1536, rearSlices.sumOf { it.rightPx - it.leftPx })
        assertEquals(1024, rearSlices[0].bottomPx - rearSlices[0].topPx)
        assertEquals(-1f, rearSlices[0].ndcLeft, 1e-4f)
        assertEquals(0f, rearSlices[0].ndcRight, 1e-4f)
        assertEquals(0f, rearSlices[1].ndcLeft, 1e-4f)
        assertEquals(1f, rearSlices[1].ndcRight, 1e-4f)

        // Watching a dimmed movie inside center +-23 deg freezes front patch updates
        val edgeScreenU = 0.5f + 16f / 360f
        val edgeCand = math.selectPatchSpec(edgeScreenU, 0.44f, hasFull16k = false, hasFront16k = true, hasFull8k = true)
        assertFalse(math.shouldUpdatePatch(front, edgeCand, edgeScreenU, 0.44f, movieDimmed = true))
    }
}
