package com.jzh.locoview.media.capture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.view.WindowManager
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.UserFacingException

/**
 * MediaProjection 授权与 VirtualDisplay 生命周期。
 *
 * 这是"普通权限能不能做到"的核心。要点（全部来自 R02 调研的实测结论）：
 *
 * 1. **顺序不能反**：必须先 `createScreenCaptureIntent()` 拿到用户同意，
 *    再启动前台服务（`foregroundServiceType="mediaProjection"`），
 *    最后才 `getMediaProjection(resultCode, data)`。顺序颠倒会在
 *    Android 14+ 抛 `SecurityException`。
 * 2. **API 34+ 每次都要重新授权**：不能复用旧的 `data` Intent。
 *    用户每次开始共享都会看到系统弹窗（这是平台的隐私设计，不要试图绕过）。
 * 3. **一个 MediaProjection 只能建一个 VirtualDisplay**：切换分辨率时必须
 *    先 `release()` VirtualDisplay 再重建，不能直接改尺寸。
 * 4. **Android 14+ 支持"仅共享单个应用"**：通过 `MediaProjectionConfig`
 *    让用户在系统弹窗里选择，我们只负责传参数，不猜用户选了什么
 *    （真实尺寸从 `VirtualDisplay` 的回调里拿）。
 * 5. **授权被撤销**（用户在通知栏点停止、系统回收）必须由
 *    `onStop()` 回调感知，并让整个采集管线有序停止。
 */
class ScreenCaptureController(private val context: Context) {

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null
    private var callback: Callback? = null
    @Volatile
    private var projectionCallback: MediaProjection.Callback? = null

    interface Callback {
        /** 用户撤销授权 / 系统停止。 */
        fun onProjectionStopped()
    }

    /** 屏幕真实尺寸（像素）与密度。 */
    data class ScreenMetrics(val width: Int, val height: Int, val densityDpi: Int)

    fun screenMetrics(): ScreenMetrics {
        val dm = DisplayMetrics()
        val display = context.getSystemService(DisplayManager::class.java)
            ?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        if (display != null) {
            // getRealMetrics 会按当前旋转返回宽高（横屏时宽高互换）。
            // 不能用 application context 的 currentWindowMetrics：它在部分
            // 系统/模拟器上始终返回自然方向，导致旋转后检测不到尺寸变化。
            @Suppress("DEPRECATION")
            display.getRealMetrics(dm)
            return ScreenMetrics(dm.widthPixels, dm.heightPixels, dm.densityDpi)
        }
        val wm = context.getSystemService(WindowManager::class.java)
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        return ScreenMetrics(dm.widthPixels, dm.heightPixels, dm.densityDpi)
    }

