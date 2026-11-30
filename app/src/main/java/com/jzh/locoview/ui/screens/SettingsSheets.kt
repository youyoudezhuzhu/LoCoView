package com.jzh.locoview.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.jzh.locoview.core.model.DanmakuArea
import com.jzh.locoview.core.model.DanmakuSettings
import com.jzh.locoview.media.encoder.VideoEncoderConfig
import com.jzh.locoview.ui.components.PrimaryAction
import com.jzh.locoview.ui.components.TagChip
import kotlin.math.roundToInt

private val sheetShape = RoundedCornerShape(24.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QualityPickerSheet(
    selected: VideoEncoderConfig.Quality,
    onDismiss: () -> Unit,
    onSelect: (VideoEncoderConfig.Quality) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp),
        ) {
            Text("默认共享画质", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                "实际分辨率与帧率还会受设备编码器能力限制，共享时会显示真实值。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            VideoEncoderConfig.Quality.entries.forEach { q ->
                val isSelected = q == selected
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(sheetShape)
                        .background(
                            if (isSelected) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainer
                        )
                        .clickable { onSelect(q) }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = q.label,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = if (q.width == 0) "跟随屏幕原始分辨率 · ${q.fps} FPS"
                            else "${q.width}×${q.height} · ${q.fps} FPS · ${q.bitrate / 1_000_000} Mbps",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f)
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (isSelected) {
                        Icon(
                            Icons.Rounded.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DanmakuSettingsSheet(
    initial: DanmakuSettings,
    onDismiss: () -> Unit,
    onSave: (DanmakuSettings) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var settings by remember { mutableStateOf(initial.copy()) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp).padding(bottom = 28.dp),
        ) {
            Text("弹幕设置", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(18.dp))

            SliderSetting(
                title = "字号",
                valueLabel = "${settings.fontSizeSp} sp",
                value = settings.fontSizeSp.toFloat(),
                range = DanmakuSettings.MIN_FONT_SP.toFloat()..DanmakuSettings.MAX_FONT_SP.toFloat(),
                steps = DanmakuSettings.MAX_FONT_SP - DanmakuSettings.MIN_FONT_SP - 1,
                onChange = { settings = settings.copy(fontSizeSp = it.roundToInt()) },
            )
            SliderSetting(
                title = "不透明度",
                valueLabel = "${settings.opacityPercent}%",
                value = settings.opacityPercent.toFloat(),
                range = DanmakuSettings.MIN_OPACITY.toFloat()..DanmakuSettings.MAX_OPACITY.toFloat(),
                onChange = { settings = settings.copy(opacityPercent = it.roundToInt()) },
            )
            SliderSetting(
                title = "滚动速度",
                valueLabel = "${settings.speedPxPerSec} px/s",
                value = settings.speedPxPerSec.toFloat(),
                range = DanmakuSettings.MIN_SPEED.toFloat()..DanmakuSettings.MAX_SPEED.toFloat(),
                onChange = { settings = settings.copy(speedPxPerSec = it.roundToInt()) },
            )
            SliderSetting(
                title = "同屏密度",
                valueLabel = "${(settings.density * 100).roundToInt()}%",
                value = settings.density,
                range = 0.3f..1f,
                onChange = { settings = settings.copy(density = it) },
            )

            Text("显示区域", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TagChip(
                    text = "上方",
                    selected = settings.area == DanmakuArea.TOP_QUARTER,
                    onClick = { settings = settings.copy(area = DanmakuArea.TOP_QUARTER) },
                )
                TagChip(
                    text = "中间",
                    selected = settings.area == DanmakuArea.MIDDLE_HALF,
                    onClick = { settings = settings.copy(area = DanmakuArea.MIDDLE_HALF) },
                )
                TagChip(
                    text = "全屏",
                    selected = settings.area == DanmakuArea.FULL,
                    onClick = { settings = settings.copy(area = DanmakuArea.FULL) },
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(sheetShape)
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("显示昵称", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "在弹幕前面带上发送者昵称",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = settings.showNickname,
                    onCheckedChange = { settings = settings.copy(showNickname = it) },
                )
            }
            Spacer(Modifier.height(22.dp))
            PrimaryAction(
                text = "保存弹幕设置",
                onClick = { onSave(settings) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SliderSetting(
    title: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(
                valueLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            steps = steps,
        )
    }
}
