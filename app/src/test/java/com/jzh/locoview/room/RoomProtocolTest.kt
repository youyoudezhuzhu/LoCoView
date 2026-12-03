package com.jzh.locoview.room

import com.jzh.locoview.core.common.FakeMonotonicClock
import com.jzh.locoview.core.model.JoinOutcome
import com.jzh.locoview.core.model.UserId
import com.jzh.locoview.core.model.UserProfile
import com.jzh.locoview.core.network.FrameCodec
import com.jzh.locoview.room.client.RoomClient
import com.jzh.locoview.room.server.RoomServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.net.Socket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 房间服务端/客户端核心安全与重连回归测试：
 * 1. 未通过密码校验的连接不得收到房间聊天或带 mediaToken 的 ROOM_STATE 广播；
 * 2. 客户端不得冒充房主 UUID 加入；
 * 3. 同 UUID 重连不会在旧连接退出时把刚重连成功的自己删掉，且满员时允许原成员重连；
 * 4. RoomClient.leave() 在尚未建立连接（out == null）时仍完整执行状态清理；
 * 5. ZWJ 组合 Emoji 头像不会被 `.take(8)` 截断。
 */
class RoomProtocolTest {

    @Test
    fun `未认证或密码错误的连接不能收到广播且被断开`() = runBlocking {
        val clock = FakeMonotonicClock(1_000_000_000L)
        val host = UserProfile(UserId("host-1"), "房主", "🐼")
        val server = RoomServer(clock, host, "密码房", password = "secret", maxMembers = 4, hostAddress = "127.0.0.1")
        val port = server.start()
        val unauthSocket = Socket("127.0.0.1", port).apply { soTimeout = 1_500 }
        val wrongPwSocket = Socket("127.0.0.1", port).apply { soTimeout = 1_500 }
        try {
            // 错误密码尝试加入
            val badJoin = """{"type":"join_request","payload":{"user":{"id":"intruder-1","nickname":"闯入者","avatar":"🦊"},"password":"wrong"}}"""
            FrameCodec.writeText(wrongPwSocket.getOutputStream(), badJoin)
            val wrongIn = wrongPwSocket.getInputStream().buffered()
            val first = FrameCodec.read(wrongIn)
            assertTrue(first != null && first.payloadAsString().contains("wrong_password"))
            // 服务端应在返回 wrong_password 后关闭连接，后续读应返回 EOF
            val next = runCatching { FrameCodec.read(wrongIn) }.getOrNull()
            assertNull(next, "密码错误后服务端必须关闭连接")

            // 房主发言：尚未认证的 unauthSocket 不得收到任何广播
            server.hostSay("机密消息")
            delay(150)
            assertEquals(0, unauthSocket.getInputStream().available(), "未认证连接不得收到聊天/状态广播")
        } finally {
            runCatching { unauthSocket.close() }
            runCatching { wrongPwSocket.close() }
            server.close("test")
        }
    }

    @Test
    fun `拒绝冒充房主 UUID 加入`() = runBlocking {
        val clock = FakeMonotonicClock(1_000_000_000L)
        val host = UserProfile(UserId("host-uuid-1"), "房主", "🐼")
        val server = RoomServer(clock, host, "测试房", maxMembers = 4, hostAddress = "127.0.0.1")
        val port = server.start()
        val impostor = RoomClient(clock, UserProfile(UserId("host-uuid-1"), "假房主", "👻"))
        try {
            val outcome = impostor.join("127.0.0.1", port, null)
            assertIs<JoinOutcome.Rejected>(outcome)
            assertEquals(1, server.state.value.members.size)
            assertEquals("房主", server.state.value.members.first().nickname)
        } finally {
            impostor.leave()
            server.close("test")
        }
    }

