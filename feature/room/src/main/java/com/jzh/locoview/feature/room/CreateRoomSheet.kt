package com.jzh.locoview.feature.room

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.sp
import com.jzh.locoview.core.design.LcMotion
import com.jzh.locoview.core.design.LcSpace
import com.jzh.locoview.core.design.onSurfaceFaintCompat
import com.jzh.locoview.room.membership.PasswordGate

/** 房间名长度上限。超长名字在首页卡片、顶部标题里都会被截断，不如一开始就不让输。 */
const val ROOM_NAME_MAX_LENGTH: Int = 24

/** 人数上限范围。1 人 = 只有房主自己（先建房间再邀请）。 */
const val ROOM_MAX_MEMBERS_MIN: Int = 1
const val ROOM_MAX_MEMBERS_MAX: Int = 8
const val ROOM_MAX_MEMBERS_DEFAULT: Int = 8

/**
 * 房间密码的校验结果。
 *
 * 为什么自己定义而不是直接用 [PasswordGate.validate] 返回的字符串：
 * - `validate()` 返回的是硬编码中文，直接显示会绕过 `stringResource`，英文版就露馅；
 * - 但**规则必须与它一致**，所以长度常量直接引用 [PasswordGate.MIN_LENGTH] /
 *   [PasswordGate.MAX_LENGTH]，改规则时两边一起动。
 *
 * 这里只做结构判断（纯函数），文案由 `passwordProblemMessage()` 在 Composable 里取。
 */
enum class PasswordProblem {
    TooShort,
    TooLong,
    ControlCharacter,
}

fun passwordProblem(password: String): PasswordProblem? = when {
    password.length < PasswordGate.MIN_LENGTH -> PasswordProblem.TooShort
    password.length > PasswordGate.MAX_LENGTH -> PasswordProblem.TooLong
    password.any { it.isISOControl() } -> PasswordProblem.ControlCharacter
    else -> null
}

@Composable
fun passwordProblemMessage(problem: PasswordProblem): String = when (problem) {
    PasswordProblem.TooShort ->
        stringResource(R.string.create_room_password_too_short, PasswordGate.MIN_LENGTH)
    PasswordProblem.TooLong ->
        stringResource(R.string.create_room_password_too_long, PasswordGate.MAX_LENGTH)
    PasswordProblem.ControlCharacter -> stringResource(R.string.create_room_password_control)
}

/**
 * 创建房间表单的可变状态。
 *
 * 用 `@Stable` class + `mutableStateOf` 而不是把 6 个独立参数摊在 Composable 签名上：
 * 表单字段彼此独立变化，逐个 hoist 会让调用方写一屏 `onNameChange`/`onPasswordChange`…
 * 而真正需要上报给业务层的只有最后一次「创建」点击的三个值。
 *
 * 仍然保持"无副作用"：这个类不发请求、不碰 IO，`creating` / `errorMessage`
 * 由调用方（ViewModel）写回，所以 `@Preview` 可以直接构一个假状态。
 */
@Stable
class CreateRoomFormState(
    name: String = "",
    passwordEnabled: Boolean = false,
    password: String = "",
    maxMembers: Int = ROOM_MAX_MEMBERS_DEFAULT,
) {
    var name by mutableStateOf(name)
    var passwordEnabled by mutableStateOf(passwordEnabled)
    var password by mutableStateOf(password)

    /** 人数上限：用 Int 而不是 Float，避免滑杆拖动产生 4.999 这种值。 */
    var maxMembers by mutableStateOf(maxMembers)

    /** 提交中：按钮变 loading、禁止重复点。 */
    var creating by mutableStateOf(false)

    /** 创建失败的提示（已本地化的文案由调用方给）。 */
    var errorMessage by mutableStateOf<String?>(null)

    /** 密码输入框是否可见（默认隐藏，房间里可能有人围观）。 */
    var passwordVisible by mutableStateOf(false)

    /** 名称为空时禁止创建；密码开启但非法时同样禁止。 */
    val canSubmit: Boolean
        get() = name.isNotBlank() &&
            !creating &&
            (!passwordEnabled || passwordProblem(password) == null)
}

/**
 * 创建一个记得"随机默认房间名"的表单状态。
 *
 * 默认名用 `rememberSaveable` 记住：旋转屏幕不该换名字——用户可能已经照着这个名字
 * 在口头告诉别人了。`@Preview` 走另一个重载，直接指定名字，保证预览稳定。
 */
