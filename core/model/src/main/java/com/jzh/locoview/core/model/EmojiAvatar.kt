package com.jzh.locoview.core.model

/**
 * 头像：**任意 Emoji**，不只是内置面板里的 24 个。
 *
 * ## 为什么允许任意输入
 *
 * 内置面板解决"不知道选什么"，但解决不了"我就想用这个"。
 * 一个观影应用的头像本质是自我表达，限制在 24 个里会让所有人长得一样。
 *
 * ## 校验规则（都是真踩过坑的）
 *
 * 1. **必须只含 Emoji**，不能塞文字——否则头像框里会出现半句话，布局崩。
 * 2. **必须限制"字素簇（grapheme cluster）数量"**，不是码点数：
 *    👨‍👩‍👧‍👦 是 7 个码点但视觉上 1 个字符；🏳️‍🌈 是 5 个码点。
 *    用码点数限制会让正常的家庭 Emoji 被拒。
 * 3. **长度上限按 UTF-16 单元算**（存进 string 里就是它），
 *    防止有人粘一段超长 ZWJ 序列把界面撑爆。
 *
 * ## 兼容性
 *
 * 老设备可能没有新 Emoji 的字形，会显示成豆腐块。这**不是 bug**，
 * 也不该在服务端拒绝——同一串字符在新设备上就是对的。
 * UI 层用 `minSdk 29` 的系统字体渲染，缺字形是系统的事。
 */
object EmojiAvatar {

    /** 内置面板（快选）。用户也可以输入任意 Emoji。 */
    val PRESETS: List<String> = listOf(
        // 动物
        "🐼", "🦊", "🐱", "🐶", "🐨", "🐯", "🦁", "🐮", "🐷", "🐸",
        "🐵", "🐰", "🦉", "🦄", "🐙", "🐳", "🐧", "🦋", "🐝", "🦖",
        // 观影相关
        "🍿", "🎬", "🎧", "🎞️", "📽️", "🎭", "🌟", "🌙", "☕", "🍜",
        // 表情（含肤色变体示例）
        "😀", "😎", "🤩", "🥳", "😂", "🤔", "😴", "👻", "🤖", "👽",
    )

    /** 单个头像允许的最大字素簇数。1 是常态；留 2 给"人+饰物"的组合。 */
    const val MAX_GRAPHEMES = 2

    /** 最大 UTF-16 单元数（家庭 Emoji 大约 11，给到 32 足够宽松）。 */
    const val MAX_UTF16_UNITS = 32

    /**
     * 校验并返回规范化后的头像字符串。
     *
     * @return null 表示不合法（调用方应给用户提示，而不是静默替换）
     */
    fun sanitize(raw: String): String? {
        // 顺序很关键：**先查控制字符，再 trim**。
        // 若先 trim，"🐼\n" 会被 trim 成 "🐼" 而错误地通过——
        // 这正是本类单测抓到的问题（见 EmojiAvatarTest「控制字符被拒绝」）。
        if (raw.any { it.isISOControl() && it != ' ' }) return null
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.length > MAX_UTF16_UNITS) return null
        // 必须全部是 Emoji 类字符（含皮肤色调修饰符、ZWJ、变体选择符、区域指示符）
        if (!isEmojiOnly(trimmed)) return null
        // 字素簇数量用简单但足够准的规则：以 ZWJ 连接的整体算 1，
        // 皮肤色调/变体选择符不单独计数。
        if (graphemeCount(trimmed) > MAX_GRAPHEMES) return null
        return trimmed
    }

    /** 宽松校验：不限制数量，只判断"像不像 Emoji"（用于输入时的即时提示）。 */
    fun looksLikeEmoji(raw: String): Boolean {
        val t = raw.trim()
        return t.isNotEmpty() && t.length <= MAX_UTF16_UNITS && isEmojiOnly(t)
    }

    /**
     * 判断字符串是否只由 Emoji 组成。
     *
     * 覆盖：基础 Emoji 区、符号区、Dingbats、肤色修饰符（U+1F3FB..U+1F3FF）、
     * 变体选择符（U+FE0F）、ZWJ（U+200D）、区域指示符（旗帜）、
     * 键帽（U+20E3）。
     */
    fun isEmojiOnly(text: String): Boolean {
        if (text.isBlank()) return false
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (!isEmojiCodePoint(cp)) return false
            i += Character.charCount(cp)
        }
        return true
    }

    private fun isEmojiCodePoint(cp: Int): Boolean {
        // 空白（有些用户会粘贴带空格）
        if (cp == 0x20) return true
        // ZWJ / 变体选择符 / 键帽
        if (cp == 0x200D || cp == 0xFE0F || cp == 0x20E3 || cp == 0xFE0E) return true
        // 肤色修饰符
        if (cp in 0x1F3FB..0x1F3FF) return true
        // 区域指示符（国旗）
        if (cp in 0x1F1E6..0x1F1FF) return true
        // 主要 Emoji 区
        if (cp in 0x1F300..0x1F5FF) return true   // 杂项符号与图形
        if (cp in 0x1F600..0x1F64F) return true   // 表情
        if (cp in 0x1F680..0x1F6FF) return true   // 交通
        if (cp in 0x1F700..0x1F77F) return true   // 炼金符号
        if (cp in 0x1F780..0x1F7FF) return true   // 几何扩展
        if (cp in 0x1F800..0x1F8FF) return true   // 补充箭头
        if (cp in 0x1F900..0x1F9FF) return true   // 补充符号与象形
        if (cp in 0x1FA00..0x1FAFF) return true   // 扩展 A
        if (cp in 0x2600..0x27BF) return true     // 杂项符号 + Dingbats
        if (cp in 0x2B00..0x2BFF) return true     // 杂项符号与箭头
        if (cp == 0x2764) return true             // ❤
        if (cp == 0x00A9 || cp == 0x00AE || cp == 0x2122) return true // © ® ™
        if (cp in 0x2190..0x21FF) return true     // 箭头（部分被当 Emoji）
        if (cp in 0x2900..0x297F) return true     // 补充箭头 B
        if (cp in 0x1F000..0x1F0FF) return true   // 麻将/扑克
        return false
    }

    /**
     * 粗略的字素簇计数。
     *
     * 规则：跳过 ZWJ 及其后一个码点、跳过变体选择符与肤色修饰符、
     * 把区域指示符成对算一个（国旗）。其余每个码点算一个。
     *
     * 不追求完全符合 UAX #29——对"最多允许 2 个头像字符"这个用途足够。
     */
    fun graphemeCount(text: String): Int {
        var count = 0
        var i = 0
        var pendingRegional = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val step = Character.charCount(cp)
            when {
                cp == 0x200D -> { i += step; // 吞掉 ZWJ 后面的那个码点
                    if (i < text.length) i += Character.charCount(text.codePointAt(i))
                    continue
                }
                cp == 0xFE0F || cp == 0xFE0E || cp == 0x20E3 -> { i += step; continue }
                cp in 0x1F3FB..0x1F3FF -> { i += step; continue }
                cp in 0x1F1E6..0x1F1FF -> {
                    pendingRegional++
                    if (pendingRegional % 2 == 1) count++  // 成对算一个
                    i += step; continue
                }
                else -> { count++; pendingRegional = 0; i += step }
            }
        }
        return count
    }
}
