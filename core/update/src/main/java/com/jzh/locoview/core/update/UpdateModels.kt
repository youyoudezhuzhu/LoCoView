package com.jzh.locoview.core.update

/** 更新渠道：手机/平板端与 Android TV 端分别下载对应的安装包。 */
enum class UpdateChannel { APP, TV }

data class UpdateAsset(
    val name: String,
    val url: String,
    val sizeBytes: Long,
)

data class UpdateInfo(
    val versionName: String,
    val tagName: String,
    val notes: String,
    val asset: UpdateAsset,
    val releaseUrl: String,
) {
    val downloadUrl: String get() = asset.url
}

sealed interface UpdateCheckResult {
    data object UpToDate : UpdateCheckResult
    data class Available(val info: UpdateInfo) : UpdateCheckResult
    data class Failed(val message: String) : UpdateCheckResult
}

/** 两端共用的更新弹窗状态。 */
sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data class Available(val info: UpdateInfo) : UpdateUiState
    data class Downloading(val info: UpdateInfo, val progress: Int) : UpdateUiState
    data class Failed(val message: String, val info: UpdateInfo? = null) : UpdateUiState
}