@Composable
fun rememberCreateRoomFormState(
    defaultName: String,
    maxMembers: Int = ROOM_MAX_MEMBERS_DEFAULT,
): CreateRoomFormState {
    val names = stringArrayResource(R.array.create_room_default_names)
    // 只在首次组合时抽一次；names 变化不影响已抽到的名字
    val picked = rememberSaveable(names.size) {
        names.randomOrNull() ?: defaultName
    }
    return remember(picked, maxMembers) {
        CreateRoomFormState(
            name = picked.take(ROOM_NAME_MAX_LENGTH),
            maxMembers = maxMembers.coerceIn(ROOM_MAX_MEMBERS_MIN, ROOM_MAX_MEMBERS_MAX),
        )
    }
}

/**
 * 创建房间底部弹层（docs/UI_DESIGN.md §3「创建房间」）。
 *
 * 布局取舍：
 * - 房间名放最上面且自动聚焦，因为这是唯一"必填"的东西；
 * - 密码做成开关 + 条件输入，默认关闭——大多数家庭场景不需要密码，
 *   把密码框一直摊着会让创建流程显得很重；
 * - 人数上限用分段选择而不是滑杆：1–8 是有限离散值，一步到位，
 *   滑杆在 1–8 这么小的区间里很难精确选中。
 *
 * 视觉上这一屏是"暗场里的表单"：不画输入框边框（聚焦时才亮），
 * 只有一个主按钮（创建），取消是纯文字。表单越安静，越不像工具软件。
 *
 * 纯函数式：状态与回调全部来自参数/状态对象，方便预览与快照测试。
 */
