package com.jzh.locoview.web

import android.content.Context
import android.net.wifi.WifiManager
import com.jzh.locoview.core.common.L
import com.jzh.locoview.core.network.LanAddress
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketAddress
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 应用内置的 mDNS 响应器：给门户一个局域网域名，而不是只有 `IP:端口`。
 *
 * 发布内容：
 * - `locoview.local` 的 A 记录（当前 Wi-Fi / 热点 IPv4）；
 * - `_http._tcp.local` 的服务实例（SRV 指向上面的域名，TXT 标记门户）；
 * - 启动时与每 60 秒的主动 announcement。
 *
 * **重名处理**：name 固定为 `locoview.local`，若启动时探测到局域网里已有别的设备
 * 应答这个名字（A 记录指向不同 IP），自动退化为 `locoview-<短ID>.local`，
 * 避免两台手机的地址互相顶掉。
 *
 * 为什么不用 Android `NsdManager` 注册了事：
 * - NsdManager 注册的是**服务实例**，SRV target 由系统 mdnsd 决定，
 *   名字通常是 `Android.local`，无法保证 A 记录。
 *
 * **诚实限制**：`.local` 依赖客户端支持 mDNS。macOS / iOS / 多数 Linux
 * （Avahi）可以直接打开；Windows 默认解析器与 Chrome/Edge 导航不支持
 * mDNS（实测 Windows 11 + Edge 返回 ERR_NAME_NOT_RESOLVED），Windows 请用
 * [LlmnrPortalResponder] 发布的 `http://locoview:端口/`；
 * Android 系统解析器两者都不做，浏览器只能用 `IP:端口`。
 */
