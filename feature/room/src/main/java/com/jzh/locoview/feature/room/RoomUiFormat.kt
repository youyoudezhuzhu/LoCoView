package com.jzh.locoview.feature.room

import androidx.annotation.StringRes
import com.jzh.locoview.core.model.Member
import com.jzh.locoview.core.model.RoomRole
import com.jzh.locoview.core.model.SharingState

/**
 * 房间界面共用的排序与格式化。
 *
 * 为什么单独抽出来：房间等待页、成员弹层、共享卡都要用同一套"谁排前面""画质怎么写"，
 * 三处各写一遍必然出现"成员列表里房主在中间、网格里房主在最后"这种不一致。
 */

/** 房主 → 共享者 → 其他，同级按加入时间。顺序固定，避免状态刷新时头像乱跳。 */
fun orderedMembers(members: List<Member>): List<Member> = members.sortedWith(
    compareBy<Member>(
        { it.role != RoomRole.HOST },
        { it.role != RoomRole.SHARER },
        { it.joinedAtMs },
        { it.userId.value },
    )
)

/** 角色徽章文案资源。MEMBER 没有徽章，用 null 表达"不显示"。 */
@StringRes
fun roleBadgeRes(role: RoomRole): Int? = when (role) {
    RoomRole.HOST -> R.string.room_waiting_role_host
    RoomRole.SHARER -> R.string.room_waiting_role_sharer
    RoomRole.MEMBER -> null
}

/** 码率展示：bps → Mbps，保留一位小数。0 表示还没上报，交给调用方决定是否隐藏。 */
fun formatMbps(bitrateBps: Int): Double = bitrateBps / 1_000_000.0

/** 采样率展示：Hz → kHz。 */
fun formatKhz(sampleRateHz: Int): Double = sampleRateHz / 1000.0

/**
 * 共享是否"真的已经开始"。
 *
 * [SharingState.active] 只表示房主已批准、共享者已上报开始；
 * 但采集参数可能还没填（上报前为 0），这时 UI 应显示"准备中"而不是 "0 × 0"。
 */
fun SharingState.hasMetrics(): Boolean = active && captureWidth > 0 && captureHeight > 0
