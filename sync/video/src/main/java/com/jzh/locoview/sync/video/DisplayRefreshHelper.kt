package com.jzh.locoview.sync.video

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.Display
import android.view.Window

/**
 * 屏幕刷新率与硬件 VSync 相位跟踪器（电视端与手机端共用）。
 *
 * 职责：
 * 1. 监听 `DisplayManager` 获取当前真实刷新率（50 / 59.94 / 60 / 90 / 120Hz）；
 * 2. 播放期间每 500ms 通过 `Choreographer` 采样一次真实硬件 VSync 时刻，
 *    喂给 [FramePacer.updateVsyncSample] 以实现确定性 VSync 相位吸附；
 * 3. 提供 [applyPreferredDisplayMode] / [restoreDisplayMode]，在播放器页面按源帧率选择
 *    最不易触发 judder 或 TV MEMC 补帧抖动的显示模式，退出播放页时自动恢复。
 */
class DisplayRefreshHelper(
    context: Context,
    private val onVsyncSample: (vsyncTimeNs: Long, refreshRateHz: Float) -> Unit,
) {
    private val appContext = context.applicationContext
    private val displayManager = appContext.getSystemService(DisplayManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var currentRefreshHz: Float = 60f
    private var choreographer: Choreographer? = null

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                refreshDisplayRate()
            }
        }
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            onVsyncSample(frameTimeNanos, currentRefreshHz)
            // 仅每 500ms 采样一次相位：Crystal 晶振漂移极小，零常驻 CPU/GPU 负担。
            mainHandler.postDelayed(scheduleSampleRunnable, SAMPLE_INTERVAL_MS)
        }
    }

    private val scheduleSampleRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!running) return
            runCatching { choreographer?.postFrameCallback(frameCallback) }
        }
    }

    fun start() {
        if (running) return
        running = true
        mainHandler.post {
            if (!running) return@post
            refreshDisplayRate()
            runCatching { displayManager?.registerDisplayListener(displayListener, mainHandler) }
            choreographer = runCatching { Choreographer.getInstance() }.getOrNull()
            runCatching { choreographer?.postFrameCallback(frameCallback) }
        }
    }

    fun stop() {
        running = false
        mainHandler.post {
            mainHandler.removeCallbacks(scheduleSampleRunnable)
            runCatching { choreographer?.removeFrameCallback(frameCallback) }
            choreographer = null
            runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        }
    }

    private fun refreshDisplayRate() {
        val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY) ?: return
        val hz = display.refreshRate
        if (hz.isFinite() && hz in 24f..240f) {
            currentRefreshHz = hz
            onVsyncSample(0L, hz)
        }
    }

    fun currentHz(): Float = currentRefreshHz

    companion object {
        private const val SAMPLE_INTERVAL_MS = 500L

        /**
         * 按目标视频帧率请求最匹配的显示模式（保持当前分辨率，优先精确匹配或最低整数倍）。
         * @return 实际选中的刷新率（Hz），未切换或不支持时返回 null。
         */
        @Suppress("DEPRECATION")
        fun applyPreferredDisplayMode(window: Window?, targetFps: Int): Float? {
            if (window == null || targetFps !in 15..240) return null
            val display: Display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching { window.context.display }.getOrNull()
            } else {
                null
            } ?: runCatching { window.windowManager.defaultDisplay }.getOrNull() ?: return null
            val current = display.mode ?: return null
            val candidates = display.supportedModes.map { mode ->
                DisplayModeSelector.ModeCandidate(
                    modeId = mode.modeId,
                    width = mode.physicalWidth,
                    height = mode.physicalHeight,
                    refreshRateHz = mode.refreshRate,
                )
            }
            val best = DisplayModeSelector.selectBestMode(
                modes = candidates,
                currentWidth = current.physicalWidth,
                currentHeight = current.physicalHeight,
                targetFps = targetFps,
            ) ?: return null
            val attrs = window.attributes
            if (attrs.preferredDisplayModeId != best.modeId) {
                attrs.preferredDisplayModeId = best.modeId
                window.attributes = attrs
            }
            return best.refreshRateHz
        }

        /** 离开播放器时恢复系统默认显示模式。 */
        fun restoreDisplayMode(window: Window?) {
            if (window == null) return
            val attrs = window.attributes
            if (attrs.preferredDisplayModeId != 0) {
                attrs.preferredDisplayModeId = 0
                window.attributes = attrs
            }
        }
    }
}
