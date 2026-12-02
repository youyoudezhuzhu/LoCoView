package com.jzh.locoview.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.NoPhotography
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.jzh.locoview.ui.components.CircleIconButton
import com.jzh.locoview.ui.components.EmptyState
import com.jzh.locoview.ui.components.PrimaryAction
import com.jzh.locoview.ui.theme.LcPalette
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 邀请二维码扫描页。
 *
 * 只接受 `locoview://join?...`，其他二维码（付款码、网址）一律忽略，
 * 不上传、不打开链接。
 */
@Composable
fun QrScannerScreen(
    onClose: () -> Unit,
    onDecoded: (String) -> Unit,
) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted = it }

    LaunchedEffect(Unit) {
        if (!granted) launcher.launch(Manifest.permission.CAMERA)
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (granted) {
            CameraScanner(onDecoded = onDecoded)
            ScannerOverlay()
        } else {
            EmptyState(
                icon = Icons.Rounded.NoPhotography,
                title = "需要相机权限",
                body = "扫码只在本地识别，不会上传照片，也不会打开二维码里的链接。",
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 12.dp),
                action = {
                    PrimaryAction(
                        text = "授予相机权限",
                        onClick = { launcher.launch(Manifest.permission.CAMERA) },
                    )
                },
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 14.dp)
                .padding(top = 12.dp)
                .align(Alignment.TopCenter),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircleIconButton(
                icon = Icons.Rounded.Close,
                contentDescription = "关闭",
                onClick = onClose,
                tint = Color.White,
                background = Color.Black.copy(alpha = 0.35f),
            )
            Spacer(Modifier.width(12.dp))
            Column {
                Text("扫描邀请二维码", style = MaterialTheme.typography.titleMedium, color = Color.White)
                Text(
                    "只识别 LoCoView 邀请码",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.65f),
                )
            }
        }
    }
}

@Composable
private fun CameraScanner(onDecoded: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val found = remember { AtomicBoolean(false) }
    val disposed = remember { AtomicBoolean(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var cameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var torchOn by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            disposed.set(true)
            runCatching { camera?.cameraControl?.enableTorch(false) }
            runCatching { cameraProvider?.unbindAll() }
            camera = null
            cameraProvider = null
            executor.shutdown()
        }
    }

    LaunchedEffect(Unit) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (disposed.get()) return@addListener
            val provider = runCatching { future.get() }.getOrNull() ?: return@addListener
            if (disposed.get()) return@addListener
            cameraProvider = provider
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .build()
            val reader = MultiFormatReader().apply {
                setHints(
                    mapOf(
                        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                        DecodeHintType.TRY_HARDER to true,
                    )
                )
            }
            analysis.setAnalyzer(executor) { proxy ->
                try {
                    if (!disposed.get() && !found.get()) {
                        val text = decodeQr(proxy, reader)
                        if (text != null && text.startsWith("locoview://") && found.compareAndSet(false, true)) {
                            ContextCompat.getMainExecutor(context).execute {
                                if (!disposed.get()) onDecoded(text)
                            }
                        }
                    }
                } catch (_: Throwable) {
                    // 单帧解码失败是常态，继续下一帧。
                } finally {
                    proxy.close()
                }
                reader.reset()
            }
            runCatching {
                if (disposed.get()) return@addListener
                provider.unbindAll()
                camera = provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis,
                )
            }
        }, ContextCompat.getMainExecutor(context))
    }

    LaunchedEffect(torchOn, camera) {
        camera?.cameraControl?.enableTorch(torchOn)
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 34.dp)
                .clip(RoundedCornerShape(50))
                .background(Color.Black.copy(alpha = 0.55f))
                .padding(horizontal = 6.dp, vertical = 6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircleIconButton(
                    icon = if (torchOn) Icons.Rounded.FlashOff else Icons.Rounded.FlashOn,
                    contentDescription = if (torchOn) "关闭手电筒" else "打开手电筒",
                    onClick = { torchOn = !torchOn },
                    tint = if (torchOn) LcPalette.Amber else Color.White,
                    background = Color.White.copy(alpha = 0.12f),
                    size = 38.dp,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    "对准房主手机上的邀请二维码",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.85f),
                )
                Spacer(Modifier.width(14.dp))
            }
        }
    }
}

private fun decodeQr(
    proxy: androidx.camera.core.ImageProxy,
    reader: MultiFormatReader,
): String? {
    val image = proxy.image ?: return null
    val plane = image.planes.firstOrNull() ?: return null
    val width = image.width
    val height = image.height
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    val dup = plane.buffer.duplicate()
    val limit = dup.limit()
    if (rowStride <= 0 || limit <= 0) return null

    val luminance = ByteArray(width * height)
    for (row in 0 until height) {
        val rowOut = row * width
        var index = row * rowStride
        if (index >= limit) break
        if (pixelStride == 1) {
            val count = minOf(width, limit - index)
            dup.position(index)
            dup.get(luminance, rowOut, count)
        } else {
            for (col in 0 until width) {
                if (index >= limit) break
                luminance[rowOut + col] = dup.get(index)
                index += pixelStride
            }
        }
    }
    val source = PlanarYUVLuminanceSource(luminance, width, height, 0, 0, width, height, false)
    return runCatching { reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text }.getOrNull()
}

@Composable
private fun ScannerOverlay() {
    val scrim = Color.Black.copy(alpha = 0.55f)
    Canvas(Modifier.fillMaxSize()) {
        val side = size.minDimension * 0.66f
        val left = (size.width - side) / 2f
        val top = (size.height - side) / 2f
        val right = left + side
        val bottom = top + side

        drawRect(scrim, Offset.Zero, Size(size.width, top))
        drawRect(scrim, Offset(0f, bottom), Size(size.width, size.height - bottom))
        drawRect(scrim, Offset(0f, top), Size(left, side))
        drawRect(scrim, Offset(right, top), Size(size.width - right, side))

        val corner = side * 0.16f
        val stroke = 3.dp.toPx()
        fun line(from: Offset, to: Offset) {
            drawLine(LcPalette.Amber, from, to, strokeWidth = stroke, cap = StrokeCap.Round)
        }
        line(Offset(left, top), Offset(left + corner, top))
        line(Offset(left, top), Offset(left, top + corner))
        line(Offset(right, top), Offset(right - corner, top))
        line(Offset(right, top), Offset(right, top + corner))
        line(Offset(left, bottom), Offset(left + corner, bottom))
        line(Offset(left, bottom), Offset(left, bottom - corner))
        line(Offset(right, bottom), Offset(right - corner, bottom))
        line(Offset(right, bottom), Offset(right, bottom - corner))
        drawRect(
            color = Color.White.copy(alpha = 0.10f),
            topLeft = Offset(left, top),
            size = Size(side, side),
            style = Stroke(width = 1.dp.toPx()),
        )
    }
}
