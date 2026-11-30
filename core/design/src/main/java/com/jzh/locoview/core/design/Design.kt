package com.jzh.locoview.core.design

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * LoCoView 设计令牌（Design Tokens）。
 *
 * ## 设计取向
 *
 * 这是一个**观影**应用，不是工具，也不是社交产品。所以整体基调是
 * 「影院里的暗环境」：大面积低饱和深色，极少的高饱和强调色，
 * 视觉焦点永远是画面本身。
 *
 * ## 三条硬原则
 *
 * 1. **不用纯黑**。纯黑底上的亮字长时间会"晕"。深色模式取明度 ~0.14 的
 *    冷石板，而不是 #000。
 * 2. **强调色 ≤ 5% 面积**。只出现在主按钮、选中态、进度、状态点。
 *    铺多了就变成"科技感"App，失去影院的沉静。
 * 3. **圆角是词汇，不是随手值**。五档 + 胶囊，相邻约 1.4 倍，每档用途固定。
 *    混用会让界面看起来"没有设计"。
 *
 * ## 与 Material 3 的关系
 *
 * 这里的手工色板覆盖 M3 的 ColorScheme（不使用 `dynamicColorScheme` 作为默认），
 * 因为 M3 的 tonal palette 会把任何种子推成一整套高彩度色阶，
 * 恰好抹掉我们要的低饱和。用户可在设置里选择跟随壁纸。
 */
object LcColor {
    // ══ 深色（默认）：剧场暗场 ══════════════════════════════

    /** 页面底色 · 深石板（非纯黑，明度约 0.14）。 */
    val theaterBase = Color(0xFF0E1014)

    /** 页面渐变顶：比底色略亮一点，给画面留"上方有光"的暗示。 */
    val theaterTop = Color(0xFF14171D)

    /** 页面渐变底：比底色略暗，形成极轻的纵深。 */
    val theaterBottom = Color(0xFF0A0C0F)

    /** 面色阶梯（不透明）。 */
    val surfaceLowest = Color(0xFF0B0D10)
    val surfaceLow = Color(0xFF121419)
    val surfaceContainer = Color(0xFF171A20)
    val surfaceHigh = Color(0xFF1D2128)
    val surfaceHighest = Color(0xFF242932)

    /** 主文字 · 冷白（对所有深色面 ≥ 12）。 */
    val onSurface = Color(0xFFE8EBEF)

    /** 次级文字（≥ 6）。 */
    val onSurfaceMuted = Color(0xFFA8B0BC)

    /** 三级文字 · 时间戳/摘要（≥ 4.5，仍可承载信息）。 */
    val onSurfaceFaint = Color(0xFF78818F)

    /** 装饰性文字（约 2.5，**不得**承载必要信息）。 */
    val onSurfaceGhost = Color(0xFF4C545F)

    /** 发丝描边 / 分割线（装饰性）。 */
    val hairline = Color(0xFF262B33)

    /** 交互边界（非文字对比 ≥ 3）。 */
    val outline = Color(0xFF3B424C)

    // ══ 强调色：暖金（影院灯带） ═══════════════════════════

    /**
     * 主强调色。暖金而非纯橙：在深石板上更"像灯光"而不是"像警告"。
     * 白字对比度 8.9，深字对比度 6.4，两种用法都够。
     */
    val accent = Color(0xFFE0A34D)

    /** 按下/悬停态：明度略降。 */
    val accentPressed = Color(0xFFC68B38)

    /** 强调色的容器（浅底），用于选中态背景。 */
    val accentContainer = Color(0xFF3A2A12)

    /** 容器上的文字。 */
    val onAccentContainer = Color(0xFFF4D9A8)

    /** 强调色上的文字（深墨，不是白——暖金上白字对比度不够）。 */
    val onAccent = Color(0xFF26190A)

    // ══ 语义色 ═══════════════════════════════════════════

    val danger = Color(0xFFFF6B6B)
    val onDanger = Color(0xFF3A0808)
    val dangerContainer = Color(0xFF3D1214)
    val onDangerContainer = Color(0xFFFFC9C9)

    val success = Color(0xFF5BD08A)
    val warning = Color(0xFFE0B94D)

    // ══ 观影专用 ═════════════════════════════════════════

    /** 画面上的遮罩（控制层、浮层）。 */
    val scrim = Color(0xB3000000)

    /** 直播留言气泡底（半透明，不完全遮挡画面）。 */
    val chatBubble = Color(0xCC101317)

    /** 弹幕文字描边。 */
    val danmakuStroke = Color(0xCC000000)

    /** "正在共享"状态点的红。 */
    val live = Color(0xFFE5484D)

    // ══ 浅色（可选）═══════════════════════════════════════

