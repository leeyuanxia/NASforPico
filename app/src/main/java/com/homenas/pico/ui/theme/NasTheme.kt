package com.homenas.pico.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.SliderDefaults
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextFieldDefaults
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.graphics.SpatialHoverStyle
import kotlin.math.abs

/**
 * **Obsidian Glass · Spatial Cinema Pro** design tokens for PICO OS 6.
 *
 * Visual restraint & luxury rules:
 * - Smoked obsidian glass surfaces with subtle top specular sheen & hairline `0.8–1 dp` rim.
 * - Disciplined accents: Luminous Pure White (primary hero transport & active segments),
 *   Cinema Sapphire (`#4C8DFF`), and Spatial Iris (`#826FFF`) used sparingly for semantic cues.
 * - Every interactive control maintains generous `>= 44–58 dp` eye-tracking hit targets with
 *   native OS compositor gaze highlight ([SpatialHoverStyle.Highlight]).
 */
object NasColors {
    val bg = Color(0xF2080A0F)
    val bgDeep = Color(0xFA05070B)
    val sidebar = Color(0xEB0C1017)
    val panel = Color(0xEB11161F)
    val panelRaised = Color(0xF2171E2A)
    val panelGlass = Color(0xE80D1119)
    val well = Color(0x9906080D) // recessed dark capsule for segmented controls
    val inputBg = Color(0xCC0A0E15)
    val line = Color(0x1EFFFFFF)
    val lineBright = Color(0x30FFFFFF)
    val glassRim = Color(0x2BFFFFFF)
    val glassRimTop = Color(0x45FFFFFF)

    val text = Color(0xFFF2F5FA)
    val textSoft = Color(0xFFBDC7D6)
    val muted = Color(0xFF7D8A9E)

    val accent = Color(0xFF4C8DFF)
    val accentLight = Color(0xFF80B2FF)
    val accentSoft = Color(0x2B4C8DFF)
    val accentBorder = Color(0x734C8DFF)

    val stereo = Color(0xFF826FFF)
    val stereoLight = Color(0xFFB5A8FF)
    val stereoSoft = Color(0x2E826FFF)
    val stereoBorder = Color(0x7A826FFF)

    val ok = Color(0xFF34D399)
    val okSoft = Color(0x2234D399)
    val danger = Color(0xFFFF5F6D)
    val dangerSoft = Color(0x26FF5F6D)
    val warn = Color(0xFFF5B942)
    val hdrGold = Color(0xFFE7C26A)

    val folderTint = Color(0xFFF2C257)
    val imageTint = Color(0xFF4CC3F7)
    val videoTint = Color(0xFF9F8BFF)
    val audioTint = Color(0xFF34D399)
    val textTint = Color(0xFF8FB8F8)
    val archiveTint = Color(0xFFF59B56)
    val docTint = Color(0xFFEE7DB3)

    val accentGradient = Brush.horizontalGradient(listOf(Color(0xFF5694FF), Color(0xFF3A73E8)))
    val stereoGradient = Brush.horizontalGradient(listOf(Color(0xFF6B66F8), Color(0xFF8B63F6)))
    val windowGradient = Brush.verticalGradient(listOf(Color(0xF50E131C), Color(0xF8080A0F)))
    val consoleGradient = Brush.verticalGradient(
        colorStops = arrayOf(
            0.0f to Color(0xF2151B26),
            0.22f to Color(0xF20D1119),
            1.0f to Color(0xF6090C12),
        )
    )
    val drawerGradient = Brush.verticalGradient(
        listOf(Color(0xD8151C28), Color(0xDE0E131D))
    )
    val specularRimBrush = Brush.verticalGradient(
        listOf(Color(0x42FFFFFF), Color(0x16FFFFFF), Color(0x22FFFFFF))
    )
}

@Composable
fun NasTheme(content: @Composable () -> Unit) {
    PicoTheme {
        content()
    }
}

