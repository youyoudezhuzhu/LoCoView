package com.jzh.locoview.feature.room

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ScreenShare
import androidx.compose.material.icons.rounded.Celebration
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.sp
import com.jzh.locoview.core.design.LcMotion
import com.jzh.locoview.core.design.LcShape
import com.jzh.locoview.core.design.LcSpace
import com.jzh.locoview.core.design.LiveDot
import com.jzh.locoview.core.design.onSurfaceFaintCompat
import com.jzh.locoview.core.model.MediaSourceType
import com.jzh.locoview.core.model.SharingState
import com.jzh.locoview.core.model.UserId

/**
 * 自己在这个房间里的共享处境。
 *
 * 为什么不是一堆 boolean：这四种状态互斥，用 boolean 组合会出现
 * `requested && approvedNotStarted` 这种无意义组合，UI 就会自相矛盾。
 */
enum class ShareRequestUiState {
    /** 房间空闲、没有待审批的申请 → 可以发起申请。 */
    CanRequest,

    /** 自己的申请正在等房主审批。 */
    Requested,

    /** 别人在等房主审批，自己暂时不能申请（协议只允许一个待审批）。 */
    WaitingOthers,

    /** 房主已同意、但还没真正开始推流。 */
    ApprovedNotStarted,
}

/**
 * 共享状态卡（需求 §13：房间等待页"含空状态设计，**不显示大面积空白播放器**"）。
 *
 * ## 未共享：引导卡
 *
 * 这一块是整个等待页的视觉主角，所以不是一块空白，而是一张**有设计的引导卡**：
 * 一个带光晕的图标台 + 一句主标题 + 三步说明 + 一个主按钮。
 *
 * 刻意**不做** 16:9 的黑色占位播放器——那既没有信息量，又让人误以为"画面坏了"。
 * 也刻意不用灰色虚线框：虚线框是"这里缺东西"的语义，而这里其实是
 * "还没轮到下一步"，语气应该更积极。
 *
 * ## 已共享：参数卡
 *
 * 参数全部来自 [SharingState] 的**实测值**（captureWidth/Height/fps/bitrate），
 * 不显示配置目标值。没上报的项直接不显示，绝不用配置值充数。
 */
