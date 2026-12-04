package com.jzh.locoview.core.update

/**
 * 比较两个版本号（支持 `v0.1.0-alpha.15` 这类带预发布标识的标签）。
 *
 * 遵循 SemVer 的优先级规则：核心数字逐段比较；有预发布标识的版本低于同版本号的正式版；
 * 预发布标识逐段比较，纯数字段按数值比较且低于字母段。
 */
fun compareVersions(a: String, b: String): Int {
    val pa = parseVersion(a)
    val pb = parseVersion(b)
    val coreSize = maxOf(pa.core.size, pb.core.size)
    for (i in 0 until coreSize) {
        val x = pa.core.getOrElse(i) { 0 }
        val y = pb.core.getOrElse(i) { 0 }
        if (x != y) return x.compareTo(y)
    }
    val preA = pa.preRelease
    val preB = pb.preRelease
    if (preA == null && preB == null) return 0
    if (preA == null) return 1
    if (preB == null) return -1
    val preSize = maxOf(preA.size, preB.size)
    for (i in 0 until preSize) {
        val x = preA.getOrNull(i) ?: return -1
        val y = preB.getOrNull(i) ?: return 1
        val nx = x.toIntOrNull()
        val ny = y.toIntOrNull()
        val cmp = when {
            nx != null && ny != null -> nx.compareTo(ny)
            nx != null -> -1
            ny != null -> 1
            else -> x.compareTo(y)
        }
        if (cmp != 0) return cmp
    }
    return 0
}

fun isNewerVersion(candidate: String, current: String): Boolean =
    compareVersions(candidate, current) > 0

private data class ParsedVersion(val core: List<Int>, val preRelease: List<String>?)

private fun parseVersion(raw: String): ParsedVersion {
    val trimmed = raw.trim().removePrefix("v").substringBefore('+')
    val dash = trimmed.indexOf('-')
    val corePart = if (dash >= 0) trimmed.substring(0, dash) else trimmed
    val prePart = if (dash >= 0) trimmed.substring(dash + 1) else null
    val core = corePart.split('.').map { it.toIntOrNull() ?: 0 }
    val pre = prePart
        ?.takeIf { it.isNotBlank() }
        ?.split('.')
        ?.filter { it.isNotBlank() }
    return ParsedVersion(core, pre)
}
