package com.jzh.locoview.media.source

import android.Manifest
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Surface
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.MonotonicClock
import com.jzh.locoview.core.common.UserFacingException
import com.jzh.locoview.media.capture.InternalAudioCapture
import com.jzh.locoview.media.capture.ScreenCaptureController
import com.jzh.locoview.media.encoder.BlackScreenHeuristic
import com.jzh.locoview.media.encoder.ScreenVideoEncoder
import com.jzh.locoview.core.model.SourceConfig
import com.jzh.locoview.core.model.SourceInfo
import com.jzh.locoview.media.encoder.VideoEncoderConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger

/**
 * 屏幕共享完整管线：授权 → 采集 → 编码 → 音频 → 帧回调。
 *
 * 这是媒体链路的"总装"：把 capture / encoder / audio 三个模块拼起来，
 * 对外只暴露 [start] / [stop] / [reconfigure] 与两个帧回调。
 *
 * 生命周期（严格顺序，Android 14+ 硬要求）：
 * ```
 * 1. Activity 请求授权 → onActivityResult(RESULT_OK, data)
 * 2. **先** ServiceHelper.startForeground()（mediaProjection 类型）
 * 3. capture.startProjection(resultCode, data, callback)
 * 4. encoder.start() → 得到 InputSurface
 * 5. capture.createVirtualDisplay(surface, ...)
 * 6. audio.start() → readLoop（可选）
 * 7. 停止：audio.stop() → capture.release() → encoder.stop() → 前台服务 stop
 * ```
 *
 * 为什么时间戳不用编码器的 PTS：见 [ScreenVideoEncoder] 类注释。
 */
