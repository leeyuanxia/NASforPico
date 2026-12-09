package com.homenas.pico.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.homenas.pico.data.FileKind
import com.homenas.pico.ui.theme.NasColors

@Composable
fun NasCubeLogo(modifier: Modifier = Modifier, size: Dp = 26.dp, color: Color = Color.White) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.08f
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val hex = Path().apply {
            moveTo(w * 0.5f, h * 0.12f)
            lineTo(w * 0.88f, h * 0.31f)
            lineTo(w * 0.88f, h * 0.69f)
            lineTo(w * 0.5f, h * 0.88f)
            lineTo(w * 0.12f, h * 0.69f)
            lineTo(w * 0.12f, h * 0.31f)
            close()
        }
        drawPath(hex, color = color, style = stroke)
        drawLine(color, Offset(w * 0.12f, h * 0.31f), Offset(w * 0.5f, h * 0.5f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.88f, h * 0.31f), Offset(w * 0.5f, h * 0.5f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.5f, h * 0.5f), Offset(w * 0.5f, h * 0.88f), sw, StrokeCap.Round)
    }
}

@Composable
fun FileKindIcon(kind: FileKind, size: Dp = 32.dp, modifier: Modifier = Modifier) {
    val tint = kindColor(kind)
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = (w * 0.072f).coerceAtLeast(1.8f)
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)

        when (kind) {
            FileKind.FOLDER -> {
                val p = Path().apply {
                    moveTo(w * 0.10f, h * 0.24f)
                    lineTo(w * 0.40f, h * 0.24f)
                    lineTo(w * 0.49f, h * 0.34f)
                    lineTo(w * 0.90f, h * 0.34f)
                    lineTo(w * 0.90f, h * 0.80f)
                    lineTo(w * 0.10f, h * 0.80f)
                    close()
                }
                drawPath(p, color = tint.copy(alpha = 0.24f))
                drawPath(p, color = tint, style = stroke)
            }
            FileKind.IMAGE -> {
                drawRoundRect(tint.copy(alpha = 0.18f), Offset(w * 0.12f, h * 0.18f), Size(w * 0.76f, h * 0.64f), CornerRadius(w * 0.10f))
                drawRoundRect(tint, Offset(w * 0.12f, h * 0.18f), Size(w * 0.76f, h * 0.64f), CornerRadius(w * 0.10f), style = stroke)
                drawCircle(tint, w * 0.068f, Offset(w * 0.33f, h * 0.37f))
                val mtn = Path().apply {
                    moveTo(w * 0.18f, h * 0.72f)
                    lineTo(w * 0.42f, h * 0.49f)
                    lineTo(w * 0.58f, h * 0.63f)
                    lineTo(w * 0.70f, h * 0.52f)
                    lineTo(w * 0.84f, h * 0.72f)
                }
                drawPath(mtn, color = tint, style = stroke)
            }
            FileKind.VIDEO -> {
                drawRoundRect(tint.copy(alpha = 0.20f), Offset(w * 0.10f, h * 0.18f), Size(w * 0.80f, h * 0.64f), CornerRadius(w * 0.11f))
                drawRoundRect(tint, Offset(w * 0.10f, h * 0.18f), Size(w * 0.80f, h * 0.64f), CornerRadius(w * 0.11f), style = stroke)
                val tri = Path().apply {
                    moveTo(w * 0.42f, h * 0.36f)
                    lineTo(w * 0.67f, h * 0.50f)
                    lineTo(w * 0.42f, h * 0.64f)
                    close()
                }
                drawPath(tri, color = tint)
            }
            FileKind.AUDIO -> {
                drawCircle(tint.copy(alpha = 0.20f), w * 0.36f, Offset(w * 0.5f, h * 0.5f))
                drawCircle(tint, w * 0.088f, Offset(w * 0.36f, h * 0.67f))
                drawCircle(tint, w * 0.088f, Offset(w * 0.66f, h * 0.61f))
                drawLine(tint, Offset(w * 0.44f, h * 0.65f), Offset(w * 0.44f, h * 0.29f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.74f, h * 0.59f), Offset(w * 0.74f, h * 0.24f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.44f, h * 0.29f), Offset(w * 0.74f, h * 0.24f), sw * 1.2f, StrokeCap.Round)
            }
            else -> {
                val doc = Path().apply {
                    moveTo(w * 0.22f, h * 0.14f)
                    lineTo(w * 0.60f, h * 0.14f)
                    lineTo(w * 0.78f, h * 0.32f)
                    lineTo(w * 0.78f, h * 0.86f)
                    lineTo(w * 0.22f, h * 0.86f)
                    close()
                }
                drawPath(doc, color = tint.copy(alpha = 0.16f))
                drawPath(doc, color = tint, style = stroke)
                drawLine(tint, Offset(w * 0.34f, h * 0.48f), Offset(w * 0.66f, h * 0.48f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.34f, h * 0.62f), Offset(w * 0.60f, h * 0.62f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.34f, h * 0.74f), Offset(w * 0.52f, h * 0.74f), sw, StrokeCap.Round)
            }
        }
    }
}

