package com.jzh.locoview.ui.screens

import android.app.Activity
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.os.SystemClock
import android.provider.Settings
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.jzh.locoview.core.model.ChatMessage
import com.jzh.locoview.core.model.DanmakuArea
import com.jzh.locoview.core.model.Member
import com.jzh.locoview.core.model.MessageDisplayMode
import com.jzh.locoview.core.model.RoomRole
import com.jzh.locoview.sync.multidevice.SyncMetrics
import com.jzh.locoview.sync.video.DisplayRefreshHelper
import com.jzh.locoview.ui.AppPreferences
import com.jzh.locoview.ui.RoomUiState
import com.jzh.locoview.ui.components.Avatar
import com.jzh.locoview.ui.components.CircleIconButton
import com.jzh.locoview.ui.components.LiveBadge
import com.jzh.locoview.ui.components.TagChip
import com.jzh.locoview.ui.theme.LcPalette
import kotlinx.coroutines.delay

/** 全屏播放器画面缩放/裁切模式：与网页端及主流播放器一致，并额外提供智能去黑边。 */
internal enum class VideoScaleMode(val label: String) {
    /** 保持原始比例完整显示（黑边留白）。 */
    FIT("适应"),
    /** 实时检测画面四边黑边并自动放大到有效内容紧贴屏幕边缘。 */
    AUTO_CROP("去黑边"),
    /** 保持原始比例等比放大直到四边完全铺满，超出部分裁切（CenterCrop）。 */
    CROP("裁剪"),
    /** 拉伸宽和高严格贴合屏幕四条物理边缘（无黑边）。 */
    STRETCH("拉伸");

    fun next(): VideoScaleMode = entries[(ordinal + 1) % entries.size]
}

/** 检测到的有效画面四边黑边占比（各边 0f..0.38f）。 */
internal data class ContentCrop(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 0f,
    val bottom: Float = 0f,
)

/**
 * 扫描低分辨率缩略图四边的纯黑/近黑像素行与列，定位录屏内嵌黑边。
 *
 * 采样尺寸仅 96x54（~5K 像素），单次耗时 < 1.5ms；若有效区域小于 30%（例如纯黑转场画面），
 * 直接返回 null 保持上一帧裁切，避免暗场误裁。
 */
internal fun detectBlackBars(bitmap: Bitmap): ContentCrop? {
    val w = bitmap.width
    val h = bitmap.height
    if (w < 16 || h < 16) return null
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

    fun isDark(px: Int): Boolean {
        val r = (px ushr 16) and 0xFF
        val g = (px ushr 8) and 0xFF
        val b = px and 0xFF
        // BT.601 近似亮度；阈值 20 兼容编码压缩后的近黑噪点
        val luma = (77 * r + 150 * g + 29 * b) ushr 8
        return luma <= 20
    }

    fun isRowBlack(y: Int): Boolean {
        val rowOff = y * w
        var dark = 0
        for (x in 0 until w) if (isDark(pixels[rowOff + x])) dark++
        return dark >= (w * 92) / 100
    }

    fun isColBlack(x: Int): Boolean {
        var dark = 0
        for (y in 0 until h) if (isDark(pixels[y * w + x])) dark++
        return dark >= (h * 92) / 100
    }

    val maxTop = (h * 0.38f).toInt()
    val maxSide = (w * 0.38f).toInt()
    var topPx = 0
    while (topPx < maxTop && isRowBlack(topPx)) topPx++
    var bottomPx = 0
    while (bottomPx < maxTop && isRowBlack(h - 1 - bottomPx)) bottomPx++
    var leftPx = 0
    while (leftPx < maxSide && isColBlack(leftPx)) leftPx++
    var rightPx = 0
    while (rightPx < maxSide && isColBlack(w - 1 - rightPx)) rightPx++

    val contentW = (w - leftPx - rightPx).toFloat() / w
    val contentH = (h - topPx - bottomPx).toFloat() / h
    // 全黑过场或极暗画面：放弃本次检测，防止画面乱跳
    if (contentW < 0.30f || contentH < 0.30f) return null

    // 忽略极小的 1–2 像素边缘抖动
    val l = if (leftPx <= 1) 0f else leftPx.toFloat() / w
    val r = if (rightPx <= 1) 0f else rightPx.toFloat() / w
    val t = if (topPx <= 1) 0f else topPx.toFloat() / h
    val b = if (bottomPx <= 1) 0f else bottomPx.toFloat() / h
    return ContentCrop(left = l, top = t, right = r, bottom = b)
}

private data class VideoTransform(
    val sx: Float,
    val sy: Float,
    val cropOffsetX: Float,
    val cropOffsetY: Float,
    val maxPanX: Float,
    val maxPanY: Float,
)

