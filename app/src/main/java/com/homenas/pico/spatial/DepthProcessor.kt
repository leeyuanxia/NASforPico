package com.homenas.pico.spatial

import android.graphics.Bitmap
import android.graphics.Color
import com.homenas.pico.data.StereoStyle
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Pure on-device real-time binocular parallax (2D -> Side-by-Side 3D) generator for static images.
 * Used with PICO's native `StereoImage(bitmap, TextureLayout.SideBySide)` in the planar window.
 * Zero AI model dependency and zero network round-trips.
 */
object DepthProcessor {

    const val IMAGE_GRID_COLS = 96
    const val IMAGE_GRID_ROWS = 60

    /**
     * Computes a smooth normalized disparity cue grid `[0f, 1f]` (higher = closer) purely from
     * image visual cues in < 8 ms on device.
     */
    fun computeDisparityGrid(
        src: Bitmap,
        style: StereoStyle,
        cols: Int = IMAGE_GRID_COLS,
        rows: Int = IMAGE_GRID_ROWS,
    ): FloatArray {
        val gw = cols + 1
        val gh = rows + 1
        val n = gw * gh

        if (style == StereoStyle.SHIFT_ONLY) {
            return FloatArray(n) { 1f }
        }

        val scaled = Bitmap.createScaledBitmap(src, gw, gh, true)
        val pixels = IntArray(n)
        scaled.getPixels(pixels, 0, gw, 0, 0, gw, gh)
        if (scaled !== src) scaled.recycle()

        val luma = FloatArray(n)
        val warmth = FloatArray(n)
        for (i in 0 until n) {
            val p = pixels[i]
            val r = ((p ushr 16) and 0xFF) / 255f
            val g = ((p ushr 8) and 0xFF) / 255f
            val b = (p and 0xFF) / 255f
            luma[i] = 0.299f * r + 0.587f * g + 0.114f * b
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            val sat = if (mx > 1e-4f) (mx - mn) / mx else 0f
            warmth[i] = (0.58f * sat + 0.42f * ((r - b) * 0.5f + 0.5f)).coerceIn(0f, 1f)
        }

        if (style == StereoStyle.CINEMA_DEPTH) {
            val softLuma = luma.copyOf()
            boxBlurGrid(softLuma, gw, gh, passes = 4)
            val depth = FloatArray(n)
            for (y in 0 until gh) {
                val ny = y.toFloat() / max(1, gh - 1)
                val cy = (ny - 0.52f) * 2f
                for (x in 0 until gw) {
                    val nx = x.toFloat() / max(1, gw - 1)
                    val cx = (nx - 0.5f) * 2f
                    val radial = (1f - (cx * cx * 0.48f + cy * cy * 0.42f)).coerceIn(0f, 1f)
                    val idx = y * gw + x
                    depth[idx] = (0.42f * ny.pow(0.9f) + 0.34f * radial + 0.24f * softLuma[idx]).coerceIn(0f, 1f)
                }
            }
            boxBlurGrid(depth, gw, gh, passes = 2)
            normalizePercentile(depth, 0.02f, 0.98f)
            return depth
        }

        // SMART_PARALLAX: local sharpness/focus + warm chroma + vertical perspective + center framing
        val blur = luma.copyOf()
        boxBlurGrid(blur, gw, gh, passes = 3)
        val detail = FloatArray(n)
        for (i in 0 until n) detail[i] = abs(luma[i] - blur[i])
        boxBlurGrid(detail, gw, gh, passes = 2)
        normalizePercentile(detail, 0.02f, 0.98f)

        val depth = FloatArray(n)
        for (y in 0 until gh) {
            val ny = y.toFloat() / max(1, gh - 1)
            val verticalPrior = ny.pow(0.88f)
            val cy = (ny - 0.52f) * 2f
            for (x in 0 until gw) {
                val nx = x.toFloat() / max(1, gw - 1)
                val cx = (nx - 0.5f) * 2f
                val radial = (1f - hypot(cx, cy) * 0.65f).coerceIn(0f, 1f)
                val idx = y * gw + x
                depth[idx] = 0.40f * detail[idx] +
                    0.26f * verticalPrior +
                    0.18f * radial +
                    0.16f * warmth[idx]
            }
        }
        boxBlurGrid(depth, gw, gh, passes = 2)
        normalizePercentile(depth, 0.02f, 0.98f)
        return depth
    }

