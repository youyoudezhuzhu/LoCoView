package com.jzh.locoview.feature.room

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.tooling.preview.Preview

/**
 * 加入密码房间时的密码输入框。
 *
 * 为什么要单独一个对话框，而不是在房间卡片上直接输：
 * - 卡片是列表项，放输入框会让整列高度抖动；
 * - 密码是敏感输入，需要一个"明确进入"的上下文，方便取消。
 *
 * 错误提示由调用方写回 [JoinPasswordState.errorMessage]——服务端只回
 * `wrong_password`，本地不做任何强度/长度推测（那是房主的规则，客户端不该猜）。
 *
 * 视觉上与其他房间界面共用 [RoomDialog] / [RoomTextField]：这一屏以前是唯一
 * 用 Material 默认外观 + 硬编码中文的弹窗，跟旁边几个弹层放在一起时
 * 圆角、字重、按钮位置全都不一样。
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
    remember(roomName) { JoinPasswordState(roomName) }

@Composable
fun JoinPasswordDialog(
    state: JoinPasswordState,
    onJoin: (password: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val submit: () -> Unit = {
        if (state.password.isNotEmpty() && !state.connecting) {
            state.errorMessage = null
            onJoin(state.password)
        }
    }

    RoomDialog(
        onDismissRequest = { if (!state.connecting) onDismiss() },
        title = stringResource(R.string.join_password_title, state.roomName),
        message = stringResource(R.string.join_password_body),
        confirmText = stringResource(
            if (state.connecting) R.string.join_ip_connecting else R.string.join_password_action
        ),
        onConfirm = submit,
        confirmEnabled = state.password.isNotEmpty() && !state.connecting,
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = { if (!state.connecting) onDismiss() },
    ) {
        RoomTextField(
            value = state.password,
            onValueChange = {
                state.password = it
                state.errorMessage = null
            },
            placeholder = stringResource(R.string.create_room_password_label),
            enabled = !state.connecting,
            isError = state.errorMessage != null,
            visualTransformation = if (state.passwordVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            trailing = {
                RoomTextAction(
                    text = stringResource(
                        if (state.passwordVisible) R.string.create_room_password_hide
                        else R.string.create_room_password_show
                    ),
                    onClick = { state.passwordVisible = !state.passwordVisible },
                )
            },
            supportingText = state.errorMessage,
            supportingIsError = true,
        )
    }
}

@Preview(name = "加入密码房间", showBackground = true, widthDp = 380, heightDp = 400)
@Composable
private fun JoinPasswordDialogPreview() {
    RoomPreviewSurface {
        JoinPasswordDialog(
            state = JoinPasswordState("周末观影").apply { password = "1234" },
            onJoin = {},
            onDismiss = {},
        )
    }
}
