package com.homenas.pico.spatial

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Backing file resolution tier used to stream a dynamic foveated skybox patch. */
enum class SkyPatchSource(val tierLabel: String) {
    /** Full 360°×180° `16384×8192` master JPEG (native `45.5 px/deg` everywhere). */
    FULL_16K("16K"),

    /** Front hemisphere `8192×5120` JPEG (`u=0.25..0.75`, `vTop=0.125..0.750`, native `45.5 px/deg`). */
    FRONT_16K("16K"),

    /** Full 360°×180° `8192×4096` JPEG (native `22.8 px/deg`, used for rear views when no full 16K exists). */
    FULL_8K("8K"),
}

/**
 * One non-wrapping pixel rectangle decoded via `BitmapRegionDecoder` and mapped into
 * `[ndcLeft, ndcRight]` horizontally across full patch height `[-1, +1]`.
 */
data class SkyPatchSlice(
    val leftPx: Int,
    val topPx: Int,
    val rightPx: Int,
    val bottomPx: Int,
    val ndcLeft: Float,
    val ndcRight: Float,
)

/**
 * World-fixed equirectangular grid patch on the `96×48` dome sphere.
 * [c0] is normalized to `[0, 96)`; [c0] + [cols] may exceed `96` when spanning the rear seam (`u = 0/1`).
 */
data class SkyPatchSpec(
    val c0: Int,
    val cols: Int,
    val r0: Int,
    val rows: Int,
    val source: SkyPatchSource,
) {
    /** Patch center longitude coordinate in `[0, 1)`. */
    val centerU: Float
        get() {
            val raw = (c0 + cols * 0.5) / FoveatedSkyMath.LON_SEGS.toDouble()
            return (raw - floor(raw)).toFloat()
        }

    /** Patch center top-down latitude coordinate in `[0, 1]` (`0` = zenith `+Y`, `1` = nadir `-Y`). */
    val centerVTop: Float
        get() = ((r0 + rows * 0.5) / FoveatedSkyMath.LAT_SEGS.toDouble()).toFloat()

    /** Patch center yaw in degrees (`0°` straight ahead `-Z`, `+90°` right `+X`, `-90°` left `-X`). */
    val centerLonDeg: Float
        get() = FoveatedSkyMath.uToLonDeg(centerU)

    /** Patch center elevation in degrees (`+90°` zenith, `0°` horizon, `-90°` nadir). */
    val centerElevDeg: Float
        get() = FoveatedSkyMath.vTopToElevDeg(centerVTop)

    /**
     * Computes 1 source crop rectangle (or 2 horizontal rectangles when wrapping across `u = 0/1`)
     * against a JPEG of dimensions [srcW] × [srcH].
     */
    fun computeSrcSlices(srcW: Int, srcH: Int): List<SkyPatchSlice> {
        if (srcW <= 0 || srcH <= 0) return emptyList()
        return when (source) {
            SkyPatchSource.FRONT_16K -> {
                val spanC = (FoveatedSkyMath.FRONT_C1 - FoveatedSkyMath.FRONT_C0).toDouble()
                val spanR = (FoveatedSkyMath.FRONT_R1 - FoveatedSkyMath.FRONT_R0).toDouble()
                val left = (((c0 - FoveatedSkyMath.FRONT_C0) / spanC) * srcW).roundToInt().coerceIn(0, srcW - 1)
                val right = (((c0 + cols - FoveatedSkyMath.FRONT_C0) / spanC) * srcW).roundToInt().coerceIn(left + 1, srcW)
                val top = (((r0 - FoveatedSkyMath.FRONT_R0) / spanR) * srcH).roundToInt().coerceIn(0, srcH - 1)
                val bot = (((r0 + rows - FoveatedSkyMath.FRONT_R0) / spanR) * srcH).roundToInt().coerceIn(top + 1, srcH)
                listOf(SkyPatchSlice(left, top, right, bot, ndcLeft = -1f, ndcRight = 1f))
            }

            SkyPatchSource.FULL_16K, SkyPatchSource.FULL_8K -> {
                val lonSegs = FoveatedSkyMath.LON_SEGS.toDouble()
                val latSegs = FoveatedSkyMath.LAT_SEGS.toDouble()
                val top = ((r0 / latSegs) * srcH).roundToInt().coerceIn(0, srcH - 1)
                val bot = (((r0 + rows) / latSegs) * srcH).roundToInt().coerceIn(top + 1, srcH)
                val c1 = c0 + cols
                if (c1 <= FoveatedSkyMath.LON_SEGS) {
                    val left = ((c0 / lonSegs) * srcW).roundToInt().coerceIn(0, srcW - 1)
                    val right = ((c1 / lonSegs) * srcW).roundToInt().coerceIn(left + 1, srcW)
                    listOf(SkyPatchSlice(left, top, right, bot, ndcLeft = -1f, ndcRight = 1f))
                } else {
                    val firstCols = FoveatedSkyMath.LON_SEGS - c0
                    val secondCols = c1 - FoveatedSkyMath.LON_SEGS
                    val splitFrac = firstCols.toFloat() / cols.toFloat()
                    val splitNdc = -1f + 2f * splitFrac
                    val left1 = ((c0 / lonSegs) * srcW).roundToInt().coerceIn(0, srcW - 1)
                    val right2 = ((secondCols / lonSegs) * srcW).roundToInt().coerceIn(1, srcW)
                    listOf(
                        SkyPatchSlice(left1, top, srcW, bot, ndcLeft = -1f, ndcRight = splitNdc),
                        SkyPatchSlice(0, top, right2, bot, ndcLeft = splitNdc, ndcRight = 1f),
                    )
                }
            }
        }
    }
}

