# 应用内在线更新

手机/平板端（`com.jzh.locoview`）与 Android TV 端（`com.jzh.locoview.tv`）都内置了
基于 GitHub Releases 的在线更新。没有自建更新服务器，也不需要账号。

## 行为

- **启动时**：静默检查一次 GitHub 最新发布；有新版才弹窗，失败不打扰用户。
- **设置页**：手机端「设置 → 关于与诊断 → 检查更新」；TV 端「TV 设置 → 在线更新」。
  手动检查会明确反馈「已是最新版本」或失败原因。
- **发现新版本**：弹窗显示版本号、安装包大小和发布说明；确认后下载并交给系统安装器。
- **下载中**：显示百分比进度，可按返回/取消终止；下载完成后自动打开系统安装界面。
- **安装**：通过两端各自的 `${applicationId}.files` FileProvider 暴露缓存中的 APK，
  由 Android 系统安装器完成覆盖安装。

## 渠道区分

GitHub Release 同时上传手机与 TV 两个正式包：

| 渠道 | 匹配的附件 |
| --- | --- |
| 手机 / 平板 | `LoCoView-v<版本>-release.apk` |
| Android TV | `LoCoView-TV-v<版本>-release.apk` |

`core:update` 中的 `UpdateChannel.APP` / `UpdateChannel.TV` 决定选哪个附件；
两端各自传入自己的 `BuildConfig.VERSION_NAME` 做比较。不会把 TV 包推给手机，
也不会把手机包推给 TV。debug 包不参与更新匹配。

版本比较遵循 SemVer 预发布规则（`0.1.0-alpha.9 < 0.1.0-alpha.10 < 0.1.0`），
因此 `alpha/beta` 预发布版本也能正常发现更新。

首个内置更新器的版本是 **alpha.16**。已发布的 alpha.15 及更早版本没有这段代码，
需要手动安装一次 alpha.16；从 alpha.16 起可以应用内更新到后续版本。

## 网络与隐私

- 只访问 `https://api.github.com/repos/youyoudezhuzhu/LoCoView/releases`
  与 GitHub Release 附件下载地址（`github.com` / `githubusercontent.com`）。
- 请求只带应用名 User-Agent（`LoCoView-Android`），不上报设备、账号、房间或聊天信息。
- 未认证的 GitHub API 有每小时 60 次/IP 的限制；启动检查已做「每进程一次」，
  手动检查遇到 403/429 会提示稍后再试。
- 如果所在网络无法访问 GitHub（例如部分大陆网络环境），启动检查会静默失败，
  手动检查会提示「无法连接更新服务」。这不影响局域网观影主功能。

## 安装权限

Android 8+ 要求应用获得「安装未知应用」授权后才能拉起系统安装器：

1. 首次点击「下载并安装」后，系统会要求允许 LoCoView 安装应用；
2. 允许后返回即可继续安装；
3. 若系统没有自动弹出授权页，可在系统设置中搜索「安装未知应用」，
   为 LoCoView / LoCoView TV 打开开关。

注意：调试包与正式包使用不同签名，不能互相覆盖安装；从调试包切换到正式包需要
先卸载调试包。正式版本之间的覆盖安装不会清除本机身份、偏好或历史记录。

## TV 图标

TV 端与安卓端共用同一套「爆米花放映机」自适应图标（`@mipmap/ic_launcher`）。
由于本项目不面向 Google TV 系统，TV 端不再声明 Leanback 横幅与
`LEANBACK_LAUNCHER` 入口，普通电视盒子桌面会直接显示与手机端一致的图标。