fun kindColor(kind: FileKind): Color = when (kind) {
    FileKind.FOLDER -> NasColors.folderTint
    FileKind.IMAGE -> NasColors.imageTint
    FileKind.VIDEO -> NasColors.videoTint
    FileKind.AUDIO -> NasColors.audioTint
    FileKind.TEXT -> NasColors.textTint
    FileKind.ARCHIVE -> NasColors.archiveTint
    FileKind.PDF, FileKind.DOC -> NasColors.docTint
    FileKind.FILE -> NasColors.muted
}

@Composable
fun PlayPauseIcon(playing: Boolean, size: Dp = 20.dp, color: Color = Color.White) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        if (playing) {
            drawRoundRect(color, Offset(w * 0.22f, h * 0.18f), Size(w * 0.20f, h * 0.64f), CornerRadius(w * 0.07f))
            drawRoundRect(color, Offset(w * 0.58f, h * 0.18f), Size(w * 0.20f, h * 0.64f), CornerRadius(w * 0.07f))
        } else {
            val tri = Path().apply {
                moveTo(w * 0.28f, h * 0.16f)
                lineTo(w * 0.84f, h * 0.50f)
                lineTo(w * 0.28f, h * 0.84f)
                close()
            }
            drawPath(tri, color = color)
        }
    }
}

@Composable
fun SkipTrackIcon(isNext: Boolean, size: Dp = 18.dp, color: Color = Color.White) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        if (isNext) {
            val tri = Path().apply {
                moveTo(w * 0.20f, h * 0.22f)
                lineTo(w * 0.64f, h * 0.50f)
                lineTo(w * 0.20f, h * 0.78f)
                close()
            }
            drawPath(tri, color = color)
            drawRoundRect(color, Offset(w * 0.69f, h * 0.22f), Size(w * 0.12f, h * 0.56f), CornerRadius(w * 0.05f))
        } else {
            drawRoundRect(color, Offset(w * 0.19f, h * 0.22f), Size(w * 0.12f, h * 0.56f), CornerRadius(w * 0.05f))
            val tri = Path().apply {
                moveTo(w * 0.80f, h * 0.22f)
                lineTo(w * 0.36f, h * 0.50f)
                lineTo(w * 0.80f, h * 0.78f)
                close()
            }
            drawPath(tri, color = color)
        }
    }
}

@Composable
fun VolumeIcon(muted: Boolean, size: Dp = 19.dp, color: Color = Color.White) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = (w * 0.09f).coerceAtLeast(1.6f)
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val speaker = Path().apply {
            moveTo(w * 0.14f, h * 0.39f)
            lineTo(w * 0.31f, h * 0.39f)
            lineTo(w * 0.50f, h * 0.22f)
            lineTo(w * 0.50f, h * 0.78f)
            lineTo(w * 0.31f, h * 0.61f)
            lineTo(w * 0.14f, h * 0.61f)
            close()
        }
        drawPath(speaker, color = color)
        if (muted) {
            drawLine(color, Offset(w * 0.64f, h * 0.35f), Offset(w * 0.88f, h * 0.65f), sw, StrokeCap.Round)
            drawLine(color, Offset(w * 0.88f, h * 0.35f), Offset(w * 0.64f, h * 0.65f), sw, StrokeCap.Round)
        } else {
            drawArc(
                color = color,
                startAngle = -45f,
                sweepAngle = 90f,
                useCenter = false,
                topLeft = Offset(w * 0.48f, h * 0.31f),
                size = Size(w * 0.24f, h * 0.38f),
                style = stroke,
            )
            drawArc(
                color = color,
                startAngle = -48f,
                sweepAngle = 96f,
                useCenter = false,
                topLeft = Offset(w * 0.50f, h * 0.19f),
                size = Size(w * 0.38f, h * 0.62f),
                style = stroke,
            )
        }
    }
}

