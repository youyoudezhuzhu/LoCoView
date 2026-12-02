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
 * 应用内置的 LLMNR 响应器：让 **Windows** 也能用简短名字打开门户。
 *
 * 为什么需要它：mDNS 只负责 `.local`，而 Windows 的浏览器（Edge / Chrome）
 * 走系统解析器，默认不查 mDNS；但它默认会为**单段名字**发 LLMNR
 * （Link-Local Multicast Name Resolution，UDP 5355 / 224.0.0.252）。
 * 于是 `http://locoview:45763/` 在 Windows 上能直接打开，不需要 hosts 或路由器配置。
 *
 * 报文解析与构造在 `core:network` 的 [LlmnrAnswer] 里，有 JVM 单测覆盖。
 *
 * **诚实限制**：
 * - Android 的系统解析器既不做 mDNS 也不做 LLMNR，Android 浏览器只能用 IP；
 * - 名字固定为 `locoview`，同一局域网两台手机都开门户时会冲突（Windows 取先应答的）；
 * - 企业网络若通过组策略关闭 LLMNR，这个入口不可用。
 */
class LlmnrPortalResponder(
    private val context: Context,
    /** 单段名字；Windows 只会用 LLMNR 查询**没有点**的名字。 */
    private val name: String = DEFAULT_NAME,
) {
    private val running = AtomicBoolean(false)
    private var socket: MulticastSocket? = null
    private var thread: Thread? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    /** 查询很稀疏，地址按需刷新即可（开热点/换 Wi-Fi 后要跟着变）。 */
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
                bind(InetSocketAddress(5355))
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
        L.i(TAG, "LLMNR 已发布 http://$name/")
        return name
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { socket?.close() }
        socket = null
        thread = null
        releaseMulticastLock()
        L.i(TAG, "LLMNR 已停止")
    }

    private fun loop(sock: MulticastSocket) {
        val buf = ByteArray(1500)
        while (running.get()) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                sock.soTimeout = 1000
                sock.receive(packet)
                handleQuery(sock, packet)
            } catch (t: SocketTimeoutException) {
                // 正常：用于退出检查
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
        // 单播回给查询方（Windows 用的是临时源端口，不是 5355）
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
        interfaceCandidates().forEach { nif ->
            runCatching { sock.joinGroup(InetSocketAddress(group, 5355), nif) }
                .onFailure { L.d(TAG, "加入 LLMNR 组失败(${nif.name}): ${it.message}") }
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
        private const val ADDR_REFRESH_MS = 5_000L
    }
}
