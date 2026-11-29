package com.jzh.locoview.feature.room

import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ScreenShare
import androidx.compose.material.icons.rounded.Celebration
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
 * 未共享时这里是一张引导卡：说明 + 三步流程 + 一个明确的主操作。
 * 刻意**不做**一个 16:9 的黑色占位播放器——那既没有信息量，又让人误以为"画面坏了"。
 *
 * 已共享时卡片变成"共享者 + 真实参数 + 开始观看"，参数全部来自
 * [SharingState] 的实测值（captureWidth/Height/fps/bitrate），不显示配置目标值。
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
    RoomCard(modifier = modifier.animateContentSize()) {
        if (sharing.active) {
            SharingActiveContent(
                sharing = sharing,
                sharerNickname = sharerNickname,
                requestState = requestState,
                onStartSharing = onStartSharing,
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
    Row(verticalAlignment = Alignment.CenterVertically) {
        // 图标框：用 primaryContainer 做点缀，而不是整张卡都上强调色
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text("🎬", fontSize = 24.sp)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.sharing_empty_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.sharing_empty_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    Spacer(Modifier.height(16.dp))

    // 三步流程：顺序本身就是信息，所以用数字圈 + 箭头，而不是三个并排 chip
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        StepPill(1, R.string.sharing_empty_step_1)
        StepPill(2, R.string.sharing_empty_step_2)
        StepPill(3, R.string.sharing_empty_step_3)
    }

    Spacer(Modifier.height(18.dp))

    when (requestState) {
        ShareRequestUiState.ApprovedNotStarted -> {
            // 房主已同意：这时"开始共享"是唯一有意义的动作
            Column {
                Text(
                    text = stringResource(R.string.sharing_empty_you_are_sharer_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.sharing_empty_you_are_sharer_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = onStartSharing,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.ScreenShare,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.sharing_empty_start_sharing))
                }
            }
        }

        ShareRequestUiState.CanRequest -> {
            Button(
                onClick = onRequestShare,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.ScreenShare,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.sharing_empty_request))
            }
        }

        ShareRequestUiState.Requested -> {
            OutlinedButton(
                onClick = {},
                enabled = false,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.sharing_empty_requested))
            }
        }

        ShareRequestUiState.WaitingOthers -> {
            // 别人的申请在等房主：房主应该直接看到"同意/拒绝"，其他人只看到状态
            if (isHost) {
                Column {
                    Text(
                        text = stringResource(R.string.sharing_empty_pending_other),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { onRespondShareRequest(true) },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.sharing_request_accept)) }
                        OutlinedButton(
                            onClick = { onRespondShareRequest(false) },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.sharing_request_decline)) }
                    }
                }
            } else {
                Text(
                    text = stringResource(R.string.sharing_empty_pending_other),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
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
    onStartSharing: () -> Unit,
    onStopSharing: () -> Unit,
    onWatch: () -> Unit,
) {
    val metricsReady = sharing.hasMetrics()
    val sharer = sharerNickname ?: stringResource(R.string.room_waiting_role_sharer)

    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(MaterialTheme.colorScheme.primary),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = stringResource(R.string.sharing_active_by, sharer),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = if (metricsReady) {
                stringResource(R.string.sharing_active_quality, sharing.qualityLabel)
            } else {
                stringResource(R.string.sharing_active_preparing)
            },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }

    Spacer(Modifier.height(12.dp))

    // 全靠实测值：分辨率/FPS/码率/音频。没上报的项不显示，绝不用配置目标值充数。
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (metricsReady) {
            InfoPill(
                text = stringResource(
                    R.string.sharing_active_resolution,
                    sharing.captureWidth,
                    sharing.captureHeight,
                ),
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

    Spacer(Modifier.height(16.dp))

    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            onClick = onWatch,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.weight(1f),
        ) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.sharing_active_watch))
        }
        if (requestState == ShareRequestUiState.ApprovedNotStarted) {
            // 已被批准但还没开始推流：这里也允许再次进入"开始共享"
            OutlinedButton(
                onClick = onStartSharing,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(R.string.sharing_empty_start_sharing)) }
        }
        TextButton(onClick = onStopSharing, shape = RoundedCornerShape(14.dp)) {
            Text(stringResource(R.string.sharing_active_stop))
        }
    }
}

/**
 * 共享申请横幅（房主视角）：显示"XX 申请共享"+ 同意/拒绝。
 *
 * 单独做成横幅而不是塞进卡片：申请是**有时效**的事件，横幅出现在内容顶部
 * 最容易被看到；卡片里的按钮在滚动时会跑掉。
 */
@Composable
fun ShareRequestBanner(
    applicantNickname: String,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Rounded.Celebration,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.sharing_request_banner, applicantNickname),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onAccept,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.sharing_request_accept)) }
                OutlinedButton(
                    onClick = onDecline,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.sharing_request_decline)) }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Preview
// ---------------------------------------------------------------------------

@Preview(name = "共享卡 · 未共享（可申请）", showBackground = true, widthDp = 380)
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
            modifier = Modifier.padding(horizontal = 20.dp),
        )
    }
}

@Preview(name = "共享卡 · 已共享（真实参数）", showBackground = true, widthDp = 380)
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
            modifier = Modifier.padding(horizontal = 20.dp),
        )
    }
}

@Preview(name = "共享卡 · 已通过但未开始推流", showBackground = true, widthDp = 380)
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
            modifier = Modifier.padding(horizontal = 20.dp),
        )
    }
}