@Composable
fun EyeOffIcon(size: Dp = 18.dp, color: Color = Color.White) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = (w * 0.088f).coerceAtLeast(1.5f)
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val eye = Path().apply {
            moveTo(w * 0.10f, h * 0.50f)
            quadraticTo(w * 0.50f, h * 0.16f, w * 0.90f, h * 0.50f)
            quadraticTo(w * 0.50f, h * 0.84f, w * 0.10f, h * 0.50f)
        }
        drawPath(eye, color = color.copy(alpha = 0.85f), style = stroke)
        drawCircle(color.copy(alpha = 0.85f), w * 0.11f, Offset(w * 0.5f, h * 0.5f), style = stroke)
        drawLine(color, Offset(w * 0.18f, h * 0.82f), Offset(w * 0.82f, h * 0.18f), sw * 1.08f, StrokeCap.Round)
    }
}

@Composable
fun SlidersIcon(size: Dp = 17.dp, color: Color = Color.White) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = (w * 0.09f).coerceAtLeast(1.5f)
        val ys = floatArrayOf(0.26f, 0.50f, 0.74f)
        val xs = floatArrayOf(0.36f, 0.68f, 0.44f)
        for (i in 0..2) {
            val y = h * ys[i]
            drawLine(color.copy(alpha = 0.75f), Offset(w * 0.14f, y), Offset(w * 0.86f, y), sw, StrokeCap.Round)
            drawCircle(color, w * 0.10f, Offset(w * xs[i], y))
        }
    }
}

@Composable
fun AudioWaveIcon(size: Dp = 17.dp, color: Color = Color.White) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = (w * 0.105f).coerceAtLeast(1.8f)
        val bars = listOf(0.18f to 0.30f, 0.39f to 0.62f, 0.61f to 0.44f, 0.82f to 0.74f)
        for ((xF, lenF) in bars) {
            val half = h * lenF * 0.5f
            drawLine(color, Offset(w * xF, h * 0.5f - half), Offset(w * xF, h * 0.5f + half), sw, StrokeCap.Round)
        }
    }
}

@Composable
fun CinemaScreenIcon(size: Dp = 17.dp, color: Color = Color.White) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = (w * 0.088f).coerceAtLeast(1.5f)
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val curved = Path().apply {
            moveTo(w * 0.12f, h * 0.24f)
            quadraticTo(w * 0.50f, h * 0.34f, w * 0.88f, h * 0.24f)
            lineTo(w * 0.88f, h * 0.74f)
            quadraticTo(w * 0.50f, h * 0.64f, w * 0.12f, h * 0.74f)
            close()
        }
        drawPath(curved, color = color.copy(alpha = 0.16f))
        drawPath(curved, color = color, style = stroke)
    }
}

@Composable
fun PlaylistIcon(size: Dp = 17.dp, color: Color = Color.White) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = (w * 0.095f).coerceAtLeast(1.6f)
        drawLine(color, Offset(w * 0.16f, h * 0.28f), Offset(w * 0.84f, h * 0.28f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.16f, h * 0.50f), Offset(w * 0.84f, h * 0.50f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.16f, h * 0.72f), Offset(w * 0.58f, h * 0.72f), sw, StrokeCap.Round)
    }
}

@Composable
fun SubtitleIcon(size: Dp = 17.dp, color: Color = Color.White) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = (w * 0.088f).coerceAtLeast(1.4f)
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.10f, h * 0.20f),
            size = Size(w * 0.80f, h * 0.60f),
            cornerRadius = CornerRadius(w * 0.14f),
            style = Stroke(width = sw),
        )
        drawLine(color, Offset(w * 0.24f, h * 0.48f), Offset(w * 0.56f, h * 0.48f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.66f, h * 0.48f), Offset(w * 0.76f, h * 0.48f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.24f, h * 0.64f), Offset(w * 0.40f, h * 0.64f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.50f, h * 0.64f), Offset(w * 0.76f, h * 0.64f), sw, StrokeCap.Round)
    }
}

