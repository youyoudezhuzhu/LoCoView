package com.jzh.locoview.room.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.model.RoomSummary
import com.jzh.locoview.core.network.WireProtocol
import java.util.Base64

/**
 * 房主侧 mDNS/NSD 发布。
 *
 * 与 UDP 广播并行，解决"路由器只屏蔽广播、放行多播"的情况。
 * 服务类型固定 `_locoview._tcp.`，端口复用房间控制端口，因此浏览器/客户端
 * 解析到服务后可以直接走同一条 TCP 控制通道。
 *
 * 房间摘要放进 TXT 记录（Base64 后按 220 字节分片，键名 `d0..dN`），
 * 避免 NsdServiceInfo 单条属性 255 字节的限制，也避免中文被错误切分。
 * TXT 里**不含密码**，只有 `hasPassword` 标志。
 */
class NsdRoomPublisher(context: Context) {

    private val nsdManager: NsdManager? =
        runCatching { context.getSystemService(Context.NSD_SERVICE) as NsdManager }.getOrNull()

    private var listener: NsdManager.RegistrationListener? = null
    private var fingerprint: String? = null
    private var registeringFingerprint: String? = null
    private var registering = false
    private var pending: RoomSummary? = null

    /** 发布/更新房间。内容未变化时不重复注册，避免 NSD 抖动。 */
    @Synchronized
    fun publish(summary: RoomSummary) {
        val nsd = nsdManager ?: return
        if (summary.controlPort !in 1..65535) return
        val fp = fingerprintOf(summary)
        if (fp == fingerprint && listener != null) return
        fingerprint = fp
        pending = summary
        // 注册是异步的；上一次还没回调完时，只记住最新值，回调后补注册。
        if (registering) return
        unregisterLocked()
        registerLocked(summary)
    }

    @Synchronized
    fun stop() {
        fingerprint = null
        pending = null
        unregisterLocked()
    }

    private fun registerLocked(summary: RoomSummary) {
        val nsd = nsdManager ?: return
        val info = NsdServiceInfo().apply {
            // 服务名必须是 ASCII 且 ≤63 字节；房间名放在 TXT 里。
            serviceName = "LoCoView-${summary.roomId.take(8)}"
            serviceType = SERVICE_TYPE
            port = summary.controlPort
            val json = WireProtocol.json.encodeToString(RoomSummary.serializer(), summary)
            val encoded = Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))
            encoded.chunked(MAX_TXT_CHUNK).forEachIndexed { index, chunk ->
                setAttribute("d$index", chunk)
            }
            setAttribute("v", "1")
        }
        registering = true
        registeringFingerprint = fingerprintOf(summary)
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                L.i(TAG, "mDNS 已注册 ${info.serviceName} :${info.port}")
                synchronized(this@NsdRoomPublisher) {
                    registering = false
                    val newest = pending
                    if (newest == null && fingerprint == null) {
                        // stop() 在注册完成前被调用，立刻注销避免服务泄漏。
                        if (listener === this) listener = null
                        runCatching { nsd.unregisterService(this) }
                        return
                    }
                    // 注册期间内容变了：注销后用最新内容重注册。
                    if (newest != null && fingerprintOf(newest) != registeringFingerprint) {
                        fingerprint = fingerprintOf(newest)
                        unregisterLocked()
                        registerLocked(newest)
                    }
                }
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                L.w(TAG, "mDNS 注册失败 code=$errorCode")
                synchronized(this@NsdRoomPublisher) {
                    registering = false
                    if (listener === this) listener = null
                }
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit

            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                L.w(TAG, "mDNS 注销失败 code=$errorCode")
                synchronized(this@NsdRoomPublisher) {
                    listener = null
                }
            }
        }
        listener = l
        val ok = runCatching {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
        }.isSuccess
        if (!ok) {
            registering = false
            listener = null
            L.w(TAG, "mDNS 注册调用失败（可能缺少 NEARBY_WIFI_DEVICES 权限）")
        }
    }

    private fun unregisterLocked() {
        val nsd = nsdManager ?: return
        val l = listener ?: return
        listener = null
        runCatching { nsd.unregisterService(l) }
    }

    /** 只比较会影响卡片展示的字段；不比较 updatedAtMs，避免每次广播都重注册。 */
    private fun fingerprintOf(s: RoomSummary): String {
        val sh = s.sharing
        return buildString {
            append(s.roomId).append('|')
            append(s.name).append('|')
            append(s.controlPort).append('|')
            append(s.memberCount).append('|')
            append(s.maxMembers).append('|')
            append(s.hasPassword).append('|')
            append(sh.active).append('|')
            append(sh.captureWidth).append('x').append(sh.captureHeight).append('@').append(sh.captureFps)
            append('|').append(sh.codecMime).append('|').append(sh.bitrateBps)
            append('|').append(sh.hasAudio).append('|').append(sh.sharerAddress)
            append('|').append(s.portalPort).append('|').append(sh.sharerPortalPort)
        }
    }

    companion object {
        const val SERVICE_TYPE = "_locoview._tcp."
        private const val TAG = "NsdPublisher"
        private const val MAX_TXT_CHUNK = 220
    }
}
