package com.jzh.locoview.room.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.model.RoomSummary
import com.jzh.locoview.core.network.WireProtocol
import java.util.Base64

/**
 * 客户端侧 mDNS/NSD 发现。
 *
 * 只作为 UDP 广播的补充：解析到 `_locoview._tcp.` 后，把 TXT 里的房间摘要
 * 与解析出的主机地址合并，交给 [RoomScanner] 统一做去重与过期。
 *
 * 不在这里做去重/排序，也不直接信任 TXT：真正的房间身份仍由 TCP 握手校验。
 */
class NsdRoomScanner(
    context: Context,
    private val onRoom: (RoomSummary) -> Unit,
    private val onError: (String) -> Unit = {},
) {
    private val nsdManager: NsdManager? =
        runCatching { context.getSystemService(Context.NSD_SERVICE) as NsdManager }.getOrNull()

    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val resolveLock = Any()
    private val pendingResolve = ArrayDeque<NsdServiceInfo>()
    private val queuedNames = HashSet<String>()
    private var resolvingActive = false
    private val resolved = java.util.concurrent.ConcurrentHashMap<String, RoomSummary>()

    @Synchronized
    fun start() {
        val nsd = nsdManager ?: return
        if (discoveryListener != null) return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                L.i(TAG, "mDNS 发现已启动 $serviceType")
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                L.w(TAG, "mDNS 发现启动失败 code=$errorCode")
                onError("mDNS 发现不可用（$errorCode）")
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                L.w(TAG, "mDNS 发现停止失败 code=$errorCode")
            }

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onServiceFound(info: NsdServiceInfo) {
                val foundType = info.serviceType.orEmpty().trim('.')
                val expectedType = NsdRoomPublisher.SERVICE_TYPE.trim('.')
                if (!foundType.equals(expectedType, ignoreCase = true)) return
                enqueueResolve(nsd, info)
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                // 不立即移除 UI 卡片：UDP 广播可能仍在刷新同一房间，交给 RoomScanner 的过期策略。
                resolved.remove(info.serviceName)
            }
        }
        discoveryListener = listener
        val ok = runCatching {
            nsd.discoverServices(NsdRoomPublisher.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }.isSuccess
        if (!ok) {
            discoveryListener = null
            onError("mDNS 发现不可用（权限或系统服务限制）")
        }
    }

    private fun enqueueResolve(nsd: NsdManager, info: NsdServiceInfo) {
        synchronized(resolveLock) {
            if (discoveryListener == null) return
            val name = info.serviceName ?: return
            if (!queuedNames.add(name)) return
            pendingResolve.addLast(info)
            resolveNextLocked(nsd)
        }
    }

    /** Android 旧版 NsdManager.resolveService 不允许并发调用，必须串行排队避免 FAILURE_ALREADY_ACTIVE。 */
    private fun resolveNextLocked(nsd: NsdManager) {
        if (resolvingActive || discoveryListener == null) return
        val next = pendingResolve.removeFirstOrNull() ?: return
        resolvingActive = true
        val ok = runCatching {
            @Suppress("DEPRECATION")
            nsd.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    L.d(TAG, "解析 ${serviceInfo.serviceName} 失败 code=$errorCode")
                    synchronized(resolveLock) {
                        queuedNames.remove(serviceInfo.serviceName)
                        resolvingActive = false
                        resolveNextLocked(nsd)
                    }
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val summary = parse(serviceInfo)
                    if (summary == null) {
                        L.d(TAG, "忽略无法解析的 mDNS 服务 ${serviceInfo.serviceName}")
                    } else {
                        resolved[serviceInfo.serviceName] = summary
                        onRoom(summary)
                    }
                    synchronized(resolveLock) {
                        queuedNames.remove(serviceInfo.serviceName)
                        resolvingActive = false
                        resolveNextLocked(nsd)
                    }
                }
            })
        }.isSuccess
        if (!ok) {
            queuedNames.remove(next.serviceName)
            resolvingActive = false
            resolveNextLocked(nsd)
        }
    }

    @Synchronized
    fun stop() {
        val nsd = nsdManager ?: return
        val listener = discoveryListener ?: return
        discoveryListener = null
        synchronized(resolveLock) {
            pendingResolve.clear()
            queuedNames.clear()
            resolvingActive = false
        }
        resolved.clear()
        runCatching { nsd.stopServiceDiscovery(listener) }
    }

    /** 收到 UDP BYE 时主动剔除已缓存的 mDNS 记录，避免被定期续期复活。 */
    fun evictRoom(roomId: String) {
        resolved.entries.removeIf { it.value.roomId == roomId }
    }

    /**
     * 当前由 mDNS 解析到、且尚未收到 `onServiceLost` 的房间。
     *
     * NsdManager 只在服务出现时回调一次，不会周期刷新；因此 [RoomScanner]
     * 在每次过期扫描时用这份快照续期，避免 mDNS 房间 6 秒后被误删。
     */
    fun resolvedRooms(): List<RoomSummary> = resolved.values.toList()

    private fun parse(info: NsdServiceInfo): RoomSummary? {
        val attrs = info.attributes ?: return null
        val encoded = attrs.keys
            .filter { it.startsWith("d") && it.drop(1).toIntOrNull() != null }
            .sortedBy { it.drop(1).toInt() }
            .mapNotNull { key -> attrs[key]?.let { String(it, Charsets.UTF_8) } }
            .joinToString("")
        if (encoded.isEmpty()) return null
        val json = runCatching {
            String(Base64.getDecoder().decode(encoded), Charsets.UTF_8)
        }.getOrNull() ?: return null
        val summary = runCatching {
            WireProtocol.json.decodeFromString(RoomSummary.serializer(), json)
        }.getOrNull() ?: return null
        val resolvedAddr = info.host
        val host = resolvedAddr?.hostAddress
        val keepSummaryV4 = resolvedAddr is java.net.Inet6Address &&
            resolvedAddr.isLinkLocalAddress &&
            summary.hostAddress.isNotBlank() &&
            summary.hostAddress != "0.0.0.0" &&
            !summary.hostAddress.contains(':')
        return summary.copy(
            controlPort = if (info.port in 1..65535) info.port else summary.controlPort,
            hostAddress = when {
                keepSummaryV4 -> summary.hostAddress
                !host.isNullOrBlank() -> host
                else -> summary.hostAddress
            },
        )
    }

    private companion object { const val TAG = "NsdScanner" }
}
