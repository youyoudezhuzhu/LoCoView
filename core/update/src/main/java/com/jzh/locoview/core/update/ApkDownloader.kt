package com.jzh.locoview.core.update

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object ApkDownloader {
    /**
     * 下载更新包到应用缓存目录，并回调 0–100 的进度。
     * 缓存目录与两端 FileProvider 的 `updates/` 路径对应，下载完成后可直接交给系统安装器。
     */
    suspend fun download(
        context: Context,
        info: UpdateInfo,
        onProgress: (Int) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { if (it.isFile) it.delete() }
        val safeName = info.asset.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val file = File(dir, safeName)

        val conn = (URL(info.downloadUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/octet-stream")
            setRequestProperty("User-Agent", "LoCoView-Android")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("下载失败（HTTP $code）")
            val total = conn.contentLengthLong
            var received = 0L
            conn.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        received += read
                        if (total > 0) {
                            onProgress(((received * 100) / total).toInt().coerceIn(0, 100))
                        }
                    }
                }
            }
            if (file.length() <= 0L) throw IOException("下载内容为空")
            onProgress(100)
            file
        } finally {
            conn.disconnect()
        }
    }
}
