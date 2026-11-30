package com.jzh.locoview.feature.room

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import com.jzh.locoview.core.design.LcShape
import com.jzh.locoview.core.design.LcSpace
import com.jzh.locoview.core.design.onSurfaceFaintCompat

/**
 * 手动输入 `IP:端口` 加入房间的可变状态。
 *
 * 与 [CreateRoomFormState] 同样的理由：字段少但都独立变化，
 * 逐个 hoist 不如一个 @Stable 状态对象；仍然不发请求，`connecting` / `errorMessage`
 * 由调用方写回，所以 `@Preview` 可以摆任意状态。
 */
@Stable
class JoinByIpState(
    initialInput: String = "",
) {
    var input by mutableStateOf(initialInput)

    /** 正在连接（按钮变 loading、禁止重复点）。 */
    var connecting by mutableStateOf(false)

    /** 连接失败的提示（由调用方本地化后写回）。 */
    var errorMessage by mutableStateOf<String?>(null)

    /** 用户是否已经编辑过：没编辑过时不抢先报错，避免一进对话框就红一片。 */
    var touched by mutableStateOf(false)
}

@Composable
fun rememberJoinByIpState(initialInput: String = ""): JoinByIpState =
    remember(initialInput) { JoinByIpState(initialInput) }

/**
 * 手动输入 `IP:端口` 的对话框。
 *
 * 为什么必须有这个入口（需求 §5）：UDP 广播在 AP 隔离的公共 Wi-Fi、
 * 部分企业路由、以及某些双频合一路由器上会被吞掉；这时"让用户手输地址"
 * 是唯一不依赖发现的兜底路径，所以它不能藏在三级菜单里。
 *
 * 设计取舍：
 * - 一个输入框解决 IP + 端口，而不是两个框：用户手里的信息就是一串 `192.168.1.20:8888`，
 *   拆成两个框等于逼他自己解析；
 * - 地址用**等宽字体**：IP 里数字和点交替，等宽字体下更容易一眼核对有没有输错一位；
 * - IPv6 提示常驻而不是只在出错时出现：`[fe80::1]:8888` 这种写法没人猜得出来；
 * - 最近使用记录用 pill 一次点击填入，这是重复加入同一台设备的高频路径。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun JoinByIpDialog(
    state: JoinByIpState,
    recentAddresses: List<RoomAddress>,
    onConnect: (RoomAddress) -> Unit,
    onDismiss: () -> Unit,
) {
    val parseResult = RoomAddresses.parse(state.input)
    // 只有"用户动过输入"或"点了连接失败"时才展示错误
    val showError = state.touched && parseResult !is AddressParseResult.Valid &&
        parseResult !is AddressParseResult.Empty
    val focusManager = LocalFocusManager.current

    val submit: () -> Unit = {
        state.touched = true
        val result = RoomAddresses.parse(state.input)
        if (result is AddressParseResult.Valid) {
            focusManager.clearFocus()
            onConnect(result.address)
        }
    }

    RoomDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.join_ip_title),
        message = stringResource(R.string.join_ip_hint),
        confirmText = stringResource(
            if (state.connecting) R.string.join_ip_connecting else R.string.join_ip_connect
        ),
        onConfirm = submit,
        confirmEnabled = !state.connecting && state.input.isNotBlank(),
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onDismiss,
    ) {
        RoomTextField(
            value = state.input,
            onValueChange = {
                state.touched = true
                // 地址里不可能有换行；顺手挡掉粘贴进来的换行符
                state.input = it.replace("\n", "").replace("\r", "")
            },
            label = stringResource(R.string.join_ip_label),
            placeholder = stringResource(R.string.join_ip_placeholder),
            isError = showError,
            leadingIcon = Icons.Rounded.Link,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            supportingText = when {
                showError -> addressProblemMessage(parseResult)
                else -> stringResource(R.string.join_ip_ipv6_note)
            },
            supportingIsError = showError,
            // 等宽字体：IP 里数字和点交替，等宽下更容易一眼核对有没有输错一位
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        )

        if (state.errorMessage != null) {
            Spacer(Modifier.height(LcSpace.md))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(LcShape.radiusSm)
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(horizontal = LcSpace.md, vertical = LcSpace.sm),
            ) {
                Text(
                    text = state.errorMessage.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }

        if (recentAddresses.isNotEmpty()) {
            Spacer(Modifier.height(LcSpace.xl))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.History,
                    contentDescription = null,
                    modifier = Modifier.size(RoomSize.iconXs),
                    tint = MaterialTheme.colorScheme.onSurfaceFaintCompat,
                )
                Spacer(Modifier.width(LcSpace.sm))
                Text(
                    text = stringResource(R.string.join_ip_recent),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(LcSpace.sm))
            // 最近记录最多 3 条：多了会把对话框撑高，而真正的输入框会被挤走
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(LcSpace.sm),
                verticalArrangement = Arrangement.spacedBy(LcSpace.sm),
            ) {
                for (address in recentAddresses.take(3)) {
                    Box(
                        modifier = Modifier
                            .clip(LcShape.pill)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .clickable {
                                state.touched = false
                                state.errorMessage = null
                                state.input = address.display
                            }
                            .padding(horizontal = LcSpace.md, vertical = LcSpace.sm),
                    ) {
                        MonoText(
                            text = address.display,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/** 解析失败 → 本地化文案。每种失败给不同提示，否则用户只能反复试。 */
@Composable
private fun addressProblemMessage(result: AddressParseResult): String = when (result) {
    AddressParseResult.Empty -> stringResource(R.string.join_ip_error_empty_host)
    AddressParseResult.MissingPort -> stringResource(R.string.join_ip_error_missing_port)
    AddressParseResult.BadPort -> stringResource(R.string.join_ip_error_bad_port)
    AddressParseResult.BadIpv6 -> stringResource(R.string.join_ip_error_bad_ipv6)
    AddressParseResult.BadHost -> stringResource(R.string.join_ip_error_bad_host)
    is AddressParseResult.Valid -> stringResource(R.string.join_ip_ipv6_note)
}

// ---------------------------------------------------------------------------
// Preview
// ---------------------------------------------------------------------------

@Preview(name = "输入 IP · 正常", showBackground = true, widthDp = 380, heightDp = 460)
@Composable
private fun JoinByIpDialogPreview() {
    RoomPreviewSurface {
        JoinByIpDialog(
            state = rememberJoinByIpState(initialInput = "192.168.1.20:8888"),
            recentAddresses = listOf(RoomAddress("192.168.1.20", 8888)),
            onConnect = {},
            onDismiss = {},
        )
    }
}

@Preview(name = "输入 IP · 错误提示", showBackground = true, widthDp = 380, heightDp = 420)
@Composable
private fun JoinByIpDialogErrorPreview() {
    // touched = true 才会有红字：预览里手动摆出"用户已经输错过"的状态
    val state = rememberJoinByIpState(initialInput = "fe80::1")
    state.touched = true
    RoomPreviewSurface {
        JoinByIpDialog(
            state = state,
            recentAddresses = emptyList(),
            onConnect = {},
            onDismiss = {},
        )
    }
}