private fun computeVideoTransform(
    vw: Float,
    vh: Float,
    videoAspect: Float,
    mode: VideoScaleMode,
    zoom: Float,
    crop: ContentCrop = ContentCrop(),
): VideoTransform? {
    if (vw <= 0f || vh <= 0f || videoAspect <= 0f) return null
    val viewAspect = vw / vh
    val (baseSx, baseSy) = when (mode) {
        VideoScaleMode.STRETCH -> 1f to 1f
        VideoScaleMode.FIT -> if (viewAspect > videoAspect) {
            (videoAspect / viewAspect) to 1f
        } else {
            1f to (viewAspect / videoAspect)
        }
        VideoScaleMode.CROP -> if (viewAspect > videoAspect) {
            1f to (viewAspect / videoAspect)
        } else {
            (videoAspect / viewAspect) to 1f
        }
        VideoScaleMode.AUTO_CROP -> {
            val cw = (1f - crop.left - crop.right).coerceIn(0.30f, 1f)
            val ch = (1f - crop.top - crop.bottom).coerceIn(0.30f, 1f)
            val contentAspect = videoAspect * (cw / ch)
            if (viewAspect > contentAspect) {
                val sy = 1f / ch
                val sx = sy * (videoAspect / viewAspect)
                sx to sy
            } else {
                val sx = 1f / cw
                val sy = sx * (viewAspect / videoAspect)
                sx to sy
            }
        }
    }
    val sx = baseSx * zoom
    val sy = baseSy * zoom
    val cropOffsetX = if (mode == VideoScaleMode.AUTO_CROP) {
        val cx = (crop.left + (1f - crop.right)) / 2f
        (0.5f - cx) * vw * sx
    } else 0f
    val cropOffsetY = if (mode == VideoScaleMode.AUTO_CROP) {
        val cy = (crop.top + (1f - crop.bottom)) / 2f
        (0.5f - cy) * vh * sy
    } else 0f
    val maxPanX = ((sx - 1f) * vw / 2f).coerceAtLeast(0f)
    val maxPanY = ((sy - 1f) * vh / 2f).coerceAtLeast(0f)
    return VideoTransform(sx, sy, cropOffsetX, cropOffsetY, maxPanX, maxPanY)
}

/** 贴边吸附：松手时靠近屏幕左右/上下边缘或中心一定距离，自动吸附对齐。 */
private fun snapPan(raw: Float, maxPan: Float, thresholdPx: Float): Float {
    if (maxPan <= 0f) return 0f
    val clamped = raw.coerceIn(-maxPan, maxPan)
    return when {
        kotlin.math.abs(clamped + maxPan) <= thresholdPx -> -maxPan
        kotlin.math.abs(clamped - maxPan) <= thresholdPx -> maxPan
        kotlin.math.abs(clamped) <= thresholdPx -> 0f
        else -> clamped
    }
}

internal fun applyVideoMatrix(
    view: TextureView,
    videoAspect: Float,
    mode: VideoScaleMode,
    zoom: Float,
    panX: Float,
    panY: Float,
    crop: ContentCrop = ContentCrop(),
) {
    val vw = view.width.toFloat()
    val vh = view.height.toFloat()
    val tf = computeVideoTransform(vw, vh, videoAspect, mode, zoom, crop) ?: return
    val matrix = Matrix().apply {
        setScale(tf.sx, tf.sy, vw / 2f, vh / 2f)
        postTranslate(
            (tf.cropOffsetX + panX).coerceIn(-tf.maxPanX, tf.maxPanX),
            (tf.cropOffsetY + panY).coerceIn(-tf.maxPanY, tf.maxPanY),
        )
    }
    view.setTransform(matrix)
}

/**
 * 全屏观看页。
 *
 * 视频由 TextureView + Matrix 直接承接 MediaCodec 硬件解码输出：
 * 支持精确的「适应 / 裁剪 / 拉伸」三档画幅、100%–250% 双指捏合纯放大与拖拽平移。
 * 弹幕/留言由 Compose 叠在上层；控制层 4 秒无操作自动隐藏，点击画面重新唤出。
 */
