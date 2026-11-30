package com.jzh.locoview.feature.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.sp
import com.jzh.locoview.core.design.LcColor
import com.jzh.locoview.core.design.LcShape
import com.jzh.locoview.core.model.ChatMessage
import com.jzh.locoview.core.model.DanmakuArea
import com.jzh.locoview.core.model.DanmakuSettings
import com.jzh.locoview.core.model.UserId
import kotlin.math.min

/**
 * 弹幕覆盖层（docs/UI_DESIGN.md §5.2 / PRODUCT_REQUIREMENTS §7）。
 *
 * ## 为什么不用「每条弹幕一个 animateFloatAsState」
 *
 * 设计稿允许同屏几十条。每条各挂一个动画就是几十个独立动画协程 + 几十次每帧重组，
 * 而且各条起始时间不同，无法保证同一帧拿到一致的时间基准，观感上会成组抖动。
 *
 * 这里用**一个** `LaunchedEffect` + **一个** `withFrameNanos` 循环：
 * - 每帧只采样一次时间，然后按同一个 dt 推进**所有**存活弹幕的 x；
 * - 弹幕的 x 是引擎里的普通 `Float`，不进 snapshot；帧循环只把一个帧计数器
 *   （`frameTick`）写进 snapshot，`Canvas` 读它来触发重绘；
 * - 因此没有子组合、没有逐条动画、也没有逐帧的测量/布局，
 *   弹幕再多也只是多几段 `drawText`。
 *
 * **这条性能路径是硬约束**：视觉可以改（描边色、字色、圆角底板），但驱动逻辑
 * 必须保持"单循环 + 帧计数"，不要退化成逐条动画。
 *
 * ## 分轨避让
 *
 * 轨道数 = 可用高度能排几行 × 密度系数（0.3 / 0.6 / 1.0），上限 6 轨（设计稿上限）。
 * 新弹幕只进入「尾部已经完全进入屏幕」的轨道中最空的那条。
 * 因为所有弹幕**同速**，只要入场瞬间不重叠，之后间距恒定、必然不会追尾 ——
 * 这也是本实现只支持统一速度的原因（`DanmakuSettings` 本身也只有一个速度）。
 * 若某条弹幕找不到安全轨道则**丢弃**：弹幕是瞬时内容，堆积比丢失更糟。
 *
 * ## 可读性（新设计系统）
 *
 * 亮画面上纯白字会消失，所以三层叠加：
 * 1. 圆角底板 [LcColor.chatBubble]（[LcShape.bubble] 圆角）——给字一个稳定的"底"；
 * 2. 描边 [LcColor.danmakuStroke]——抗高亮画面比单靠阴影稳（UI_DESIGN §5.2）；
 * 3. 填充 [LcColor.onSurface]（冷白，和全应用主文字同一个色相，不是刺眼的纯白）。
 *
 * 三层都跟随 [DanmakuSettings.opacityPercent]，用户调透明度时整体一起变淡。
 * 底板只多一次 `drawRoundRect`，与文字绘制同量级，不影响帧率。
 */

/**
 * 一条正在飞行的弹幕。
 *
 * 用 `class` + `var x` 而不是 `data class` + `copy`：每帧要给每条弹幕更新 x，
 * 用不可变对象会每帧产生几十个新对象，GC 压力直接落在绘制线程上。
 * 这个类只在主线程帧循环里读写，不需要线程安全。
 */
internal class DanmakuItem(
    val id: String,
    val text: String,
    var x: Float,
    val width: Float,
    val lane: Int,
)

/**
 * 弹幕轨道的纯状态机。
 *
 * 抽成普通类（不是 Composable）的原因：
 * 1. 轨道分配数学可以单独写单元测试，不必启动 UI；
 * 2. 帧循环每帧只碰这几个字段，不被 Compose 的 snapshot 机制反复包装。
 *
 * 线程约束：只允许在主线程（Compose 帧循环）调用，因此内部字段都是普通类型。
 */
internal class DanmakuEngine {
    /** 存活弹幕。顺序即入场顺序，绘制不需要额外排序。 */
    val items: MutableList<DanmakuItem> = mutableListOf()

