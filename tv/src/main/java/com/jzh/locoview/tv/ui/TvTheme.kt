package com.jzh.locoview.tv.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp

object TvPalette {
    val Ink = Color(0xFF0B0D11)
    val InkRaised = Color(0xFF12161D)
    val InkCard = Color(0xFF171C24)
    val InkHigh = Color(0xFF1F2530)
    val OnInk = Color(0xFFF4F1EA)
    val OnInkMuted = Color(0xFFAAB2BE)
    val Hairline = Color(0xFF2B3340)

    val Amber = Color(0xFFFFB45C)
    val OnAmber = Color(0xFF2B1802)
    val AmberContainer = Color(0xFF3B2912)
    val Mint = Color(0xFF79D7C6)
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
    MaterialTheme(
        colorScheme = TvColorScheme,
        content = content,
    )
}

/**
 * TV 遥控器通用焦点容器：支持方向键焦点高亮（琥珀色粗边框 + 微放大）与确认键/点击触发。
 */
@Composable
fun TvFocusableSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
    containerColor: Color = TvPalette.InkCard,
    focusedColor: Color = TvPalette.InkHigh,
    selected: Boolean = false,
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.04f else 1f, label = "tvScale")
    val bg by animateColorAsState(
        when {
            focused -> focusedColor
            selected -> TvPalette.AmberContainer.copy(alpha = 0.65f)
            else -> containerColor
        },
        label = "tvBg",
    )
    val border = when {
        focused -> BorderStroke(2.5.dp, TvPalette.Amber)
        selected -> BorderStroke(1.5.dp, TvPalette.Amber.copy(alpha = 0.55f))
        else -> BorderStroke(1.dp, TvPalette.Hairline)
    }

    Surface(
        modifier = modifier
            .scale(scale)
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .onKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyUp &&
                    (ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter)
                ) {
                    onClick()
                    true
                } else {
                    false
                }
            }
            .clickable(onClick = onClick),
        shape = shape,
        color = bg,
        border = border,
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
        containerColor = if (selected) TvPalette.Amber.copy(alpha = 0.22f) else TvPalette.InkCard,
        focusedColor = TvPalette.Amber,
        selected = selected,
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
fun TvLiveDot(active: Boolean) {
    Box(
        modifier = Modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(if (active) TvPalette.Mint else TvPalette.OnInkMuted.copy(alpha = 0.45f))
            .border(1.dp, Color.Black.copy(alpha = 0.3f), CircleShape),
    )
}