@Composable
fun PlayerScreen(
    state: RoomUiState,
    prefs: AppPreferences,
    selfId: String?,
    metricsProvider: () -> SyncMetrics?,
    onStop: () -> Unit,
    onAttachSurface: (android.view.Surface?) -> Unit,
    onDetachSurface: (android.view.Surface) -> Unit = { onAttachSurface(null) },
    onSetVolume: (Float) -> Unit,
    onSetMuted: (Boolean) -> Unit,
    onSetDisplayMode: (MessageDisplayMode) -> Unit,
    onSendChat: (String) -> Unit,
    onOpenDiagnostics: () -> Unit,
    onEnterPip: (() -> Unit)? = null,
    onRequestQuality: ((com.jzh.locoview.media.encoder.VideoEncoderConfig.Quality) -> Unit)? = null,
    onSetSyncMode: ((com.jzh.locoview.sync.multidevice.SyncMode) -> Unit)? = null,
) {
    BackHandler(onBack = onStop)

    val view = LocalView.current
    val density = LocalDensity.current
    val activityWindow = remember(view) {
        generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>()
            .firstOrNull()
            ?.window
    }
    DisposableEffect(view, activityWindow) {
        view.keepScreenOn = true
        activityWindow?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            view.keepScreenOn = false
            activityWindow?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            // 退出全屏播放器时恢复系统自动亮度。
            activityWindow?.let { win ->
                win.attributes = win.attributes.apply {
                    screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
            }
        }
    }

    val room = state.room
    val members = room?.members.orEmpty()
    val sharing = room?.summary?.sharing
    val sourceFps = sharing?.captureFps ?: 0
    // 注意：部分安卓平板/ColorOS（如 Android 17 / MTK）在全屏播放 SurfaceView 时
    // 动态切换 preferredDisplayModeId 会导致显示管线黑屏卡死（需按电源键才能恢复），
    // 因此不再在手机/平板全屏页自动切换显示模式。
    var danmakuVerifyOn by remember { mutableStateOf(false) }
    val aspect = remember(sharing?.captureWidth, sharing?.captureHeight) {
        val w = sharing?.captureWidth ?: 0
        val h = sharing?.captureHeight ?: 0
        if (w > 0 && h > 0) w.toFloat() / h.toFloat() else 16f / 9f
    }

    var controlsVisible by remember { mutableStateOf(true) }
    var scaleMode by remember { mutableStateOf(VideoScaleMode.FIT) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var panY by remember { mutableFloatStateOf(0f) }
    var muted by remember { mutableStateOf(false) }
    var volume by remember { mutableFloatStateOf(1f) }
    var brightness by remember(activityWindow) {
        val initial = activityWindow?.attributes?.screenBrightness?.takeIf { it >= 0f }
            ?: (Settings.System.getInt(view.context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f)
        mutableFloatStateOf(initial.coerceIn(0.02f, 1f))
    }
    var gestureHudKind by remember { mutableStateOf<GestureHudKind?>(null) }
    var gestureHudValue by remember { mutableFloatStateOf(0f) }
    var gestureHudSeq by remember { mutableLongStateOf(0L) }
    var chatOpen by remember { mutableStateOf(false) }
    var membersOpen by remember { mutableStateOf(false) }
    var qualityOpen by remember { mutableStateOf(false) }
    var textureRef by remember { mutableStateOf<TextureView?>(null) }
    var detectedCrop by remember { mutableStateOf(ContentCrop()) }

    val autoCropDetector = remember { MobileAutoCropDetector() }

    // 仅在切到「去黑边」或分辨率变化后的前 10 秒内采样一次并锁定，
    // 锁定后不再反复巡检重裁；若裁切不合适，切换裁切模式再切回即可重新采样。
    LaunchedEffect(textureRef, scaleMode, sharing?.captureWidth, sharing?.captureHeight) {
        autoCropDetector.reset()
        detectedCrop = ContentCrop()
        if (scaleMode != VideoScaleMode.AUTO_CROP) return@LaunchedEffect
        val tv = textureRef ?: return@LaunchedEffect
        val lumaBuf = IntArray(MobileAutoCropDetector.SAMPLE_WIDTH * MobileAutoCropDetector.SAMPLE_HEIGHT)
        var elapsedMs = 0L
        val maxWindowMs = 10_000L
        val interval = 500L
        while (elapsedMs < maxWindowMs) {
            if (tv.isAvailable && tv.width > 0 && tv.height > 0) {
                val bmp = runCatching {
                    tv.getBitmap(MobileAutoCropDetector.SAMPLE_WIDTH, MobileAutoCropDetector.SAMPLE_HEIGHT)
                }.getOrNull()
                if (bmp != null) {
                    val ok = MobileAutoCropDetector.extractLuma(bmp, lumaBuf)
                    bmp.recycle()
                    if (ok) {
                        val snap = autoCropDetector.pushLumaFrame(lumaBuf)
                        if (snap.changed) {
                            detectedCrop = snap.crop
                        }
                        if (snap.locked) break
                    }
                }
            }
            delay(interval)
            elapsedMs += interval
        }
    }

    LaunchedEffect(textureRef, aspect, scaleMode, zoom, panX, panY, detectedCrop) {
        textureRef?.let { applyVideoMatrix(it, aspect, scaleMode, zoom, panX, panY, detectedCrop) }
    }

    var metricsSnap by remember { mutableStateOf<PlayerMetricsSnapshot?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            val m = metricsProvider()
            metricsSnap = m?.let {
                PlayerMetricsSnapshot(
                    framesRendered = it.framesRendered,
                    framesDropped = it.framesDropped,
                    e2eLatencyMs = it.e2eLatencyMs,
                    clockTrusted = it.clockTrusted,
                )
            }
            delay(500)
        }
    }

    LaunchedEffect(controlsVisible, chatOpen, qualityOpen) {
        if (controlsVisible && !chatOpen && !qualityOpen) {
            delay(4_200)
            controlsVisible = false
        }
    }

    LaunchedEffect(gestureHudSeq) {
        if (gestureHudSeq > 0L) {
            delay(900)
            gestureHudKind = null
        }
    }

    val rendered = metricsSnap?.framesRendered ?: 0L
    var waitedMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(rendered == 0L) {
        if (rendered == 0L) {
            waitedMs = 0
            while (waitedMs < 20_000) {
                delay(500)
                waitedMs += 500
            }
        }
    }

    val snapThresholdPx = with(density) { 18.dp.toPx() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // 手势层仅包住视频画布，不拦截顶部/底部控制栏按钮（避免左下角清晰度菜单被父层同一帧关掉）。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(aspect, scaleMode, snapThresholdPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startX = down.position.x
                        val touchSlop = viewConfiguration.touchSlop
                        var mode = PlayerGestureMode.NONE
                        var totalDx = 0f
                        var totalDy = 0f
                        var lastX = down.position.x
                        var lastY = down.position.y

                        while (true) {
                            val event = awaitPointerEvent()
                            val pressedChanges = event.changes.filter { it.pressed }
                            val pressedCount = pressedChanges.size
                            if (pressedCount == 0) break

                            if (pressedCount >= 2) {
                                // 仅双指时触发缩放与拖拽平移
                                mode = PlayerGestureMode.PINCH
                                val gestureZoom = event.calculateZoom()
                                val pan = event.calculatePan()
                                val nextZoom = (zoom * gestureZoom).coerceIn(1f, 2.5f)
                                zoom = nextZoom
                                if (nextZoom <= 1.01f) {
                                    zoom = 1f
                                    panX = 0f
                                    panY = 0f
                                } else {
                                    val vw = (textureRef?.width ?: size.width).toFloat()
                                    val vh = (textureRef?.height ?: size.height).toFloat()
                                    val tf = computeVideoTransform(vw, vh, aspect, scaleMode, nextZoom, detectedCrop)
                                    val maxX = tf?.maxPanX ?: 0f
                                    val maxY = tf?.maxPanY ?: 0f
                                    panX = (panX + pan.x).coerceIn(-maxX, maxX)
                                    panY = (panY + pan.y).coerceIn(-maxY, maxY)
                                }
                                event.changes.forEach { it.consume() }
                            } else if (mode != PlayerGestureMode.PINCH) {
                                val ch = pressedChanges.first()
                                val dx = ch.position.x - lastX
                                val dy = ch.position.y - lastY
                                lastX = ch.position.x
                                lastY = ch.position.y
                                totalDx += dx
                                totalDy += dy

                                if (mode == PlayerGestureMode.NONE) {
                                    val dist = kotlin.math.hypot(totalDx, totalDy)
                                    if (dist > touchSlop && kotlin.math.abs(totalDy) > kotlin.math.abs(totalDx)) {
                                        mode = if (startX < size.width / 2f) {
                                            PlayerGestureMode.BRIGHTNESS
                                        } else {
                                            PlayerGestureMode.VOLUME
                                        }
                                    } else if (dist > touchSlop) {
                                        mode = PlayerGestureMode.IGNORED
                                    }
                                }

                                when (mode) {
                                    PlayerGestureMode.BRIGHTNESS -> {
                                        val delta = -dy / (size.height * 0.65f).coerceAtLeast(1f)
                                        val next = (brightness + delta).coerceIn(0.02f, 1f)
                                        brightness = next
                                        activityWindow?.let { win ->
                                            win.attributes = win.attributes.apply { screenBrightness = next }
                                        }
                                        gestureHudKind = GestureHudKind.BRIGHTNESS
                                        gestureHudValue = next
                                        gestureHudSeq++
                                        ch.consume()
                                    }
                                    PlayerGestureMode.VOLUME -> {
                                        val delta = -dy / (size.height * 0.65f).coerceAtLeast(1f)
                                        val next = (volume + delta).coerceIn(0f, 1f)
                                        volume = next
                                        val nextMuted = next <= 0.005f
                                        if (nextMuted != muted) {
                                            muted = nextMuted
                                            onSetMuted(nextMuted)
                                        }
                                        onSetVolume(next)
                                        gestureHudKind = GestureHudKind.VOLUME
                                        gestureHudValue = next
                                        gestureHudSeq++
                                        ch.consume()
                                    }
                                    else -> Unit
                                }
                            }
                        }

                        when (mode) {
                            PlayerGestureMode.PINCH -> if (zoom > 1.01f) {
                                val vw = (textureRef?.width ?: size.width).toFloat()
                                val vh = (textureRef?.height ?: size.height).toFloat()
                                val tf = computeVideoTransform(vw, vh, aspect, scaleMode, zoom, detectedCrop)
                                if (tf != null) {
                                    panX = snapPan(panX, tf.maxPanX, snapThresholdPx)
                                    panY = snapPan(panY, tf.maxPanY, snapThresholdPx)
                                }
                            }
                            PlayerGestureMode.NONE -> {
                                if (qualityOpen) {
                                    qualityOpen = false
                                } else {
                                    controlsVisible = !controlsVisible
                                }
                            }
                            else -> Unit
                        }
                    }
                },
        ) {
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).apply {
                        isOpaque = true
                        var boundSurface: Surface? = null
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                boundSurface?.release()
                                val surf = Surface(st)
                                boundSurface = surf
                                applyVideoMatrix(this@apply, aspect, scaleMode, zoom, panX, panY, detectedCrop)
                                onAttachSurface(surf)
                            }

                            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                                applyVideoMatrix(this@apply, aspect, scaleMode, zoom, panX, panY, detectedCrop)
                            }

                            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                boundSurface?.let { surf ->
                                    onDetachSurface(surf)
                                    runCatching { surf.release() }
                                }
                                boundSurface = null
                                return true
                            }

                            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                        }
                        textureRef = this
                    }
                },
                update = { tv ->
                    textureRef = tv
                    applyVideoMatrix(tv, aspect, scaleMode, zoom, panX, panY, detectedCrop)
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (rendered == 0L) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(
                    color = LcPalette.Amber,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    text = if (waitedMs >= 12_000) "还没收到画面，正在重试…" else "正在接入画面…",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.65f),
                )
            }
        }

        // 留言/弹幕层
        if (prefs.displayMode == MessageDisplayMode.DANMAKU) {
            DanmakuOverlay(
                messages = state.chat,
                settings = prefs.danmaku,
                modifier = Modifier.fillMaxSize().padding(top = 30.dp, bottom = 70.dp),
            )
        } else if (prefs.displayMode == MessageDisplayMode.LIVE) {
            LiveCommentOverlay(
                messages = state.chat,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 22.dp, bottom = if (controlsVisible) 96.dp else 28.dp)
                    .fillMaxWidth(0.62f),
            )
        }
        if (danmakuVerifyOn) {
            DanmakuVerifyOverlay(
                labelPrefix = "手机端 · ${sourceFps.takeIf { it > 0 } ?: 60}fps",
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 顶部控制
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)
                        )
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircleIconButton(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回房间",
                    onClick = onStop,
                    tint = Color.White,
                    background = Color.White.copy(alpha = 0.12f),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = room?.summary?.name ?: "放映中",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = metricsLine(metricsSnap, members.size),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                        color = Color.White.copy(alpha = 0.62f),
                        maxLines = 1,
                    )
                }
                LiveBadge()
                Spacer(Modifier.width(8.dp))
                CircleIconButton(
                    icon = Icons.Rounded.Groups,
                    contentDescription = "在座成员",
                    onClick = { membersOpen = true },
                    tint = Color.White,
                    background = Color.White.copy(alpha = 0.12f),
                )
            }
        }

        // 亮度 / 音量滑动调节 HUD
        AnimatedVisibility(
            visible = gestureHudKind != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 64.dp),
        ) {
            val kind = gestureHudKind
            if (kind != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color(0xD8121116))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Icon(
                        imageVector = when {
                            kind == GestureHudKind.BRIGHTNESS -> Icons.Rounded.Brightness6
                            gestureHudValue <= 0.005f -> Icons.AutoMirrored.Rounded.VolumeOff
                            else -> Icons.AutoMirrored.Rounded.VolumeUp
                        },
                        contentDescription = null,
                        tint = LcPalette.Amber,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    LinearProgressIndicator(
                        progress = { gestureHudValue.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .width(96.dp)
                            .height(4.dp)
                            .clip(CircleShape),
                        color = LcPalette.Amber,
                        trackColor = Color.White.copy(alpha = 0.2f),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "${(gestureHudValue * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                    )
                }
            }
        }

        // 底部控制
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))
                        )
                    )
                    .padding(horizontal = 16.dp)
                    .padding(top = 26.dp, bottom = 14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (danmakuVerifyOn) LcPalette.Amber.copy(alpha = 0.24f)
                                else Color.White.copy(alpha = 0.14f)
                            )
                            .clickable { danmakuVerifyOn = !danmakuVerifyOn }
                            .padding(horizontal = 11.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = if (danmakuVerifyOn) "停止测流畅" else "测流畅",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (danmakuVerifyOn) LcPalette.Amber else Color.White.copy(alpha = 0.85f),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    DisplayModePicker(current = prefs.displayMode, onChange = onSetDisplayMode)
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val qualityLabel = sharing?.qualityLabel?.ifBlank { "画质" } ?: "画质"
                    PlayerQualityButton(
                        qualityLabel = qualityLabel,
                        expanded = qualityOpen,
                        onToggle = { qualityOpen = !qualityOpen },
                        onDismiss = { qualityOpen = false },
                        onRequestQuality = onRequestQuality,
                    )
                    if (onSetSyncMode != null) {
                        Spacer(Modifier.width(6.dp))
                        val syncEntries = com.jzh.locoview.sync.multidevice.SyncMode.entries
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.14f))
                                .clickable {
                                    val next = syncEntries[(prefs.syncMode.ordinal + 1) % syncEntries.size]
                                    onSetSyncMode(next)
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = prefs.syncMode.labelZh,
                                style = MaterialTheme.typography.labelSmall,
                                color = LcPalette.Amber,
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    // 画幅模式三档切换：适应 / 裁剪 / 拉伸
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (scaleMode != VideoScaleMode.FIT) LcPalette.Amber.copy(alpha = 0.24f)
                                else Color.White.copy(alpha = 0.14f)
                            )
                            .clickable {
                                scaleMode = scaleMode.next()
                                panX = 0f
                                panY = 0f
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = scaleMode.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (scaleMode != VideoScaleMode.FIT) LcPalette.Amber else Color.White,
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    // 纯放大快捷切换（100% / 125% / 150% / 200%，也支持双指捏合自由缩放到 250%）
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (zoom > 1.01f) LcPalette.Amber.copy(alpha = 0.24f)
                                else Color.White.copy(alpha = 0.14f)
                            )
                            .clickable {
                                val presets = listOf(1.0f, 1.25f, 1.5f, 2.0f)
                                val next = presets.firstOrNull { it > zoom + 0.05f } ?: 1.0f
                                zoom = next
                                if (next <= 1.01f) {
                                    panX = 0f
                                    panY = 0f
                                }
                            }
                            .padding(horizontal = 11.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = "${(zoom * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (zoom > 1.01f) LcPalette.Amber else Color.White,
                        )
                    }
                    if (onEnterPip != null) {
                        Spacer(Modifier.width(8.dp))
                        CircleIconButton(
                            icon = Icons.Rounded.PictureInPictureAlt,
                            contentDescription = "小窗播放",
                            onClick = onEnterPip,
                            tint = Color.White,
                            background = Color.White.copy(alpha = 0.12f),
                            size = 38.dp,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    CircleIconButton(
                        icon = Icons.Rounded.ChatBubbleOutline,
                        contentDescription = "发言",
                        onClick = { chatOpen = true },
                        tint = Color.White,
                        background = Color.White.copy(alpha = 0.12f),
                        size = 38.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    CircleIconButton(
                        icon = Icons.Rounded.BugReport,
                        contentDescription = "诊断",
                        onClick = onOpenDiagnostics,
                        tint = Color.White,
                        background = Color.White.copy(alpha = 0.12f),
                        size = 38.dp,
                    )
                }
            }
        }
    }

    if (chatOpen) {
        PlayerChatDialog(
            onDismiss = { chatOpen = false },
            onSend = {
                onSendChat(it)
                chatOpen = false
            },
        )
    }

    if (membersOpen) {
        PlayerMembersSheet(
            members = members,
            selfId = selfId,
            sharerId = room?.sharerId?.value,
            onDismiss = { membersOpen = false },
        )
    }
}

