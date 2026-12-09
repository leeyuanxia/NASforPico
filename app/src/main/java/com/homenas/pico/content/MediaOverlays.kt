package com.homenas.pico.content

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.homenas.pico.data.CinemaEnvironment
import com.homenas.pico.spatial.CinemaSkyboxHelper
import com.homenas.pico.spatial.SubtitleBitmapCue
import com.homenas.pico.state.NasAppStore
import com.homenas.pico.ui.OrbControlsIcon
import com.homenas.pico.ui.theme.NasColors
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.graphics.SpatialHoverStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Renders both **text subtitles** (SRT / ASS / SSA / WebVTT) and **Blu-ray bitmap subtitles**
 * (HDMV PGS / VobSub / DVB) emitted by Media3 `Player.Listener.onCues`.
 *
 * PGS bitmaps already include studio anti-aliased strokes & drop shadows, so they render cleanly
 * without an opaque box around transparent artwork.
 */
@Composable
fun SubtitleOverlay(
    text: String,
    bitmaps: List<SubtitleBitmapCue>,
    modifier: Modifier = Modifier,
    baseFontSp: Float = 22f,
    maxWidth: Dp = 880.dp,
    maxBitmapHeight: Dp = 128.dp,
) {
    if (text.isBlank() && bitmaps.isEmpty()) return
    val scale = NasAppStore.subtitleSize.scale

    Column(
        modifier = modifier.widthIn(max = maxWidth),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (bitmaps.isNotEmpty()) {
            bitmaps.forEach { cue ->
                val bmp = cue.bitmap
                val aspect = if (bmp.height > 0) bmp.width.toFloat() / bmp.height.toFloat() else 4f
                // Compute a natural crisp cinema height proportional to native cue size & user size preference
                val fracH = if (cue.bitmapHeight in 0.01f..0.6f) {
                    (cue.bitmapHeight * 620f).coerceIn(32f, 160f)
                } else {
                    (bmp.height * 0.56f).coerceIn(34f, 130f)
                }
                val targetH = (fracH * scale).dp.coerceAtMost(maxBitmapHeight * scale)
                val targetW = (targetH * aspect).coerceAtMost(maxWidth)
                Image(
                    bitmap = bmp,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    filterQuality = FilterQuality.High,
                    modifier = Modifier
                        .width(targetW)
                        .heightIn(max = targetH),
                )
            }
        }
        if (text.isNotBlank()) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xBC04060A))
                    .border(0.5.dp, Color(0x22FFFFFF), RoundedCornerShape(12.dp))
                    .padding(horizontal = 22.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = text,
                    color = Color.White,
                    fontSize = (baseFontSp * scale).sp,
                    lineHeight = (baseFontSp * scale * 1.32f).sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/**
 * Minimalist translucent **Obsidian Glass Floating Orb** (`悬浮小球`) shown underneath the video
 * when the control dock is hidden (via tapping the video or pressing `隐藏`).
 * Clicking this orb is the explicit action that brings the full control dock back.
 */
@Composable
fun FloatingControlOrb(
    onRestore: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    hintText: String? = null,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!hintText.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xB8080C14))
                    .border(0.75.dp, Color(0x2EFFFFFF), RoundedCornerShape(18.dp))
                    .padding(horizontal = 16.dp, vertical = 7.dp),
            ) {
                Text(
                    text = hintText,
                    color = Color(0xEBFFFFFF),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        val orbBrush = remember {
            Brush.radialGradient(
                colors = listOf(
                    Color(0xD8242C3D),
                    Color(0xC8101520),
                    Color(0xC0070A10),
                ),
            )
        }
        val rimBrush = remember {
            Brush.verticalGradient(
                colors = listOf(
                    Color(0x78FFFFFF),
                    Color(0x26FFFFFF),
                    Color(0x14FFFFFF),
                ),
            )
        }

        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(orbBrush, CircleShape)
                .border(1.1.dp, rimBrush, CircleShape)
                .spatialHoverEffect(style = SpatialHoverStyle.Highlight)
                .clickable(onClick = onRestore),
            contentAlignment = Alignment.Center,
        ) {
            OrbControlsIcon(size = size * 0.46f, color = Color(0xF0FFFFFF))
        }
    }
}

private object EnvPreviewCache {
    private val cache = mutableMapOf<String, ImageBitmap>()
    fun get(path: String): ImageBitmap? = synchronized(cache) { cache[path] }
    fun put(path: String, bmp: ImageBitmap) = synchronized(cache) { cache[path] = bmp }
}

/** Visual thumbnail card for selecting 360° immersive cinema scenes in `Cinema3DStage`. */
@Composable
fun CinemaEnvironmentCard(
    env: CinemaEnvironment,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val assetPath = env.assetPath
    var preview by remember(assetPath) {
        mutableStateOf(if (assetPath != null) EnvPreviewCache.get(assetPath) else null)
    }

    LaunchedEffect(assetPath) {
        if (assetPath != null && preview == null) {
            val loaded = withContext(Dispatchers.IO) {
                CinemaSkyboxHelper.decodePreviewThumbnail(context, assetPath, maxWidth = 280)?.asImageBitmap()
            }
            if (loaded != null) {
                EnvPreviewCache.put(assetPath, loaded)
                preview = loaded
            }
        }
    }

    val shape = RoundedCornerShape(14.dp)
    val accent = Color(env.accentHex)
    val bgBrush = remember(env) {
        when (env) {
            CinemaEnvironment.PASSTHROUGH -> Brush.linearGradient(
                listOf(Color(0xFF1D293B), Color(0xFF2D3F57), Color(0xFF1A2433))
            )
            CinemaEnvironment.DARKROOM -> Brush.linearGradient(
                listOf(Color(0xFF0A0C10), Color(0xFF030406), Color(0xFF0F131A))
            )
            else -> Brush.linearGradient(listOf(accent.copy(alpha = 0.45f), Color(0xFF0B1018)))
        }
    }

    Column(
        modifier = modifier
            .width(126.dp)
            .clip(shape)
            .background(if (selected) Color(0x2AFFFFFF) else Color(0x12FFFFFF), shape)
            .border(
                width = if (selected) 1.5.dp else 0.75.dp,
                color = if (selected) Color.White else Color(0x22FFFFFF),
                shape = shape,
            )
            .spatialHoverEffect(style = SpatialHoverStyle.Highlight)
            .clickable(onClick = onClick)
            .padding(5.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(62.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(bgBrush),
            contentAlignment = Alignment.Center,
        ) {
            if (preview != null) {
                Image(
                    bitmap = preview!!,
                    contentDescription = env.label,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    text = if (env == CinemaEnvironment.PASSTHROUGH) "MR" else "IMAX",
                    color = Color.White.copy(alpha = if (env == CinemaEnvironment.PASSTHROUGH) 0.72f else 0.50f),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.6.sp,
                )
            }
            if (selected) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(Color.White),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = env.shortLabel,
                color = if (selected) Color.White else NasColors.textSoft,
                fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (env.isPhotoSky) {
                val tier = remember(env, NasAppStore.showStageTunePanel, NasAppStore.activeSkyTierLabel) {
                    CinemaSkyboxHelper.detectInstalledTier(context, env).ifBlank { "360°" }
                }
                val tierColor = when {
                    tier == "16K" -> NasColors.hdrGold
                    tier == "8K" -> if (selected) accent else NasColors.accentLight
                    selected -> accent
                    else -> NasColors.muted.copy(alpha = 0.72f)
                }
                Text(
                    text = tier,
                    color = tierColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}
