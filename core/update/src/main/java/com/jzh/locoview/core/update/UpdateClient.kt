package com.jzh.locoview.core.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 从本项目 GitHub Releases 读取最新版本。
 *
 * 所有 LoCoView 发布均为 Pre-release（alpha/beta），因此不能使用 `/releases/latest`
 * （GitHub 会忽略预发布版本），而是拉取 releases 列表后按版本号挑选最高版本。
 */
object UpdateClient {
    private const val REPO_PATH = "youyoudezhuzhu/LoCoView"
    private const val RELEASES_URL =
        "https://api.github.com/repos/$REPO_PATH/releases?per_page=30"
    private const val RELEASES_ATOM_URL =
        "https://github.com/$REPO_PATH/releases.atom"
    private const val DOWNLOAD_BASE_URL =
        "https://github.com/$REPO_PATH/releases/download"

    suspend fun checkForUpdate(
        currentVersion: String,
        channel: UpdateChannel,
        fetcher: HttpFetcher = UrlConnectionFetcher,
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        try {
            val json = fetcher.get(RELEASES_URL)
            parseReleases(json, currentVersion, channel)
                ?.let { UpdateCheckResult.Available(it) }
                ?: UpdateCheckResult.UpToDate
        } catch (e: CancellationException) {
            throw e
        } catch (primaryError: Throwable) {
            // GitHub REST API 未认证每 IP 仅 60 次/小时，共享代理节点极易触发 403 限流；
            // 自动回退到不限流的 releases.atom 源，按规范命名拼接 Release APK 直链。
            try {
                val atom = fetcher.get(RELEASES_ATOM_URL)
                parseReleasesAtom(atom, currentVersion, channel)
                    ?.let { UpdateCheckResult.Available(it) }
                    ?: UpdateCheckResult.UpToDate
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                when (primaryError) {
                    is UpdateHttpException -> UpdateCheckResult.Failed(primaryError.message ?: "检查更新失败")
                    is IOException -> UpdateCheckResult.Failed("无法连接更新服务，请检查网络后重试")
                    else -> UpdateCheckResult.Failed("检查更新失败：${primaryError.message ?: "未知错误"}")
                }
            }
        }
    }

    /** 纯函数：从 GitHub Releases JSON 中挑选比 [currentVersion] 新的最高版本。 */
    internal fun parseReleases(
        json: String,
        currentVersion: String,
        channel: UpdateChannel,
    ): UpdateInfo? {
        val releases = Json.parseToJsonElement(json).jsonArray
        var best: UpdateInfo? = null
        for (element in releases) {
            val release = element.jsonObject
            if (release.boolean("draft")) continue
            val tag = release.string("tag_name") ?: continue
            val version = tag.removePrefix("v")
            if (!isNewerVersion(version, currentVersion)) continue
            val asset = selectAsset(parseAssets(release), channel) ?: continue
            val info = UpdateInfo(
                versionName = version,
                tagName = tag,
                notes = release.string("body").orEmpty(),
                asset = asset,
                releaseUrl = release.string("html_url").orEmpty(),
            )
            if (best == null || compareVersions(info.versionName, best.versionName) > 0) {
                best = info
            }
        }
        return best
    }

    /**
     * 兜底解析器：从 GitHub `releases.atom`（不受 60次/小时 REST API 限流）挑选比
     * [currentVersion] 新的最高版本，并按本项目命名规范拼出对应渠道的签名 APK 直链。
     */
    internal fun parseReleasesAtom(
        xml: String,
        currentVersion: String,
        channel: UpdateChannel,
    ): UpdateInfo? {
        val entryRegex = Regex("<entry>(.*?)</entry>", setOf(RegexOption.DOT_MATCHES_ALL))
        val tagLinkRegex = Regex("""href="https://github\.com/[^"]+/releases/tag/([^"]+)"""")
        val contentRegex = Regex("<content[^>]*>(.*?)</content>", setOf(RegexOption.DOT_MATCHES_ALL))
        var best: UpdateInfo? = null
        for (match in entryRegex.findAll(xml)) {
            val entry = match.groupValues[1]
            val tag = tagLinkRegex.find(entry)?.groupValues?.get(1)?.trim() ?: continue
            if (tag.isEmpty()) continue
            val version = tag.removePrefix("v")
            if (!isNewerVersion(version, currentVersion)) continue
            val apkName = when (channel) {
                UpdateChannel.TV -> "LoCoView-TV-$tag-release.apk"
                UpdateChannel.APP -> "LoCoView-$tag-release.apk"
            }
            val rawNotes = contentRegex.find(entry)?.groupValues?.get(1).orEmpty()
            val notes = decodeAtomHtmlToText(rawNotes)
            val info = UpdateInfo(
                versionName = version,
                tagName = tag,
                notes = notes,
                asset = UpdateAsset(
                    name = apkName,
                    url = "$DOWNLOAD_BASE_URL/$tag/$apkName",
                    sizeBytes = 0L,
                ),
                releaseUrl = "https://github.com/$REPO_PATH/releases/tag/$tag",
            )
            if (best == null || compareVersions(info.versionName, best.versionName) > 0) {
                best = info
            }
        }
        return best
    }

    private fun decodeAtomHtmlToText(raw: String): String {
        if (raw.isBlank()) return ""
        val unescaped = raw
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&amp;", "&")
        return unescaped
            .replace(Regex("(?i)<(br|/p|/li|/h[1-6]|/blockquote)\\s*/?>"), "\n")
            .replace(Regex("<[^>]+>"), "")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    internal fun selectAsset(assets: List<UpdateAsset>, channel: UpdateChannel): UpdateAsset? {
        val releaseApks = assets.filter { it.name.endsWith("-release.apk") }
        val asset = when (channel) {
            UpdateChannel.TV -> releaseApks.firstOrNull { it.name.startsWith("LoCoView-TV-") }
            UpdateChannel.APP -> releaseApks.firstOrNull {
                it.name.startsWith("LoCoView-") && !it.name.startsWith("LoCoView-TV-")
            }
        }
        return asset?.takeIf { it.url.startsWith("https://") }
    }

    private fun parseAssets(release: JsonObject): List<UpdateAsset> {
        val assets = release["assets"]?.jsonArray ?: return emptyList()
        return assets.mapNotNull { element ->
            val obj = element.jsonObject
            val name = obj.string("name") ?: return@mapNotNull null
            val url = obj.string("browser_download_url") ?: return@mapNotNull null
            val size = obj["size"]?.jsonPrimitive?.longOrNull ?: 0L
            UpdateAsset(name, url, size)
        }
    }

    private fun JsonObject.string(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull

    private fun JsonObject.boolean(key: String): Boolean =
        this[key]?.jsonPrimitive?.booleanOrNull ?: false
}

fun interface HttpFetcher {
    fun get(url: String): String
}

class UpdateHttpException(message: String) : IOException(message)

object UrlConnectionFetcher : HttpFetcher {
    override fun get(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/vnd.github+json")
            // GitHub API 要求请求带 User-Agent；这里只使用应用名，不上报设备或用户信息。
            setRequestProperty("User-Agent", "LoCoView-Android")
        }
        try {
            val code = conn.responseCode
            if (code == 403 || code == 429) {
                throw UpdateHttpException("检查更新过于频繁，请稍后再试")
            }
            if (code !in 200..299) {
                throw UpdateHttpException("更新服务返回 HTTP $code")
            }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