    /** 每条轨道上最近入场的那条，用于判断新弹幕能否接在它后面。 */
    private val laneTail: MutableMap<Int, DanmakuItem> = mutableMapOf()

    private var laneCount: Int = 0
    private var viewportWidth: Float = 0f

    /**
     * 更新视口与轨道数。
     *
     * @param viewportWidthPx 可绘制区宽度
     * @param viewportHeightPx 可绘制区高度（已按显示区域裁剪）
     * @param lineHeightPx 单轨行高
     * @param density 来自 [DanmakuSettings.density] 的密度系数
     */
    fun updateLayout(
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        lineHeightPx: Float,
        density: Float,
    ) {
        if (lineHeightPx <= 0f) return
        viewportWidth = viewportWidthPx
        val fit = (viewportHeightPx / lineHeightPx).toInt()
        // 至少 1 轨：密度调到最低时长屏也可能算出 0，那样弹幕永远进不来。
        laneCount = (fit * density).toInt().coerceIn(1, MAX_LANES)
    }

    fun laneCount(): Int = laneCount

    /**
     * 按 [dtSec] 推进所有弹幕，并移除完全滑出左边界的。
     *
     * 单帧步长由调用方夹住，避免切后台回来的时间跳变让弹幕瞬间清空。
     * 用「读写下标分离」原地压缩而不是 `removeAll`：后者在几十条时会产生大量搬移。
     */
    fun advance(dtSec: Float, speedPxPerSec: Float) {
        if (items.isEmpty()) return
        val dx = speedPxPerSec * dtSec
        var write = 0
        for (read in items.indices) {
            val item = items[read]
            item.x -= dx
            // 只有整条（左边缘 + 宽度）都越过 0 才算离场。
            if (item.x + item.width > 0f) {
                items[write] = item
                write++
            } else if (laneTail[item.lane] === item) {
                // 该轨尾部离场后清掉引用，否则新弹幕会被一条已看不见的弹幕挡住。
                laneTail.remove(item.lane)
            }
        }
        while (items.size > write) {
            items.removeAt(items.size - 1)
        }
    }

    /**
     * 尝试让一条弹幕入场。宽度已由调用方量好，本方法不依赖任何绘制 API。
     *
     * @return 成功返回 true；所有轨道都不安全返回 false（调用方应丢弃该条）。
     */
    fun tryEnter(
        id: String,
        text: String,
        measuredWidth: Float,
    ): Boolean {
        if (laneCount <= 0 || viewportWidth <= 0f) return false
        val lane = pickLane() ?: return false
        val item = DanmakuItem(
            id = id,
            text = text,
            // 左边缘贴着屏幕右边界进入。
            x = viewportWidth,
            width = measuredWidth,
            lane = lane,
        )
        items.add(item)
        laneTail[lane] = item
        return true
    }

    /**
     * 选一条最空的可用轨道。
     *
     * 「可用」= 该轨上一条弹幕的右边缘已经越过 `viewportWidth`（完全进入画面）。
     * 同速条件下这一条既排除入场重叠，也保证之后不会追尾。
     * 在可用轨道里选剩余空间最大的，观感上最疏。
     */
    private fun pickLane(): Int? {
        var best: Int? = null
        var bestFree = Float.NEGATIVE_INFINITY
        for (lane in 0 until laneCount) {
            val tail = laneTail[lane]
            if (tail == null) return lane // 空轨优先
            val tailRight = tail.x + tail.width
            if (tailRight > viewportWidth) continue // 还没完全进场，接上去会叠字
            val free = viewportWidth - tailRight
            if (free > bestFree) {
                bestFree = free
                best = lane
            }
        }
        return best
    }

    /** 清空（切模式 / 换房间时用）。 */
    fun clear() {
        items.clear()
        laneTail.clear()
    }

    companion object {
        /** 设计稿上限 6 轨：再多文字就糊成一片，失去可读性。 */
        const val MAX_LANES: Int = 6
    }
}

/**
 * 弹幕覆盖层。
 *
 * @param messages 消息流（按时间正序）。新增的逐条尝试入场。
 * @param settings 字号 / 透明度 / 速度 / 密度 / 区域 / 昵称开关，全部来自本地偏好。
 */
