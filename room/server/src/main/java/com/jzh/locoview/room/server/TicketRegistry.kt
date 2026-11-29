package com.jzh.locoview.room.server

import com.jzh.locoview.core.common.MonotonicClock
import com.jzh.locoview.core.model.UserId
import java.security.SecureRandom

/**
 * 媒体访问票据。
 *
 * 威胁模型（需求 14）：局域网里任何设备都能扫到房主的媒体端口，
 * 如果媒体端口只认"IP"，那么同网段的人可以**绕过房间密码**直接看画面。
 * 所以：媒体连接建立后第一件事就是出示票据，票据 = 随机 32 hex + 绑定 userId + 短期有效。
 *
 * 生命周期：
 * - 加入房间成功后（或首次拉流前）签发；
 * - 房间结束时全部吊销；
 * - 成员离开/被踢时按 userId 吊销（[revokeAll]）；
 * - 有效期 [TTL_MS]，到期需重新签发（客户端有重连逻辑）。
 */
class TicketRegistry(
    private val clock: MonotonicClock,
    private val ttlMs: Long = 12 * 60 * 60 * 1000L, // 12h：长片够用，不追求短期轮换
) {
    data class Ticket(val token: String, val userId: UserId, val expiresAtMs: Long)

    private val random = SecureRandom()
    private val byToken = HashMap<String, Ticket>()
    private val tokensByUser = HashMap<UserId, MutableSet<String>>()

    @Synchronized
    fun issue(userId: UserId): Ticket {
        val bytes = ByteArray(16).also { random.nextBytes(it) }
        val token = bytes.joinToString("") { "%02x".format(it) }
        val ticket = Ticket(token, userId, clock.millis() + ttlMs)
        byToken[token] = ticket
        tokensByUser.getOrPut(userId) { HashSet() } += token
        return ticket
    }

    @Synchronized
    fun validate(token: String): UserId? {
        val t = byToken[token] ?: return null
        if (clock.millis() > t.expiresAtMs) {
            byToken.remove(token)
            tokensByUser[t.userId]?.remove(token)
            return null
        }
        return t.userId
    }

    @Synchronized
    fun revokeAll(userId: UserId) {
        val tokens = tokensByUser.remove(userId) ?: return
        tokens.forEach { byToken.remove(it) }
    }

    @Synchronized
    fun revokeAll() {
        byToken.clear()
        tokensByUser.clear()
    }
}
