package com.jzh.locoview.feature.player

import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jzh.locoview.core.model.ChatMessage
import com.jzh.locoview.core.model.UserId

/**
 * 直播模式留言浮层（docs/UI_DESIGN.md §5.2 / PRODUCT_REQUIREMENTS §7）。
 *
 * 三条来自设计稿的硬约束：
 * 1. **只在左下角**，宽度 ≤ 屏宽 55%——观影时画面才是主角，浮层不能横跨整屏；
 * 2. 最多 3–5 条（默认 4），新消息从下往上推，旧消息淡出；
 * 3. 每条都有半透明深色底 + 文字阴影，保证在任意亮度画面上都可读。
 *
 * 实现选择：用 `LazyColumn(reverseLayout = true)` 而不是 `Column` + 手动位移。
 * - reverseLayout 让列表天然"贴着底边生长"，新消息出现在底部、旧消息被推向顶部，
 *   正是设计稿要的方向，不需要自己算偏移量；
 * - 每个 item 加 `animateItem()`，插入/移除时自动做淡入淡出与位移动画
 *   （180–240ms，符合 UI_DESIGN §1 的动效时长约定）；
 * - 容器本身**不画背景**，只有每条气泡自己画底色——
 *   这样"条数少的时候遮挡就少"，而不是固定占一块 4 行的黑块。
 */
@Composable
fun LiveChatOverlay(
    messages: List<ChatMessage>,
    modifier: Modifier = Modifier,
    selfId: UserId? = null,
    /** 可见条数。设计稿给的是 3–5，越界会被夹回区间而不是静默画错。 */
    maxVisibleLines: Int = DEFAULT_LIVE_CHAT_LINES,
) {
    val visibleLines = maxVisibleLines.coerceIn(MIN_LIVE_CHAT_LINES, MAX_LIVE_CHAT_LINES)
    // 只保留最近 N 条，且**新的在前**：配合 reverseLayout，索引 0 落在最底部。
    val visible = remember(messages, visibleLines) {
        messages.takeLast(visibleLines).asReversed()
    }
    val listState = rememberLazyListState()

    // 一条都没有时给一句提示，而不是留一块空白：
    // 观影界面里"左下角什么都没有"会被误认为留言功能坏了。
    if (visible.isEmpty()) {
        Text(
            text = stringResource(R.string.chat_empty_hint),
            style = MaterialTheme.typography.labelMedium,
            color = PlayerChrome.secondaryOnScrim,
            modifier = modifier
                .clip(RoundedCornerShape(8.dp))
                .background(PlayerChrome.scrim.copy(alpha = 0.5f))
                .padding(horizontal = 10.dp, vertical = 6.dp),
        )
        return
    }

    LazyColumn(
        modifier = modifier
            // 宽度按设计稿限制在 55%，避免横屏时浮层横跨半个画面。
            .fillMaxWidth(0.55f)
            .height(LiveChatRowSlotHeight * visibleLines),
        // 高度固定按条数算：容器不画底色，所以多留的空间不会变成黑块。
        // LazyColumn 必须有确定高度，否则在无限约束下会抛异常。
        contentPadding = PaddingValues(vertical = 2.dp),
        state = listState,
        reverseLayout = true,
        verticalArrangement = Arrangement.spacedBy(LiveChatRowSpacing),
    ) {
        items(items = visible, key = { it.id }) { message ->
            // animateItem 负责"插入淡入 / 移除淡出 / 其余项平滑移动"，
            // 不需要外面再套 AnimatedVisibility（两者叠加会导致动画互相拖拽）。
            // 它是 LazyItemScope 的扩展，所以必须直接写在 item 内容里，不能再套一层 Box。
            LiveChatRow(
                message = message,
                isSelf = message.senderId == selfId,
                modifier = Modifier.animateItem(
                    fadeInSpec = tween(durationMillis = CHAT_ANIM_MS),
                    placementSpec = tween(durationMillis = CHAT_ANIM_MS),
                    fadeOutSpec = tween(durationMillis = CHAT_ANIM_MS),
                ),
            )
        }
    }
}

/**
 * 单条留言：Emoji 头像 + 昵称 + 内容。
 *
 * 昵称用次要色小字号（设计稿要求），内容用主文字色；
 * 纯 Emoji 互动（[ChatMessage.isReaction]）放大到 20sp——观影时"哈哈哈"通常就是一个表情，
 * 和正文一样大是浪费，这一点与房间等待页的处理保持一致。
 */
