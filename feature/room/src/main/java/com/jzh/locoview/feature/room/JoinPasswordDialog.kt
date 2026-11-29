package com.jzh.locoview.feature.room

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp

/**
 * 加入密码房间时的密码输入框。
 *
 * 为什么要单独一个对话框，而不是在房间卡片上直接输：
 * - 卡片是列表项，放输入框会让整列高度抖动；
 * - 密码是敏感输入，需要一个"明确进入"的上下文，方便取消。
 *
 * 错误提示由调用方写回 [JoinPasswordState.errorMessage]——服务端只回
 * `wrong_password`，本地不做任何强度/长度推测（那是房主的规则，客户端不该猜）。
 */
class JoinPasswordState(
    val roomName: String,
) {
    var password by mutableStateOf("")
    var connecting by mutableStateOf(false)
    var errorMessage by mutableStateOf<String?>(null)
    var passwordVisible by mutableStateOf(false)
}

@Composable
fun rememberJoinPasswordState(roomName: String): JoinPasswordState =
    androidx.compose.runtime.remember(roomName) { JoinPasswordState(roomName) }

@Composable
fun JoinPasswordDialog(
    state: JoinPasswordState,
    onJoin: (password: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var showPassword by rememberSaveable { mutableStateOf(false) }
    val submit = {
        if (state.password.isNotEmpty() && !state.connecting) {
            state.errorMessage = null
            onJoin(state.password)
        }
    }

    AlertDialog(
        onDismissRequest = { if (!state.connecting) onDismiss() },
        title = { Text("加入「${state.roomName}」") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    "这是一个密码房间，请输入房间密码。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = state.password,
                    onValueChange = {
                        state.password = it
                        state.errorMessage = null
                    },
                    label = { Text("房间密码") },
                    singleLine = true,
                    enabled = !state.connecting,
                    isError = state.errorMessage != null,
                    visualTransformation = if (showPassword) {
                        androidx.compose.ui.text.input.VisualTransformation.None
                    } else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    trailingIcon = {
                        TextButton(onClick = { showPassword = !showPassword }) {
                            Text(if (showPassword) "隐藏" else "显示")
                        }
                    },
                    supportingText = {
                        state.errorMessage?.let {
                            Text(it, color = MaterialTheme.colorScheme.error)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = submit, enabled = state.password.isNotEmpty() && !state.connecting) {
                if (state.connecting) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Text("加入")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !state.connecting) { Text("取消") }
        },
    )
}

@Preview(showBackground = true)
@Composable
private fun JoinPasswordDialogPreview() {
    MaterialTheme {
        JoinPasswordDialog(
            state = JoinPasswordState("周末观影").apply { password = "1234" },
            onJoin = {},
            onDismiss = {},
        )
    }
}
