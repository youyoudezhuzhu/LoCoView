package com.jzh.locoview.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 自定义 Emoji 头像的校验规则测试。
 *
 * 重点覆盖"看起来像 1 个字符、实际是多个码点"的情况——
 * 这是这类校验最容易写错的地方。
 */
class EmojiAvatarTest {

    @Test
    fun `普通单个 emoji 通过`() {
        listOf("🐼", "🎬", "😀", "🍿").forEach {
            assertEquals(it, EmojiAvatar.sanitize(it), "应接受 $it")
        }
    }

    @Test
    fun `家庭 emoji（多码点 + ZWJ）应被当作 1 个字素通过`() {
        val family = "👨‍👩‍👧‍👦"  // 7 个码点、4 个基础 emoji + 3 个 ZWJ
        assertEquals(1, EmojiAvatar.graphemeCount(family))
        assertNotNull(EmojiAvatar.sanitize(family), "家庭 emoji 必须通过")
    }

    @Test
    fun `彩虹旗（ZWJ 序列）通过`() {
        val flag = "🏳️‍🌈"
        assertNotNull(EmojiAvatar.sanitize(flag))
    }

    @Test
    fun `带肤色的 emoji 通过且算 1 个字素`() {
        val wave = "\uD83D\uDC4B\uD83C\uDFFD" // 👋🏽
        assertEquals(1, EmojiAvatar.graphemeCount(wave))
        assertNotNull(EmojiAvatar.sanitize(wave))
    }

    @Test
    fun `国旗（两个区域指示符）算 1 个字素`() {
        val cn = "🇨🇳"
        assertEquals(1, EmojiAvatar.graphemeCount(cn))
        assertNotNull(EmojiAvatar.sanitize(cn))
    }

    @Test
    fun `纯文字被拒绝`() {
        assertNull(EmojiAvatar.sanitize("abc"))
        assertNull(EmojiAvatar.sanitize("你好"))
        assertNull(EmojiAvatar.sanitize("🐼abc"))
    }

    @Test
    fun `空字符串被拒绝`() {
        assertNull(EmojiAvatar.sanitize(""))
        assertNull(EmojiAvatar.sanitize("   "))
    }

    @Test
    fun `超过 2 个字素被拒绝`() {
        assertNull(EmojiAvatar.sanitize("🐼🦊🐱"))
        assertNotNull(EmojiAvatar.sanitize("🐼🦊"))  // 2 个刚好可以
    }

    @Test
    fun `超长 ZWJ 序列被 UTF-16 上限挡住`() {
        // 用一个远超 32 个 UTF-16 单元的 emoji 序列
        val huge = "👨‍👩‍👧‍👦".repeat(4)  // 每份 11 单元，共 44
        assertNull(EmojiAvatar.sanitize(huge))
    }

    @Test
    fun `控制字符被拒绝`() {
        assertNull(EmojiAvatar.sanitize("🐼\n"))
        assertNull(EmojiAvatar.sanitize("🐼\u0000"))
    }

    @Test
    fun `首尾空白被 trim`() {
        assertEquals("🐼", EmojiAvatar.sanitize("  🐼  "))
    }

    @Test
    fun `looksLikeEmoji 用于输入即时提示`() {
        assertTrue(EmojiAvatar.looksLikeEmoji("🐼"))
        assertFalse(EmojiAvatar.looksLikeEmoji("熊猫"))
        assertFalse(EmojiAvatar.looksLikeEmoji(""))
    }

    @Test
    fun `内置预设全部合法`() {
        EmojiAvatar.PRESETS.forEach {
            assertNotNull(EmojiAvatar.sanitize(it), "预设 $it 必须通过校验")
        }
    }

    @Test
    fun `预设没有重复`() {
        assertEquals(EmojiAvatar.PRESETS.size, EmojiAvatar.PRESETS.toSet().size)
    }
}