private enum class PlayerGestureMode { NONE, PINCH, BRIGHTNESS, VOLUME, IGNORED }

private enum class GestureHudKind { BRIGHTNESS, VOLUME }

private data class PlayerMetricsSnapshot(
    val framesRendered: Long,
    val framesDropped: Long,
    val e2eLatencyMs: Double,
    val clockTrusted: Boolean,
)

private fun metricsLine(metrics: PlayerMetricsSnapshot?, memberCount: Int): String {
    if (metrics == null) return "$memberCount 人在座 · 正在连接"
    val latency = metrics.e2eLatencyMs
    val parts = mutableListOf<String>()
    parts += "$memberCount 人在座"
    if (latency > 0) parts += "延迟 ${latency.toInt()} ms"
    if (metrics.framesDropped > 0) parts += "丢帧 ${metrics.framesDropped}"
    parts += if (metrics.clockTrusted) "同步已校准" else "同步校准中"
    return parts.joinToString(" · ")
}

@Composable
internal fun PlayerQualityButton(
    qualityLabel: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    onDismiss: () -> Unit,
    onRequestQuality: ((com.jzh.locoview.media.encoder.VideoEncoderConfig.Quality) -> Unit)?,
) {
    Box {
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(
                    if (expanded) LcPalette.Amber.copy(alpha = 0.24f)
                    else Color.White.copy(alpha = 0.14f)
                )
                .clickable(enabled = onRequestQuality != null, onClick = onToggle)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(
                text = if (onRequestQuality != null) "$qualityLabel ▾" else qualityLabel,
                style = MaterialTheme.typography.labelSmall,
                color = LcPalette.Amber,
            )
        }
        if (onRequestQuality != null) {
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = onDismiss,
                containerColor = Color(0xF01C1B22),
                shape = RoundedCornerShape(14.dp),
            ) {
                com.jzh.locoview.media.encoder.VideoEncoderConfig.Quality.entries.forEach { q ->
                    val selected = qualityLabel.contains(q.label, ignoreCase = true) ||
                        (q.height > 0 && qualityLabel.contains("${q.height}P${q.fps}", ignoreCase = true))
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = q.label,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (selected) LcPalette.Amber else Color.White,
                            )
                        },
                        trailingIcon = if (selected) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = LcPalette.Amber,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        } else null,
                        onClick = {
                            onDismiss()
                            onRequestQuality(q)
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun DisplayModePicker(
    current: MessageDisplayMode,
    onChange: (MessageDisplayMode) -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.12f))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        MessageDisplayMode.entries.forEach { mode ->
            val selected = mode == current
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (selected) LcPalette.Amber.copy(alpha = 0.22f) else Color.Transparent)
                    .clickable { onChange(mode) }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) {
                Text(
                    text = when (mode) {
                        MessageDisplayMode.LIVE -> "直播"
                        MessageDisplayMode.DANMAKU -> "弹幕"
                        MessageDisplayMode.OFF -> "纯净"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) LcPalette.Amber else Color.White.copy(alpha = 0.6f),
                )
            }
        }
    }
}

