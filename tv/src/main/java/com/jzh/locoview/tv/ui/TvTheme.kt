package com.jzh.locoview.tv.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

object TvPalette {
    val Ink = Color(0xFF07090D)
    val InkRaised = Color(0xFF10141B)
    val InkCard = Color(0xFF151A23)
    val InkHigh = Color(0xFF1E2532)
    val InkGlass = Color(0xDE10141C)
    val OnInk = Color(0xFFF5F2EB)
    val OnInkMuted = Color(0xFFA2ABB8)
    val Hairline = Color(0xFF28303E)

    val Amber = Color(0xFFFFB45C)
    val AmberSoft = Color(0xFFFFD094)
    val OnAmber = Color(0xFF261502)
    val AmberContainer = Color(0xFF392710)
    val Mint = Color(0xFF74DAC8)
    val MintContainer = Color(0xFF0E2F2A)
    val Coral = Color(0xFFFF8A80)
}

private val TvColorScheme = darkColorScheme(
    primary = TvPalette.Amber,
    onPrimary = TvPalette.OnAmber,
    primaryContainer = TvPalette.AmberContainer,
    secondary = TvPalette.Mint,
    background = TvPalette.Ink,
    onBackground = TvPalette.OnInk,
    surface = TvPalette.InkRaised,
    onSurface = TvPalette.OnInk,
    surfaceContainer = TvPalette.InkCard,
    surfaceContainerHigh = TvPalette.InkHigh,
    onSurfaceVariant = TvPalette.OnInkMuted,
    error = TvPalette.Coral,
)

@Composable
fun TvCinemaTheme(content: @Composable () -> Unit) {
    val baseDensity = LocalDensity.current
    val config = LocalConfiguration.current
    // 标准 Android TV 10 英尺参考坐标系为 960×540dp（1080p@2x / 4K@4x）。
    // 部分电视厂商把 1080p 上报为 3x（仅 640×360dp）或开启系统大字号，导致所有页面整体偏大溢出；
    // 按实际像素按需回调 density 保证至少 960×540dp 画布，并限制 fontScale <= 1.05f。
    val effectiveDensity = remember(baseDensity, config.screenWidthDp, config.screenHeightDp) {
        val widthPx = config.screenWidthDp * baseDensity.density
        val heightPx = config.screenHeightDp * baseDensity.density
        val scaleForW = if (config.screenWidthDp in 1 until 960 && widthPx > 0f) widthPx / 960f else baseDensity.density
        val scaleForH = if (config.screenHeightDp in 1 until 540 && heightPx > 0f) heightPx / 540f else baseDensity.density
        val targetDensity = minOf(baseDensity.density, scaleForW, scaleForH).coerceAtLeast(1f)
        val targetFontScale = baseDensity.fontScale.coerceAtMost(1.05f)
        Density(density = targetDensity, fontScale = targetFontScale)
    }
    CompositionLocalProvider(LocalDensity provides effectiveDensity) {
        MaterialTheme(
            colorScheme = TvColorScheme,
            content = content,
        )
    }
}

/**
 * 放映厅静态环境光背景：左上暖琥珀放映机光晕 + 右下深邃冷墨层次，
 * 纯静态径向渐变绘制（无逐帧动画），给 10 英尺大屏带来立体纵深感且零 CPU 负担。
 */
fun Modifier.tvCinemaBackdrop(): Modifier = this
    .background(TvPalette.Ink)
    .drawBehind {
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(TvPalette.Amber.copy(alpha = 0.13f), Color.Transparent),
                center = Offset(size.width * 0.16f, size.height * 0.14f),
                radius = size.width * 0.58f,
            ),
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(TvPalette.Mint.copy(alpha = 0.06f), Color.Transparent),
                center = Offset(size.width * 0.88f, size.height * 0.86f),
                radius = size.width * 0.48f,
            ),
        )
    }

/**
 * TV 遥控器通用弹簧焦点容器：
 * 方向键落焦时提供清脆的弹簧抬升（scale + elevation）与暖琥珀流光描边，
 * 3 米客厅距离也能一眼看清当前焦点。
 */
@Composable
fun TvFocusableSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(18.dp),
    containerColor: Color = TvPalette.InkCard,
    focusedColor: Color = TvPalette.InkHigh,
    selected: Boolean = false,
    focusedScale: Float = 1.045f,
    onFocusStateChanged: ((Boolean) -> Unit)? = null,
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    var pressedHere by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) focusedScale else 1f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMedium),
        label = "tvScale",
    )
    val elevation by animateDpAsState(
        targetValue = if (focused) 14.dp else 0.dp,
        animationSpec = tween(160),
        label = "tvElev",
    )
    val bg by animateColorAsState(
        targetValue = when {
            focused -> focusedColor
            selected -> TvPalette.AmberContainer.copy(alpha = 0.72f)
            else -> containerColor
        },
        animationSpec = tween(150),
        label = "tvBg",
    )
    val border = when {
        focused -> BorderStroke(
            2.5.dp,
            Brush.linearGradient(listOf(TvPalette.AmberSoft, TvPalette.Amber)),
        )
        selected -> BorderStroke(1.5.dp, TvPalette.Amber.copy(alpha = 0.55f))
        else -> BorderStroke(1.dp, TvPalette.Hairline.copy(alpha = 0.85f))
    }

    Surface(
        modifier = modifier
            .scale(scale)
            .onFocusChanged {
                val now = it.isFocused
                if (focused != now) {
                    focused = now
                    if (!now) pressedHere = false
                    onFocusStateChanged?.invoke(now)
                }
            }
            .focusable()
            .onKeyEvent { ev ->
                val isConfirm = ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter
                if (!isConfirm) return@onKeyEvent false
                when (ev.type) {
                    KeyEventType.KeyDown -> {
                        pressedHere = true
                        true
                    }
                    KeyEventType.KeyUp -> {
                        if (pressedHere) {
                            pressedHere = false
                            onClick()
                        }
                        true
                    }
                    else -> false
                }
            }
            .clickable(onClick = onClick),
        shape = shape,
        color = bg,
        border = border,
        shadowElevation = elevation,
    ) {
        Box { content(focused) }
    }
}

@Composable
fun TvActionChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    selected: Boolean = false,
    padding: PaddingValues = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
) {
    TvFocusableSurface(
        onClick = onClick,
        modifier = modifier,
        shape = CircleShape,
        containerColor = if (selected) TvPalette.Amber.copy(alpha = 0.22f) else TvPalette.InkCard.copy(alpha = 0.92f),
        focusedColor = TvPalette.Amber,
        selected = selected,
        focusedScale = 1.06f,
    ) { focused ->
        val fg = when {
            focused -> TvPalette.OnAmber
            selected -> TvPalette.Amber
            else -> TvPalette.OnInk
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(padding),
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = fg,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun TvLiveDot(active: Boolean, pulse: Boolean = false) {
    val alpha = if (active && pulse) {
        val transition = rememberInfiniteTransition(label = "liveDot")
        val a by transition.animateFloat(
            initialValue = 0.45f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "dotAlpha",
        )
        a
    } else 1f
    Box(
        modifier = Modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(
                if (active) TvPalette.Mint.copy(alpha = alpha)
                else TvPalette.OnInkMuted.copy(alpha = 0.45f)
            )
            .border(1.dp, Color.Black.copy(alpha = 0.3f), CircleShape),
    )
}