@Composable
fun DanmakuOverlay(
    messages: List<ChatMessage>,
    settings: DanmakuSettings,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val nicknameFormat = stringResource(R.string.danmaku_with_nickname)

    // 设置先夹到合法区间：偏好可能来自旧版本或被手改，越界值不该让 UI 画崩。
    val opacity = settings.opacityPercent.coerceIn(
        DanmakuSettings.MIN_OPACITY,
        DanmakuSettings.MAX_OPACITY,
    ) / 100f
    val fontSizeSp = settings.fontSizeSp.coerceIn(
        DanmakuSettings.MIN_FONT_SP,
        DanmakuSettings.MAX_FONT_SP,
    )
    val speed = settings.speedPxPerSec.coerceIn(
        DanmakuSettings.MIN_SPEED,
        DanmakuSettings.MAX_SPEED,
    ).toFloat()

    val textStyle = remember(fontSizeSp) {
        TextStyle(
            fontSize = fontSizeSp.sp,
            // 冷白而不是 #FFF：和全应用主文字同一色相，长看更不刺眼。
            color = LcColor.onSurface,
            shadow = Shadow(color = Color.Black, offset = Offset(0f, 1f), blurRadius = 4f),
        )
    }

    // 单轨行高：字号折算成像素再乘系数，给描边和上下留白留出空间，避免相邻轨道贴字。
    val lineHeightPx = remember(fontSizeSp, density.fontScale, density.density) {
        with(density) { fontSizeSp.sp.toPx() } * LINE_HEIGHT_FACTOR
    }

    // 底板圆角：取设计系统的 radiusSm（10dp）折算成像素。
    // 不在 draw 里现算 Dp→px，避免每帧每条的重复换算。
    val plateCornerPx = remember(density.density) {
        with(density) { LcShape.sm.toPx() }
    }

    // 引擎随会影响轨道划分的设置重建：字号/密度/区域变了，旧轨道布局不再成立。
    val engine = remember(fontSizeSp, settings.density, settings.area) { DanmakuEngine() }

    // 视口尺寸由 onSizeChanged 记录。
    // 不能在 draw 块里写 state——那是在绘制阶段修改快照，Compose 会直接报错。
    var viewportW by remember { mutableLongStateOf(0L) }
    var viewportH by remember { mutableLongStateOf(0L) }

    // 帧计数器：每帧自增，Canvas 读它来重绘。这是"每帧重绘但不重组子项"的关键。
    var frameTick by remember { mutableLongStateOf(0L) }

    // 文本 → 排版结果。构图阶段用不到，只在入场与绘制时查表；
    // 用普通 HashMap 而不是 snapshot state：排版结果不是响应式状态，
    // 它的变化必然伴随 items 变化，不需要额外触发重组。
    val layoutCache = remember(engine) { HashMap<String, TextLayoutResult>() }

    // 待入场队列 + 已见 id 集合。
    // 用 id 去重而不是"上次处理到第几条"：房间环形缓冲会整段替换，
    // 靠计数在列表被裁剪时会漏消息或重复入场。
    val pending = remember(engine) { ArrayDeque<ChatMessage>() }
    val seenIds = remember(engine) { LinkedHashSet<String>() }

    LaunchedEffect(messages, engine) {
        messages.forEach { message ->
            if (seenIds.add(message.id)) {
                pending.addLast(message)
                // 只保留最近一段 id：长期观影时集合不能无限增长。
                if (seenIds.size > MAX_SEEN_IDS) {
                    val oldest = seenIds.iterator()
                    if (oldest.hasNext()) {
                        oldest.next()
                        oldest.remove()
                    }
                }
            }
        }
    }

    // 唯一的帧循环：一次采样时间，推进全部弹幕。
    LaunchedEffect(engine, speed, lineHeightPx) {
        var lastNanos = 0L
        while (true) {
            withFrameNanos { now ->
                if (lastNanos == 0L) {
                    // 首帧只用来建时间基准，不推进，否则第一条 dt 会是巨大值。
                    lastNanos = now
                } else {
                    val dtSec = (now - lastNanos) / 1_000_000_000.0f
                    lastNanos = now
                    // 夹住单帧步长：切后台回来 now 会跳一大截，不夹会让弹幕瞬间清空。
                    val step = min(dtSec, MAX_FRAME_STEP_SEC)

                    val w = viewportW.toFloat()
                    val h = viewportH.toFloat()
                    if (w > 0f && h > 0f) {
                        engine.updateLayout(w, h, lineHeightPx, settings.density)

                        // 同帧最多放入"轨道数"条，其余留到后续帧，
                        // 避免一帧涌入几十条把轨道瞬间填满。
                        var budget = engine.laneCount()
                        while (pending.isNotEmpty() && budget > 0) {
                            val message = pending.removeFirst()
                            val text = if (settings.showNickname) {
                                // 用资源格式串，保证英文译文里的冒号位置正确。
                                nicknameFormat.format(message.senderNickname) + message.text
                            } else {
                                message.text
                            }
                            // 量一次排版并缓存：宽度给引擎分轨，排版结果留给绘制。
                            // 缓存按文本内容索引，重复内容（"哈哈哈"）只量一次。
                            val layout = layoutCache.getOrPut(text) {
                                measureLayout(textMeasurer, text, textStyle)
                            }
                            if (engine.tryEnter(message.id, text, layout.size.width.toFloat())) {
                                budget--
                            } else {
                                // 该条找不到安全轨道：丢弃它（弹幕是瞬时内容，堆积更糟）。
                                // 本帧不再尝试后续条目：轨道都满了，继续试只是白费测量。
                                budget = 0
                            }
                        }
                        engine.advance(step, speed)
                        frameTick++
                    }
                }
            }
        }
    }

    // 区域裁剪：只影响可见范围，不影响轨道数学，所以放在绘制层而不是引擎里。
    Box(modifier = modifier, contentAlignment = areaAlignment(settings.area)) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(areaHeightFraction(settings.area))
                .clipToBounds()
                .onSizeChanged { size ->
                    viewportW = size.width.toLong()
                    viewportH = size.height.toLong()
                },
        ) {
            // 刻意读取帧计数：draw 阶段的 state 读取只登记"重绘"依赖，
            // 帧号变化会让这段绘制重跑，但**不会**触发任何重组。
            // 没有这一行，引擎里原地修改的 x 不会让画面更新。
            @Suppress("UNUSED_EXPRESSION")
            frameTick

            val items = engine.items
            if (items.isEmpty()) return@Canvas

            items.forEach { item ->
                // 排版结果在入场时就算好并缓存了，这里只查表，不在每帧重新测量。
                val layout = layoutCache[item.text] ?: return@forEach
                val topLeft = Offset(item.x, item.lane * lineHeightPx)

                // 1) 圆角底板：给文字一个稳定的底，亮画面上也不会"消失"。
                //    圆角取设计系统的 bubble 档，padding 让底板比字大一圈。
                drawRoundRect(
                    color = LcColor.chatBubble,
                    topLeft = Offset(topLeft.x - PLATE_PAD_X, topLeft.y - PLATE_PAD_Y),
                    size = Size(
                        width = layout.size.width + PLATE_PAD_X * 2f,
                        height = layout.size.height + PLATE_PAD_Y * 2f,
                    ),
                    alpha = opacity * PLATE_ALPHA,
                    cornerRadius = CornerRadius(plateCornerPx),
                )

                // 2) 描边：先描边后填充，反过来黑边会盖住白字边缘的一半，字会显细。
                drawText(
                    textLayoutResult = layout,
                    topLeft = topLeft,
                    alpha = opacity,
                    color = LcColor.danmakuStroke,
                    drawStyle = Stroke(width = STROKE_PX),
                )

                // 3) 填充：冷白 + 轻阴影柔化边缘。
                drawText(
                    textLayoutResult = layout,
                    topLeft = topLeft,
                    alpha = opacity,
                    color = LcColor.onSurface,
                    shadow = textStyle.shadow,
                )
            }
        }
    }
}