@Composable
fun OrbControlsIcon(size: Dp = 22.dp, color: Color = Color.White) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = (w * 0.082f).coerceAtLeast(1.6f)
        // Outer subtle spatial ring + minimalist 3-dot/chevron expand cue
        drawCircle(
            color = color.copy(alpha = 0.28f),
            radius = w * 0.40f,
            center = Offset(w * 0.5f, h * 0.5f),
            style = Stroke(width = sw * 0.85f),
        )
        val chevron = Path().apply {
            moveTo(w * 0.34f, h * 0.50f)
            lineTo(w * 0.50f, h * 0.35f)
            lineTo(w * 0.66f, h * 0.50f)
        }
        drawPath(chevron, color = color, style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawLine(
            color = color.copy(alpha = 0.82f),
            start = Offset(w * 0.34f, h * 0.64f),
            end = Offset(w * 0.66f, h * 0.64f),
            strokeWidth = sw,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
fun DriveIcon(size: Dp = 16.dp, color: Color = NasColors.textSoft) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = (w * 0.10f).coerceAtLeast(1.4f)
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.10f, h * 0.26f),
            size = Size(w * 0.80f, h * 0.48f),
            cornerRadius = CornerRadius(w * 0.12f),
            style = Stroke(width = sw),
        )
        drawCircle(color, w * 0.07f, Offset(w * 0.72f, h * 0.50f))
        drawLine(color, Offset(w * 0.24f, h * 0.50f), Offset(w * 0.50f, h * 0.50f), sw, StrokeCap.Round)
    }
}

@Composable
fun Glasses3DIcon(size: Dp = 16.dp, color: Color = Color.White) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = (w * 0.095f).coerceAtLeast(1.4f)
        drawRoundRect(color, Offset(w * 0.08f, h * 0.28f), Size(w * 0.36f, h * 0.44f), CornerRadius(w * 0.10f), style = Stroke(sw))
        drawRoundRect(color, Offset(w * 0.56f, h * 0.28f), Size(w * 0.36f, h * 0.44f), CornerRadius(w * 0.10f), style = Stroke(sw))
        drawLine(color, Offset(w * 0.44f, h * 0.48f), Offset(w * 0.56f, h * 0.48f), sw, StrokeCap.Round)
    }
}

@Composable
fun GridListIcon(isGrid: Boolean, size: Dp = 16.dp, color: Color = NasColors.textSoft) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        if (isGrid) {
            val g = w * 0.10f
            val s = (w - g * 3f) / 2f
            drawRoundRect(color, Offset(g, g), Size(s, s), CornerRadius(w * 0.08f))
            drawRoundRect(color, Offset(g * 2f + s, g), Size(s, s), CornerRadius(w * 0.08f))
            drawRoundRect(color, Offset(g, g * 2f + s), Size(s, s), CornerRadius(w * 0.08f))
            drawRoundRect(color, Offset(g * 2f + s, g * 2f + s), Size(s, s), CornerRadius(w * 0.08f))
        } else {
            val sw = (h * 0.12f).coerceAtLeast(1.6f)
            drawLine(color, Offset(w * 0.14f, h * 0.25f), Offset(w * 0.86f, h * 0.25f), sw, StrokeCap.Round)
            drawLine(color, Offset(w * 0.14f, h * 0.50f), Offset(w * 0.86f, h * 0.50f), sw, StrokeCap.Round)
            drawLine(color, Offset(w * 0.14f, h * 0.75f), Offset(w * 0.86f, h * 0.75f), sw, StrokeCap.Round)
        }
    }
}

@Composable
fun SearchGlyph(size: Dp = 16.dp, color: Color = NasColors.muted) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = (w * 0.11f).coerceAtLeast(1.5f)
        drawCircle(color, w * 0.28f, Offset(w * 0.42f, h * 0.42f), style = Stroke(sw))
        drawLine(color, Offset(w * 0.63f, h * 0.63f), Offset(w * 0.86f, h * 0.86f), sw, StrokeCap.Round)
    }
}
