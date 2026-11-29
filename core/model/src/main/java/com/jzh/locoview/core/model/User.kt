package com.jzh.locoview.core.model

import kotlinx.serialization.Serializable

/**
 * 用户身份。
 *
 * LoCoView 完全本地化：首次启动生成 UUID，永不上传、永不注册。
 * 昵称允许重复，身份只由 [UserId] 区分——这是刻意的设计，
 * 避免"昵称唯一性"带来服务器依赖。
 */
@JvmInline
@Serializable
value class UserId(val value: String) {
    init {
        require(value.isNotBlank()) { "UserId 不能为空" }
    }

    companion object {
        /** 生成本地身份：UUIDv4，无网络、无账号。 */
        fun generate(): UserId = UserId(java.util.UUID.randomUUID().toString())
    }
}

/**
 * 用户的展示信息。
 *
 * [avatar] 存 Emoji 字符本身（如 "🐼"），不是资源 ID——
 * 这样任意 Emoji 都能用，也不需要随版本更新图标资源。
 */
@Serializable
data class UserProfile(
    val id: UserId,
    val nickname: String,
    val avatar: String,
) {
    companion object {
        const val MAX_NICKNAME_LENGTH = 16

        /** 内置 Emoji 面板：三类，够用且不臃肿。 */
        val AVATAR_CHOICES: List<String> = listOf(
            "🐼", "🦊", "🐱", "🐶", "🐨", "🐯", "🦁", "🐮",
            "🐷", "🐸", "🐵", "🐰", "🦉", "🦄", "🐙", "🐳",
            "🍿", "🎬", "🎧", "🎮", "☕", "🍜", "🌙", "⭐️",
        )

        /** 默认昵称：与头像一起随机，保证首次进入就有完整形象。 */
        fun default(nickname: String? = null, avatar: String? = null): UserProfile =
            UserProfile(
                id = UserId.generate(),
                nickname = (nickname ?: randomNickname()).take(MAX_NICKNAME_LENGTH),
                avatar = avatar ?: AVATAR_CHOICES.random(),
            )

        private fun randomNickname(): String {
            val a = listOf("安静的", "好奇的", "早到的", "路过的", "吃爆米花的", "找座的")
            val b = listOf("放映员", "观众", "夜猫子", "沙发客", "邻座", "影迷")
            return a.random() + b.random()
        }

        /** 校验昵称：允许中文/英文/数字/常见符号，禁止控制字符与首尾空白。 */
        fun sanitizeNickname(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.length > MAX_NICKNAME_LENGTH) return null
            if (trimmed.any { it.isISOControl() }) return null
            return trimmed
        }
    }
}