    /**
     * Synthesizes a Side-by-Side (`2W x H`) stereoscopic bitmap for PICO's native
     * `StereoImage(bitmap, TextureLayout.SideBySide)` with zero black borders/holes.
     */
    fun synthesizeSbsStereoBitmap(
        src: Bitmap,
        disparityGrid: FloatArray,
        style: StereoStyle,
        strength: Float,
        convergence: Float,
        swapEyes: Boolean = false,
        cols: Int = IMAGE_GRID_COLS,
        rows: Int = IMAGE_GRID_ROWS,
        maxEyeWidth: Int = 960,
    ): Bitmap {
        val eyeW = min(src.width, maxEyeWidth).coerceAtLeast(64)
        val eyeH = ((eyeW.toFloat() * src.height / max(1, src.width)).toInt()).coerceAtLeast(64)

        val work = if (src.width == eyeW && src.height == eyeH) {
            src
        } else {
            Bitmap.createScaledBitmap(src, eyeW, eyeH, true)
        }
        val srcPixels = IntArray(eyeW * eyeH)
        work.getPixels(srcPixels, 0, eyeW, 0, 0, eyeW, eyeH)
        if (work !== src) work.recycle()

        val outW = eyeW * 2
        val outPixels = IntArray(outW * eyeH)
        val eyeFlip = if (swapEyes) -1f else 1f
        val maxShiftPx = eyeW * 0.036f * strength.coerceIn(0f, 1f)
        val zeroPlane = (0.50f - convergence * 0.65f).coerceIn(0.10f, 0.90f)

        if (style == StereoStyle.SHIFT_ONLY) {
            val shiftPx = (maxShiftPx * (0.45f + convergence)).coerceIn(-eyeW * 0.045f, eyeW * 0.045f) * eyeFlip
            // Slightly zoom in to avoid repeating clamped side borders
            val margin = abs(shiftPx)
            val usableW = (eyeW - 1 - margin * 2f).coerceAtLeast(1f)
            val invW = 1f / max(1, eyeW - 1)
            for (y in 0 until eyeH) {
                val srcRow = y * eyeW
                val outRow = y * outW
                for (x in 0 until eyeW) {
                    val base = margin + (x * invW) * usableW
                    outPixels[outRow + x] = sampleRowLinear(srcPixels, srcRow, eyeW, base - shiftPx)
                    outPixels[outRow + eyeW + x] = sampleRowLinear(srcPixels, srcRow, eyeW, base + shiftPx)
                }
            }
            return Bitmap.createBitmap(outW, eyeH, Bitmap.Config.ARGB_8888).apply {
                setPixels(outPixels, 0, outW, 0, 0, outW, eyeH)
            }
        }

        val gw = cols + 1
        val gh = rows + 1
        val rowDepth = FloatArray(eyeW)
        val invW = 1f / max(1, eyeW - 1)
        val invH = 1f / max(1, eyeH - 1)
        val safeMargin = maxShiftPx * 0.18f
        val maxX = (eyeW - 1).toFloat()

        for (y in 0 until eyeH) {
            val gy = y * invH * rows
            val y0 = gy.toInt().coerceIn(0, gh - 1)
            val y1 = min(y0 + 1, gh - 1)
            val fy = gy - y0
            val r0Off = y0 * gw
            val r1Off = y1 * gw
            for (x in 0 until eyeW) {
                val gx = x * invW * cols
                val x0 = gx.toInt().coerceIn(0, gw - 1)
                val x1 = min(x0 + 1, gw - 1)
                val fx = gx - x0
                val dTop = disparityGrid[r0Off + x0] * (1f - fx) + disparityGrid[r0Off + x1] * fx
                val dBot = disparityGrid[r1Off + x0] * (1f - fx) + disparityGrid[r1Off + x1] * fx
                rowDepth[x] = dTop * (1f - fy) + dBot * fy
            }

            val srcRow = y * eyeW
            val outRow = y * outW
            for (x in 0 until eyeW) {
                val u = x * invW
                val edgeDist = min(u, 1f - u)
                val t = ((edgeDist - 0.004f) / 0.111f).coerceIn(0f, 1f)
                val taper = t * t * (3f - 2f * t)
                val base = safeMargin + u * (maxX - safeMargin * 2f).coerceAtLeast(1f)
                val sxL = traceBackward(base, -eyeFlip * taper, rowDepth, eyeW, maxShiftPx, zeroPlane)
                val sxR = traceBackward(base, +eyeFlip * taper, rowDepth, eyeW, maxShiftPx, zeroPlane)
                outPixels[outRow + x] = sampleRowLinear(srcPixels, srcRow, eyeW, sxL)
                outPixels[outRow + eyeW + x] = sampleRowLinear(srcPixels, srcRow, eyeW, sxR)
            }
        }

        return Bitmap.createBitmap(outW, eyeH, Bitmap.Config.ARGB_8888).apply {
            setPixels(outPixels, 0, outW, 0, 0, outW, eyeH)
        }
    }