/**
 * Pure-math coordinate, grid-snapping, and hysteresis helper for world-fixed gaze/head-tracked
 * foveated 16K skybox patch streaming.
 *
 * Matches [CinemaSkyboxHelper.createEquirectangularDomeMesh] exactly:
 * - `u = 0.5` straight ahead (`-Z`), `u = 0.25` left (`-X`), `u = 0.75` right (`+X`).
 * - `vTop = 0.0` zenith (`+Y`), `vTop = 0.5` horizon, `vTop = 1.0` nadir (`-Y`).
 */
object FoveatedSkyMath {
    const val LON_SEGS = 96
    const val LAT_SEGS = 48

    // Exact alignment with 8192×5120 front16k JPEG cropped from 16384×8192 master:
    // 3 cells = 11.25° = exact 512 px at 16K and exact 256 px at 8K!
    const val FRONT_C0 = 24
    const val FRONT_C1 = 72
    const val FRONT_R0 = 6
    const val FRONT_R1 = 36

    const val STEP_CELLS = 3
    const val FOV_COLS = 18 // 67.5° horizontal = 3072 px at native 16K
    const val FOV_ROWS = 12 // 45.0° vertical   = 2048 px at native 16K

    // Avoid degenerate pole pinch near zenith/nadir when sampling full-sphere 8K/16K
    const val FULL_MIN_R0 = 3
    const val FULL_MAX_R0 = LAT_SEGS - FOV_ROWS - 3 // 33

    // Generous hysteresis: leaves >= 21.25° horizontal & >= 14.0° vertical 16K margin before edge
    const val HYSTERESIS_LON_DEG = 12.5f
    const val HYSTERESIS_LAT_DEG = 8.5f

    // Default initial gaze target (straight ahead, slightly above horizon where peaks/sky sit)
    const val DEFAULT_GAZE_U = 0.5f
    const val DEFAULT_GAZE_VTOP = 0.44f

