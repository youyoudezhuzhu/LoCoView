package com.jzh.locoview.core.update

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

object ApkInstaller {
    /**
     * 交给系统安装器安装已下载的 APK。
     *
     * 两端 Manifest 都声明了 `${applicationId}.files` 的 FileProvider，并在
     * `res/xml/file_paths.xml` 中暴露 cache/updates/，因此这里可以直接生成 content:// URI。
     */
    fun install(context: Context, file: File): Result<Unit> = runCatching {
        require(file.isFile) { "安装包不存在" }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            // 部分 OEM 安装器只从 ClipData 读取 URI 授权。
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    /** 供安装失败提示使用：跳到本应用的「安装未知应用」授权页。 */
    fun openInstallPermissionSettings(context: Context): Result<Unit> = runCatching {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
