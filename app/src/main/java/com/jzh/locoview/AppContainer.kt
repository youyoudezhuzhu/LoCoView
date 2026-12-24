package com.jzh.locoview

import android.content.Context
import com.jzh.locoview.core.common.AndroidMonotonicClock
import com.jzh.locoview.core.common.MonotonicClock
import com.jzh.locoview.core.diagnostics.DiagnosticsCollector
import com.jzh.locoview.core.storage.UserStore
import com.jzh.locoview.room.discovery.RoomAdvertiser
import com.jzh.locoview.room.discovery.RoomScanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 应用级容器：把一个"房间会话"需要的所有东西装配起来。
 *
 * 为什么不直接用 ViewModel 持有：
 * - 房间服务（RoomServer）、发现（Scanner/Advertiser）、采集、媒体收发
 *   的生命周期比任何单个 Activity 都长（切后台、旋转都不应重建）；
 * - 但也不能是全局单例无限生长——所以只有**一个** [Session] 槽位，
 *   "进入房间"创建、"离开房间"销毁。
 *
 * 线程模型：容器自己的 scope 用 IO；session 用独立的 SupervisorJob，
 * 这样一次会话里的异常不会影响下一次会话。
 */
class AppContainer(context: Context) {
    internal val appContext = context.applicationContext
    val clock: MonotonicClock = AndroidMonotonicClock
    val userStore = UserStore(appContext)
    val diagnostics = DiagnosticsCollector(clock)

    /** 发现相关：应用级常驻（首页需要一直扫）。 */
    val discoveryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val scanner = RoomScanner(discoveryScope, appContext)

    /** 应用级浏览器门户：开启后浏览器可发现/加入房间，只观看不共享。 */
    val webPortal = com.jzh.locoview.web.WebPortalServer(this)

    /** 当前房间会话；null 表示不在房间。 */
    @Volatile
    var session: RoomSession? = null
        private set

    fun createSession(): RoomSession {
        session?.close()
        val s = RoomSession(appContext, this)
        session = s
        return s
    }

    fun endSession() {
        session?.close()
        session = null
    }

    fun close() {
        endSession()
        webPortal.stop()
        scanner.stop()
        discoveryScope.cancel()
    }
}

/**
 * 一次"进入房间"的完整上下文。
 *
 * 角色决定这里持什么：
 * - 房主：持有 [RoomServer] + [RoomAdvertiser]；
 * - 成员：持有 [RoomClient]；
 * - 共享者（可能是房主也可能是成员）：额外持有采集/编码/发送；
 * - 观看者：额外持有接收/解码/渲染。
 */
class RoomSession(
    private val context: Context,
    val container: AppContainer,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var advertiser: RoomAdvertiser? = null

    /** 房主侧服务（成员为 null）。 */
    var server: com.jzh.locoview.room.server.RoomServer? = null
        private set

    /** 成员侧客户端（房主为 null）。 */
    var client: com.jzh.locoview.room.client.RoomClient? = null
        private set

    val isHost: Boolean get() = server != null

    /**
     * 创建房间（成为房主）。
     * @return 房间摘要（含实际端口），供 UI 展示房间号
     */
    suspend fun startAsHost(
        profile: com.jzh.locoview.core.model.UserProfile,
        roomName: String,
        password: String?,
        maxMembers: Int,
    ): com.jzh.locoview.core.model.RoomSummary {
        // 热点/多网卡下可能暂时探测不到地址；留空让发现包的来源地址兜底，
        // 绝不能把 127.0.0.1 广播给其他设备。
        val hostAddr = com.jzh.locoview.core.network.LanAddress.primaryHostAddress().orEmpty()
        // 媒体端口：让系统分配后回填（这里先用 0，start 后从 summary 取）
        val srv = com.jzh.locoview.room.server.RoomServer(
            clock = container.clock,
            profile = profile,
            roomName = roomName,
            password = password,
            maxMembers = maxMembers,
            controlPort = 0,
            mediaPort = 0,
            hostAddress = hostAddr,
            scope = scope,
            portalPort = container.webPortal.activePort(),
        )
        server = srv
        val port = srv.start()
        // 回填实际控制端口（RoomServer.start 已更新到 summary）
        val summary = srv.summary()
        val adv = RoomAdvertiser(container.discoveryScope, context)
        advertiser = adv
        adv.publish(summary.copy(controlPort = port))
        return summary.copy(controlPort = port)
    }

    /** 加入房间（成为成员）。 */
    suspend fun startAsMember(
        profile: com.jzh.locoview.core.model.UserProfile,
        host: String,
        port: Int,
        password: String?,
    ): com.jzh.locoview.core.model.JoinOutcome {
        val c = com.jzh.locoview.room.client.RoomClient(
            clock = container.clock,
            initialProfile = profile,
            scope = scope,
            socketFactory = { createLanSocket(context) },
        )
        client = c
        return c.join(host, port, password)
    }

    /**
     * 优先在当前 Wi-Fi / 以太网 Network 上创建 TCP Socket，绕开 Android 双通道加速/移动数据/VPN
     * 偶发把 192.168.x.x 局域网连接路由错网卡的问题。
     */
    private fun createLanSocket(ctx: Context): java.net.Socket {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            ?: return java.net.Socket()
        fun isLanNonVpn(net: android.net.Network?): Boolean {
            net ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            val isLan = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
            return isLan && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
        val lanNetwork = runCatching {
            val active = cm.activeNetwork
            if (isLanNonVpn(active)) active
            else cm.allNetworks.firstOrNull { isLanNonVpn(it) }
        }.getOrNull()
        return runCatching { lanNetwork?.socketFactory?.createSocket() }.getOrNull() ?: java.net.Socket()
    }

    /** 房间状态变化时更新局域网广播（成员数/共享状态/房间名）。 */
    suspend fun updateAdvertisement(summary: com.jzh.locoview.core.model.RoomSummary) {
        advertiser?.publish(summary)
    }

    /** 房主关房 / 成员离开。 */
    fun close() {
        // 广播 BYE 用独立的 scope：本会话的 scope 马上就要取消，
        // 在它里面 launch 会导致 BYE 还没发出去就被 cancel。
        val adv = advertiser
        advertiser = null
        if (adv != null) {
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { adv.stop() }
        }
        runCatching { server?.close("房间已结束") }
        server = null
        val c = client
        client = null
        if (c != null) {
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { c.leave() }
        }
        scope.cancel()
    }
}
