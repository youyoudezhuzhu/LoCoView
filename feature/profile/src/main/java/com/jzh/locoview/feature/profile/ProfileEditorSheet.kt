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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jzh.locoview.core.design.LcShape
import com.jzh.locoview.core.design.LcSpace
import com.jzh.locoview.core.design.LcSurface
import com.jzh.locoview.core.model.EmojiAvatar
import com.jzh.locoview.core.model.UserProfile

/**
 * 个人资料编辑：昵称 + **任意 Emoji 头像**。
 *
 * ## 头像这块为什么这么设计
 *
 * 内置面板解决"不知道选什么"，但解决不了"我就想用这个"。
 * 所以两种方式并存：
 * 1. **直接输入**（主路径）：一个输入框，用户从系统 Emoji 键盘选，
 *    或者粘贴任意 Emoji。实时校验并给内联反馈。
 * 2. **预设面板**（快选）：40 个常用的，点一下就选中。
 * 3. **最近使用**（省事）：记住用户以前用过的，最多 8 个。
 *
 * 校验完全复用 [EmojiAvatar.sanitize]——和服务端/房间广播是同一套规则，
 * 不会出现"UI 说可以、别人那里显示成豆腐块"的割裂。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileEditorSheet(
    initialNickname: String,
    initialAvatar: String,
    onDismiss: () -> Unit,
    onSave: (nickname: String, avatar: String) -> Unit,
    modifier: Modifier = Modifier,
    /** 最近用过的头像（由调用方从本地存储读，最多 8 个）。 */
    recentAvatars: List<String> = emptyList(),
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var nickname by rememberSaveable { mutableStateOf(initialNickname) }
    var avatar by rememberSaveable { mutableStateOf(initialAvatar) }
    // 自定义输入框的内容（与 avatar 分开：输入中途可能不合法）
    var customInput by rememberSaveable { mutableStateOf("") }
    var showCustomError by rememberSaveable { mutableStateOf(false) }

    val focusManager = LocalFocusManager.current
    val sanitizedNickname = UserProfile.sanitizeNickname(nickname)
    val nicknameError = when {
        nickname.isBlank() -> null
        sanitizedNickname == null ->
            "昵称需要 1–${UserProfile.MAX_NICKNAME_LENGTH} 个字符，且不能含控制字符"
        else -> null
    }
    val canSave = sanitizedNickname != null && EmojiAvatar.sanitize(avatar) != null

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = LcShape.dialog,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = LcSpace.xxl)
                .padding(bottom = LcSpace.xxxl),
        ) {
            Text(
                "个人资料",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(LcSpace.xs))
            Text(
                "只保存在这台设备上，不需要注册或登录",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(LcSpace.xxl))

            // ── 预览 ──────────────────────────────
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(62.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(avatar.ifBlank { "🙂" }, fontSize = 31.sp, lineHeight = 36.sp)
                }
                Spacer(Modifier.size(LcSpace.lg))
                Column {
                    Text(
                        text = sanitizedNickname ?: "（昵称无效）",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        "这就是别人看到的样子",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(LcSpace.xxl))

            // ── 昵称 ──────────────────────────────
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
                shape = LcShape.radiusMd,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(LcSpace.lg))

            // ── 自定义 Emoji 输入（主路径）──────────
            Text(
                "头像",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(LcSpace.sm))
            OutlinedTextField(
                value = customInput,
                onValueChange = { raw ->
                    // 只保留 32 个 UTF-16 单元，防止粘一大段把输入框撑爆
                    val clipped = if (raw.length > EmojiAvatar.MAX_UTF16_UNITS) {
                        raw.substring(0, EmojiAvatar.MAX_UTF16_UNITS)
                    } else raw
                    customInput = clipped
                    showCustomError = false
                    EmojiAvatar.sanitize(clipped)?.let { avatar = it }
                },
                label = { Text("输入或粘贴任意 Emoji") },
                placeholder = { Text("例如 🐼 🎬 👨‍👩‍👧‍👦") },
                singleLine = true,
                isError = showCustomError,
                supportingText = {
                    when {
                        showCustomError -> Text(
                            "请只输入 1–2 个 Emoji（不含文字）",
                            color = MaterialTheme.colorScheme.error,
                        )
                        customInput.isNotEmpty() && EmojiAvatar.sanitize(customInput) == null -> Text(
                            "还不能用：请只输入 Emoji",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        customInput.isNotEmpty() -> Text(
                            "已选用",
                            color = MaterialTheme.colorScheme.primary,
                        )
                        else -> Text(
                            "支持任意 Emoji，包括组合与肤色变体",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = {
                    if (EmojiAvatar.sanitize(customInput) != null) {
                        focusManager.clearFocus()
                    } else if (customInput.isNotEmpty()) {
                        showCustomError = true
                    }
                }),
                shape = LcShape.radiusMd,
                modifier = Modifier.fillMaxWidth(),
            )

            // ── 最近使用 ──────────────────────────
            if (recentAvatars.isNotEmpty()) {
                Spacer(Modifier.height(LcSpace.lg))
                Text(
                    "最近使用",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(LcSpace.sm))
                Row(horizontalArrangement = Arrangement.spacedBy(LcSpace.sm)) {
                    recentAvatars.take(8).forEach { e ->
                        EmojiCell(emoji = e, selected = e == avatar, size = 40) { avatar = e }
                    }
                }
            }

            // ── 预设面板（快选）──────────────────
            Spacer(Modifier.height(LcSpace.lg))
            Text(
                "或者选一个",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(LcSpace.sm))
            LazyVerticalGrid(
                columns = GridCells.Fixed(8),
                verticalArrangement = Arrangement.spacedBy(LcSpace.sm),
                horizontalArrangement = Arrangement.spacedBy(LcSpace.sm),
                modifier = Modifier.height(172.dp),
            ) {
                items(EmojiAvatar.PRESETS) { emoji ->
                    EmojiCell(emoji = emoji, selected = emoji == avatar, size = 38) {
                        avatar = emoji
                        customInput = ""
                        showCustomError = false
                    }
                }
            }

            Spacer(Modifier.height(LcSpace.xxl))

            // ── 操作 ──────────────────────────────
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(LcSpace.sm),
            ) {
                // 取消：弱化（文本按钮）
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(LcShape.pill)
                        .clickable(onClick = onDismiss)
                        .padding(vertical = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "取消",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // 保存：实心（唯一的强调色）
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(LcShape.pill)
                        .background(
                            if (canSave) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceContainerHighest
                        )
                        .clickable(enabled = canSave) {
                            val ok = EmojiAvatar.sanitize(avatar)
                            val nick = sanitizedNickname
                            if (ok != null && nick != null) onSave(nick, ok)
                        }
                        .padding(vertical = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "保存",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (canSave) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * 一个 Emoji 格子。
 *
 * 选中态用"强调色描边 + 强调容器底"，而不是放大——放大会造成
 * 网格跳动（每个格子尺寸变化），描边则完全不影响布局。
 */
@Composable
private fun EmojiCell(
    emoji: String,
    selected: Boolean,
    size: Int,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(LcShape.radiusSm)
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainer
            )
            .then(
                if (selected) {
                    Modifier.border(1.5.dp, MaterialTheme.colorScheme.primary, LcShape.radiusSm)
                } else Modifier
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(emoji, fontSize = (size * 0.52).sp, textAlign = TextAlign.Center)
    }
}
