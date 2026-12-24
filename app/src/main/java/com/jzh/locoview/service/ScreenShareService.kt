package com.jzh.locoview.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.jzh.locoview.LoCoViewApp
import com.jzh.locoview.MainActivity
import com.jzh.locoview.R
import com.jzh.locoview.core.common.L

/**
 * 屏幕共享前台服务。
 *
 * **这是 Android 14+ 的硬性要求**：调用 `MediaProjectionManager.getMediaProjection()`
 * 之前，进程必须已经有一个 `foregroundServiceType="mediaProjection"` 的前台服务在跑，
 * 否则抛 `SecurityException`。
 *
 * 生命周期：
 * ```
 * MainActivity: 用户同意授权 (RESULT_OK)
 *     ↓
 * startForegroundService(Intent(this, ScreenShareService::class.java))
 *     ↓
 * onStartCommand → startForeground(id, notification, type)
 *     ↓
 * 应用回到前台/Activity 拿到授权结果 → getMediaProjection()
 *     ↓
 * 停止共享 → stopSelf() → onDestroy
 * ```
 *
 * 为什么 `START_STICKY` 改为 `START_NOT_STICKY`：
 * 屏幕共享一旦被系统杀掉，恢复也没有意义（projection token 已失效），
 * 重启服务只会造成一个"幽灵通知"。所以显式不 sticky。
 */
class ScreenShareService : Service() {

    private var screenWakeLock: PowerManager.WakeLock? = null
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        L.i(TAG, "前台服务创建")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                L.i(TAG, "收到停止指令")
                val cb = onStopRequested
                onStopRequested = null
                runCatching { cb?.invoke() }
                stopSelf()
                return START_NOT_STICKY
            }
            else -> startAsForeground(
                quality = intent?.getStringExtra(EXTRA_QUALITY) ?: "1080P60",
                viewers = intent?.getIntExtra(EXTRA_VIEWERS, 0) ?: 0,
            )
        }
        return START_NOT_STICKY
    }

    private fun startAsForeground(quality: String, viewers: Int) {
        val notification = buildNotification(quality, viewers)
        // minSdk 29：始终可以显式声明 mediaProjection 前台服务类型。
        startForeground(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
        )
        foreground.value = true
        acquireScreenWakeLock()
        acquireWifiLock()
        L.i(TAG, "已进入前台（type=mediaProjection）")
    }

    @Suppress("DEPRECATION")
    private fun acquireScreenWakeLock() {
        val wl = screenWakeLock ?: run {
            val pm = getSystemService(PowerManager::class.java) ?: return
            pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE,
                "locoview:ScreenShareKeepOn",
            ).apply { setReferenceCounted(false) }.also { screenWakeLock = it }
        }
        if (!wl.isHeld) {
            runCatching { wl.acquire() }
                .onFailure { L.w(TAG, "获取亮屏 WakeLock 失败: ${it.message}") }
        }
    }

    private fun releaseScreenWakeLock() {
        val wl = screenWakeLock ?: return
        if (wl.isHeld) {
            runCatching { wl.release() }
        }
        screenWakeLock = null
    }

    private fun acquireWifiLock() {
        val lock = wifiLock ?: run {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
                ?: return
            wm.createWifiLock(
                android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
                "locoview:ScreenShareWifiLowLatency",
            ).apply { setReferenceCounted(false) }.also { wifiLock = it }
        }
        if (!lock.isHeld) {
            runCatching { lock.acquire() }
                .onFailure { L.w(TAG, "获取低延迟 WifiLock 失败: ${it.message}") }
        }
    }

    private fun releaseWifiLock() {
        val lock = wifiLock ?: return
        if (lock.isHeld) {
            runCatching { lock.release() }
        }
        wifiLock = null
    }

    private fun buildNotification(quality: String, viewers: Int): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ScreenShareService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, LoCoViewApp.CHANNEL_SHARE)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle(getString(R.string.share_notification_title))
            .setContentText(getString(R.string.share_notification_text, quality, viewers))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.action_stop_share), stopIntent)
            .build()
    }

    /** 更新通知里的画质与人数（共享过程中会变）。 */
    fun updateNotification(quality: String, viewers: Int) {
        runCatching {
            val nm = getSystemService(android.app.NotificationManager::class.java)
            nm.notify(NOTIFICATION_ID, buildNotification(quality, viewers))
        }
    }

    override fun onDestroy() {
        releaseWifiLock()
        releaseScreenWakeLock()
        foreground.value = false
        onStopRequested = null
        L.i(TAG, "前台服务销毁")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "ScreenShareService"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "com.jzh.locoview.action.STOP_SHARE"
        const val EXTRA_QUALITY = "quality"
        const val EXTRA_VIEWERS = "viewers"

        /** 前台服务是否已真正 startForeground（MediaProjection 的前置条件）。 */
        val foreground = kotlinx.coroutines.flow.MutableStateFlow(false)

        /** 通知栏「停止共享」按钮回调，由 RoomController 绑定以真正停止采集与推流。 */
        @Volatile
        var onStopRequested: (() -> Unit)? = null

        fun start(context: Context, quality: String = "1080P60") {
            val intent = Intent(context, ScreenShareService::class.java)
                .putExtra(EXTRA_QUALITY, quality)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            onStopRequested = null
            // 用 stopService 而非 startService：后台调用 startService 在 Android 8+ 会抛 IllegalStateException。
            runCatching { context.stopService(Intent(context, ScreenShareService::class.java)) }
        }
    }
}
