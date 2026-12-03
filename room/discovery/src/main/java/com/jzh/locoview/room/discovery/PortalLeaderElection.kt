package com.jzh.locoview.room.discovery

import com.jzh.locoview.core.model.PortalPeer

/**
 * 去中心化浏览器门户入口选主（无中心协调、零时钟漂移敏感）。
 *
 * 规则：
 * 1. 仅考虑具备有效 `nodeId`、有效端口与非空局域网地址的在线节点；
 * 2. 优先选择绑定在默认端口（`preferredPort`）上的节点，确保固定入口地址
 *    `http://locoview.local:<默认端口>/` 与 `http://locoview:<默认端口>/` 可用；
 * 3. 在候选池中按 `nodeId` 字典序最小者当选 Leader（同 `nodeId` 时按 `hostAddress` 决胜）。
 *
 * 所有节点基于同一套发现集合独立计算，必然收敛到同一个 Leader；当 Leader 发送 BYE
 * 或超时离线后，其余节点会在数秒内自动选出次小节点接管固定入口域名。
 */
object PortalLeaderElection {

    fun electLeader(
        peers: Collection<PortalPeer>,
        preferredPort: Int,
    ): PortalPeer? {
        val eligible = peers.filter {
            it.nodeId.isNotBlank() && it.portalPort in 1..65535 && it.hostAddress.isNotBlank()
        }
        if (eligible.isEmpty()) return null
        val onPreferred = eligible.filter { it.portalPort == preferredPort }
        val pool = onPreferred.ifEmpty { eligible }
        return pool.minWithOrNull(compareBy<PortalPeer> { it.nodeId }.thenBy { it.hostAddress })
    }

    fun mergePeers(
        self: PortalPeer?,
        remotePeers: Collection<PortalPeer>,
    ): List<PortalPeer> {
        val map = LinkedHashMap<String, PortalPeer>()
        remotePeers.forEach { p ->
            if (p.nodeId.isNotBlank() && p.portalPort in 1..65535 && p.hostAddress.isNotBlank()) {
                map[p.nodeId] = p
            }
        }
        if (self != null && self.nodeId.isNotBlank() && self.portalPort in 1..65535 && self.hostAddress.isNotBlank()) {
            map[self.nodeId] = self
        }
        return map.values.sortedBy { it.nodeId }
    }

    fun isLeader(
        self: PortalPeer?,
        remotePeers: Collection<PortalPeer>,
        preferredPort: Int,
    ): Boolean {
        if (self == null) return false
        val all = mergePeers(self, remotePeers)
        return electLeader(all, preferredPort)?.nodeId == self.nodeId
    }
}
