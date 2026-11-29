package com.jzh.locoview.feature.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jzh.locoview.core.model.UserProfile

/**
 * 个人资料编辑（需求 4：昵称 + Emoji 头像，无需任何注册）。
 *
 * 为什么用 ModalBottomSheet 而不是独立页面：
 * 改昵称/换头像是一个 3 秒的操作，独立页面会打断"进入房间"的动线。
 *
 * 校验规则复用 [UserProfile.sanitizeNickname]，与服务器端同一套，
 * 避免"UI 说可以、服务端拒绝"的割裂。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileEditorSheet(
    initialNickname: String,
    initialAvatar: String,
    onDismiss: () -> Unit,
    onSave: (nickname: String, avatar: String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var nickname by remember { mutableStateOf(initialNickname) }
    var avatar by remember { mutableStateOf(initialAvatar) }
    val sanitized = UserProfile.sanitizeNickname(nickname)
    val nicknameError = when {
        nickname.isBlank() -> null
        sanitized == null -> "昵称需要 1–${UserProfile.MAX_NICKNAME_LENGTH} 个字符，且不能含控制字符"
        else -> null
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
        ) {
            Text("个人资料", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                "只保存在这台设备上，不需要注册或登录",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(20.dp))

            // 当前预览：头像 + 昵称，与首页卡片一致
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(avatar, fontSize = 28.sp)
                }
                Spacer(Modifier.size(16.dp))
                Text(
                    text = sanitized ?: "（昵称无效）",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Medium,
                )
            }
            Spacer(Modifier.height(20.dp))

            OutlinedTextField(
                value = nickname,
                onValueChange = {
                    if (it.length <= UserProfile.MAX_NICKNAME_LENGTH) nickname = it
                },
                label = { Text("昵称") },
                singleLine = true,
                isError = nicknameError != null,
                supportingText = {
                    Text(
                        nicknameError ?: "${nickname.length}/${UserProfile.MAX_NICKNAME_LENGTH}",
                        color = if (nicknameError != null) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(20.dp))

            Text("头像", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(10.dp))
            LazyVerticalGrid(
                columns = GridCells.Fixed(6),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.height(180.dp),
            ) {
                items(UserProfile.AVATAR_CHOICES) { emoji ->
                    val selected = emoji == avatar
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .background(
                                if (selected) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceVariant,
                                RoundedCornerShape(12.dp),
                            )
                            .then(
                                if (selected) Modifier.border(
                                    2.dp,
                                    MaterialTheme.colorScheme.primary,
                                    RoundedCornerShape(12.dp),
                                ) else Modifier
                            )
                            .clickable { avatar = emoji },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(emoji, fontSize = 22.sp, textAlign = TextAlign.Center)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onDismiss) { Text("取消") }
                Spacer(Modifier.size(8.dp))
                Button(
                    onClick = { sanitized?.let { onSave(it, avatar) } },
                    enabled = sanitized != null,
                ) { Text("保存") }
            }
        }
    }
}
