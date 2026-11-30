package com.jzh.locoview.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * 用 Canvas 直接画二维码模块，避免生成 Bitmap 再缩放导致的模糊。
 *
 * 二维码前景/背景固定为纯黑/纯白：它需要被另一台手机的相机识别，
 * 不能跟随深色主题，否则对比度不足。
 */
@Composable
fun QrCodeView(
    content: String,
    modifier: Modifier = Modifier,
    foreground: Color = Color.Black,
    background: Color = Color.White,
) {
    val matrix = remember(content) {
        runCatching {
            QRCodeWriter().encode(
                content,
                BarcodeFormat.QR_CODE,
                0,
                0,
                mapOf(
                    EncodeHintType.CHARACTER_SET to "UTF-8",
                    EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                    EncodeHintType.MARGIN to 0,
                ),
            )
        }.getOrNull()
    }

    Canvas(modifier.aspectRatio(1f)) {
        drawRect(background)
        val m = matrix ?: return@Canvas
        val module = size.minDimension / m.width
        for (y in 0 until m.height) {
            for (x in 0 until m.width) {
                if (m.get(x, y)) {
                    drawRect(
                        color = foreground,
                        topLeft = Offset(x * module, y * module),
                        size = Size(module + 0.35f, module + 0.35f),
                    )
                }
            }
        }
    }
}