    @Test
    fun `同 UUID 重连在满员时成功且不被旧连接清理误删，保留 ZWJ Emoji 头像`() = runBlocking {
        val clock = FakeMonotonicClock(1_000_000_000L)
        val host = UserProfile(UserId("host-2"), "房主", "🐼")
        // maxMembers = 2：房主 + 1 成员即满员
        val server = RoomServer(clock, host, "两人房", maxMembers = 2, hostAddress = "127.0.0.1")
        val port = server.start()
        val familyEmoji = "👨\u200D👩\u200D👧\u200D👦"
        val memberProfile = UserProfile(UserId("member-1"), "小明", familyEmoji)
        val firstClient = RoomClient(clock, memberProfile)
        val secondClient = RoomClient(clock, memberProfile)
        try {
            val out1 = firstClient.join("127.0.0.1", port, null)
            assertIs<JoinOutcome.Success>(out1)
            assertEquals(2, server.state.value.members.size)
            assertEquals(familyEmoji, server.state.value.members.first { it.userId == memberProfile.id }.avatar)

            // 房间已满，但同一个 UUID 重连必须成功且不被旧连接 finally 删掉
            val out2 = secondClient.join("127.0.0.1", port, null)
            assertIs<JoinOutcome.Success>(out2)
            delay(200)
            assertEquals(2, server.state.value.members.size, "同 UUID 重连后成员不得被旧会话退出清理删掉")
            assertTrue(server.state.value.members.any { it.userId == memberProfile.id })
        } finally {
            firstClient.leave()
            secondClient.leave()
            server.close("test")
        }
    }

    @Test
    fun `RoomClient 在未连接状态调用 leave 仍完整清理状态`() = runBlocking {
        val clock = FakeMonotonicClock(1_000_000_000L)
        val client = RoomClient(clock, UserProfile(UserId("u-1"), "测试", "🐼"))
        client.leave()
        assertEquals(RoomClient.ConnectionState.DISCONNECTED, client.connection.value)
        assertNull(client.room.value)
        assertNull(client.currentTicket())
    }

    @Test
    fun `浏览器成员标记 hasBrowserViewer、禁止申请共享并透传门户端口`() = runBlocking {
        val clock = FakeMonotonicClock(1_000_000_000L)
        val host = UserProfile(UserId("host-portal"), "房主", "🐼")
        val server = RoomServer(
            clock = clock,
            profile = host,
            roomName = "去中心化房",
            maxMembers = 4,
            hostAddress = "127.0.0.1",
            portalPort = 45763,
        )
        val port = server.start()
        val browserClient = RoomClient(clock, UserProfile(UserId("web-1"), "网页观众", "🦊"), isBrowser = true)
        try {
            val outcome = browserClient.join("127.0.0.1", port, null)
            assertIs<JoinOutcome.Success>(outcome)
            assertTrue(outcome.self.isBrowser, "浏览器加入的成员应标记 isBrowser=true")
            assertTrue(server.state.value.hasBrowserViewer, "服务端应感知房间内存在浏览器观众")
            assertEquals(45763, outcome.room.summary.portalPort)

            // 浏览器尝试发起共享申请必须被服务端拒绝
            browserClient.requestShare()
            delay(150)
            assertNull(server.state.value.pendingShareRequest, "浏览器成员不得触发共享申请")

            // 房主开始共享并上报本机门户端口，客户端应收到 sharerPortalPort
            server.hostSelfStartSharing(
                width = 1920, height = 1080, fps = 60, codec = "video/avc", bitrate = 12_000_000,
                hasAudio = true, sampleRate = 48_000, channels = 2, mediaPort = 52000,
                sharerAddress = "127.0.0.1", sharerPortalPort = 45763,
            )
            delay(150)
            assertEquals(45763, browserClient.room.value?.summary?.sharing?.sharerPortalPort)

            // 动态更新门户端口（例如关闭门户）应同步广播
            server.updatePortalPort(0)
            delay(150)
            assertEquals(0, browserClient.room.value?.summary?.portalPort)
            assertEquals(0, browserClient.room.value?.summary?.sharing?.sharerPortalPort)
        } finally {
            browserClient.leave()
            server.close("test")
        }
    }
}