@Composable
fun SharingStatusCard(
    sharing: SharingState,
    sharerNickname: String?,
    requestState: ShareRequestUiState,
    isHost: Boolean,
    onRequestShare: () -> Unit,
    onRespondShareRequest: (accept: Boolean) -> Unit,
    onStartSharing: () -> Unit,
    onStopSharing: () -> Unit,
    onWatch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    RoomCard(modifier = modifier.animateContentSize(tween(LcMotion.COLLAPSE_MS))) {
        if (sharing.active) {
            SharingActiveContent(
                sharing = sharing,
                sharerNickname = sharerNickname,
                requestState = requestState,
                onStopSharing = onStopSharing,
                onWatch = onWatch,
            )
        } else {
            SharingEmptyContent(
                requestState = requestState,
                isHost = isHost,
                onRequestShare = onRequestShare,
                onRespondShareRequest = onRespondShareRequest,
                onStartSharing = onStartSharing,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 未共享：引导卡
// ---------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SharingEmptyContent(
    requestState: ShareRequestUiState,
    isHost: Boolean,
    onRequestShare: () -> Unit,
    onRespondShareRequest: (accept: Boolean) -> Unit,
    onStartSharing: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ScreeningIcon()

        Spacer(Modifier.height(LcSpace.lg))

        Text(
            text = stringResource(R.string.sharing_empty_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(LcSpace.sm))
        Text(
            text = stringResource(R.string.sharing_empty_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            lineHeight = 19.sp,
        )

        Spacer(Modifier.height(LcSpace.xl))

        // 三步流程：顺序本身就是信息，所以用数字圈按行竖排（横排在小屏上会折行，
        // 折行后"1→2→3"的方向感就断了）
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(LcSpace.md),
        ) {
            StepPill(index = 1, labelRes = R.string.sharing_empty_step_1)
            StepPill(index = 2, labelRes = R.string.sharing_empty_step_2)
            StepPill(index = 3, labelRes = R.string.sharing_empty_step_3)
        }

        Spacer(Modifier.height(LcSpace.xl))

        SharingEmptyAction(
            requestState = requestState,
            isHost = isHost,
            onRequestShare = onRequestShare,
            onRespondShareRequest = onRespondShareRequest,
            onStartSharing = onStartSharing,
        )
    }
}

/**
 * 引导卡的图标台：一块暖色容器 + 一层从上往下的柔光。
 *
 * 为什么不是直接放一个大 Emoji：纯 Emoji 在深色底上看起来像"贴纸"，
 * 加一个容器和光晕之后它才像"银幕上的一束光"——这是整张卡的气质来源。
 */
@Composable
private fun ScreeningIcon() {
    val glow = MaterialTheme.colorScheme.primary
    Box(
        modifier = Modifier
            .size(RoomSize.heroTile)
            .clip(LcShape.radiusXl)
            .background(
                Brush.verticalGradient(
                    listOf(
                        MaterialTheme.colorScheme.primaryContainer,
                        MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                )
            ),
        contentAlignment = Alignment.Center,
    ) {
        // 极淡的内圈光晕：把注意力收到图标本身，而不是铺满整张卡
        Box(
            modifier = Modifier
                .size(RoomSize.heroTile - LcSpace.lg)
                .clip(CircleShape)
                .background(glow.copy(alpha = 0.10f)),
        )
        Text(text = "🎬", fontSize = 30.sp)
    }
}

/**
 * 引导卡底部的动作区：四种处境给四种形态。
 *
 * 这里遵守"**一个界面一个主操作**"：无论哪种处境，只有一个是实心强调色的，
 * 其余（拒绝、停止共享）走描边或纯文字。
 */
@Composable
private fun SharingEmptyAction(
    requestState: ShareRequestUiState,
    isHost: Boolean,
    onRequestShare: () -> Unit,
    onRespondShareRequest: (accept: Boolean) -> Unit,
    onStartSharing: () -> Unit,
) {
    when (requestState) {
        ShareRequestUiState.ApprovedNotStarted -> {
            // 房主已同意：这时"开始共享"是唯一有意义的动作
            StatusLine(
                title = stringResource(R.string.sharing_empty_you_are_sharer_title),
                body = stringResource(R.string.sharing_empty_you_are_sharer_body),
                emphasis = true,
            )
            Spacer(Modifier.height(LcSpace.lg))
            RoomPrimaryPill(
                text = stringResource(R.string.sharing_empty_start_sharing),
                onClick = onStartSharing,
                leadingIcon = Icons.AutoMirrored.Rounded.ScreenShare,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        ShareRequestUiState.CanRequest -> {
            RoomPrimaryPill(
                text = stringResource(R.string.sharing_empty_request),
                onClick = onRequestShare,
                leadingIcon = Icons.AutoMirrored.Rounded.ScreenShare,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        ShareRequestUiState.Requested -> {
            // 等待态**不该有实心按钮**：这时用户唯一能做的是等，
            // 一个亮着的按钮会让人反复点它。
            RoomSecondaryPill(
                text = stringResource(R.string.sharing_empty_requested),
                onClick = {},
                enabled = false,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        ShareRequestUiState.WaitingOthers -> {
            if (isHost) {
                // 房主应该直接看到"同意/拒绝"：申请是时限性事件，
                // 让他再去找一遍申请人在哪是不合理的。
                StatusLine(
                    title = stringResource(R.string.sharing_empty_pending_other),
                    body = null,
                    emphasis = false,
                )
                Spacer(Modifier.height(LcSpace.lg))
                Row(horizontalArrangement = Arrangement.spacedBy(LcSpace.sm)) {
                    RoomPrimaryPill(
                        text = stringResource(R.string.sharing_request_accept),
                        onClick = { onRespondShareRequest(true) },
                        modifier = Modifier.weight(1f),
                    )
                    RoomSecondaryPill(
                        text = stringResource(R.string.sharing_request_decline),
                        onClick = { onRespondShareRequest(false) },
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                StatusLine(
                    title = stringResource(R.string.sharing_empty_pending_other),
                    body = null,
                    emphasis = false,
                )
            }
        }
    }
}

/** 卡内的小状态块：一句主文案 + 可选说明，[emphasis] 时主文案用强调色。 */
@Composable
private fun StatusLine(title: String, body: String?, emphasis: Boolean) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = if (emphasis) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        if (body != null) {
            Spacer(Modifier.height(LcSpace.xs))
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                lineHeight = 19.sp,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 已共享：参数卡
// ---------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SharingActiveContent(
    sharing: SharingState,
    sharerNickname: String?,
    requestState: ShareRequestUiState,
    onStopSharing: () -> Unit,
    onWatch: () -> Unit,
) {
    val metricsReady = sharing.hasMetrics()
    val sharer = sharerNickname ?: stringResource(R.string.room_waiting_role_sharer)

    Row(verticalAlignment = Alignment.CenterVertically) {
        LiveDot(size = RoomSize.iconXs / 2, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(LcSpace.sm))
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.sharing_active_by, sharer),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(LcSpace.xxs))
            Text(
                text = if (metricsReady) {
                    stringResource(R.string.sharing_active_quality, sharing.qualityLabel)
                } else {
                    stringResource(R.string.sharing_active_preparing)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceFaintCompat,
            )
        }
    }

    Spacer(Modifier.height(LcSpace.lg))

    // 全靠实测值：分辨率/FPS/码率/音频。没上报的项不显示，绝不用配置目标值充数。
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(LcSpace.sm),
        verticalArrangement = Arrangement.spacedBy(LcSpace.sm),
    ) {
        if (metricsReady) {
            InfoPill(
                text = stringResource(
                    R.string.sharing_active_resolution,
                    sharing.captureWidth,
                    sharing.captureHeight,
                ),
                emphasized = true,
            )
        }
        if (sharing.captureFps > 0) {
            InfoPill(text = stringResource(R.string.sharing_active_fps, sharing.captureFps))
        }
        if (sharing.bitrateBps > 0) {
            InfoPill(text = stringResource(R.string.sharing_active_bitrate, formatMbps(sharing.bitrateBps)))
        }
        if (sharing.hasAudio && sharing.audioSampleRate > 0) {
            InfoPill(text = stringResource(R.string.sharing_active_audio, formatKhz(sharing.audioSampleRate)))
        } else {
            InfoPill(text = stringResource(R.string.sharing_active_no_audio))
        }
        if (sharing.sourceType != MediaSourceType.SCREEN) {
            // 第一阶段只有 SCREEN；其余是扩展位，先把类型露出来，避免以后 UI 悄悄骗人
            InfoPill(text = sharing.sourceType.name)
        }
    }

    Spacer(Modifier.height(LcSpace.xl))

    Row(horizontalArrangement = Arrangement.spacedBy(LcSpace.sm)) {
        // 这里刻意用**描边**而不是实心：同一屏的底部操作栏里已经有一个实心的
        // "开始观看"（那是常驻主入口）。两个实心强调色按钮同时出现在屏幕上，
        // 观众就不知道该看哪一个——"一束光"原则。
        RoomSecondaryPill(
            text = stringResource(R.string.sharing_active_watch),
            onClick = onWatch,
            leadingIcon = Icons.Rounded.PlayArrow,
            modifier = Modifier.weight(1f),
        )
        // 停止共享只给共享者（PRD §6：共享者才有开始/停止权限）。
        // 其他人看到"停止共享"会以为自己能替别人关掉，是纯粹的误导。
        if (requestState == ShareRequestUiState.ApprovedNotStarted) {
            RoomSecondaryPill(
                text = stringResource(R.string.sharing_active_stop),
                onClick = onStopSharing,
                danger = true,
            )
        }
    }
}

/**
 * 共享申请横幅（房主视角）：显示"XX 申请共享" + 同意/拒绝。
 *
 * 单独做成横幅而不是塞进卡片：申请是**有时效**的事件，横幅出现在内容顶部
 * 最容易被看到；卡片里的按钮在滚动时会跑掉。
 *
 * 视觉上用"强调容器底 + 不透明描边"而不是实心强调色：
 * 这是一条**通知**，不是这个界面的主操作——主操作永远是"开始观看"。
 */
@Composable
fun ShareRequestBanner(
    applicantNickname: String,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    modifier: Modifier = Modifier,
) {
    RoomCard(modifier = modifier, selected = true) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Rounded.Celebration,
                contentDescription = null,
                modifier = Modifier.size(RoomSize.iconSm),
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Spacer(Modifier.width(LcSpace.sm))
            Text(
                text = stringResource(R.string.sharing_request_banner, applicantNickname),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(LcSpace.md))
        Row(horizontalArrangement = Arrangement.spacedBy(LcSpace.sm)) {
            RoomPrimaryPill(
                text = stringResource(R.string.sharing_request_accept),
                onClick = onAccept,
                modifier = Modifier.weight(1f),
            )
            RoomSecondaryPill(
                text = stringResource(R.string.sharing_request_decline),
                onClick = onDecline,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Preview
// ---------------------------------------------------------------------------

@Preview(name = "共享卡 · 未共享（可申请）", showBackground = true, widthDp = 380, heightDp = 520)
@Composable
private fun SharingEmptyPreview() {
    RoomPreviewSurface {
        SharingStatusCard(
            sharing = SharingState(),
            sharerNickname = null,
            requestState = ShareRequestUiState.CanRequest,
            isHost = false,
            onRequestShare = {},
            onRespondShareRequest = {},
            onStartSharing = {},
            onStopSharing = {},
            onWatch = {},
            modifier = Modifier.padding(LcSpace.pageH),
        )
    }
}

@Preview(name = "共享卡 · 已共享（真实参数）", showBackground = true, widthDp = 380, heightDp = 320)
@Composable
private fun SharingActivePreview() {
    RoomPreviewSurface {
        SharingStatusCard(
            sharing = SharingState(
                active = true,
                sharerId = UserId("host"),
                captureWidth = 1920,
                captureHeight = 1080,
                captureFps = 60,
                codecMime = "video/avc",
                bitrateBps = 6_000_000,
                hasAudio = true,
                audioSampleRate = 48_000,
                audioChannels = 2,
            ),
            sharerNickname = "安静的放映员",
            requestState = ShareRequestUiState.CanRequest,
            isHost = false,
            onRequestShare = {},
            onRespondShareRequest = {},
            onStartSharing = {},
            onStopSharing = {},
            onWatch = {},
            modifier = Modifier.padding(LcSpace.pageH),
        )
    }
}

@Preview(name = "共享卡 · 已通过但未开始推流", showBackground = true, widthDp = 380, heightDp = 520)
@Composable
private fun SharingApprovedPreview() {
    RoomPreviewSurface {
        SharingStatusCard(
            sharing = SharingState(),
            sharerNickname = null,
            requestState = ShareRequestUiState.ApprovedNotStarted,
            isHost = false,
            onRequestShare = {},
            onRespondShareRequest = {},
            onStartSharing = {},
            onStopSharing = {},
            onWatch = {},
            modifier = Modifier.padding(LcSpace.pageH),
        )
    }
}

@Preview(name = "共享申请横幅 · 房主视角", showBackground = true, widthDp = 380, heightDp = 180)
@Composable
private fun ShareRequestBannerPreview() {
    RoomPreviewSurface {
        ShareRequestBanner(
            applicantNickname = "阿狸",
            onAccept = {},
            onDecline = {},
            modifier = Modifier.padding(LcSpace.pageH),
        )
    }
}