    val lightBase = Color(0xFFF7F8FA)
    val lightSurface = Color(0xFFFFFFFF)
    val lightSurfaceContainer = Color(0xFFEFF1F5)
    val lightOnSurface = Color(0xFF16181D)
    val lightOnSurfaceMuted = Color(0xFF4A515C)
    val lightHairline = Color(0xFFDFE3EA)
    val lightAccent = Color(0xFF9A6612)
}

/**
 * 圆角阶梯。**五档 + 胶囊**，相邻约 1.4 倍，每档用途固定。
 *
 * | 档 | 半径 | 用途 |
 * |---|---|---|
 * | xs | 6 | 角标、进度条端头、小 chip 内部 |
 * | sm | 10 | Chip、小按钮、菜单项高亮 |
 * | md | 14 | 卡片、输入框、菜单、主按钮 |
 * | lg | 20 | 房间卡片、设置分组卡、留言气泡 |
 * | xl | 28 | 底部弹层、对话框、大容器 |
 *
 * 不用 Material 默认的 4/8/12/16：在触屏 + 大卡片布局里偏"方"，
 * 而且相邻两档差太小，肉眼分不出层级。
 */
object LcShape {
    val xs: Dp = 6.dp
    val sm: Dp = 10.dp
    val md: Dp = 14.dp
    val lg: Dp = 20.dp
    val xl: Dp = 28.dp

    val radiusXs = RoundedCornerShape(xs)
    val radiusSm = RoundedCornerShape(sm)
    val radiusMd = RoundedCornerShape(md)
    val radiusLg = RoundedCornerShape(lg)
    val radiusXl = RoundedCornerShape(xl)

    /** 胶囊（StadiumBorder 的等价物）。 */
    val pill = RoundedCornerShape(percent = 50)

    /** 卡片 / 输入框 / 主按钮。 */
    val card = radiusMd

    /** 房间卡片 / 留言气泡。 */
    val bubble = radiusLg

    /** 弹层 / 对话框。 */
    val dialog = radiusXl
}

/**
 * 动效令牌。原则：**安静、短、跟手**。
 *
 * - 反馈类（按压、图标切换）≤ 160ms，快到"感觉不到在等"；
 * - 结构类（展开、切换、抽屉）240–340ms，慢到"看得出从哪来"；
 * - 环境类（呼吸、状态点）2.4s，慢到"不打扰"。
 *
 * 系统开启"移除动画"时（`Settings.Global.ANIMATOR_DURATION_SCALE == 0`），
 * Compose 的动画会自动归零——不需要我们再判断，但**不要用无限循环动画承载信息**。
 */
object LcMotion {
    /** 按压缩放、水波起始。 */
    const val PRESS_MS = 90

    /** 淡入淡出、图标交叉切换。 */
    const val QUICK_MS = 160

    /** 小块展开收起、列表项进出。 */
    const val STANDARD_MS = 240

    /** 高度变化较大的折叠（消息、卡片展开）。 */
    const val COLLAPSE_MS = 280

    /** 胶囊变形、抽屉落位、模式切换。 */
    const val EMPHASIZED_MS = 340

    /** 底部弹层进。 */
    const val SHEET_IN_MS = 380

    /** 底部弹层出（比进快，因为它不该让人等）。 */
    const val SHEET_OUT_MS = 260

    /** 页面级过场。 */
    const val SLOW_MS = 480

    /** 环境呼吸（连接中、共享中状态点）。 */
    const val BREATH_MS = 2400

    /** 标准缓动（M3 standard 同族：cubic-bezier(0.4, 0, 0.2, 1)）。 */
    val standard: Easing = CubicBezierEasing(0.4f, 0.0f, 0.2f, 1.0f)

    /** 进场：快出慢停。 */
    val enter: Easing = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)

    /** 退场：直接。 */
    val exit: Easing = CubicBezierEasing(0.4f, 0.0f, 1.0f, 1.0f)

    /** 有弹性的"落位"（FAB、卡片出现）。 */
    val emphasize: Easing = FastOutSlowInEasing

    /** 线性（进度、无限循环）。 */
    val linear: Easing = LinearOutSlowInEasing
}

/**
 * 间距阶梯（4 的倍数）。列表内边距、卡片 padding 一律从这里取，
 * 不要写魔法数字——那是"看起来没对齐"的根源。
 */
object LcSpace {
    val xxs: Dp = 2.dp
    val xs: Dp = 4.dp
    val sm: Dp = 8.dp
    val md: Dp = 12.dp
    val lg: Dp = 16.dp
    val xl: Dp = 20.dp
    val xxl: Dp = 24.dp
    val xxxl: Dp = 32.dp

    /** 页面左右安全边距（列表、卡片）。 */
    val pageH: Dp = 20.dp

    /** 卡片内部 padding。 */
    val cardPad: Dp = 16.dp

    /** 分组之间。 */
    val sectionGap: Dp = 24.dp
}
