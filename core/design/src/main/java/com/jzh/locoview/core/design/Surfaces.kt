package com.jzh.locoview.core.design

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 表面层级（Surface Tiers）。
 *
 * 四种表面，用途固定：
 *
 * | 层级 | 用在哪 | 有无描边 | 有无阴影 |
 * |---|---|---|---|
 * | [LcSurface.chrome] | 顶栏、圆钮、输入条 —— 浮在滚动内容上的 | 是（发丝） | 轻 |
 * | [LcSurface.sheet] | 底部弹层、菜单、抽屉 | 是 | 重 |
 * | [LcSurface.card] | 房间卡片、设置分组 —— 躺在页面上的 | 是（更淡） | 无 |
 * | [LcSurface.pill] | 状态 chip、小标签 | 可选 | 无 |
 *
 * **为什么 card 不加阴影**：卡片在一个静态渐变背景上，阴影只会让
 * 界面显得"糊"。真正需要分层的地方（弹层）才用阴影。
 *
 * 不做真正的毛玻璃（`BackdropFilter`）：列表里几十个表面各做一次模糊
 * 会让低端机掉帧，而视觉收益在这个深色调上很小。用"半透明 + 发丝描边 +
 * 顶边高光"来暗示材质，开销接近零。
 */
object LcSurface {

    /**
     * 顶栏 / 输入条 / 浮在内容上的容器。
     */
    @Composable
    fun chrome(
        modifier: Modifier = Modifier,
        shape: Shape = LcShape.pill,
        content: @Composable BoxScope.() -> Unit,
    ) {
        TieredSurface(
            modifier = modifier,
            shape = shape,
            fill = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.92f),
            hairline = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
            elevation = 6.dp,
            content = content,
        )
    }

    /**
     * 底部弹层 / 抽屉。
     */
    @Composable
    fun sheet(
        modifier: Modifier = Modifier,
        shape: Shape = LcShape.dialog,
        content: @Composable BoxScope.() -> Unit,
    ) {
        TieredSurface(
            modifier = modifier,
            shape = shape,
            fill = MaterialTheme.colorScheme.surfaceContainerHigh,
            hairline = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.8f),
            elevation = 16.dp,
            content = content,
        )
    }

    /**
     * 卡片（房间、设置分组）。无阴影。
     */
    @Composable
    fun card(
        modifier: Modifier = Modifier,
        shape: Shape = LcShape.card,
        selected: Boolean = false,
        content: @Composable BoxScope.() -> Unit,
    ) {
        TieredSurface(
            modifier = modifier,
            shape = shape,
            fill = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            },
            hairline = if (selected) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
            },
            elevation = 0.dp,
            content = content,
        )
    }

    /**
     * 小 pill / chip。
     */
    @Composable
    fun pill(
        modifier: Modifier = Modifier,
        fill: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
        content: @Composable BoxScope.() -> Unit,
    ) {
        TieredSurface(
            modifier = modifier,
            shape = LcShape.pill,
            fill = fill,
            hairline = Color.Transparent,
            elevation = 0.dp,
            content = content,
        )
    }

    @Composable
    private fun TieredSurface(
        modifier: Modifier,
        shape: Shape,
        fill: Color,
        hairline: Color,
        elevation: Dp,
        content: @Composable BoxScope.() -> Unit,
    ) {
        Box(
            modifier = modifier
                .then(if (elevation > 0.dp) Modifier.shadow(elevation, shape, clip = false) else Modifier)
                .clip(shape)
                .background(fill)
                .then(
                    if (hairline != Color.Transparent) {
                        Modifier.border(0.5.dp, hairline, shape)
                    } else Modifier
                ),
            content = content,
        )
    }
}

/**
 * 页面背景：极轻的竖向渐变，给深色界面一点纵深。
 *
 * 为什么不用纯色：整屏单一深色在 OLED 上会显得"死"，
 * 一点点 4–6 个色阶的渐变就足够让它"活"，且几乎不耗性能（静态）。
 */
@Composable
fun LcPageBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val top = MaterialTheme.colorScheme.surfaceContainerLowest
    val mid = MaterialTheme.colorScheme.background
    val bottom = MaterialTheme.colorScheme.surfaceContainerLowest
    Box(
        modifier = modifier.background(
            Brush.verticalGradient(0f to top, 0.45f to mid, 1f to bottom)
        ),
        content = content,
    )
}

/**
 * "正在共享"指示点：呼吸动画。
 *
 * **注意**：无限循环动画只用于**装饰性**状态提示，不承载唯一信息——
 * 旁边永远有文字说明。系统开启"移除动画"时 Compose 会自动归零，
 * 此时点仍然可见（只是不呼吸），信息不丢。
 */
@Composable
fun LiveDot(
    modifier: Modifier = Modifier,
    color: Color = LcColor.live,
    size: Dp = 7.dp,
) {
    val transition = rememberInfiniteTransition(label = "liveDot")
    val alpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(LcMotion.BREATH_MS / 2, easing = LcMotion.standard),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "liveDotAlpha",
    )
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(percent = 50))
            .background(color.copy(alpha = alpha))
    )
}
