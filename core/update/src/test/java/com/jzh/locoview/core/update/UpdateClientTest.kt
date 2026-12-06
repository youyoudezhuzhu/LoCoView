package com.jzh.locoview.core.update

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class UpdateClientTest {
    private val releasesJson = """
        [
          {
            "tag_name": "v0.1.0-alpha.17",
            "draft": true,
            "body": "draft release",
            "html_url": "https://github.com/youyoudezhuzhu/LoCoView/releases/tag/v0.1.0-alpha.17",
            "assets": [
              {"name": "LoCoView-v0.1.0-alpha.17-release.apk", "browser_download_url": "https://github.com/a/app17.apk", "size": 100}
            ]
          },
          {
            "tag_name": "v0.1.0-alpha.16",
            "draft": false,
            "body": "TV updates",
            "html_url": "https://github.com/youyoudezhuzhu/LoCoView/releases/tag/v0.1.0-alpha.16",
            "assets": [
              {"name": "LoCoView-v0.1.0-alpha.16-debug.apk", "browser_download_url": "https://github.com/a/app16-debug.apk", "size": 200},
              {"name": "LoCoView-TV-v0.1.0-alpha.16-release.apk", "browser_download_url": "https://github.com/a/tv16.apk", "size": 300},
              {"name": "LoCoView-v0.1.0-alpha.16-release.apk", "browser_download_url": "https://github.com/a/app16.apk", "size": 400}
            ]
          },
          {
            "tag_name": "v0.1.0-alpha.15",
            "draft": false,
            "body": "older",
            "html_url": "https://github.com/youyoudezhuzhu/LoCoView/releases/tag/v0.1.0-alpha.15",
            "assets": [
              {"name": "LoCoView-v0.1.0-alpha.15-release.apk", "browser_download_url": "https://github.com/a/app15.apk", "size": 500}
            ]
          }
        ]
    """.trimIndent()

    @Test
    fun `app channel picks the app release asset`() {
        val info = UpdateClient.parseReleases(releasesJson, "0.1.0-alpha.15", UpdateChannel.APP)
        assertNotNull(info)
        assertEquals("0.1.0-alpha.16", info.versionName)
        assertEquals("LoCoView-v0.1.0-alpha.16-release.apk", info.asset.name)
        assertEquals(400L, info.asset.sizeBytes)
    }

    @Test
    fun `tv channel picks the tv release asset`() {
        val info = UpdateClient.parseReleases(releasesJson, "0.1.0-alpha.15", UpdateChannel.TV)
        assertNotNull(info)
        assertEquals("0.1.0-alpha.16", info.versionName)
        assertEquals("LoCoView-TV-v0.1.0-alpha.16-release.apk", info.asset.name)
    }

    @Test
    fun `draft releases are ignored`() {
        val info = UpdateClient.parseReleases(releasesJson, "0.1.0-alpha.16", UpdateChannel.APP)
        assertNull(info)
    }

    @Test
    fun `same version has no update`() {
        val info = UpdateClient.parseReleases(releasesJson, "0.1.0-alpha.16", UpdateChannel.TV)
        assertNull(info)
    }

    @Test
    fun `channel without matching asset is skipped`() {
        val json = """
            [
              {
                "tag_name": "v0.2.0",
                "draft": false,
                "body": "",
                "html_url": "",
                "assets": [
                  {"name": "LoCoView-v0.2.0-release.apk", "browser_download_url": "https://github.com/a/app.apk", "size": 1}
                ]
              }
            ]
        """.trimIndent()
        assertNull(UpdateClient.parseReleases(json, "0.1.0", UpdateChannel.TV))
        assertNotNull(UpdateClient.parseReleases(json, "0.1.0", UpdateChannel.APP))
    }

    @Test
    fun `falls back to releases atom when rest api is rate limited`() = kotlinx.coroutines.runBlocking {
        val atomXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry>
                <link rel="alternate" type="text/html" href="https://github.com/youyoudezhuzhu/LoCoView/releases/tag/v0.1.0-alpha.19"/>
                <title>v0.1.0-alpha.19</title>
                <content type="html">&lt;h2&gt;更新&lt;/h2&gt;&lt;p&gt;修复卡顿&lt;/p&gt;</content>
              </entry>
              <entry>
                <link rel="alternate" type="text/html" href="https://github.com/youyoudezhuzhu/LoCoView/releases/tag/v0.1.0-alpha.18"/>
                <title>v0.1.0-alpha.18</title>
                <content type="html">&lt;p&gt;旧版&lt;/p&gt;</content>
              </entry>
            </feed>
        """.trimIndent()
        val fetcher = HttpFetcher { url ->
            if (url.contains("api.github.com")) {
                throw UpdateHttpException("检查更新过于频繁，请稍后再试")
            }
            atomXml
        }
        val appRes = UpdateClient.checkForUpdate("0.1.0-alpha.18", UpdateChannel.APP, fetcher)
        val appAvail = appRes as? UpdateCheckResult.Available
        assertNotNull(appAvail)
        assertEquals("0.1.0-alpha.19", appAvail.info.versionName)
        assertEquals("LoCoView-v0.1.0-alpha.19-release.apk", appAvail.info.asset.name)
        assertEquals(
            "https://github.com/youyoudezhuzhu/LoCoView/releases/download/v0.1.0-alpha.19/LoCoView-v0.1.0-alpha.19-release.apk",
            appAvail.info.asset.url,
        )

        val tvRes = UpdateClient.checkForUpdate("0.1.0-alpha.18", UpdateChannel.TV, fetcher)
        val tvAvail = tvRes as? UpdateCheckResult.Available
        assertNotNull(tvAvail)
        assertEquals("LoCoView-TV-v0.1.0-alpha.19-release.apk", tvAvail.info.asset.name)
    }
}