/** 量一次排版结果。只在入场时调用，不在每帧调用。 */
private fun measureLayout(
    measurer: TextMeasurer,
    text: String,
    style: TextStyle,
): TextLayoutResult = measurer.measure(
    text = text,
    style = style,
    maxLines = 1,
    overflow = TextOverflow.Clip,
)

/** 显示区域 → 画布高度占比。 */
private fun areaHeightFraction(area: DanmakuArea): Float = when (area) {
    DanmakuArea.TOP_QUARTER -> 0.25f
    DanmakuArea.MIDDLE_HALF -> 0.5f
    DanmakuArea.FULL -> 1f
}

/** 显示区域 → 画布贴边方式：上方 1/4 贴上、中间 1/2 居中、全屏铺满。 */
private fun areaAlignment(area: DanmakuArea): Alignment = when (area) {
    DanmakuArea.TOP_QUARTER -> Alignment.TopCenter
    DanmakuArea.MIDDLE_HALF, DanmakuArea.FULL -> Alignment.Center
}

/** 单帧最大步长（秒）：超过当作时间跳变截断。 */
private const val MAX_FRAME_STEP_SEC = 0.05f

/** 行高系数：字号的 1.6 倍。 */
private const val LINE_HEIGHT_FACTOR = 1.6f

/** 描边宽度（px）。4f 在 1080p 上清晰且不糊字。 */
private const val STROKE_PX = 4f