    /**
     * Rotates PICO Spatial local forward vector `(0, 0, -1)` by quaternion `(qx, qy, qz, qw)`.
     * Safe against slightly unnormalized or zero quaternions (returns `(0, 0, -1)` if degenerate).
     */
    fun forwardFromQuat(qx: Float, qy: Float, qz: Float, qw: Float): Triple<Float, Float, Float> {
        val lenSq = qx * qx + qy * qy + qz * qz + qw * qw
        if (!lenSq.isFinite() || lenSq < 1e-8f) return Triple(0f, 0f, -1f)
        val inv = 1f / sqrt(lenSq)
        val x = qx * inv
        val y = qy * inv
        val z = qz * inv
        val w = qw * inv
        // v' = v + 2w(u × v) + 2(u × (u × v)) for v = (0, 0, -1)
        val dx = -2f * (x * z + w * y)
        val dy = 2f * (w * x - y * z)
        val dz = -(1f - 2f * (x * x + y * y))
        val dLen = sqrt(dx * dx + dy * dy + dz * dz)
        if (!dLen.isFinite() || dLen < 1e-6f) return Triple(0f, 0f, -1f)
        return Triple(dx / dLen, dy / dLen, dz / dLen)
    }

    /** Exact inverse of `createEquirectangularDomeMesh` mapping unit direction `(dx, dy, dz)` to `(u, vTop)`. */
    fun directionToEquirectUv(dx: Float, dy: Float, dz: Float): Pair<Float, Float> {
        val len = sqrt((dx * dx + dy * dy + dz * dz).toDouble())
        if (!len.isFinite() || len < 1e-6) return DEFAULT_GAZE_U to 0.5f
        val nx = dx.toDouble() / len
        val ny = (dy.toDouble() / len).coerceIn(-1.0, 1.0)
        val nz = dz.toDouble() / len
        val theta = atan2(nx, -nz) // [-pi, +pi], 0 at -Z, +pi/2 at +X
        var u = 0.5 + theta / (2.0 * PI)
        if (u < 0.0) u += 1.0
        if (u >= 1.0) u -= 1.0
        val vTop = acos(ny) / PI // [0, 1], 0 at +Y zenith
        return u.toFloat().coerceIn(0f, 0.999999f) to vTop.toFloat().coerceIn(0f, 1f)
    }

    fun uToLonDeg(u: Float): Float {
        val raw = ((u - 0.5f) * 360f) % 360f
        return when {
            raw >= 180f -> raw - 360f
            raw < -180f -> raw + 360f
            else -> raw
        }
    }

    fun vTopToElevDeg(vTop: Float): Float = (0.5f - vTop.coerceIn(0f, 1f)) * 180f

    /** Shortest signed angular difference `aDeg - bDeg` normalized to `[-180, +180]`. */
    fun angularDeltaLonDeg(aDeg: Float, bDeg: Float): Float {
        var d = (aDeg - bDeg) % 360f
        if (d > 180f) d -= 360f
        if (d < -180f) d += 360f
        return d
    }

    /** True when gaze sits comfortably inside the center `±23°` cinema movie screen rectangle. */
    fun isLookingInsideMovieScreen(gazeU: Float, gazeVTop: Float): Boolean {
        val lon = uToLonDeg(gazeU)
        val elev = vTopToElevDeg(gazeVTop)
        return abs(lon) <= 23f && elev in -13f..17f
    }

    /** Snaps [cell] to the nearest multiple of [STEP_CELLS] (`3` cells = `512 px` at 16K). */
    private fun snapToStep(cell: Double): Int =
        (cell / STEP_CELLS.toDouble()).roundToInt() * STEP_CELLS

    private fun wrapCol(c: Int): Int {
        val m = c % LON_SEGS
        return if (m < 0) m + LON_SEGS else m
    }