@Composable
internal fun LiveCommentOverlay(messages: List<ChatMessage>, modifier: Modifier = Modifier) {
    // 每条直播留言只停留 12 秒（最后 2 秒渐隐），避免旧消息永久堆积在左下角。
    val seenAt = remember { mutableMapOf<String, Long>() }
    var seeded by remember { mutableStateOf(false) }
    var nowMs by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }

    LaunchedEffect(messages) {
        val now = SystemClock.uptimeMillis()
        if (!seeded) {
            // 首次进入将历史留言标记为已过期，避免一进房满屏旧记录；之后新到达的留言停留 12 秒自动渐隐
            messages.forEach { msg ->
                seenAt[msg.id] = now - LIVE_COMMENT_TTL_MS - 1_000L
            }
            seeded = true
        } else {
            messages.forEach { msg ->
                if (!seenAt.containsKey(msg.id)) {
                    seenAt[msg.id] = now
                }
            }
            if (seenAt.size > 200) {
                val activeIds = messages.mapTo(HashSet()) { it.id }
                seenAt.keys.retainAll(activeIds)
            }
        }
        nowMs = now
    }

    val active = messages.mapNotNull { msg ->
        val born = seenAt[msg.id] ?: return@mapNotNull null
        val age = nowMs - born
        if (age < 0L || age >= LIVE_COMMENT_TTL_MS) return@mapNotNull null
        msg to age
    }.takeLast(4)

    LaunchedEffect(active.isNotEmpty()) {
        while (active.isNotEmpty()) {
            delay(400)
            nowMs = SystemClock.uptimeMillis()
        }
    }

    if (active.isEmpty()) return

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        active.forEach { (message, age) ->
            val fadeAlpha = if (age > LIVE_COMMENT_TTL_MS - LIVE_COMMENT_FADE_MS) {
                ((LIVE_COMMENT_TTL_MS - age).toFloat() / LIVE_COMMENT_FADE_MS).coerceIn(0f, 1f)
            } else {
                1f
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.Black.copy(alpha = 0.36f * fadeAlpha))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    text = message.senderNickname,
                    style = MaterialTheme.typography.labelSmall,
                    color = LcPalette.Amber.copy(alpha = fadeAlpha),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = fadeAlpha),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private const val LIVE_COMMENT_TTL_MS = 12_000L