    private fun traceBackward(
        baseX: Float,
        eyeSign: Float,
        rowDepth: FloatArray,
        width: Int,
        maxShiftPx: Float,
        zeroPlane: Float,
    ): Float {
        val maxX = (width - 1).toFloat()
        var sx = baseX
        repeat(3) {
            val ix = sx.toInt().coerceIn(0, width - 1)
            val d = rowDepth[ix]
            sx = (baseX + (d - zeroPlane) * maxShiftPx * eyeSign).coerceIn(0f, maxX)
        }
        return sx
    }

    private fun sampleRowLinear(pixels: IntArray, rowOffset: Int, width: Int, fxPos: Float): Int {
        val x0 = fxPos.toInt().coerceIn(0, width - 1)
        val x1 = min(x0 + 1, width - 1)
        val t = fxPos - x0
        if (t <= 0.001f || x0 == x1) return pixels[rowOffset + x0]
        val c0 = pixels[rowOffset + x0]
        val c1 = pixels[rowOffset + x1]
        val inv = 1f - t
        val r = (((c0 ushr 16) and 0xFF) * inv + ((c1 ushr 16) and 0xFF) * t).toInt()
        val g = (((c0 ushr 8) and 0xFF) * inv + ((c1 ushr 8) and 0xFF) * t).toInt()
        val b = ((c0 and 0xFF) * inv + (c1 and 0xFF) * t).toInt()
        return Color.rgb(r, g, b)
    }

    private fun boxBlurGrid(data: FloatArray, w: Int, h: Int, passes: Int) {
        val tmp = FloatArray(data.size)
        repeat(passes) {
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    val xm = if (x > 0) x - 1 else 0
                    val xp = if (x < w - 1) x + 1 else w - 1
                    tmp[row + x] = (data[row + xm] + data[row + x] * 2f + data[row + xp]) * 0.25f
                }
            }
            for (y in 0 until h) {
                val ym = (if (y > 0) y - 1 else 0) * w
                val y0 = y * w
                val yp = (if (y < h - 1) y + 1 else h - 1) * w
                for (x in 0 until w) {
                    data[y0 + x] = (tmp[ym + x] + tmp[y0 + x] * 2f + tmp[yp + x]) * 0.25f
                }
            }
        }
    }

    private fun normalizePercentile(data: FloatArray, lowFrac: Float, highFrac: Float) {
        if (data.isEmpty()) return
        val sorted = data.copyOf()
        sorted.sort()
        val lo = sorted[(sorted.lastIndex * lowFrac).toInt().coerceIn(0, sorted.lastIndex)]
        val hi = sorted[(sorted.lastIndex * highFrac).toInt().coerceIn(0, sorted.lastIndex)]
        val span = (hi - lo).coerceAtLeast(1e-5f)
        for (i in data.indices) {
            data[i] = ((data[i] - lo) / span).coerceIn(0f, 1f)
        }
    }
}