@Composable
fun nasTextFieldColors() = TextFieldDefaults.textFieldColors(
    textColor = NasColors.text,
    backgroundColor = NasColors.inputBg,
    focusedColor = NasColors.accent,
    placeholderColor = NasColors.muted,
    errorColor = NasColors.danger,
)

@Composable
fun nasSliderColors(accent: Color = NasColors.accent) = SliderDefaults.sliderColors(
    trackColor = Color(0x3DFFFFFF),
    progressColor = accent,
    progressHighColor = accent,
    thumbColor = Color.White,
    thumbHighColor = Color.White,
)

@Composable
fun nasEyeSliderSpec() = SliderDefaults.sliderSpec(
    thumbAreaSize = 48.dp,
    thumbSize = 22.dp,
    thumbPressedSize = 26.dp,
    thumbHoverSize = 26.dp,
    trackHeight = 8.dp,
)

/**
 * Refined quiet pill button: borderless frosted glass at rest, crisp specular lift when selected.
 * Eliminates visual border clutter while keeping generous eye-tracking hit boxes.
 */
@Composable
fun NasPill(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    accent: Color = Color.White,
    enabled: Boolean = true,
    height: Dp = 46.dp,
    minWidth: Dp = 56.dp,
    cornerRadius: Dp = 23.dp,
    padding: PaddingValues = PaddingValues(horizontal = 16.dp),
    containerColor: Color? = null,
    borderColor: Color? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val isWhiteAccent = accent == Color.White
    val bg = containerColor ?: when {
        !enabled -> Color(0x0CFFFFFF)
        selected && isWhiteAccent -> Color(0x2EFFFFFF)
        selected -> accent.copy(alpha = 0.24f)
        else -> Color(0x12FFFFFF)
    }
    val border = borderColor ?: when {
        !enabled -> Color.Transparent
        selected && isWhiteAccent -> Color(0x58FFFFFF)
        selected -> accent.copy(alpha = 0.62f)
        else -> Color(0x1AFFFFFF)
    }
    Row(
        modifier = modifier
            .defaultMinSize(minWidth = minWidth)
            .height(height)
            .clip(shape)
            .background(bg, shape)
            .then(if (border != Color.Transparent) Modifier.border(if (selected) 1.dp else 0.75.dp, border, shape) else Modifier)
            .spatialHoverEffect(style = SpatialHoverStyle.Highlight, enabled = enabled)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(padding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
        content = content,
    )
}

@Composable
fun NasTextPill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    accent: Color = Color.White,
    enabled: Boolean = true,
    height: Dp = 46.dp,
    minWidth: Dp = 56.dp,
    fontSize: TextUnit = 14.sp,
) {
    NasPill(
        onClick = onClick,
        modifier = modifier,
        selected = selected,
        accent = accent,
        enabled = enabled,
        height = height,
        minWidth = minWidth,
    ) {
        Text(
            text = text,
            fontSize = fontSize,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = when {
                !enabled -> NasColors.muted.copy(alpha = 0.42f)
                selected -> Color.White
                else -> NasColors.textSoft
            },
            maxLines = 1,
        )
    }
}

/**
 * Tactile circular icon button for hero transport (`Play/Pause`, `Skip`, `Mute`, `Hide UI`).
 * When [hero] is true, renders a luminous pure-white disc like visionOS Theater.
 */