private const val LIVE_COMMENT_FADE_MS = 2_000L

// ---------------- 弹幕渲染 ----------------

private data class FlyingDanmaku(
    val sender: String,
    val body: String,
    val lane: Int,
    val bornNs: Long,
    val senderWidthPx: Float,
    val totalWidthPx: Float,
)

@Composable
internal fun DanmakuOverlay(
    messages: List<ChatMessage>,
    settings: com.jzh.locoview.core.model.DanmakuSettings,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val items = remember { mutableStateListOf<FlyingDanmaku>() }
    val seen = remember { mutableSetOf<String>() }
    var seeded by remember { mutableStateOf(false) }
    val bodyPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            color = android.graphics.Color.WHITE
        }
    }
    val senderPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            color = 0xFFF5B759.toInt() // 暖琥珀色，突出发送者名字
        }
    }
    val shadowPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            color = 0xC0000000.toInt()
        }
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var frameNs by remember { mutableLongStateOf(0L) }

    val fontPx = with(density) { settings.fontSizeSp.sp.toPx() }
    val lineHeight = fontPx * 1.55f

    LaunchedEffect(fontPx, settings.opacityPercent) {
        val a = (settings.opacityPercent * 255 / 100)
        bodyPaint.textSize = fontPx
        bodyPaint.alpha = a
        senderPaint.textSize = fontPx
        senderPaint.alpha = a
        shadowPaint.textSize = fontPx
        shadowPaint.alpha = (a * 3) / 4
    }

    val areaFraction = when (settings.area) {
        DanmakuArea.TOP_QUARTER -> 0.25f
        DanmakuArea.MIDDLE_HALF -> 0.5f
        DanmakuArea.FULL -> 1f
    }
    val laneCount = ((size.height * areaFraction) / lineHeight).toInt().coerceIn(1, 40)
    val topOffset = when (settings.area) {
        DanmakuArea.TOP_QUARTER -> 6f
        DanmakuArea.MIDDLE_HALF -> size.height * 0.2f
        DanmakuArea.FULL -> 6f
    }
    val speed = settings.speedPxPerSec * (size.width.coerceAtLeast(1) / 1080f).coerceIn(0.6f, 1.8f)

    LaunchedEffect(messages, size, laneCount) {
        if (size.width == 0) return@LaunchedEffect
        // 首次切入弹幕模式时把当前所有历史留言标记为已读，绝不重刷旧消息；
        // 仅发射切换之后新到达的留言。
        if (!seeded) {
            messages.forEach { seen.add(it.id) }
            seeded = true
            return@LaunchedEffect
        }
        val alive = messages.mapTo(HashSet(messages.size)) { it.id }
        seen.retainAll(alive)
        val fresh = messages.filter { seen.add(it.id) }.takeLast(8)
        val baseNs = if (frameNs > 0L) frameNs else System.nanoTime()
        fresh.forEachIndexed { index, message ->
            val senderPrefix = if (settings.showNickname && message.senderNickname.isNotBlank()) {
                "${message.senderNickname}："
            } else {
                ""
            }
            val body = message.text.replace("\n", " ")
            val senderW = if (senderPrefix.isNotEmpty()) senderPaint.measureText(senderPrefix) else 0f
            val bodyW = bodyPaint.measureText(body)
            val lane = if (laneCount <= 0) 0 else (items.size + index) % laneCount
            items += FlyingDanmaku(
                sender = senderPrefix,
                body = body,
                lane = lane,
                bornNs = baseNs + index * 220_000_000L,
                senderWidthPx = senderW,
                totalWidthPx = senderW + bodyW,
            )
        }
        if (items.size > 80) items.subList(0, items.size - 80).clear()
    }

    val hasItems = items.isNotEmpty()
    LaunchedEffect(hasItems) {
        if (!hasItems) return@LaunchedEffect
        while (true) {
            withFrameNanos { frameNs = it }
        }
    }

    LaunchedEffect(speed, size.width, hasItems) {
        if (!hasItems) return@LaunchedEffect
        while (true) {
            delay(700)
            val nowNs = if (frameNs > 0L) frameNs else System.nanoTime()
            val safeSpeed = speed.coerceAtLeast(40f)
            items.removeAll { item ->
                val maxLifeNs = ((size.width + item.totalWidthPx + 64f) / safeSpeed * 1e9f).toLong()
                nowNs - item.bornNs > maxLifeNs
            }
        }
    }

    Canvas(modifier.onSizeChanged { size = it }) {
        // 严格使用 Choreographer VSync frameNs（零相位抖动），不再混用 uptimeMillis。
        val nowNs = if (frameNs > 0L) frameNs else System.nanoTime()
        val w = this.size.width
        val h = this.size.height
        if (w <= 0 || h <= 0) return@Canvas
        val lanes = ((h * areaFraction) / lineHeight).toInt().coerceIn(1, 40)
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            items.forEach { item ->
                val elapsed = (nowNs - item.bornNs) / 1e9f
                if (elapsed < 0f) return@forEach
                val x = w - elapsed * speed
                if (x + item.totalWidthPx < 0f) return@forEach
                val lane = (item.lane % lanes)
                val y = topOffset + lane * lineHeight + fontPx
                if (item.sender.isNotEmpty()) {
                    native.drawText(item.sender, x + 1.5f, y + 1.5f, shadowPaint)
                    native.drawText(item.body, x + item.senderWidthPx + 1.5f, y + 1.5f, shadowPaint)
                    native.drawText(item.sender, x, y, senderPaint)
                    native.drawText(item.body, x + item.senderWidthPx, y, bodyPaint)
                } else {
                    native.drawText(item.body, x + 1.5f, y + 1.5f, shadowPaint)
                    native.drawText(item.body, x, y, bodyPaint)
                }
            }
        }
        // 让 frameNs 参与重组（Canvas 每帧重绘）
        if (frameNs < 0) drawCircle(Color.Transparent, 1f, Offset.Zero)
    }
}

