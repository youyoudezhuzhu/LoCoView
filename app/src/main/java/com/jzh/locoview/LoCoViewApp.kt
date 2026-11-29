package com.jzh.locoview

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.jzh.locoview.core.common.AndroidMonotonicClock
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.common.MonotonicClock
import com.jzh.locoview.core.diagnostics.DiagnosticsCollector
import com.jzh.locoview.core.storage.UserStore

/**
 * 应用入口。
 *
 * 这里做一个**极简的手工依赖装配**（Service Locator），不上 Hilt/Koin：
 * - 全应用只有 5–6 个单例，DI 框架的收益不抵它的构建时间与复杂度；
 * - 但所有依赖都通过接口暴露（[MonotonicClock]、[UserStore]），测试可替换。
 *
 * 如果你将来要换 DI，这个类就是唯一需要改的地方。
 */
class LoCoViewApp : Application() {

    lateinit var clock: MonotonicClock
        private set
    lateinit var userStore: UserStore
        private set
    lateinit var diagnostics: DiagnosticsCollector
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Release 构建关闭 verbose 日志，避免把房间信息写进 logcat
        L.verboseEnabled = BuildConfig.DEBUG
        clock = AndroidMonotonicClock
        userStore = UserStore(this)
        diagnostics = DiagnosticsCollector(clock)
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        // 屏幕共享前台通知（低优先级，不打扰）
        val share = NotificationChannel(
            CHANNEL_SHARE,
            getString(R.string.share_notification_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "共享屏幕时显示状态"
            setShowBadge(false)
        }
        nm.createNotificationChannel(share)
    }

    companion object {
        const val CHANNEL_SHARE = "locoview_share"

        lateinit var instance: LoCoViewApp
            private set
    }
}
