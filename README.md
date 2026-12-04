<div align="center">

# LoCoView

**不同屏幕，同一幕。**

局域网多人同步观影 · 无需服务器 · 无需账号 · 无需公网

[![Build](https://github.com/youyoudezhuzhu/LoCoView/actions/workflows/build.yml/badge.svg)](https://github.com/youyoudezhuzhu/LoCoView/actions)
[![Release](https://img.shields.io/badge/version-0.1.0--alpha.12-orange)](CHANGELOG.md)
[![minSdk](https://img.shields.io/badge/minSdk-29%20(Android%2010)-3DDC84)](https://developer.android.com/)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)

</div>

---

## 这是什么

LoCoView（**Lo**cal + **Co**llaborative + **View**）是一个 Android 局域网同步观影应用。

连接同一个 Wi-Fi，一个人开房间共享屏幕和系统内部音频，其他人连进来一起看、一起聊。
**没有云服务器、没有注册登录、没有互联网依赖**——房主的手机就是服务器。
应用内更新检查是可选项，只访问 GitHub Releases，不影响局域网观影主流程。

它不是一个普通录屏投屏工具：核心是**多人同步**与**共同观影体验**。

## 当前状态

> **v0.1.0-alpha.12 · 可运行原型**

代码、界面和媒体链路已经整合为一个可安装的 APK。当前验证程度：

| 已验证 | 未验证 |
|---|---|
| 模拟器（Pixel 6 / API 34）上的完整 UI 流程 | **第二台 Android 设备上的应用内端到端播放** |
| OnePlus GM1911（Android 16 / API 36）真机：安装、权限、前台服务、真实采集与 H.264/H.265 编码 | 接收端解码、Surface 渲染、音频输出、音画同步 |
| 真机 + 真实 Wi-Fi + PC Edge：浏览器门户找房间、加入、MSE 出画面（1920×1080）；模拟器 + PC Edge：单条 SourceBuffer 同时出画面与声音 | 真机上的音视频合流、端到端延迟、音画偏差、观众间偏差 |
| 模拟器 ↔ 真机互相加入、成员列表一致（2/8）、聊天与共享状态同步 | 扫码加入、双机发现稳定性、动态画质实际降档 |
| 诊断页真实指标展示、报告导出到系统分享面板 | 浏览器延迟、长时间稳定性与兼容矩阵 |
| 165 项 JVM 单元测试 | 弱网、长稳、8 人与兼容性矩阵 |

**仍没有第二台 Android 设备上的应用内播放证据，也没有端到端性能数据。**
真机 ↔ 模拟器的媒体订阅被 Windows 模拟器 NAT 挡住（K-MEDIA-13），
不能据此声称端到端播放已通过。逐项状态见
[`docs/ACCEPTANCE_REPORT.md`](docs/ACCEPTANCE_REPORT.md)，已知问题见
[`docs/KNOWN_ISSUES.md`](docs/KNOWN_ISSUES.md)。

## 界面

| 首页 | 房间 | 观看 |
|---|---|---|
| ![首页](docs/images/home.png) | ![房间](docs/images/room.png) | ![观看](docs/images/player.png) |

| 设置 | 诊断 | 邀请 |
|---|---|---|
| ![设置](docs/images/settings.png) | ![诊断](docs/images/diagnostics.png) | ![邀请](docs/images/invite.png) |

界面采用「墨色影厅 + 琥珀放映机」的暗色设计，另有纸张质感的浅色主题；
状态色只用两种：琥珀表示操作与连接，薄荷绿表示同步已校准，珊瑚红表示正在共享。
观看页截图来自 debug 构建的布局预览（无真实视频画面），其余截图来自模拟器实机运行。

真机截图（OnePlus GM1911，Android 16，浅色主题）：

| 首页 | 房间 | 邀请 |
|---|---|---|
| ![真机首页](docs/images/real-device-home.png) | ![真机房间](docs/images/real-device-room.png) | ![真机邀请](docs/images/real-device-invite-browser.png) |

浏览器观看（PC Edge，真实 Wi-Fi）：
![PC 浏览器观看](docs/images/browser-viewer-pc.png)

## 特性

| 方向 | 内容 | 状态 |
|---|---|---|
| 使用门槛 | 安装即用；只需系统屏幕录制授权与（可选）音频录制授权 | 已实现 |
| 免依赖 | 不需要 root / ADB / Shizuku / 无障碍 / 电脑激活 / 云服务器 / 注册登录 | 已实现 |
| 身份 | 本地 UUID + 昵称 + Emoji 头像，可随时修改，不联网 | 已实现 |
| 发现 | UDP 广播 + mDNS（`_locoview._tcp`）+ IPv6 链路本地多播；二维码 / 手动地址加入；密码房间 | 已实现；模拟器 ↔ 真机发现成功过一次，稳定性未测 |
| 房间 | 房主 / 共享者 / 观众三种角色，共享申请与审批，踢人、关房 | 已实现 |
| 画质 | 720P / 1080P / 1440P，H.264 / H.265 硬件编码，能力协商后回读真实参数；按观看端丢帧自适应升降码率/分辨率 | 真机 H.264/H.265 编码已验证；自适应有单测，未触发真实降档 |
| 音频 | AudioPlaybackCapture 采集系统内部音频，48kHz PCM 直传 | 采集启动在模拟器验证；真机采集与接收端输出未验证 |
| 同步 | 四时间戳时钟同步 + 音频主时钟 + 视频按音频时间戳调度（等待 / 立即 / 丢帧 / 重锚） | 算法有单测，端到端未联调 |
| 聊天 | 直播浮层 / 弹幕 / 纯净三种模式，每人独立偏好；弹幕轨道与样式可调 | 已实现 |
| 共享悬浮窗 | 共享者可在设置中开启：浏览器观众发来的聊天/弹幕以系统悬浮窗显示在屏幕上方；需要手动授予「显示在其他应用上层」权限，不使用无障碍服务 | 已实现；Android 14 模拟器验证（授权、共享时显示、停止共享后移除） |
| 诊断 | 采集、编码、网络、同步指标，区分实测 / 估算 / 目标；报告可导出 | 已实现并验证导出 |
| 浏览器加入 | 应用级 Web 门户（默认开启，设置页可关；局域网内每台 Android 端自动协同，确定性选主响应 `locoview.local`，浏览器优先直连共享者 / 房主，入口失联自动切换备用节点；`http://<手机IP>:45763/`）：首页每 3 秒自动刷新，房间页为「上方播放器 + 下方聊天」单列布局；可搜索全网房间、加入观看、聊天、改资料、调弹幕；只读观众，不能共享。播放器支持适应 / 填充 / 拉伸、100%–200% 缩放、只放大播放器的全屏与画中画。音视频合成同一个 fMP4、单条 SourceBuffer、同一个 `<video>`（共享端采集到内部音频时有声音）；真机验证过画面链路，合流音视频与横竖屏旋转重协商在模拟器 + PC Edge 验证，去中心化选主 / 故障切换有 loopback 单测、多真机未测，**延迟未测** | 实验性，默认开启 |
| 内容保护 | 检测到疑似黑屏（DRM / FLAG_SECURE）时提示，**绝不绕过系统内容保护** | 启发式，已实现 |

## 快速开始

### 作为用户

1. 在 [Releases](https://github.com/youyoudezhuzhu/LoCoView/releases) 下载 APK 并安装。
2. 两台以上手机连接**同一个 Wi-Fi**（或同一热点）。
3. 一台手机点「开一场」，其他人从首页列表加入（或扫码 / 输入地址）。
4. 共享者点「开始共享」，授予屏幕录制权限 → 其他人进入观看。
5. 想让电脑/iPad 看：浏览器门户默认开启（可在「设置 → 允许浏览器观看」关闭），
   用电脑浏览器访问设置页显示的 `http://<手机IP>:45763/`，选择房间加入即可。
   浏览器只能观看，不能共享；共享端采集到内部音频时网页端有声音。

> **路由器提示**：如果开了「AP 隔离 / 客户端隔离」，设备之间无法互相发现。
> 此时请用房间二维码或手动输入 IP 加入。

### 作为开发者

```bash
git clone https://github.com/youyoudezhuzhu/LoCoView.git
cd LoCoView
# 需要 JDK 17+ 与 Android SDK（compileSdk 36）
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
./gradlew test
```

#### release 构建与固定签名

```bash
./gradlew :app:assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

release 签名默认从**仓库外**的 `~/.locoview/keystore.properties` 读取，
也可用 `-Plocoview.keystore.properties=<path>` 或环境变量
`LOCOVIEW_KEYSTORE_PROPERTIES` 指向别处。文件格式：

```properties
storeFile=C:/Users/<you>/.locoview/locoview-release.p12
storePassword=<password>
keyAlias=locoview
keyPassword=<password>
```

密钥与口令**不得提交到仓库**；文件缺失时 release 仍能构建，但产物未签名。
同一证书签名的 APK 才能覆盖安装，换证书需先卸载旧版。

## 项目结构

```
LoCoView
├── app                      # Activity、导航、SessionViewModel、Compose UI
│   ├── ui
│   │   ├── theme            # 配色 / 字体 / 形状
│   │   ├── components       # 通用组件
│   │   └── screens          # 首页 / 房间 / 观看 / 设置 / 诊断 / 扫码
│   └── web                  # 应用级浏览器门户（HTTP/JSON + fMP4 over MSE）
├── core
│   ├── model                # 用户 / 房间 / 聊天 / 共享状态
│   ├── common               # 单调时钟、日志
│   ├── network              # 局域网地址、线协议、帧编解码
│   ├── storage              # 本地身份与偏好（DataStore）
│   ├── diagnostics          # 指标快照与报告导出
│   └── update               # GitHub Releases 检查、APK 下载与系统安装
├── room
│   ├── discovery            # UDP 广播发现
│   ├── server               # 房主侧房间服务
│   ├── client               # 成员侧客户端与重连
│   ├── membership           # 密码、票据、成员策略
│   └── chat                 # 聊天存储与限流
├── media
│   ├── source               # MediaSource 抽象
│   ├── capture              # MediaProjection + AudioPlaybackCapture
│   ├── encoder              # MediaCodec 硬件编码（含能力回退）
│   ├── transport            # 分片、重组、订阅分发、fMP4 桥接
│   ├── decoder              # MediaCodec 硬件解码（带渲染时间戳）
│   └── renderer             # Surface 渲染与画面比例
└── sync
    ├── clock                # 四时间戳时钟同步
    ├── audio                # 音频主时钟
    ├── video                # 视频渲染调度
    └── multi-device         # 房间媒体时钟、多种延迟模式
```

## 文档

| 文档 | 内容 |
|---|---|
| [产品需求](docs/PRODUCT_REQUIREMENTS.md) | 完整需求与验收目标 |
| [技术调研](docs/TECHNICAL_RESEARCH.md) | 9 个参考项目的源码级调研 |
| [架构设计](docs/ARCHITECTURE.md) | 模块边界、数据流、关键接口 |
| [媒体引擎对比](docs/MEDIA_ENGINE_COMPARISON.md) | WebRTC vs 原生 RTP vs 自定义 UDP |
| [同步引擎](docs/SYNC_ENGINE.md) | 时间基准、音画同步、多端同步算法 |
| [房间协议](docs/ROOM_PROTOCOL.md) | 线格式、事件表、状态机 |
| [安全设计](docs/SECURITY.md) | 密码、票据、限流、威胁模型 |
| [UI 设计](docs/UI_DESIGN.md) | 设计语言与页面实现对照 |
| [测试计划](docs/TEST_PLAN.md) | 单元 / 集成 / 真机 / 压力测试 |
| [验收报告](docs/ACCEPTANCE_REPORT.md) | 逐项对照需求，标明验证状态 |
| [已知问题](docs/KNOWN_ISSUES.md) | 未解决问题与后续计划 |
| [浏览器门户](docs/BROWSER_MODE.md) | 应用级、去中心化、全网房间列表；fMP4 + MSE；真机已验证画面，延迟与兼容性待验 |
| [在线更新](docs/UPDATE.md) | 手机 / TV 双渠道检查 GitHub Releases、下载与系统安装；安装权限与网络限制 |

## 明确不做（第一阶段）

公网异地观影、云账号、会员、广告、本地视频播放、网络视频解析、NAS/Jellyfin/Emby 接入、
语音通话、多人同时共享、远程控制、录像、房主迁移、DRM 绕过、iOS/Windows 客户端。

架构预留了扩展位，但**不把未实现的功能描述成已实现**。

## 贡献

见 [CONTRIBUTING.md](CONTRIBUTING.md)。提交前请确保 `./gradlew test` 通过。

## 许可证

[Apache License 2.0](LICENSE) · 第三方说明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)