/**
 * 手机端弹幕流畅度验证层（弹幕验证法）：
 * 匀速横移三条验证弹幕与参考竖条，严格使用 `withFrameNanos` 驱动并实时输出 VSync 帧率/间隔/掉帧。
 */
@Composable
private fun DanmakuVerifyOverlay(
    labelPrefix: String,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val fontPx = with(density) { 15.sp.toPx() }
    val textPaint = remember(fontPx) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            textSize = fontPx
            color = android.graphics.Color.WHITE
        }
    }
    val shadowPaint = remember(fontPx) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            textSize = fontPx
            color = 0xCC000000.toInt()
        }
    }
    val barPaint = remember { Paint().apply { color = 0xCCF5B759.toInt() } }
    var frameNs by remember { mutableLongStateOf(0L) }
    var startNs by remember { mutableLongStateOf(0L) }
    var summary by remember { mutableStateOf("采样中…") }

    LaunchedEffect(Unit) {
        var prev = 0L
        var count = 0
        var sumMs = 0.0
        var maxMs = 0.0
        var janks = 0
        var reportAt = 0L
        while (true) {
            withFrameNanos { now ->
                if (startNs == 0L) startNs = now
                if (prev > 0L) {
                    val dtMs = (now - prev) / 1e6
                    if (dtMs in 2.0..200.0) {
                        count++
                        sumMs += dtMs
                        if (dtMs > maxMs) maxMs = dtMs
                        if (dtMs > 25.0) janks++
                    }
                    if (reportAt == 0L) reportAt = now
                    if (now - reportAt >= 500_000_000L && count > 0) {
                        val avg = sumMs / count
                        summary = String.format("%.1fHz · %.1fms · 最大 %.1fms · 掉帧 %d", 1000.0 / avg, avg, maxMs, janks)
                        count = 0; sumMs = 0.0; maxMs = 0.0; janks = 0; reportAt = now
                    }
                }
                prev = now
                frameNs = now
            }
        }
    }

    Box(modifier = modifier) {
        Canvas(Modifier.fillMaxSize()) {
            val now = frameNs
            val t0 = startNs
            if (now <= 0L || t0 <= 0L) return@Canvas
            val elapsed = (now - t0) / 1e9f
            val w = size.width
            val h = size.height
            val speed = (w / 4.0f).coerceAtLeast(180f)
            val barX = (elapsed * speed) % (w + 10f) - 5f
            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                native.drawRect(barX, 0f, barX + 3f, h, barPaint)
                val labels = arrayOf(
                    "▶ 弹幕验证 1 · $labelPrefix",
                    "▶ 弹幕验证 2 · $summary",
                    "▶ 弹幕验证 3 · 匀速无跳步即为流畅",
                )
                val span = w + 520f
                for (i in labels.indices) {
                    val phase = (elapsed * speed + i * (span / 3f)) % span
                    val x = w - phase
                    val y = h * (0.24f + i * 0.22f)
                    native.drawText(labels[i], x + 1.5f, y + 1.5f, shadowPaint)
                    native.drawText(labels[i], x, y, textPaint)
                }
            }
        }
        Text(
            text = "弹幕验证 · $summary",
            style = MaterialTheme.typography.labelSmall,
            color = LcPalette.Amber,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 56.dp, end = 14.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xCC11141B))
                .padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}