    /**
     * Selects the optimal `3072×2048`-grid (`18×12` cells = `67.5°×45°`) world-fixed patch centered
     * near `(gazeU, gazeVTop)` from whichever external skybox files are installed.
     */
    fun selectPatchSpec(
        gazeU: Float,
        gazeVTop: Float,
        hasFull16k: Boolean,
        hasFront16k: Boolean,
        hasFull8k: Boolean,
    ): SkyPatchSpec? {
        if (!hasFull16k && !hasFront16k && !hasFull8k) return null
        val u = gazeU - floor(gazeU.toDouble()).toFloat()
        val v = gazeVTop.coerceIn(0f, 1f)
        val desiredC0 = snapToStep(u * LON_SEGS - FOV_COLS * 0.5)
        val desiredR0 = snapToStep(v * LAT_SEGS - FOV_ROWS * 0.5)

        if (hasFull16k) {
            return SkyPatchSpec(
                c0 = wrapCol(desiredC0),
                cols = FOV_COLS,
                r0 = desiredR0.coerceIn(FULL_MIN_R0, FULL_MAX_R0),
                rows = FOV_ROWS,
                source = SkyPatchSource.FULL_16K,
            )
        }

        // Front 16K domain spans u ∈ [0.25, 0.75] (±90°), vTop ∈ [0.125, 0.750] (+67.5°..-45°)
        val inFrontLon = u in 0.235f..0.765f
        val inFrontLat = v in 0.105f..0.775f
        if (hasFront16k && ((inFrontLon && inFrontLat) || !hasFull8k)) {
            val clampedC0 = desiredC0.coerceIn(FRONT_C0, FRONT_C1 - FOV_COLS)
            val clampedR0 = desiredR0.coerceIn(FRONT_R0, FRONT_R1 - FOV_ROWS)
            return SkyPatchSpec(
                c0 = clampedC0,
                cols = FOV_COLS,
                r0 = clampedR0,
                rows = FOV_ROWS,
                source = SkyPatchSource.FRONT_16K,
            )
        }

        if (hasFull8k) {
            return SkyPatchSpec(
                c0 = wrapCol(desiredC0),
                cols = FOV_COLS,
                r0 = desiredR0.coerceIn(FULL_MIN_R0, FULL_MAX_R0),
                rows = FOV_ROWS,
                source = SkyPatchSource.FULL_8K,
            )
        }
        return null
    }

    /**
     * Hysteresis gate preventing needless tile decodes on small eye tremors or while watching
     * a heavily dimmed movie in the center of the screen.
     */
    fun shouldUpdatePatch(
        current: SkyPatchSpec?,
        candidate: SkyPatchSpec?,
        gazeU: Float,
        gazeVTop: Float,
        movieDimmed: Boolean,
    ): Boolean {
        if (candidate == null) return false
        if (current == null) return true
        if (current == candidate) return false
        if (movieDimmed && isLookingInsideMovieScreen(gazeU, gazeVTop) && current.source != SkyPatchSource.FULL_8K) {
            val dCenter = abs(angularDeltaLonDeg(current.centerLonDeg, 0f))
            if (dCenter <= 24f) return false
        }
        val dLon = abs(angularDeltaLonDeg(uToLonDeg(gazeU), current.centerLonDeg))
        val dLat = abs(vTopToElevDeg(gazeVTop) - current.centerElevDeg)
        if (candidate.source != current.source) {
            // Switch front-16K <-> rear-8K promptly once user genuinely leaves front hemisphere
            val gazeLon = abs(uToLonDeg(gazeU))
            return when {
                current.source == SkyPatchSource.FRONT_16K && candidate.source == SkyPatchSource.FULL_8K ->
                    gazeLon > 88f || vTopToElevDeg(gazeVTop) > 70f || vTopToElevDeg(gazeVTop) < -48f
                current.source == SkyPatchSource.FULL_8K && candidate.source == SkyPatchSource.FRONT_16K ->
                    gazeLon < 82f && vTopToElevDeg(gazeVTop) in -42f..64f
                else -> true
            }
        }
        return dLon >= HYSTERESIS_LON_DEG || dLat >= HYSTERESIS_LAT_DEG
    }
}