@Composable
fun CreateRoomSheet(
    state: CreateRoomFormState,
    onDismiss: () -> Unit,
    onCreate: (name: String, password: String?, maxMembers: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    RoomBottomSheet(onDismiss = onDismiss, modifier = modifier) {
        CreateRoomForm(
            state = state,
            onDismiss = onDismiss,
            onCreate = onCreate,
        )
    }
}

/**
 * 表单本体。从弹层里拆出来是刻意的：
 * `@Preview` 不需要（也不能）真的弹一个 ModalBottomSheet，直接预览表单即可。
 */
@Composable
fun CreateRoomForm(
    state: CreateRoomFormState,
    onDismiss: () -> Unit,
    onCreate: (name: String, password: String?, maxMembers: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val passwordProblem = passwordProblem(state.password).takeIf { state.passwordEnabled }
    // 密码没填（开关刚打开、还一个字没输）时不报错：还没开始输入就红字很烦人
    val visibleProblem = passwordProblem?.takeIf { state.password.isNotEmpty() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .navigationBarsPadding()
            .padding(horizontal = LcSpace.pageH, vertical = LcSpace.lg),
    ) {
        Text(
            text = stringResource(R.string.create_room_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(LcSpace.xs))
        RoomSubtitle(stringResource(R.string.create_room_subtitle))
        Spacer(Modifier.height(LcSpace.xxl))

        // ---- 房间名 ----
        RoomTextField(
            value = state.name,
            onValueChange = { state.name = it.take(ROOM_NAME_MAX_LENGTH) },
            label = stringResource(R.string.create_room_name_label),
            placeholder = stringResource(R.string.create_room_name_hint),
            supportingText = stringResource(
                R.string.create_room_name_counter,
                state.name.length,
                ROOM_NAME_MAX_LENGTH,
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )

        Spacer(Modifier.height(LcSpace.xl))

        // ---- 密码开关 ----
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Key,
                contentDescription = null,
                modifier = Modifier.size(RoomSize.iconSm),
                tint = MaterialTheme.colorScheme.onSurfaceFaintCompat,
            )
            Spacer(Modifier.width(LcSpace.md))
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.create_room_use_password),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(LcSpace.xxs))
                Text(
                    text = stringResource(R.string.create_room_use_password_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(LcSpace.md))
            RoomToggle(
                checked = state.passwordEnabled,
                onCheckedChange = {
                    state.passwordEnabled = it
                    // 关掉开关时保留已输入的密码：用户可能只是想先看看别的选项
                    state.errorMessage = null
                },
            )
        }

        AnimatedVisibility(
            visible = state.passwordEnabled,
            enter = expandVertically(tween(LcMotion.STANDARD_MS)) + fadeIn(tween(LcMotion.QUICK_MS)),
            exit = shrinkVertically(tween(LcMotion.STANDARD_MS)) + fadeOut(tween(LcMotion.QUICK_MS)),
        ) {
            Column {
                Spacer(Modifier.height(LcSpace.lg))
                RoomTextField(
                    value = state.password,
                    onValueChange = { state.password = it.take(PasswordGate.MAX_LENGTH + 8) },
                    label = stringResource(R.string.create_room_password_label),
                    placeholder = stringResource(R.string.create_room_password_hint),
                    isError = visibleProblem != null,
                    visualTransformation = if (state.passwordVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { state.passwordVisible = false }),
                    trailing = {
                        Box(
                            modifier = Modifier
                                .size(RoomSize.touch - LcSpace.lg)
                                .clip(CircleShape)
                                .clickable { state.passwordVisible = !state.passwordVisible },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (state.passwordVisible) {
                                    Icons.Rounded.VisibilityOff
                                } else {
                                    Icons.Rounded.Visibility
                                },
                                contentDescription = stringResource(
                                    if (state.passwordVisible) R.string.create_room_password_hide
                                    else R.string.create_room_password_show
                                ),
                                modifier = Modifier.size(RoomSize.iconSm),
                                tint = MaterialTheme.colorScheme.onSurfaceFaintCompat,
                            )
                        }
                    },
                    supportingText = visibleProblem?.let { passwordProblemMessage(it) }
                        ?: stringResource(R.string.create_room_password_hint),
                    supportingIsError = visibleProblem != null,
                )
            }
        }

        Spacer(Modifier.height(LcSpace.xxl))

        // ---- 人数上限：离散分段，1–8 ----
        Text(
            text = stringResource(R.string.create_room_max_members),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(LcSpace.md))
        RoomSegmented(
            options = (ROOM_MAX_MEMBERS_MIN..ROOM_MAX_MEMBERS_MAX).map { it.toString() },
            selectedIndex = state.maxMembers - ROOM_MAX_MEMBERS_MIN,
            onSelect = { index -> state.maxMembers = index + ROOM_MAX_MEMBERS_MIN },
        )
        Spacer(Modifier.height(LcSpace.md))
        Text(
            text = stringResource(R.string.create_room_max_members_value, state.maxMembers) +
                " · " + stringResource(R.string.create_room_max_members_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceFaintCompat,
            lineHeight = 16.sp,
        )

        if (state.errorMessage != null) {
            Spacer(Modifier.height(LcSpace.md))
            Text(
                text = stringResource(R.string.create_room_failed, state.errorMessage.orEmpty()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        Spacer(Modifier.height(LcSpace.xxl))

        // ---- 底部：唯一的实心强调色只给「创建」 ----
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(LcSpace.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoomTextAction(
                text = stringResource(R.string.common_cancel),
                onClick = onDismiss,
                enabled = !state.creating,
            )
            Spacer(Modifier.weight(1f))
            RoomPrimaryPill(
                text = stringResource(
                    if (state.creating) R.string.create_room_action_creating
                    else R.string.create_room_action
                ),
                onClick = {
                    if (!state.canSubmit) return@RoomPrimaryPill
                    onCreate(
                        state.name.trim(),
                        state.password.takeIf { state.passwordEnabled },
                        state.maxMembers.coerceIn(ROOM_MAX_MEMBERS_MIN, ROOM_MAX_MEMBERS_MAX),
                    )
                },
                enabled = state.canSubmit,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Preview
// ---------------------------------------------------------------------------

@Preview(name = "创建房间 · 无密码", showBackground = true, widthDp = 400, heightDp = 700)
@Composable
private fun CreateRoomFormPreview() {
    RoomPreviewSurface {
        CreateRoomForm(
            state = CreateRoomFormState(name = "周末观影", maxMembers = 4),
            onDismiss = {},
            onCreate = { _, _, _ -> },
        )
    }
}

@Preview(name = "创建房间 · 密码过短", showBackground = true, widthDp = 400, heightDp = 820)
@Composable
private fun CreateRoomFormPasswordErrorPreview() {
    RoomPreviewSurface {
        CreateRoomForm(
            state = CreateRoomFormState(
                name = "深夜放映室",
                passwordEnabled = true,
                password = "12",
                maxMembers = 2,
            ),
            onDismiss = {},
            onCreate = { _, _, _ -> },
        )
    }
}

/** 空名称：按钮必须禁用。这个 Preview 是用来"看死的"，防止有人把 enabled 写回 true。 */
@Preview(name = "创建房间 · 名称为空", showBackground = true, widthDp = 400, heightDp = 700)
@Composable
private fun CreateRoomFormEmptyNamePreview() {
    RoomPreviewSurface {
        CreateRoomForm(
            state = CreateRoomFormState(name = "", maxMembers = ROOM_MAX_MEMBERS_DEFAULT),
            onDismiss = {},
            onCreate = { _, _, _ -> },
        )
    }
}