    /**
     * 构造授权 Intent。
     *
     * Android 14+ 允许用户在系统弹窗里选"整屏 / 单个应用"，我们只需要
     * 通过 [MediaProjectionConfig] 请求"让用户选择"。
     */
    fun createCaptureIntent(): Intent {
        val mgr = context.getSystemService(MediaProjectionManager::class.java)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                mgr.createScreenCaptureIntent(MediaProjectionConfig.createConfigForUserChoice())
            }.getOrElse { mgr.createScreenCaptureIntent() }
        } else {
            mgr.createScreenCaptureIntent()
        }
    }

    /**
     * 用授权结果创建 MediaProjection。
     *
     * **调用前必须已经 `startForeground()`**（前台服务类型 mediaProjection），
     * 否则 Android 14+ 会抛 SecurityException。这里做一次防御性检查，
     * 让错误对用户可读而不是一个崩溃栈。
     */
    fun startProjection(resultCode: Int, data: Intent, cb: Callback) {
        if (resultCode != Activity.RESULT_OK) {
            throw UserFacingException("你取消了屏幕共享授权")
        }
        val mgr = context.getSystemService(MediaProjectionManager::class.java)
        val p = mgr.getMediaProjection(resultCode, data)
            ?: throw UserFacingException("无法开始屏幕共享，请重试")
        projection = p
        callback = cb
        val thread = HandlerThread("locoview-projection").also { it.start() }
        handlerThread = thread
        handler = Handler(thread.looper)
        val mpCallback = object : MediaProjection.Callback() {
            override fun onStop() {
                // 正常调用 release() 时会先清掉 projectionCallback 并注销；
                // 防御已在消息队列中排队的旧 onStop 误杀新会话。
                if (projectionCallback !== this) return
                L.i(TAG, "MediaProjection 已被系统停止")
                cb.onProjectionStopped()
            }
        }
        projectionCallback = mpCallback
        p.registerCallback(mpCallback, handler)
    }

    /**
     * 创建 VirtualDisplay，输出到编码器的 InputSurface。
     *
     * @param surface 来自 `MediaCodec.createInputSurface()`
     */
    fun createVirtualDisplay(
        surface: android.view.Surface,
        width: Int,
        height: Int,
        densityDpi: Int,
        displayName: String = "locoview-capture",
    ): VirtualDisplay {
        val p = projection ?: throw UserFacingException("屏幕共享尚未授权")
        val existing = virtualDisplay
        if (existing != null) {
            // Android 14 起，释放唯一的 VirtualDisplay 会让整个 MediaProjection
            // 失效（系统随即撤销授权），再次 createVirtualDisplay 会抛
            // SecurityException。旋转/切画质必须原地改尺寸并换 Surface。
            // 顺序关键：必须先绑定新的有效 Surface 再 resize，防止 resize 仍对着已释放的旧 Surface
            // 导致 ColorOS / MTK 的 VirtualDisplay 永久卡死（只剩音频、无视频帧）。
            existing.surface = surface
            existing.resize(width, height, densityDpi)
            currentSurface = surface
            L.i(TAG, "VirtualDisplay 已重配 ${width}x$height@${densityDpi}dpi")
            return existing
        }
        val vd = p.createVirtualDisplay(
            displayName,
            width,
            height,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            surface,
            null,
            handler,
        ) ?: throw UserFacingException("无法创建屏幕镜像，请重试")
        virtualDisplay = vd
        currentSurface = surface
        L.i(TAG, "VirtualDisplay 已创建 ${width}x$height@${densityDpi}dpi")
        return vd
    }

    /** 切换分辨率：必须释放旧 VirtualDisplay（一个 projection 只能有一个）。 */
    fun resize(width: Int, height: Int, densityDpi: Int) {
        val surface = currentSurface ?: return
        createVirtualDisplay(surface, width, height, densityDpi)
    }

    /**
     * 只释放 VirtualDisplay，保留 MediaProjection 授权。
     *
     * 动态降分辨率时用：编码器换了 InputSurface，旧显示必须先拆掉，
     * 否则一个 projection 上会同时存在两个显示（平台不允许）。
     */
    fun releaseDisplay() = releaseDisplayOnly()

    private var currentSurface: android.view.Surface? = null

    /** 在必须先停止旧编码器时先解绑 Surface，避免 VirtualDisplay 持有已销毁的 Surface。 */
    fun detachSurface() {
        runCatching { virtualDisplay?.surface = null }
        currentSurface = null
    }

    /** 记录当前编码器 Surface，供 [resize] 复用。 */
    fun bindSurface(surface: android.view.Surface?) {
        currentSurface = surface
    }

    private fun releaseDisplayOnly() {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
    }

    /** 完全释放（幂等）。 */
    fun release() {
        releaseDisplayOnly()
        currentSurface = null
        val cb = projectionCallback
        projectionCallback = null
        callback = null
        if (cb != null) {
            runCatching { projection?.unregisterCallback(cb) }
        }
        runCatching { projection?.stop() }
        projection = null
        handlerThread?.quitSafely()
        handlerThread = null
        handler = null
        L.i(TAG, "MediaProjection 已释放")
    }

    val isActive: Boolean get() = projection != null && virtualDisplay != null

    /**
     * 取出当前 MediaProjection。
     *
     * 给音频采集用：`AudioPlaybackCaptureConfiguration.Builder` 需要一个
     * 已激活的 MediaProjection 实例（不是 token、不是 Intent）。
     * 未授权时抛 [UserFacingException]，消息可直接展示。
     */
    fun requireProjection(): MediaProjection =
        projection ?: throw UserFacingException("屏幕共享尚未授权，无法采集内部音频")

    private companion object { const val TAG = "ScreenCapture" }
}