@Composable
fun NasCircleButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    hero: Boolean = false,
    active: Boolean = false,
    enabled: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val bg = when {
        !enabled -> Color(0x0CFFFFFF)
        hero -> Color(0xF5FFFFFF)
        active -> Color(0x2EFFFFFF)
        else -> Color(0x14FFFFFF)
    }
    val rim = when {
        hero -> Color(0x88FFFFFF)
        active -> Color(0x52FFFFFF)
        else -> Color(0x1CFFFFFF)
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(bg, CircleShape)
            .border(if (hero || active) 1.dp else 0.75.dp, rim, CircleShape)
            .spatialHoverEffect(style = SpatialHoverStyle.Highlight, enabled = enabled)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

/**
 * Recessed obsidian capsule hosting crisp mutually-exclusive segmented options.
 * Turns loose walls of pills into a single calm, architectural pro switch.
 */
@Composable
fun <T> NasSegmentedBar(
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 46.dp,
    itemMinWidth: Dp = 64.dp,
    fontSize: TextUnit = 13.5.sp,
    activeTint: Color = Color.White,
) {
    val outerShape = RoundedCornerShape(height / 2)
    val innerShape = RoundedCornerShape((height - 6.dp) / 2)
    val isWhite = activeTint == Color.White
    Row(
        modifier = modifier
            .height(height)
            .clip(outerShape)
            .background(NasColors.well, outerShape)
            .border(0.75.dp, Color(0x1EFFFFFF), outerShape)
            .padding(3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { opt ->
            val isSel = opt == selected
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = itemMinWidth)
                    .height(height - 6.dp)
                    .clip(innerShape)
                    .background(
                        when {
                            isSel && isWhite -> Color(0x2DFFFFFF)
                            isSel -> activeTint.copy(alpha = 0.28f)
                            else -> Color.Transparent
                        },
                        innerShape,
                    )
                    .then(
                        if (isSel) Modifier.border(
                            0.75.dp,
                            if (isWhite) Color(0x4DFFFFFF) else activeTint.copy(alpha = 0.62f),
                            innerShape,
                        ) else Modifier
                    )
                    .spatialHoverEffect(style = SpatialHoverStyle.Highlight)
                    .clickable { onSelect(opt) }
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = labelOf(opt),
                    color = if (isSel) Color.White else NasColors.muted,
                    fontSize = fontSize,
                    fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Compact pro-cinema hairline spec badge (e.g. `4K`, `DOLBY VISION`, `DD+ 5.1`, `24→60 FPS`). */
@Composable
fun NasTechBadge(
    text: String,
    tint: Color = NasColors.textSoft,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
) {
    val shape = RoundedCornerShape(7.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (filled) tint.copy(alpha = 0.18f) else Color(0x12FFFFFF), shape)
            .border(0.75.dp, tint.copy(alpha = if (filled) 0.45f else 0.24f), shape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = tint,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.3.sp,
            maxLines = 1,
        )
    }
}

@Composable
fun NasPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    stereoAccent: Boolean = false,
    height: Dp = 50.dp,
    minWidth: Dp = 96.dp,
    fontSize: TextUnit = 15.sp,
) {
    val shape = RoundedCornerShape(height / 2)
    val brush = if (stereoAccent) NasColors.stereoGradient else NasColors.accentGradient
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = minWidth)
            .height(height)
            .clip(shape)
            .then(
                if (enabled) Modifier.background(brush, shape)
                else Modifier.background(Color(0x284C8DFF), shape)
            )
            .border(0.85.dp, Color(0x4DFFFFFF), shape)
            .spatialHoverEffect(style = SpatialHoverStyle.Highlight, enabled = enabled)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            fontSize = fontSize,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) Color.White else Color.White.copy(alpha = 0.50f),
            maxLines = 1,
        )
    }
}

/**
 * Responsive eye-tracking & ray-friendly seek/value bar supporting BOTH direct tap-to-jump
 * AND butter-smooth continuous drag scrubbing across the full hit height.
 * Slim precision capsule at rest (`7 dp`), expanding cleanly to `12 dp` with luminous halo on drag.
 */