// ---------------- 弹窗 ----------------

@Composable
private fun PlayerChatDialog(onDismiss: () -> Unit, onSend: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text("说点什么") },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { if (it.length <= ChatMessage.MAX_TEXT_LENGTH) text = it },
                    placeholder = { Text("发送到影厅留言") },
                    maxLines = 3,
                    shape = RoundedCornerShape(18.dp),
                )
                Spacer(Modifier.height(10.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(ChatMessage.QUICK_REACTIONS) { emoji ->
                        Text(
                            text = emoji,
                            fontSize = 22.sp,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.08f))
                                .clickable { onSend(emoji) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSend(text) },
                enabled = text.isNotBlank(),
            ) { Text("发送") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerMembersSheet(
    members: List<Member>,
    selfId: String?,
    sharerId: String?,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 22.dp)
                .padding(bottom = 28.dp),
        ) {
            Text("今天的观众", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(14.dp))
            members.forEach { member ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(
                        emoji = member.avatar,
                        seed = member.userId.value,
                        size = 42.dp,
                        ring = member.userId.value == sharerId,
                        showHostBadge = member.role == RoomRole.HOST,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = member.nickname + if (member.userId.value == selfId) "（你）" else "",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = when (member.role) {
                                RoomRole.HOST -> "房主"
                                RoomRole.SHARER -> "正在共享"
                                RoomRole.MEMBER -> "观众"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (member.userId.value == sharerId) {
                        TagChip(text = "画面来源", selected = true, icon = Icons.Rounded.Subtitles)
                    }
                }
            }
        }
    }
}
