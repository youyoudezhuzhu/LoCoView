package com.jzh.locoview.room.membership

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * 房间密码的存储与校验。
 *
 * 安全要求（需求 14）：
 * - 密码**不得**通过局域网发现报文广播 → 发现包只带 `hasPassword: Boolean`；
 * - 密码**不得**明文记录日志 → 见 [com.jzh.locoview.core.common.L.redact]；
 * - 校验必须在房主设备本地做，且不能把密码/哈希下发给客户端。
 *
 * 实现：PBKDF2-HMAC-SHA256 + 每房间随机 salt。
 * 为什么不用 MD5/SHA256 单次：局域网虽然攻击面小，但房间密码通常很短
 * （4–8 位数字），单次哈希可以秒级爆破；PBKDF2 迭代 10 万次把爆破成本拉高。
 * 校验只在加入时发生一次，10 万次迭代在手机上约 30–60ms，可接受。
 */
class PasswordGate private constructor(
    private val salt: ByteArray,
    private val hash: ByteArray,
    private val iterations: Int,
) {
    /**
     * 常量时间比较，避免时间侧信道。
     */
    fun verify(candidate: String): Boolean {
        val computed = derive(candidate.toCharArray(), salt, iterations)
        return MessageDigest.isEqual(computed, hash)
    }

    companion object {
        private const val ITERATIONS = 100_000
        private const val KEY_LENGTH_BITS = 256
        private const val SALT_BYTES = 16

        /** 密码最短长度：允许纯数字，但太短等于没有。 */
        const val MIN_LENGTH = 4
        const val MAX_LENGTH = 32

        fun create(password: String): PasswordGate {
            require(password.length in MIN_LENGTH..MAX_LENGTH) {
                "密码长度必须在 $MIN_LENGTH–$MAX_LENGTH 之间"
            }
            val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
            val hash = derive(password.toCharArray(), salt, ITERATIONS)
            return PasswordGate(salt, hash, ITERATIONS)
        }

        /** 校验密码合法性（用于 UI 提示，不涉及存储）。 */
        fun validate(password: String): String? = when {
            password.length < MIN_LENGTH -> "密码至少 $MIN_LENGTH 位"
            password.length > MAX_LENGTH -> "密码最多 $MAX_LENGTH 位"
            password.any { it.isISOControl() } -> "密码不能包含控制字符"
            else -> null
        }

        private fun derive(chars: CharArray, salt: ByteArray, iterations: Int): ByteArray {
            val spec = PBEKeySpec(chars, salt, iterations, KEY_LENGTH_BITS)
            return try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        }
    }
}
