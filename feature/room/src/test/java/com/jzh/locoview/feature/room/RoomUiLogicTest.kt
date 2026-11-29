package com.jzh.locoview.feature.room

import com.jzh.locoview.core.model.ChatMessage
import com.jzh.locoview.core.model.Member
import com.jzh.locoview.core.model.RoomRole
import com.jzh.locoview.core.model.RoomState
import com.jzh.locoview.core.model.RoomSummary
import com.jzh.locoview.core.model.SharingState
import com.jzh.locoview.core.model.UserId
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [shareRequestState] 的状态推导。
 *
 * 为什么要测：这个函数决定房间等待页上**那一个主按钮**长什么样
 * （申请 / 等待中 / 开始共享）。协议里"同时只允许一个待审批申请"的规则
 * 如果不在这里对上，用户会看到可以点但点了被拒的按钮。
 */
class ShareRequestStateTest {

    private val host = UserId("host")
    private val me = UserId("me")
    private val other = UserId("other")

    private fun room(
        sharing: SharingState = SharingState(),
        sharerId: UserId? = null,
        pending: UserId? = null,
    ): RoomState = RoomState(
        summary = RoomSummary(
            roomId = "ABC123",
            name = "测试房间",
            hostId = host,
            hostNickname = "房主",
            hostAvatar = "🐼",
            memberCount = 3,
            maxMembers = 8,
            hasPassword = false,
            sharing = sharing,
            hostAddress = "192.168.1.2",
            controlPort = 8888,
            mediaPort = 8889,
        ),
        members = listOf(
            Member(host, "房主", "🐼", RoomRole.HOST, 0L, 0L),
            Member(me, "我", "🐱", RoomRole.MEMBER, 1L, 1L),
            Member(other, "别人", "🦊", RoomRole.MEMBER, 2L, 2L),
        ),
        sharerId = sharerId,
        pendingShareRequest = pending,
    )

    @Test
    fun `空闲时可以申请`() {
        assertEquals(ShareRequestUiState.CanRequest, shareRequestState(room(), me))
    }

    @Test
    fun `自己的申请在等审批`() {
        assertEquals(ShareRequestUiState.Requested, shareRequestState(room(pending = me), me))
    }

    @Test
    fun `别人的申请在等审批时不能插队`() {
        assertEquals(ShareRequestUiState.WaitingOthers, shareRequestState(room(pending = other), me))
    }

    @Test
    fun `已被指定为共享者但还没开始推流`() {
        val state = shareRequestState(room(sharerId = me), me)
        assertEquals(ShareRequestUiState.ApprovedNotStarted, state)
    }

    @Test
    fun `别人已在共享时自己的按钮状态交给共享卡处理`() {
        // 已 active 时卡片走"已共享"分支，不展示申请按钮；
        // 这里锁定返回值不随 active 变化而漂移，避免两处逻辑打架
        val sharing = SharingState(active = true, sharerId = other, captureWidth = 1280, captureHeight = 720)
        assertEquals(ShareRequestUiState.CanRequest, shareRequestState(room(sharing = sharing, sharerId = other), me))
    }

    @Test
    fun `自己正在共享时也算已批准`() {
        // 共享中途重进房间：sharing.active=true 且 sharer==我，应仍显示"你是共享者"
        val sharing = SharingState(active = true, sharerId = me, captureWidth = 1920, captureHeight = 1080)
        assertEquals(ShareRequestUiState.ApprovedNotStarted, shareRequestState(room(sharing = sharing, sharerId = me), me))
    }

    @Test
    fun `自己不在成员列表时不崩也不误判`() {
        assertEquals(ShareRequestUiState.CanRequest, shareRequestState(room(), null))
    }
}

/** 成员排序：房主 → 共享者 → 按加入时间。顺序不稳会让头像在每次状态刷新时乱跳。 */
class OrderedMembersTest {

    @Test
    fun `房主排第一共享者排第二其余按加入时间`() {
        val members = listOf(
            Member(UserId("c"), "C", "🐱", RoomRole.MEMBER, 30L, 0L),
            Member(UserId("s"), "S", "🦊", RoomRole.SHARER, 20L, 0L),
            Member(UserId("h"), "H", "🐼", RoomRole.HOST, 10L, 0L),
            Member(UserId("d"), "D", "🐶", RoomRole.MEMBER, 5L, 0L),
        )
        val ordered = orderedMembers(members).map { it.userId.value }
        // 房主 → 共享者 → MEMBER 里 joinedAtMs 小的先
        assertEquals(listOf("h", "s", "d", "c"), ordered)
    }

    @Test
    fun `空列表安全`() {
        assertEquals(emptyList<Member>(), orderedMembers(emptyList()))
    }
}

/** 展示格式化：码率/采样率换算，以及"参数是否已上报"的判断。 */
class RoomUiFormatTest {

    @Test
    fun `码率换算成 Mbps`() {
        assertEquals(6.0, formatMbps(6_000_000), 0.0001)
        assertEquals(3.5, formatMbps(3_500_000), 0.0001)
        assertEquals(0.0, formatMbps(0), 0.0001)
    }

    @Test
    fun `采样率换算成 kHz`() {
        assertEquals(48.0, formatKhz(48_000), 0.0001)
        assertEquals(44.1, formatKhz(44_100), 0.0001)
    }

    @Test
    fun `未上报参数时不算有指标`() {
        // active 但宽高为 0：共享卡应显示"准备中"，不能显示 0×0
        assertEquals(false, SharingState(active = true).hasMetrics())
        assertEquals(false, SharingState(active = false, captureWidth = 1920, captureHeight = 1080).hasMetrics())
        assertEquals(true, SharingState(active = true, captureWidth = 1920, captureHeight = 1080).hasMetrics())
    }

    @Test
    fun `普通成员没有徽章资源`() {
        assertEquals(null, roleBadgeRes(RoomRole.MEMBER))
        assertEquals(R.string.room_waiting_role_host, roleBadgeRes(RoomRole.HOST))
        assertEquals(R.string.room_waiting_role_sharer, roleBadgeRes(RoomRole.SHARER))
    }

    @Test
    fun `纯 Emoji 消息被识别为快捷互动`() {
        // 聊天行的字号依赖这个判断，UI 才会把"笑死"放大显示
        assertEquals(true, ChatMessage.looksLikeEmojiOnly("🍿"))
        assertEquals(false, ChatMessage.looksLikeEmojiOnly("好看"))
    }
}
