package com.jzh.locoview.web

import android.content.Context
import android.net.wifi.WifiManager
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.network.LanAddress
import com.jzh.locoview.core.network.LlmnrAnswer
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 应用内置的 LLMNR 响应器（UDP 5355 / 224.0.0.252）：让 **Windows** 也能用简短名字打开门户。
 *
 * 与 [MdnsPortalResponder] 一样，只由去中心化选主当选的唯一 Leader 启动，
 * 避免局域网内多台手机同时应答 `locoview` 造成地址抖动；Leader 离线后由次小节点接管。
 *
 * **诚实限制**：
 * - 端口 5355 属于非特权端口，未 Root 的 Android App 可以直接绑定，但 HTTP 门户仍需携带端口 `:45763`；
 * - Android 浏览器既不做 mDNS 也不做 LLMNR，仍需用 `IP:端口`；
 * - 若 Windows / 企业网络通过组策略禁用了 LLMNR，仍需回退到 `IP:端口`。
 */
class LlmnrPortalResponder(
    private val context: Context,
    /** 单段名字；Windows 只会用 LLMNR 查询**没有点**的名字。 */
    val name: String = DEFAULT_NAME,
    private val port: Int = WebPortalServer.DEFAULT_PORT,
) {
    private val running = AtomicBoolean(false)
    private var socket: MulticastSocket? = null
    private var thread: Thread? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private val joinedInterfaces = HashSet<String>()

    /** 查询很稀疏，地址按需刷新即可（开热点/换 Wi-Fi 后跟着变）。 */
    @Volatile
    private var address: Inet4Address? = null
    @Volatile
    private var lastAddrAtMs: Long = 0L

    fun start(): String? {
        if (!running.compareAndSet(false, true)) return name
        acquireMulticastLock()
        address = currentAddress()
        lastAddrAtMs = System.currentTimeMillis()
        val sock = try {
            MulticastSocket(null as InetSocketAddress?).apply {
                reuseAddress = true
                bind(InetSocketAddress(LLMNR_PORT))
                timeToLive = 255
            }
        } catch (t: Throwable) {
            L.w(TAG, "LLMNR 5355 绑定失败，Windows 简短地址不可用: ${t.message}")
            running.set(false)
            releaseMulticastLock()
            return null
        }
        socket = sock
        joinGroups(sock)
        thread = Thread({ loop(sock) }, "locoview-llmnr").apply {
            isDaemon = true
            start()
        }
        L.i(TAG, "LLMNR 门户已发布 http://$name:$port/")
        return name
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { socket?.close() }
        socket = null
        thread = null
        joinedInterfaces.clear()
        releaseMulticastLock()
        L.i(TAG, "LLMNR 门户已停止")
    }

    private fun loop(sock: MulticastSocket) {
        val buf = ByteArray(1500)
        var lastRejoinAtMs = System.currentTimeMillis()
        while (running.get()) {
            try {
                val now = System.currentTimeMillis()
                if (now - lastRejoinAtMs >= REJOIN_INTERVAL_MS) {
                    lastRejoinAtMs = now
                    joinGroups(sock)
                }
                val packet = DatagramPacket(buf, buf.size)
                sock.soTimeout = 1000
                sock.receive(packet)
                handleQuery(sock, packet)
            } catch (t: SocketTimeoutException) {
                // 正常：用于退出检查与多播组保活
            } catch (t: Throwable) {
                if (running.get()) L.d(TAG, "LLMNR 收包异常: ${t.message}")
            }
        }
    }

    private fun handleQuery(sock: MulticastSocket, packet: DatagramPacket) {
        val now = System.currentTimeMillis()
        val ip = if (address == null || now - lastAddrAtMs >= ADDR_REFRESH_MS) {
            currentAddress().also {
                address = it
                lastAddrAtMs = now
            }
        } else {
            address
        } ?: return
        val response = LlmnrAnswer.answer(
            query = packet.data,
            length = packet.length,
            name = name,
            ipv4 = ip.address,
        ) ?: return
        // 单播回给查询方（Windows 发起 LLMNR 查询使用的是临时源端口，不是 5355）
        runCatching {
            sock.send(DatagramPacket(response, response.size, packet.address, packet.port))
        }
    }

    private fun currentAddress(): Inet4Address? = runCatching {
        val host = LanAddress.primaryHostAddress()?.takeIf { it.isNotBlank() } ?: return null
        InetAddress.getByName(host) as? Inet4Address
    }.getOrNull()

    private fun joinGroups(sock: MulticastSocket) {
        val group = InetAddress.getByName(GROUP)
        val candidates = interfaceCandidates()
        val activeNames = candidates.mapTo(HashSet()) { it.name }
        joinedInterfaces.retainAll(activeNames)
        candidates.forEach { nif ->
            if (nif.name in joinedInterfaces) return@forEach
            runCatching {
                sock.joinGroup(InetSocketAddress(group, LLMNR_PORT), nif)
                joinedInterfaces.add(nif.name)
            }.onFailure { L.d(TAG, "加入 LLMNR 组失败(${nif.name}): ${it.message}") }
        }
    }

    private fun interfaceCandidates(): List<NetworkInterface> = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { nif ->
            runCatching { nif.isUp && !nif.isLoopback }.getOrDefault(false) &&
                runCatching { nif.inetAddresses.toList().any { it is Inet4Address } }.getOrDefault(false)
        }
    }.getOrDefault(emptyList())

    private fun acquireMulticastLock() {
        runCatching {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifi?.createMulticastLock("locoview-llmnr")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.onFailure { L.d(TAG, "MulticastLock 获取失败: ${it.message}") }
    }

    private fun releaseMulticastLock() {
        runCatching { multicastLock?.release() }
        multicastLock = null
    }

    companion object {
        private const val TAG = "LlmnrPortal"
        const val DEFAULT_NAME = "locoview"
        private const val GROUP = "224.0.0.252"
        private const val LLMNR_PORT = 5355
        private const val ADDR_REFRESH_MS = 5_000L
        private const val REJOIN_INTERVAL_MS = 30_000L
    }
}