/** 已见 id 集合上限：只用于去重，不需要永久记忆。 */
private const val MAX_SEEN_IDS = 512

/** 圆角底板的内边距（px）：横向多留一点，读起来不局促。 */
private const val PLATE_PAD_X = 10f
private const val PLATE_PAD_Y = 3f

/** 底板的透明度系数：只做"垫底"，不能盖住画面。 */
private const val PLATE_ALPHA = 0.55f

// ---------------------------------------------------------------------------
// 预览
// ---------------------------------------------------------------------------

internal fun previewDanmakuSettings(): DanmakuSettings = DanmakuSettings(
    fontSizeSp = 16,
    opacityPercent = 85,
    speedPxPerSec = 220,
    density = 0.6f,
    area = DanmakuArea.MIDDLE_HALF,
    showNickname = false,
)

@Preview(
    name = "弹幕覆盖层 · 中半屏",
    widthDp = 640,
    heightDp = 360,
    showBackground = true,
    backgroundColor = 0xFF0E1014,
)
@Composable
private fun DanmakuOverlayPreview() {
    PlayerPreviewSurface {
        DanmakuOverlay(
            messages = previewDanmakuMessages(),
            settings = previewDanmakuSettings(),
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Preview(
    name = "弹幕覆盖层 · 全屏带昵称",
    widthDp = 640,
    heightDp = 360,
    showBackground = true,
    backgroundColor = 0xFF0E1014,
)
@Composable
private fun DanmakuOverlayFullPreview() {
    PlayerPreviewSurface {
        DanmakuOverlay(
            messages = previewDanmakuMessages(),
            settings = previewDanmakuSettings().copy(
                area = DanmakuArea.FULL,
                showNickname = true,
                fontSizeSp = 18,
            ),
            modifier = Modifier.fillMaxSize(),
        )
    }
}

internal fun previewDanmakuMessages(): List<ChatMessage> = listOf(
    ChatMessage(
        id = "d1",
        senderId = UserId("u-panda"),
        senderNickname = "安静的放映员",
        senderAvatar = "🐼",
        text = "这段好好笑",
        sentAtMs = 1_000L,
    ),
    ChatMessage(
        id = "d2",
        senderId = UserId("u-fox"),
        senderNickname = "阿狸",
        senderAvatar = "🦊",
        text = "前方高能",
        sentAtMs = 1_100L,
    ),
    ChatMessage(
        id = "d3",
        senderId = UserId("u-cat"),
        senderNickname = "小猫",
        senderAvatar = "🐱",
        text = "这个转场真的绝了",
        sentAtMs = 1_200L,
    ),
    ChatMessage(
        id = "d4",
        senderId = UserId("u-owl"),
        senderNickname = "夜猫子",
        senderAvatar = "🦉",
        text = "哈哈哈哈哈哈",
        sentAtMs = 1_300L,
    ),
)
