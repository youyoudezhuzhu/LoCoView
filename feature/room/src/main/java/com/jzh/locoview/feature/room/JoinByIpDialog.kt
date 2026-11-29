package com.jzh.locoview.feature.room

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp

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
 * - IPv6 提示常驻而不是只在出错时出现：`[fe80::1]:8888` 这种写法没人猜得出来；
 * - 最近使用记录用 chip 一次点击填入，这是重复加入同一台设备的高频路径。
 */
@Composable
fun JoinByIpDialog(
    state: JoinByIpState,
    recentAddresses: List<RoomAddress>,
    onInputChange: (String) -> Unit,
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

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.join_ip_title)) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.join_ip_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = state.input,
                    onValueChange = {
                        state.touched = true
                        // 地址里不可能有换行；顺手挡掉粘贴进来的空白尾巴
                        onInputChange(it.replace("\n", "").replace("\r", ""))
                    },
                    label = { Text(stringResource(R.string.join_ip_label)) },
                    placeholder = { Text(stringResource(R.string.join_ip_placeholder)) },
                    singleLine = true,
                    isError = showError,
                    shape = RoundedCornerShape(14.dp),
                    leadingIcon = {
                        Icon(
                            Icons.Rounded.Link,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    supportingText = {
                        Text(
                            text = when {
                                showError -> addressProblemMessage(parseResult)
                                else -> stringResource(R.string.join_ip_ipv6_note)
                            },
                            color = if (showError) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                if (state.errorMessage != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = state.errorMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                if (recentAddresses.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.History,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.join_ip_recent),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    // 最近记录最多 3 条：多了会把对话框撑高，而真正的输入框会被挤走
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (address in recentAddresses.take(3)) {
                            AssistChip(
                                onClick = {
                                    state.touched = false
                                    state.errorMessage = null
                                    onInputChange(address.display)
                                },
                                label = { Text(address.display) },
                                shape = RoundedCornerShape(10.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = submit,
                enabled = !state.connecting && state.input.isNotBlank(),
                shape = RoundedCornerShape(12.dp),
            ) {
                if (state.connecting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    stringResource(
                        if (state.connecting) R.string.join_ip_connecting
                        else R.string.join_ip_connect
                    )
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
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

@Preview(name = "输入 IP · 正常", showBackground = true, widthDp = 380)
@Composable
private fun JoinByIpDialogPreview() {
    RoomPreviewSurface {
        JoinByIpDialog(
            state = rememberJoinByIpState(initialInput = "192.168.1.20:8888"),
            recentAddresses = listOf(RoomAddress("192.168.1.20", 8888)),
            onInputChange = {},
            onConnect = {},
            onDismiss = {},
        )
    }
}

@Preview(name = "输入 IP · 错误提示", showBackground = true, widthDp = 380)
@Composable
private fun JoinByIpDialogErrorPreview() {
    // touched = true 才会有红字：预览里手动摆出"用户已经输错过"的状态
    val state = rememberJoinByIpState(initialInput = "fe80::1")
    state.touched = true
    RoomPreviewSurface {
        JoinByIpDialog(
            state = state,
            recentAddresses = emptyList(),
            onInputChange = {},
            onConnect = {},
            onDismiss = {},
        )
    }
}