class ScreenSharePipeline(
    private val context: Context,
    private val clock: MonotonicClock,
    private val onVideoFrame: (data: ByteArray, captureNanos: Long, keyFrame: Boolean, config: Boolean) -> Unit,
    private val onAudioFrame: (pcm: ByteArray, frameCount: Int, timestampNanos: Long) -> Unit,
    private val onStopped: (reason: String) -> Unit,
    /** 屏幕旋转/尺寸变化并重建编码器后回调，让房间与浏览器拿到新的宽高。 */
    private val onInfoChanged: (SourceInfo) -> Unit = {},
) {
    private val capture = ScreenCaptureController(context)
    private var encoder: ScreenVideoEncoder? = null
    /**
     * 编码器代数：重建编码器后，旧编码器可能还有 1~2 帧在回调途中。
     * 用代数把迟到的旧帧丢弃，避免新流里混进旧尺寸的帧导致观看端解码器卡死。
     */
    private val encoderGeneration = AtomicInteger(0)
    private var audio: InternalAudioCapture? = null
    private var audioThread: Thread? = null

    // ---- 屏幕旋转：横竖屏切换时必须重配 VirtualDisplay/编码器 ----
    // 否则原画共享会一直按启动时的方向采集：手机转横屏后画面被缩进竖屏画布，
    // PC 端看到的就是"中间一小块"。
    private val displayManager: DisplayManager? by lazy {
        context.getSystemService(DisplayManager::class.java)
    }
    private val rotationHandler = Handler(Looper.getMainLooper())
    @Volatile private var rotationExecutor: java.util.concurrent.ExecutorService? = null
    @Volatile private var displayListener: DisplayManager.DisplayListener? = null
    @Volatile private var lastDisplayWidth = 0
    @Volatile private var lastDisplayHeight = 0

    // ---- 测试图样（诊断）：不经过屏幕采集，画面/声音都由本机合成 ----
    private var pattern: TestPatternRenderer? = null
    @Volatile private var patternMode = false
    @Volatile private var toneRunning = false
    private var toneThread: Thread? = null

    /** 启动时的配置（动态调画质时作为基准，保证编码器/音频参数不变）。 */
    @Volatile private var config: SourceConfig? = null

    /**
     * 黑屏启发式检测（DRM 内容通常被系统剔除成黑屏；只提示，不绕过）。
     *
     * Android 14 不允许同一个 MediaProjection 建第二个 VirtualDisplay
     * （实测会直接让系统停止投屏），所以只能从编码输出的大小间接判断。
     */
    private var blackHeuristic: BlackScreenHeuristic? = null
    private val _blackScreen = MutableStateFlow(false)
    val blackScreen: StateFlow<Boolean> = _blackScreen.asStateFlow()

    /**
     * 帧出口。默认走构造参数；[bindSink] 可以在**运行中**把它重定向到
     * 媒体枢纽（MediaHub），不必重建采集管线。
     *
     * 为什么要这个间接层：采集授权是"一次性、用户手动点确认"的，
     * 换一个下游消费者就应该换出口，而不是让用户重新授权。
     */
    @Volatile private var sinkVideo: (ByteArray, Long, Boolean, Boolean) -> Unit = onVideoFrame
    @Volatile private var sinkAudio: (ByteArray, Int, Long) -> Unit = onAudioFrame

    /** 把帧出口重定向（例如接到 MediaHub）。 */
    fun bindSink(
        onVideo: (data: ByteArray, captureNanos: Long, keyFrame: Boolean, config: Boolean) -> Unit,
        onAudio: (pcm: ByteArray, frameCount: Int, timestampNanos: Long) -> Unit,
    ) {
        sinkVideo = onVideo
        sinkAudio = onAudio
    }

    @Volatile private var started = false
    @Volatile private var audioEnabled = false
    @Volatile private var actualAudioSampleRate = 0
    @Volatile private var actualAudioChannels = 0

    val isRunning: Boolean get() = started

    /** 当前是否在测试图样模式（诊断；画面不是真实屏幕内容）。 */
    val isTestPattern: Boolean get() = patternMode

    /** 供 UI 弹系统授权对话框。 */
    fun createCaptureIntent(): Intent = capture.createCaptureIntent()

    /** 当前屏幕尺寸（用于"原画"档与 UI 提示）。 */
    fun screenMetrics() = capture.screenMetrics()

    /** 实际音频输出路径（诊断提示"你可能用蓝牙耳机，会有额外延迟"）。 */
    fun audioRouteHint(): String =
        if (patternMode) "测试图样合成音" else audio?.outputRouteHint() ?: "未开始采集"

    /**
     * 启动管线。**调用前必须已经启动前台服务**（见类注释）。
     */
    fun start(resultCode: Int, data: Intent, config: SourceConfig): SourceInfo {
        if (started) stop()
        val metrics = capture.screenMetrics()
        blackHeuristic = BlackScreenHeuristic().apply { updateSize(metrics.width, metrics.height) }
        _blackScreen.value = false

        // 1) 授权
        capture.startProjection(resultCode, data, object : ScreenCaptureController.Callback {
            override fun onProjectionStopped() {
                L.i(TAG, "系统撤销了屏幕共享授权")
                stop()
                onStopped("系统已停止屏幕共享")
            }
        })

        // 2) 编码器
        // 固定档位（720P/1080P/1440P）默认按横屏写死；竖屏启动时先交换长短边，
        // 否则会把竖屏画面塞进横屏画布。旋转后由 DisplayListener 再次按方向重配。
        val (targetW, targetH) = RotationSizing.target(config, metrics.width, metrics.height)
        val startConfig = if (targetW > 0 && targetH > 0) {
            config.copy(targetWidth = targetW, targetHeight = targetH)
        } else {
            config
        }
        val enc = createEncoder()
        val negotiated = enc.start(startConfig, metrics.width, metrics.height)
        blackHeuristic?.updateSize(negotiated.width, negotiated.height)
        encoder = enc
        val surface: Surface = enc.surface
            ?: throw UserFacingException("编码器初始化失败")

        // 3) VirtualDisplay → 编码器 InputSurface
        capture.bindSurface(surface)
        capture.createVirtualDisplay(
            surface = surface,
            width = negotiated.width,
            height = negotiated.height,
            densityDpi = metrics.densityDpi,
        )
        registerDisplayListener()

        // 4) 音频（可选；失败不阻断视频）；上报硬件实际采样的参数而非写死的配置值
        val audioActual = if (config.captureAudio) tryStartAudio(config) else null
        audioEnabled = audioActual != null
        actualAudioSampleRate = audioActual?.sampleRate ?: 0
        actualAudioChannels = audioActual?.channelCount ?: 0

        started = true
        this.config = config
        return SourceInfo(
            width = negotiated.width,
            height = negotiated.height,
            fps = negotiated.fps,
            videoMime = negotiated.mime,
            videoBitrateBps = negotiated.bitrate,
            audioEnabled = audioEnabled,
            audioSampleRate = actualAudioSampleRate,
            audioChannels = actualAudioChannels,
            audioBytesPerSample = if (audioEnabled) 2 else 0,
            encoderName = negotiated.encoderName,
        )
    }

    /**
     * 启动**测试图样**共享（诊断用）：不申请也不使用 MediaProjection。
     *
     * 画面是 [TestPatternRenderer] 直接画进编码器 InputSurface 的合成图样，
     * 声音是 [TestPattern] 合成的正弦 + 每秒「滴」声；编码、网络、解码、渲染
     * 与真实共享走完全相同的代码。观看端如果看它也卡，问题就不在屏幕采集。
     *
     * 不启动前台服务、不需要任何权限；代价是画面不是真实屏幕内容。
     */
    fun startTestPattern(config: SourceConfig): SourceInfo {
        if (started) stop()
        val metrics = capture.screenMetrics()
        blackHeuristic = null
        _blackScreen.value = false

        val enc = createEncoder()
        val negotiated = enc.start(config, metrics.width, metrics.height)
        encoder = enc
        val surface: Surface = enc.surface ?: throw UserFacingException("编码器初始化失败")
        val renderer = TestPatternRenderer(
            surface = surface,
            width = negotiated.width,
            height = negotiated.height,
            fps = negotiated.fps,
            clock = clock,
            onFatal = { msg ->
                // 回调在绘制线程上：另起线程再 stop()，否则 join 自己会等满超时。
                Thread({
                    stop()
                    onStopped(msg)
                }, "locoview-test-pattern-stop").start()
            },
        )
        renderer.start()
        pattern = renderer
        patternMode = true
        started = true
        this.config = config
        val sampleRate = config.audioSampleRate.takeIf { it > 0 } ?: 48_000
        val channels = config.audioChannels.coerceIn(1, 2)
        audioEnabled = config.captureAudio && tryStartSyntheticAudio(sampleRate, channels)
        actualAudioSampleRate = if (audioEnabled) sampleRate else 0
        actualAudioChannels = if (audioEnabled) channels else 0

        L.i(TAG, "测试图样已启动 ${negotiated.width}x${negotiated.height}@${negotiated.fps}（未采集屏幕）")
        return SourceInfo(
            width = negotiated.width,
            height = negotiated.height,
            fps = negotiated.fps,
            videoMime = negotiated.mime,
            videoBitrateBps = negotiated.bitrate,
            audioEnabled = audioEnabled,
            audioSampleRate = actualAudioSampleRate,
            audioChannels = actualAudioChannels,
            audioBytesPerSample = if (audioEnabled) 2 else 0,
            encoderName = negotiated.encoderName,
        )
    }

    /**
     * 尝试启动内部音频采集。**失败不阻断视频**——这是产品决策：
     * 没有录音权限 / 目标 App 禁止采集时，用户至少还能看画面。
     *
     * 权限前置条件：`RECORD_AUDIO` 必须由调用方（UI 层）先取得；
     * 这里不重复申请（服务/管线层不做 UI 交互），但 [InternalAudioCapture.start]
     * 内部会再检查一次并抛可展示的错误，被下面的 catch 转成"仅无音频"。
     */
    @android.annotation.SuppressLint("MissingPermission")
    private fun tryStartAudio(sourceConfig: SourceConfig): InternalAudioCapture.Actual? = try {
        val a = InternalAudioCapture(context, projectionForAudio())
            .also { audio = it }
        val actual = a.start(
            InternalAudioCapture.Config(
                sampleRate = sourceConfig.audioSampleRate.takeIf { it > 0 } ?: 48_000,
                channelCount = sourceConfig.audioChannels.coerceIn(1, 2),
            )
        )
        val t = Thread({
            a.readLoop { pcm, frames, tsNanos -> sinkAudio(pcm, frames, tsNanos) }
        }, "locoview-audio").apply { isDaemon = true; start() }
        audioThread = t
        L.i(TAG, "音频采集已启动 ${actual.sampleRate}Hz x${actual.channelCount}")
        actual
    } catch (e: UserFacingException) {
        // 用户会看到提示，但视频继续
        L.w(TAG, "音频不可用: ${e.userMessage}")
        audio = null
        null
    } catch (t: Throwable) {
        L.w(TAG, "音频采集异常: ${t.message}")
        audio = null
        null
    }

    /**
     * 测试图样模式的合成音源：20ms 一块 16-bit PCM，按实时节奏交给同一个
     * [sinkAudio] 出口。时间戳与真实采集一样取 [MonotonicClock]。
     */
    private fun tryStartSyntheticAudio(sampleRate: Int, channels: Int): Boolean {
        val framesPerChunk = TestPattern.framesPerChunk(sampleRate)
        val chunkNs = framesPerChunk.toLong() * 1_000_000_000L / sampleRate
        toneRunning = true
        toneThread = Thread({
            var startFrame = 0L
            var next = clock.nanos()
            while (toneRunning) {
                val pcm = ByteArray(framesPerChunk * channels * 2)
                TestPattern.fillPcm16(pcm, startFrame, sampleRate, channels)
                sinkAudio(pcm, framesPerChunk, clock.nanos())
                startFrame += framesPerChunk
                next += chunkNs
                val now = clock.nanos()
                val wait = next - now
                if (wait > 0) {
                    java.util.concurrent.locks.LockSupport.parkNanos(wait)
                } else if (-wait > chunkNs * 5) {
                    // 落后太多（卡顿/调度延迟）就重新对齐，不做突发补发
                    next = now
                }
            }
        }, "locoview-test-tone").apply { isDaemon = true; start() }
        L.i(TAG, "测试音已启动 ${sampleRate}Hz x$channels")
        return true
    }

    /** 内部音频采集需要 MediaProjection 实例——由 capture 模块提供。 */
    private fun projectionForAudio(): android.media.projection.MediaProjection =
        capture.requireProjection()

    /** 创建编码器并绑定当前代数；旧代数编码器迟到的输出会被丢弃。 */
    private fun createEncoder(): ScreenVideoEncoder {
        val generation = encoderGeneration.incrementAndGet()
        return ScreenVideoEncoder(clock) { data: ByteArray, ts: Long, key: Boolean, cfg: Boolean ->
            if (generation == encoderGeneration.get()) emitVideo(data, ts, key, cfg)
        }
    }

    /** 所有编码帧的统一出口：先做黑屏启发式统计，再交给真正的消费者。 */
    private fun emitVideo(data: ByteArray, captureNanos: Long, keyFrame: Boolean, config: Boolean) {
        if (!config) {
            blackHeuristic?.onFrame(data.size, keyFrame, clock.millis())?.let { black ->
                _blackScreen.value = black
                L.i(TAG, if (black) "疑似黑屏（编码帧持续过小）" else "画面恢复正常")
            }
        }
        sinkVideo(data, captureNanos, keyFrame, config)
    }

    /** 请求关键帧（新观看者加入）。 */
    fun requestKeyFrame() {
        encoder?.requestKeyFrame()
    }

    /** 动态调码率（弱网降码率）。 */
    fun setBitrate(bps: Int) {
        encoder?.setBitrate(bps)
        config = config?.copy(videoBitrateBps = bps)
    }

    private fun registerDisplayListener() {
        if (displayListener != null) return
        val dm = displayManager ?: return
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId != android.view.Display.DEFAULT_DISPLAY) return
                // 等旋转动画结束再读尺寸，避免拿到旋转过程中的中间值。
                rotationHandler.removeCallbacks(rotationCheck)
                rotationHandler.postDelayed(rotationCheck, ROTATION_DEBOUNCE_MS)
            }
        }
        dm.registerDisplayListener(listener, rotationHandler)
        displayListener = listener
        val m = capture.screenMetrics()
        lastDisplayWidth = m.width
        lastDisplayHeight = m.height
        rotationExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "locoview-rotation")
        }
    }

    private fun unregisterDisplayListener() {
        rotationHandler.removeCallbacksAndMessages(null)
        displayListener?.let { listener ->
            runCatching { displayManager?.unregisterDisplayListener(listener) }
        }
        displayListener = null
        rotationExecutor?.shutdownNow()
        rotationExecutor = null
    }

    /** 旋转稳定后检查尺寸；只有真的变了才重建，避免无谓打断编码。 */
    private val rotationCheck: Runnable = Runnable {
        val executor = rotationExecutor ?: return@Runnable
        executor.execute {
            if (!started || patternMode) return@execute
            val first = capture.screenMetrics()
            if (first.width == lastDisplayWidth && first.height == lastDisplayHeight) return@execute
            // 旋转动画期间 DisplayListener 会反复回调，尺寸可能还是过渡值。
            // 隔 300ms 再采一次，两次一致才重建；否则重新排队——
            // 连环重建会让每个观看者反复断流、黑屏、请求关键帧。
            try {
                Thread.sleep(ROTATION_SETTLE_MS)
            } catch (_: InterruptedException) {
                return@execute
            }
            if (!started || patternMode) return@execute
            val m = capture.screenMetrics()
            if (m.width != first.width || m.height != first.height) {
                rotationHandler.postDelayed(rotationCheck, ROTATION_DEBOUNCE_MS)
                return@execute
            }
            if (m.width == lastDisplayWidth && m.height == lastDisplayHeight) return@execute
            val base = config ?: return@execute
            val (targetW, targetH) = RotationSizing.target(base, m.width, m.height)
            val info = changeQuality(targetW, targetH, base.targetFps, base.videoBitrateBps)
            if (info != null) {
                L.i(TAG, "屏幕旋转，采集已重配为 ${info.width}x${info.height}")
                onInfoChanged(info)
            }
        }
    }

    /**
     * 动态切换分辨率/帧率/码率。
     *
     * 与 [reconfigure] 的区别：**不重新申请授权**。MediaProjection 与音频采集
     * 都保留，只重建编码器；VirtualDisplay 原地 `resize` 并换绑新 Surface。
     * 不释放显示：Android 14 上释放唯一的 VirtualDisplay 会让整个
     * MediaProjection 被系统撤销，之后无法再次采集。
     *
     * @return 实际生效的参数；失败时已尽量回退到原参数并返回 null。
     *         如果连回退都失败，会停止管线并回调 [onStopped]。
     */
    @Synchronized
    fun changeQuality(
        width: Int,
        height: Int,
        fps: Int,
        bitrateBps: Int,
        codec: com.jzh.locoview.core.model.VideoCodecPreference? = null,
    ): SourceInfo? {
        if (!started) return null
        if (patternMode) {
            // 图样模式没有 VirtualDisplay 可重建；码率仍可单独调（setBitrate）。
            L.i(TAG, "测试图样模式不切换分辨率")
            return null
        }
        val base = config ?: return null
        val metrics = capture.screenMetrics()
        val rawTarget = base.copy(
            targetWidth = width,
            targetHeight = height,
            targetFps = fps,
            videoBitrateBps = bitrateBps,
            codec = codec ?: base.codec,
        )
        // 保持与当前屏幕横竖屏方向一致（例如竖屏共享时，观众点 1080P60 应切为 1080x1920 而非 1920x1080）。
        val (orientedW, orientedH) = RotationSizing.target(rawTarget, metrics.width, metrics.height)
        val target = if (orientedW > 0 && orientedH > 0) {
            rawTarget.copy(targetWidth = orientedW, targetHeight = orientedH)
        } else {
            rawTarget
        }

        // 关键顺序修复（解决 OPPO/ColorOS/Android 17/MTK 切画质后全平台黑屏只剩声音）：
        // 1) 优先保留旧编码器在线，先启动新编码器并把 VirtualDisplay 切到新 Surface，再停止旧编码器；
        //    绝不让 VirtualDisplay 指向一个已经 stop/release 的死 Surface。
        // 2) 若设备仅允许单个硬件编码器导致并发 start 失败，再先 detachSurface -> stop old -> start new。
        val old = encoder
        var newEnc: ScreenVideoEncoder? = null
        var stoppedOld = false
        val result = runCatching {
            val (enc, negotiated) = try {
                val candidate = createEncoder()
                newEnc = candidate
                candidate to candidate.start(target, metrics.width, metrics.height)
            } catch (firstErr: Throwable) {
                L.w(TAG, "并发创建新编码器失败，先解绑旧 Surface 后重试: ${firstErr.message}")
                runCatching { newEnc?.stop() }
                newEnc = null
                capture.detachSurface()
                encoder = null
                encoderGeneration.incrementAndGet()
                runCatching { old?.stop() }
                stoppedOld = true
                val candidate = createEncoder()
                newEnc = candidate
                candidate to candidate.start(target, metrics.width, metrics.height)
            }
            val surface = enc.surface ?: throw UserFacingException("编码器初始化失败")
            encoderGeneration.incrementAndGet()
            capture.bindSurface(surface)
            capture.createVirtualDisplay(
                surface = surface,
                width = negotiated.width,
                height = negotiated.height,
                densityDpi = metrics.densityDpi,
            )
            blackHeuristic?.updateSize(negotiated.width, negotiated.height)
            encoder = enc
            config = target
            if (!stoppedOld && old != null) {
                runCatching { old.stop() }
            }
            enc to negotiated
        }

        result.onFailure { t ->
            // createVirtualDisplay 失败时立即释放新建的编码器，避免硬件编码器泄漏。
            runCatching { newEnc?.stop() }
            L.w(TAG, "切换画质失败: ${t.message}", t)
        }
        result.getOrNull()?.let { (_, n) ->
            lastDisplayWidth = metrics.width
            lastDisplayHeight = metrics.height
            L.i(TAG, "画质已切换 ${n.width}x${n.height}@${n.fps} ${n.bitrate / 1000}kbps")
            return SourceInfo(
                width = n.width,
                height = n.height,
                fps = n.fps,
                videoMime = n.mime,
                videoBitrateBps = n.bitrate,
                audioEnabled = audioEnabled,
                audioSampleRate = actualAudioSampleRate,
                audioChannels = actualAudioChannels,
                audioBytesPerSample = if (audioEnabled) 2 else 0,
                encoderName = n.encoderName,
            )
        }

        if (!rollback(base, metrics)) {
            L.w(TAG, "画质切换与回退都失败，停止共享")
            stop()
            onStopped("画质切换失败，屏幕共享已停止")
        }
        return null
    }

    /** 恢复原配置；成功返回 true。 */
    private fun rollback(base: SourceConfig, metrics: ScreenCaptureController.ScreenMetrics): Boolean {
        val enc = createEncoder()
        return runCatching {
            val n = enc.start(base, metrics.width, metrics.height)
            val surface = enc.surface ?: error("编码器初始化失败")
            capture.bindSurface(surface)
            capture.createVirtualDisplay(surface, n.width, n.height, metrics.densityDpi)
            encoder = enc
            config = base
            L.i(TAG, "已回退到 ${n.width}x${n.height}")
            true
        }.getOrElse { t ->
            L.w(TAG, "回退失败: ${t.message}", t)
            runCatching { enc.stop() }
            false
        }
    }

    /** 切换画质：需要重建编码器与 VirtualDisplay（因为分辨率变了）。 */
    fun reconfigure(config: SourceConfig, resultCode: Int, data: Intent): SourceInfo {
        stop()
        return start(resultCode, data, config)
    }

    fun stop() {
        unregisterDisplayListener()
        if (!started) {
            releaseAll()
            return
        }
        started = false
        config = null
        audioEnabled = false
        actualAudioSampleRate = 0
        actualAudioChannels = 0
        // 顺序：先停合成源/音频（音频还依赖 projection），等采集线程退出后再释放 projection 与编码器
        blackHeuristic = null
        _blackScreen.value = false
        runCatching { audio?.stop() }
        val at = audioThread
        audioThread = null
        at?.interrupt()
        if (at != null && at !== Thread.currentThread()) {
            runCatching { at.join(500) }
        }
        audio = null
        stopTestSources()
        runCatching { capture.release() }
        encoderGeneration.incrementAndGet()
        runCatching { encoder?.stop() }
        encoder = null
        L.i(TAG, "屏幕共享管线已停止")
    }

    private fun releaseAll() {
        unregisterDisplayListener()
        blackHeuristic = null
        audioEnabled = false
        actualAudioSampleRate = 0
        actualAudioChannels = 0
        stopTestSources()
        runCatching { audio?.stop() }
        val at = audioThread
        audioThread = null
        at?.interrupt()
        if (at != null && at !== Thread.currentThread()) {
            runCatching { at.join(500) }
        }
        audio = null
        runCatching { capture.release() }
        encoderGeneration.incrementAndGet()
        runCatching { encoder?.stop() }
        encoder = null
        _blackScreen.value = false
    }

    /** 停掉测试图样与测试音（真实采集模式下这两个本来就是空的）。 */
    private fun stopTestSources() {
        toneRunning = false
        toneThread?.interrupt()
        toneThread = null
        pattern?.stop()
        pattern = null
        patternMode = false
    }

    fun stats(): PipelineStats = PipelineStats(
        video = encoder?.stats?.value,
        negotiated = encoder?.negotiatedInfo,
        audioEnabled = audioEnabled,
        audioRoute = audioRouteHint(),
    )

    data class PipelineStats(
        val video: ScreenVideoEncoder.Stats?,
        val negotiated: VideoEncoderConfig.Negotiated?,
        val audioEnabled: Boolean,
        val audioRoute: String,
    )

    private companion object {
        const val TAG = "ScreenSharePipeline"
        const val ROTATION_DEBOUNCE_MS = 650L
        /** 旋转动画结束后再等一小段，确认尺寸不再变化才重建编码器。 */
        const val ROTATION_SETTLE_MS = 300L
    }
}