@Composable
fun NasSeekBar(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (Float) -> Unit = {},
    modifier: Modifier = Modifier,
    bufferedFraction: Float = 0f,
    enabled: Boolean = true,
    accent: Color = Color.White,
    height: Dp = 48.dp,
    restingTrackDp: Dp = 7.dp,
    draggingTrackDp: Dp = 12.dp,
) {
    var widthPx by remember { mutableFloatStateOf(1f) }
    var isDragging by remember { mutableStateOf(false) }
    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestOnFinish by rememberUpdatedState(onValueChangeFinished)
    val latestEnabled by rememberUpdatedState(enabled)

    val clamped = value.coerceIn(0f, 1f)
    val bufClamped = bufferedFraction.coerceIn(0f, 1f)
    val hitShape = RoundedCornerShape(16.dp)

    Box(
        modifier = modifier
            .height(height)
            .clip(hitShape)
            .background(if (isDragging) Color(0x18FFFFFF) else Color.Transparent, hitShape)
            .spatialHoverEffect(style = SpatialHoverStyle.Highlight, enabled = enabled)
            .onSizeChanged { if (it.width > 0) widthPx = it.width.toFloat() }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!latestEnabled) return@awaitEachGesture
                    val padPx = 14.dp.toPx()
                    fun fracOf(x: Float): Float {
                        val span = (widthPx - padPx * 2f).coerceAtLeast(1f)
                        return ((x - padPx) / span).coerceIn(0f, 1f)
                    }
                    isDragging = true
                    var lastFrac = fracOf(down.position.x)
                    down.consume()
                    latestOnChange(lastFrac)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                                ?: event.changes.firstOrNull()
                                ?: break
                            if (change.pressed) {
                                val nextFrac = fracOf(change.position.x)
                                change.consume()
                                if (abs(nextFrac - lastFrac) > 0.0005f) {
                                    lastFrac = nextFrac
                                    latestOnChange(lastFrac)
                                }
                            } else {
                                lastFrac = fracOf(change.position.x)
                                change.consume()
                                break
                            }
                        }
                    } finally {
                        isDragging = false
                        latestOnFinish(lastFrac)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val pad = 14.dp.toPx()
            val trackW = (size.width - pad * 2f).coerceAtLeast(1f)
            val trackH = if (isDragging) draggingTrackDp.toPx() else restingTrackDp.toPx()
            val topY = (size.height - trackH) * 0.5f
            val corner = CornerRadius(trackH * 0.5f, trackH * 0.5f)

            // Recessed base track
            drawRoundRect(
                color = Color(0x34FFFFFF),
                topLeft = Offset(pad, topY),
                size = Size(trackW, trackH),
                cornerRadius = corner,
            )
            // Buffered HTTP range track
            if (bufClamped > clamped) {
                drawRoundRect(
                    color = Color(0x2AFFFFFF),
                    topLeft = Offset(pad, topY),
                    size = Size(trackW * bufClamped, trackH),
                    cornerRadius = corner,
                )
            }
            // Active filled progress
            val fillW = trackW * clamped
            if (fillW > 0.5f) {
                drawRoundRect(
                    color = if (enabled) accent else Color(0x55FFFFFF),
                    topLeft = Offset(pad, topY),
                    size = Size(fillW, trackH),
                    cornerRadius = corner,
                )
            }
            // Precision luminous thumb
            val thumbX = pad + fillW
            val thumbY = size.height * 0.5f
            val thumbR = if (isDragging) 12.dp.toPx() else 8.5.dp.toPx()
            if (enabled) {
                drawCircle(
                    color = (if (accent == Color.White) NasColors.accentLight else accent).copy(alpha = if (isDragging) 0.42f else 0.18f),
                    radius = thumbR * if (isDragging) 1.70f else 1.40f,
                    center = Offset(thumbX, thumbY),
                )
                drawCircle(
                    color = Color.White,
                    radius = thumbR,
                    center = Offset(thumbX, thumbY),
                )
            }
        }
    }
}

/**
 * Clean labeled precision slider row built on [NasSeekBar] for instant tap & continuous drag
 * (replaces stiff default sliders inside drawers and image zoom bars).
 */
@Composable
fun NasLabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = Color.White,
    labelWidth: Dp = 74.dp,
    valueWidth: Dp = 56.dp,
) {
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(1e-4f)
    val norm = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            color = NasColors.textSoft,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.width(labelWidth),
            maxLines = 1,
        )
        NasSeekBar(
            value = norm,
            onValueChange = { f -> onValueChange(valueRange.start + f * span) },
            accent = accent,
            height = 42.dp,
            restingTrackDp = 6.dp,
            draggingTrackDp = 10.dp,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = valueText,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.End,
            modifier = Modifier.width(valueWidth),
            maxLines = 1,
        )
    }
}