@Composable
private fun LiveChatRow(
    message: ChatMessage,
    isSelf: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(PlayerChrome.scrim)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = message.senderAvatar,
            fontSize = 15.sp,
            // 头像本身是 Emoji，不需要 contentDescription：
            // 昵称就在右边，TalkBack 读两遍头像没有信息增益。
            modifier = Modifier.padding(end = 6.dp),
        )
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = message.senderNickname,
                    style = LiveChatNicknameStyle,
                    color = if (isSelf) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        PlayerChrome.secondaryOnScrim
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isSelf) {
                    Text(
                        text = stringResource(R.string.chat_self_prefix),
                        style = LiveChatNicknameStyle,
                        color = PlayerChrome.secondaryOnScrim,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }
            Text(
                text = message.text,
                style = LiveChatBodyStyle,
                fontSize = if (message.isReaction) 20.sp else 14.sp,
                // 最多两行：一条超长消息不应该把整个浮层撑成一大块。
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 昵称：小字号 + 阴影，保证压在亮画面上也能读。 */
private val LiveChatNicknameStyle = TextStyle(
    fontSize = 11.sp,
    fontWeight = FontWeight.Medium,
    shadow = Shadow(color = Color.Black, offset = Offset.Zero, blurRadius = 6f),
)

/** 正文：14sp 基准 + 更强阴影（UI_DESIGN §5.2「半透明/阴影保证可读」）。 */
private val LiveChatBodyStyle = TextStyle(
    fontSize = 14.sp,
    color = PlayerChrome.onScrim,
    shadow = Shadow(color = Color.Black, offset = Offset(0f, 1f), blurRadius = 6f),
)

/** 默认显示 4 条（设计稿 §5.2 的 3–5 取中）。 */
const val DEFAULT_LIVE_CHAT_LINES: Int = 4
const val MIN_LIVE_CHAT_LINES: Int = 3
const val MAX_LIVE_CHAT_LINES: Int = 5

/**
 * 每个"槽位"的高度：按两行正文 + 一行昵称估算。
 *
 * 为什么用固定槽位而不是测量真实高度：LazyColumn 需要确定高度约束，
 * 而容器本身不画背景，多算几个 dp 完全不可见（只有气泡自己绘制）。
 * 反过来若让高度自由增长，4 条长消息会瞬间盖住半个画面。
 */
private val LiveChatRowSlotHeight = 52.dp
private val LiveChatRowSpacing = 4.dp

/** 与 UI_DESIGN §1 的动效区间对齐（180–240ms）。 */
private const val CHAT_ANIM_MS = 220

// ---------------------------------------------------------------------------
// 预览
// ---------------------------------------------------------------------------

private fun previewChatMessages(): List<ChatMessage> = listOf(
    ChatMessage(
        id = "m1",
        senderId = UserId("u-panda"),
        senderNickname = "安静的放映员",
        senderAvatar = "🐼",
        text = "这段好好笑",
        sentAtMs = 1_000L,
    ),
    ChatMessage(
        id = "m2",
        senderId = UserId("u-fox"),
        senderNickname = "阿狸",
        senderAvatar = "🦊",
        text = "哈哈",
        sentAtMs = 1_100L,
    ),
    ChatMessage(
        id = "m3",
        senderId = UserId("u-cat"),
        senderNickname = "小猫",
        senderAvatar = "🐱",
        text = "😂",
        sentAtMs = 1_200L,
        isReaction = true,
    ),
    ChatMessage(
        id = "m4",
        senderId = UserId("u-panda"),
        senderNickname = "安静的放映员",
        senderAvatar = "🐼",
        text = "这个转场真的绝了，等会儿倒回去再看一遍",
        sentAtMs = 1_300L,
    ),
)

@Preview(name = "直播留言浮层 · 4 条", widthDp = 420, heightDp = 240, showBackground = true, backgroundColor = 0xFF20242A)
@Composable
private fun LiveChatOverlayPreview() {
    PlayerPreviewSurface(modifier = Modifier.padding(12.dp)) {
        Box(Modifier.fillMaxWidth()) {
            LiveChatOverlay(
                messages = previewChatMessages(),
                selfId = UserId("u-fox"),
                modifier = Modifier.align(Alignment.BottomStart),
            )
        }
    }
}

@Preview(name = "直播留言浮层 · 空", widthDp = 420, heightDp = 160, showBackground = true, backgroundColor = 0xFF20242A)
@Composable
private fun LiveChatOverlayEmptyPreview() {
    PlayerPreviewSurface(modifier = Modifier.padding(12.dp)) {
        LiveChatOverlay(messages = emptyList())
    }
}
