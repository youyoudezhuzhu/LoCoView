package com.jzh.locoview.core.model

import kotlinx.serialization.Serializable

/**
 * 聊天消息。
 *
 * 设计要点（参考 ZViewer 的 comment 模块，但按 LoCoView 的"无中心服务器"重写）：
 * - [id] 全局唯一，由发送方生成（`<userId>-<seq>`），重连后用 id 去重，不做服务端补发；
 * - [sentAtMs] 用**发送方单调时钟**，仅用于排序与本地展示，不用于同步；
 * - 房间只保留环形缓冲（默认 200 条），默认不落盘。
 */
@Serializable
data class ChatMessage(
    val id: String,
    val senderId: UserId,
    val senderNickname: String,
    val senderAvatar: String,
    val text: String,
    val sentAtMs: Long,
    /** 是否为快捷 Emoji 互动（只含 Emoji，UI 可以更大字号显示）。 */
    val isReaction: Boolean = false,
) {
    companion object {
        /** 单条消息长度上限（按 Unicode 码点算）。 */
        const val MAX_TEXT_LENGTH = 200

        /** 发送频率限制：每 [RATE_LIMIT_WINDOW_MS] 内最多 [RATE_LIMIT_COUNT] 条。 */
        const val RATE_LIMIT_WINDOW_MS = 5_000L
        const val RATE_LIMIT_COUNT = 8

        /** 快捷互动 Emoji（房间内一键发送）。 */
        val QUICK_REACTIONS: List<String> = listOf("👍", "👏", "😂", "😮", "❤️", "🍿", "🎉", "🤔")

        fun sanitizeText(raw: String): String? {
            val trimmed = raw.replace("\u0000", "").trim()
            if (trimmed.isEmpty()) return null
            val codePoints = trimmed.codePointCount(0, trimmed.length)
            if (codePoints > MAX_TEXT_LENGTH) return null
            if (trimmed.any { it.isISOControl() && it != '\n' }) return null
            return trimmed
        }

        /** 判断是否纯 Emoji（用于快捷互动的视觉区分）。 */
        fun looksLikeEmojiOnly(text: String): Boolean {
            if (text.isBlank()) return false
            return text.codePoints().allMatch { cp ->
                val block = Character.UnicodeBlock.of(cp)
                block == Character.UnicodeBlock.EMOTICONS ||
                    block == Character.UnicodeBlock.MISCELLANEOUS_SYMBOLS_AND_PICTOGRAPHS ||
                    block == Character.UnicodeBlock.MISCELLANEOUS_SYMBOLS ||
                    block == Character.UnicodeBlock.DINGBATS ||
                    Character.isWhitespace(cp) ||
                    cp == 0xFE0F || cp == 0x200D
            }
        }
    }
}

/** 留言在画面上的三种呈现方式（每个观看者独立选择，保存在本地）。 */
@Serializable
enum class MessageDisplayMode {
    /** 直播模式：左下角浮层，最近 3–5 条，向上滚动、旧消息淡出。 */
    LIVE,

    /** 弹幕模式：从右向左滚动。 */
    DANMAKU,

    /** 纯净模式：不显示，但仍接收。 */
    OFF,
}

/** 弹幕渲染参数（本地偏好）。 */
@Serializable
data class DanmakuSettings(
    var fontSizeSp: Int = 15,
    var opacityPercent: Int = 85,
    /** 滚动速度，像素/秒（按 1080p 基准，实际渲染按屏幕比例缩放）。 */
    var speedPxPerSec: Int = 220,
    /** 密度：0.3 / 0.6 / 1.0 三档，控制同屏最多行数比例。 */
    var density: Float = 0.6f,
    /** 显示区域：上方 1/4、中间 1/2、全屏 三档。 */
    var area: DanmakuArea = DanmakuArea.MIDDLE_HALF,
    var showNickname: Boolean = false,
) {
    companion object {
        const val MIN_FONT_SP = 11
        const val MAX_FONT_SP = 26
        const val MIN_OPACITY = 30
        const val MAX_OPACITY = 100
        const val MIN_SPEED = 120
        const val MAX_SPEED = 420
    }
}

@Serializable
enum class DanmakuArea { TOP_QUARTER, MIDDLE_HALF, FULL }