class MdnsPortalResponder(
    private val context: Context,
    deviceId: String,
    private val port: Int,
    private val instanceLabel: String = "LoCoView",
) {
    private val running = AtomicBoolean(false)
    private var socket: MulticastSocket? = null
    private var thread: Thread? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    private val suffix = deviceId.lowercase().filter { it.isLetterOrDigit() }.takeLast(6)
        .ifBlank { java.util.UUID.randomUUID().toString().replace("-", "").take(6) }
    /** 默认 `locoview.local`；探测到重名时改为 `locoview-<短ID>.local`。 */
    @Volatile
    var hostname: String = "locoview.local"
        private set
    @Volatile
    private var instanceName: String = instanceLabel
    private val serviceType = "_http._tcp.local"
    private val instanceFqdn: String get() = "$instanceName.$serviceType"

    @Volatile
    private var address: Inet4Address? = currentAddress()
    @Volatile
    private var lastAddrAtMs: Long = System.currentTimeMillis()

    fun start(): String? {
        if (!running.compareAndSet(false, true)) return hostname
        acquireMulticastLock()
        val sock = try {
            MulticastSocket(null as SocketAddress?).apply {
                reuseAddress = true
                bind(InetSocketAddress(5353))
                timeToLive = 255
            }
        } catch (t: Throwable) {
            L.w(TAG, "mDNS 5353 绑定失败，局域网域名不可用: ${t.message}")
            running.set(false)
            releaseMulticastLock()
            return null
        }
        socket = sock
        joinGroups(sock)
        resolveHostname(sock)
        thread = Thread({ loop(sock) }, "locoview-mdns").apply {
            isDaemon = true
            start()
        }
        L.i(TAG, "mDNS 门户已发布 http://$hostname:$port/")
        return hostname
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { socket?.close() }
        socket = null
        thread = null
        releaseMulticastLock()
        L.i(TAG, "mDNS 门户已停止")
    }

    /**
     * 探测 `locoview.local` 是否已被别的设备占用。
     *
     * 只做一次被动探测（发一条 A 查询、等 [PROBE_WINDOW_MS]）：有别的 IP 应答就
     * 换成带短 ID 的名字。探测在响应线程启动之前，所以不会收到自己的应答。
     */
    private fun resolveHostname(sock: MulticastSocket) {
        val ip = address ?: currentAddress() ?: return
        address = ip
        val query = buildQuery(hostname)
        runCatching {
            sock.send(DatagramPacket(query, query.size, InetAddress.getByName(GROUP), 5353))
        }.onFailure {
            L.d(TAG, "mDNS 重名探测发送失败: ${it.message}")
            return
        }
        val buf = ByteArray(1500)
        val deadline = System.currentTimeMillis() + PROBE_WINDOW_MS
        while (System.currentTimeMillis() < deadline) {
            sock.soTimeout = (deadline - System.currentTimeMillis()).toInt().coerceAtLeast(50)
            val packet = DatagramPacket(buf, buf.size)
            try {
                sock.receive(packet)
            } catch (t: java.net.SocketTimeoutException) {
                return
            } catch (t: Throwable) {
                return
            }
            val other = firstConflictAddress(packet.data, packet.length, hostname)
            if (other != null && !other.contentEquals(ip.address)) {
                hostname = "locoview-$suffix.local"
                instanceName = "$instanceLabel-$suffix"
                L.i(TAG, "locoview.local 已被 $other 占用，改用 $hostname")
                return
            }
        }
    }

    /** 响应里是否有针对 [name] 的 A 记录；返回第一个地址。 */
    private fun firstConflictAddress(data: ByteArray, len: Int, name: String): ByteArray? {
        val questions = ((data[4].toInt() and 0xFF) shl 8) or (data[5].toInt() and 0xFF)
        val answers = ((data[6].toInt() and 0xFF) shl 8) or (data[7].toInt() and 0xFF)
        var offset = 12
        repeat(questions) {
            val q = readName(data, len, offset) ?: return null
            offset = q.second + 4
            if (offset > len) return null
        }
        repeat(answers) {
            val rr = readName(data, len, offset) ?: return null
            val nameMatched = rr.first.trimEnd('.').equals(name, ignoreCase = true)
            var i = rr.second
            if (i + 10 > len) return null
            val type = ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            val rdLen = ((data[i + 8].toInt() and 0xFF) shl 8) or (data[i + 9].toInt() and 0xFF)
            i += 10
            if (i + rdLen > len) return null
            if (type == TYPE_A && rdLen == 4 && nameMatched) return data.copyOfRange(i, i + 4)
            offset = i + rdLen
        }
        return null
    }

    private fun buildQuery(name: String): ByteArray {
        val out = ByteArrayOutputStream(32)
        writeShort(out, 0)
        writeShort(out, 0)
        writeShort(out, 1)
        writeShort(out, 0)
        writeShort(out, 0)
        writeShort(out, 0)
        writeName(out, name)
        writeShort(out, TYPE_A)
        writeShort(out, 1)
        return out.toByteArray()
    }

    private fun loop(sock: MulticastSocket) {
        val buf = ByteArray(1500)
        var lastAnnounce = 0L
        while (running.get()) {
            try {
                val now = System.currentTimeMillis()
                if (now - lastAnnounce > ANNOUNCE_INTERVAL_MS) {
                    lastAnnounce = now
                    address = currentAddress()
                    announce(sock)
                }
                val packet = DatagramPacket(buf, buf.size)
                sock.soTimeout = 1000
                sock.receive(packet)
                if (packet.length < 12) continue
                handleQuery(sock, packet)
            } catch (t: java.net.SocketTimeoutException) {
                // 正常：用于定时 announcement 与退出检查
            } catch (t: Throwable) {
                if (running.get()) L.d(TAG, "mDNS 收包异常: ${t.message}")
            }
        }
    }

    private fun handleQuery(sock: MulticastSocket, packet: DatagramPacket) {
        val data = packet.data
        val len = packet.length
        if (len < 12) return
        val flags = ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)
        if (flags and 0x8000 != 0) return // 响应，忽略
        val qdCount = ((data[4].toInt() and 0xFF) shl 8) or (data[5].toInt() and 0xFF)
        if (qdCount <= 0) return
        var offset = 12
        val questions = ArrayList<Pair<String, Int>>(qdCount)
        repeat(qdCount) {
            val parsed = readName(data, len, offset) ?: return
            offset = parsed.second
            if (offset + 4 > len) return
            val type = ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
            offset += 4
            questions.add(parsed.first to type)
        }
        val now = System.currentTimeMillis()
        val ip = if (address == null || now - lastAddrAtMs >= ADDR_REFRESH_MS) {
            currentAddress().also {
                address = it
                lastAddrAtMs = now
            }
        } else {
            address
        } ?: return
        val records = ByteArrayOutputStream()
        var answers = 0
        val fqdnLower = instanceFqdn.lowercase()
        val instanceLower = instanceName.lowercase()
        questions.forEach { (rawName, type) ->
            val name = rawName.trimEnd('.').lowercase()
            when {
                name == hostname && (type == TYPE_A || type == TYPE_ANY) -> {
                    writeA(records, ip); answers++
                }
                name == serviceType && (type == TYPE_PTR || type == TYPE_ANY) -> {
                    writePtr(records)
                    writeSrv(records, ip)
                    writeTxt(records)
                    writeA(records, ip)
                    answers += 4
                }
                (name == fqdnLower || name == instanceLower) &&
                    (type == TYPE_SRV || type == TYPE_TXT || type == TYPE_ANY) -> {
                    writeSrv(records, ip)
                    writeTxt(records)
                    writeA(records, ip)
                    answers += 3
                }
            }
        }
        if (answers == 0) return
        val out = header(answers) + records.toByteArray()
        val target = if (packet.port == 5353) {
            InetSocketAddress(InetAddress.getByName(GROUP), 5353)
        } else {
            packet.socketAddress
        }
        runCatching { sock.send(DatagramPacket(out, out.size, target)) }
    }

    private fun announce(sock: MulticastSocket) {
        val ip = address ?: return
        val records = ByteArrayOutputStream()
        writePtr(records)
        writeSrv(records, ip)
        writeTxt(records)
        writeA(records, ip)
        val out = header(4) + records.toByteArray()
        runCatching {
            sock.send(DatagramPacket(out, out.size, InetAddress.getByName(GROUP), 5353))
        }
    }

    // ── DNS 记录 ───────────────────────────────────────

    private fun writeA(out: ByteArrayOutputStream, ip: Inet4Address) {
        writeName(out, hostname)
        writeShort(out, TYPE_A)
        writeShort(out, 0x8001) // IN + cache-flush
        writeInt(out, 120)
        writeShort(out, 4)
        out.write(ip.address)
    }

    private fun writePtr(out: ByteArrayOutputStream) {
        writeName(out, serviceType)
        writeShort(out, TYPE_PTR)
        writeShort(out, 1)
        writeInt(out, 4500)
        val rdata = ByteArrayOutputStream()
        writeName(rdata, instanceFqdn)
        writeShort(out, rdata.size())
        out.write(rdata.toByteArray())
    }

    private fun writeSrv(out: ByteArrayOutputStream, ip: Inet4Address) {
        writeName(out, instanceFqdn)
        writeShort(out, TYPE_SRV)
        writeShort(out, 0x8001)
        writeInt(out, 120)
        val rdata = ByteArrayOutputStream()
        writeShort(rdata, 0)      // priority
        writeShort(rdata, 0)      // weight
        writeShort(rdata, port)
        writeName(rdata, hostname)
        writeShort(out, rdata.size())
        out.write(rdata.toByteArray())
    }

    private fun writeTxt(out: ByteArrayOutputStream) {
        writeName(out, instanceFqdn)
        writeShort(out, TYPE_TXT)
        writeShort(out, 0x8001)
        writeInt(out, 120)
        val rdata = ByteArrayOutputStream()
        listOf("path=/", "portal=1", "version=1").forEach {
            val bytes = it.toByteArray(Charsets.UTF_8)
            rdata.write(bytes.size)
            rdata.write(bytes)
        }
        writeShort(out, rdata.size())
        out.write(rdata.toByteArray())
    }

    private fun header(answers: Int): ByteArray {
        val out = ByteArrayOutputStream(12)
        writeShort(out, 0)          // mDNS 响应 ID 为 0
        writeShort(out, 0x8400)     // QR + AA
        writeShort(out, 0)          // QDCOUNT
        writeShort(out, answers)    // ANCOUNT
        writeShort(out, 0)
        writeShort(out, 0)
        return out.toByteArray()
    }

    private fun writeName(out: ByteArrayOutputStream, name: String) {
        name.trimEnd('.').split('.').filter { it.isNotEmpty() }.forEach { label ->
            val bytes = label.toByteArray(Charsets.UTF_8)
            require(bytes.size <= 63) { "DNS label 过长" }
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
    }

    private fun readName(data: ByteArray, len: Int, start: Int): Pair<String, Int>? {
        val labels = ArrayList<String>(4)
        var i = start
        var next = -1
        var guard = 0
        while (i < len && guard++ < 128) {
            val n = data[i].toInt() and 0xFF
            if (n == 0) {
                i++
                return (labels.joinToString(".") to (if (next >= 0) next else i))
            }
            if (n and 0xC0 == 0xC0) {
                if (i + 1 >= len) return null
                val ptr = ((n and 0x3F) shl 8) or (data[i + 1].toInt() and 0xFF)
                if (next < 0) next = i + 2
                i = ptr
                continue
            }
            if (i + 1 + n > len) return null
            labels.add(String(data, i + 1, n, Charsets.UTF_8))
            i += 1 + n
        }
        return null
    }

    private fun writeShort(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    private fun writeInt(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 24) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    // ── 环境 ───────────────────────────────────────────

    private fun currentAddress(): Inet4Address? = runCatching {
        val host = LanAddress.primaryHostAddress()?.takeIf { it.isNotBlank() } ?: return null
        InetAddress.getByName(host) as? Inet4Address
    }.getOrNull()

    private fun joinGroups(sock: MulticastSocket) {
        val group = InetAddress.getByName(GROUP)
        interfaceCandidates().forEach { nif ->
            runCatching {
                sock.joinGroup(InetSocketAddress(group, 5353), nif)
            }.onFailure { L.d(TAG, "加入 mDNS 组失败(${nif.name}): ${it.message}") }
        }
    }

    private fun interfaceCandidates(): List<NetworkInterface> = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { nif ->
            runCatching { nif.isUp && !nif.isLoopback }.getOrDefault(false) &&
                runCatching {
                    nif.inetAddresses.toList().any { it is Inet4Address }
                }.getOrDefault(false)
        }
    }.getOrDefault(emptyList())

    private fun acquireMulticastLock() {
        runCatching {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifi?.createMulticastLock("locoview-mdns")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.onFailure { L.d(TAG, "MulticastLock 获取失败: ${it.message}") }
    }

    private fun releaseMulticastLock() {
        runCatching { multicastLock?.release() }
        multicastLock = null
    }

    private companion object {
        const val TAG = "MdnsPortal"
        const val GROUP = "224.0.0.251"
        const val ANNOUNCE_INTERVAL_MS = 60_000L
        const val ADDR_REFRESH_MS = 5_000L
        /** 重名探测窗口。 */
        const val PROBE_WINDOW_MS = 700L
        const val TYPE_A = 1
        const val TYPE_PTR = 12
        const val TYPE_TXT = 16
        const val TYPE_SRV = 33
        const val TYPE_ANY = 255
    }
}
