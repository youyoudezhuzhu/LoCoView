package com.jzh.locoview.core.model

import kotlinx.serialization.Serializable

/** 房间内角色。房主不一定同时是共享者。 */
@Serializable
enum class RoomRole {
    /** 房主：可管理房间、审批共享、移除成员、关闭房间。 */
    HOST,

    /** 当前共享者：可直接控制采集参数。同一房间同时只有一个。 */
    SHARER,

    /** 普通成员：观看、发言、申请共享。 */
    MEMBER,
}

@Serializable
data class Member(
    val userId: UserId,
    val nickname: String,
    val avatar: String,
    val role: RoomRole,
    /** 加入时刻（房主单调时钟，毫秒）。用于排序与"新成员"提示。 */
    val joinedAtMs: Long,
    /** 最近一次心跳/消息时刻（房主单调时钟，毫秒）。 */
    val lastSeenMs: Long,
    /** 该成员是否已成功加入媒体分发（用于统计"正在观看人数"）。 */
    val watchingMedia: Boolean = false,
    /** 该成员是否为浏览器观众（只能观看，且需要 H.264 视频流）。 */
    val isBrowser: Boolean = false,
) {
    val isHost: Boolean get() = role == RoomRole.HOST
    val isSharer: Boolean get() = role == RoomRole.SHARER
}

/** 媒体来源类型。第一阶段只实现 [SCREEN]，其余为扩展位。 */
@Serializable
enum class MediaSourceType {
    /** 屏幕共享 + 系统内部音频（第一阶段唯一实现）。 */
    SCREEN,

    /** 本地视频文件（预留）。 */
    LOCAL_FILE,

    /** 网络视频（预留）。 */
    NETWORK,

    /** NAS 媒体库（预留）。 */
    NAS,

    /** 外部推流（预留）。 */
    EXTERNAL_STREAM,
}

/** 当前共享的运行时状态。 */
@Serializable
data class SharingState(
    val active: Boolean = false,
    val sharerId: UserId? = null,
    val sourceType: MediaSourceType = MediaSourceType.SCREEN,
    /** 实际采集分辨率（不是配置目标值——必须上报真实值）。 */
    val captureWidth: Int = 0,
    val captureHeight: Int = 0,
    /** 实际采集帧率。 */
    val captureFps: Int = 0,
    /** 实际编码格式，如 "video/avc" / "video/hevc"。 */
    val codecMime: String = "",
    /** 实际编码码率（bps）。 */
    val bitrateBps: Int = 0,
    /** 是否包含音频。 */
    val hasAudio: Boolean = false,
    val audioSampleRate: Int = 0,
    val audioChannels: Int = 0,
    /** 共享者在本局域网的地址（共享者可能不是房主，观看者必须直连它）。 */
    val sharerAddress: String = "",
    /** 音频时间戳基准与视频是否同一单调时钟。 */
    val startedAtMs: Long = 0,
    /**
     * 共享者的媒体接收端口（观看者向这里订阅）。
     *
     * 注意：共享者**不一定是房主**，所以不能复用 `RoomSummary.mediaPort`；
     * 这个端口由共享者自己绑定后上报，观看者据此订阅。
     * 端口只对持票据者响应（见 MediaHub）。
     */
    val mediaPort: Int = 0,
    /** 共享者本机的浏览器门户 HTTP 端口（>0 时浏览器可直连共享者避免三角中转）。 */
    val sharerPortalPort: Int = 0,
) {
    /** 用于 UI 展示的档位标签（根据实际参数推断，而不是配置值）。 */
    val qualityLabel: String
        get() {
            // 竖屏共享时 height 是长边（例如 1080×1920），档位应按短边判断。
            val shortSide = minOf(captureWidth, captureHeight)
            return when {
                !active -> "未共享"
                shortSide >= 1440 -> "极清 ${shortSide}P"
                shortSide >= 1080 && captureFps >= 50 -> "超清 1080P60"
                shortSide >= 1080 -> "高清 1080P"
                shortSide >= 720 -> "流畅 720P"
                shortSide > 0 -> "${shortSide}P"
                else -> "准备中"
            }
        }
}

/** 房间摘要：用于局域网发现列表展示，必须足够小（UDP 单包）。 */
@Serializable
data class RoomSummary(
    val roomId: String,
    val name: String,
    val hostId: UserId,
    val hostNickname: String,
    val hostAvatar: String,
    val memberCount: Int,
    val maxMembers: Int,
    val hasPassword: Boolean,
    val sharing: SharingState,
    /** 房主 IP（IPv4 或 IPv6 字面量），用于直连兜底。 */
    val hostAddress: String,
    /** 房主控制端口。 */
    val controlPort: Int,
    /** 房主媒体端口（TCP）。 */
    val mediaPort: Int,
    /** 是否允许新成员加入。 */
    val open: Boolean = true,
    /** 摘要生成时刻（房主单调时钟毫秒），用于判新旧。 */
    val updatedAtMs: Long = 0,
    /** 房主本机的浏览器门户 HTTP 端口（>0 时浏览器可直接连接房主门户）。 */
    val portalPort: Int = 0,
)

/**
 * 局域网内的在线浏览器门户节点。
 *
 * 每个开启门户的 Android 客户端都会广播该轻量报文，用于：
 * 1. 去中心化确定性选主（决定由谁响应 `locoview.local`）；
 * 2. 浏览器前端缓存所有在线节点并在当前入口离线时自动故障切换。
 */
@Serializable
data class PortalPeer(
    val nodeId: String,
    val hostAddress: String,
    val portalPort: Int,
    val startedAtMs: Long = 0,
)

/** 房间完整状态：只有成功加入后才能拿到。 */
@Serializable
data class RoomState(
    val summary: RoomSummary,
    val members: List<Member>,
    val sharerId: UserId? = null,
    /** 当前共享申请（最多一个待审批）。 */
    val pendingShareRequest: UserId? = null,
    /** 房间创建时刻（房主单调时钟毫秒）。 */
    val createdAtMs: Long = 0,
    /** 状态版本号，单调递增；客户端丢弃旧版本。 */
    val revision: Long = 0,
    /**
     * 房间媒体访问令牌（只随加入后的 RoomState 下发，绝不进入局域网广播）。
     * 共享者用它在自己的媒体端口校验观看者，从而支持"共享者不是房主"。
     */
    val mediaToken: String = "",
    /** 房间级统一同步/稳定性模式（REALTIME / SYNC / STABLE），确保所有接收端蓄水池一致以保持多端同步。 */
    val syncMode: String = "SYNC",
) {
    /** 房间内是否存在至少一位浏览器观众（共享者据此按需切换为 H.264）。 */
    val hasBrowserViewer: Boolean
        get() = members.any { it.isBrowser }
}

/** 加入房间的结果。 */
sealed interface JoinOutcome {
    data class Success(val room: RoomState, val self: Member) : JoinOutcome
    data object WrongPassword : JoinOutcome
    data object RoomFull : JoinOutcome
    data object RoomClosed : JoinOutcome
    data object Rejected : JoinOutcome
    data class Failed(val reason: String) : JoinOutcome
}
