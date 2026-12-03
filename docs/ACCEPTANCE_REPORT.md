# 第一阶段验收报告

> **重要声明**：本报告按需求逐条对照，严格区分四种状态：
> - ✅ **已实现**：代码存在且逻辑完整，并经过单测或模拟器实际运行验证
> - 🔵 **代码完整、未验证**：逻辑已接线，但需要两台以上设备或真机才能确认
> - ⬜ **未实现**：本阶段未做
> - ⚪ **已知限制**：设计上不解决，已在文档中说明
>
> **本报告仍不包含第二台 Android 设备的端到端播放数据。** 真机部分见 §16：
> 已在 OnePlus GM1911（Android 16）上验证采集、编码、房间链路与浏览器门户，
> 但接收端解码、音频输出、音画同步、观众间同步仍未在第二台手机上跑通。
> 所有延迟与同步"目标值"来自 `docs/PRODUCT_REQUIREMENTS.md` §15，仍未实测。
>
> **alpha.7 变更摘要见 §21**；§20 为 alpha.6，§19 为 alpha.5，§18 为 alpha.4，§17 为 alpha.3，§1–§16 保留 alpha.2 的验收记录。

- 版本：`0.1.0-alpha.7`（§1–§16 记录的是 alpha.2 构建）
- 日期：2026-12-01
- 主力验证设备：Android 模拟器，Pixel 6，API 34（`google_apis` x86_64，无相机）
- 真机验证设备：OnePlus GM1911（OnePlus 7 Pro），Android 16（API 36），
  Wi-Fi `192.168.31.60`；另用 Windows PC 的 Edge 作为浏览器观看端
- 代码规模：21 个 Gradle 模块，主源码约 1.54 万行 Kotlin，单测 128 项
- 本轮验证方式：模拟器与真机 UI 操作 + adb 截图 + logcat + 本地构建 + JVM 单测

## 1. 项目与工程

| 需求 | 实现方式 | 源码 | 验证 | 状态 |
|---|---|---|---|---|
| Kotlin + Compose + MD3 | Gradle 多模块，Compose BOM | `build.gradle.kts`、`gradle/libs.versions.toml` | 本地构建通过 | ✅ |
| 最低 Android 10（API 29） | `minSdk = 29` | `app/build.gradle.kts` | 构建检查 | ✅ |
| 模块化架构 | 21 个模块，单向依赖 | `settings.gradle.kts` | `./gradlew projects` | ✅ |
| 自动构建 CI | GitHub Actions：test / lint / assembleDebug / assembleRelease | `.github/workflows/build.yml` | **本轮重做后尚未推送验证** | 🔵 |
| APK 产物 | `:app:assembleDebug` | — | 本地构建成功（70,288,580 字节，debug） | ✅ |
| 版本管理 | 语义化版本 + CHANGELOG | `CHANGELOG.md` | 人工审阅 | ✅ |
| 许可证 | Apache-2.0 + NOTICE + 第三方声明 | `LICENSE`、`NOTICE`、`THIRD_PARTY_NOTICES.md` | 人工审阅 | ✅ |
| UI 设计文档 | 设计语言、页面、截图 | `docs/UI_DESIGN.md`、`docs/images/` | 与本轮实现一致 | ✅ |

## 2. 用户系统

| 需求 | 实现 | 验证 | 状态 |
|---|---|---|---|
| 自动生成 UUID | `UserId.generate()` | 模拟器首次启动可见默认资料 | ✅ |
| 默认昵称 + Emoji 头像 | `UserProfile.default()` | 首页显示真实资料 | ✅ |
| 无需填写信息进入首页 | `UserStore.ensureProfile()` | 模拟器冷启动直接进入首页 | ✅ |
| 修改昵称/头像 | `ProfileEditorSheet` → `SessionViewModel.updateProfile` | 模拟器可打开并保存 | ✅ |
| 内置 Emoji 面板 | `UserProfile.AVATAR_CHOICES` + 自定义输入 | UI 已接 | ✅ |
| 本地持久化 | DataStore Preferences | 重启后资料保留 | ✅ |
| 重名允许，UUID 区分 | `RoomServer` 按 `UserId` 去重 | 单测 + 代码审阅 | ✅ |
| 不需要注册/登录/云端 | 无相关代码、无网络请求 | 全仓 grep 无 | ✅ |

## 3. 局域网发现

| 需求 | 实现 | 验证 | 状态 |
|---|---|---|---|
| UDP 广播发现 | `RoomBeacon` + `RoomAdvertiser` + `RoomScanner`（IPv4 广播 + 定向广播） | 模拟器扫描器已启动并持续工作；修复了 `DatagramSocket` 内 `port` 被遮蔽导致绑定端口 -1 的 bug | 🔵 未双机 |
| 状态变化及时更新 | `RoomAdvertiser.publish()` 变化即补发 | 代码审阅 | 🔵 |
| 手动 IP 兜底 | `JoinSheet` 解析 `host[:port]`、IPv6、裸地址；`LanAddress.formatHostPort` | 单测 5 项 | ✅ |
| 二维码加入 | `QrPayload` 生成 + `QrScannerScreen` CameraX/ZXing 扫描 | 生成与分享已在模拟器验证；**扫描未验证** | 🔵 |
| 二维码不含密码 | 只写 `lock=1`，密码不进二维码 | 单测 | ✅ |
| mDNS/NSD | `NsdRoomPublisher`（`_locoview._tcp`，TXT 按 220 字符分片 Base64） + `NsdRoomScanner`（解析后覆盖 host/port） | 模拟器日志 `mDNS 发现已启动`；首页状态条显示 `UDP · mDNS · IPv6` | 🔵 单机 |
| IPv6 | 直连与二维码支持；新增 `LanInterfaces` 向 `ff02::1` 发链路本地多播（端口 47811）并加入该组 | 模拟器上 IPv6 网卡枚举与发送无异常 | 🔵 未双机 |
| 发现报文不含密码 | TXT/UDP 都只有 `hasPassword` 布尔值 | 单测 + 代码审阅 | ✅ |
| 不依赖公网 DNS/服务器 | 纯 UDP 广播 + 直连 | 代码审阅 | ✅ |
| AP 隔离 | 无法解决，靠二维码/手动地址兜底 | — | ⚪ |

## 4. 房间系统

| 需求 | 实现 | 验证 | 状态 |
|---|---|---|---|
| 创建房间（名称/密码/人数） | `RoomServer` + `CreateRoomSheet` | 模拟器创建成功 | ✅ |
| 三种角色 | `RoomRole.HOST/SHARER/MEMBER` | 单机房间页可见 | ✅ |
| 房主 ≠ 共享者 | 角色与 `sharerId` 独立 | 代码审阅 | ✅ |
| 共享申请与审批 | `share_request` / `share_response`；房主侧 `ShareRequestCard` | 单测 + 代码审阅；**双人未验证** | 🔵 |
| 房主自己开始共享 | `hostSelfStartSharing()` + `RoomController` 路径 | 模拟器实际启动编码 | ✅ |
| 同时只有一个共享源 | 服务端强校验 `sharing.active` | 代码审阅 | ✅ |
| 房主权限 | 改设置/审批/停止共享/踢人/关房 | UI 与 API 已接 | 🔵 |
| 成员权限 | 观看/发言/申请/音量/偏好/离开 | UI 已接 | ✅ |
| 房间服务在房主手机 | 进程内单例 `RoomServer` | 代码审阅 | ✅ |
| 共享者直发观看者 | 共享者独立媒体端口 + 每房间票据 | 代码审阅；**未联调** | 🔵 |
| 关房通知全员 | `RoomServer.close()` 广播 `room_closed` | 代码审阅 | 🔵 |
| 断线重连 | 指数退避 0.5→8s，30s 宽限 | 代码审阅；未模拟断网 | 🔵 |
| 无房主迁移 | 未实现（明确不做） | — | ⬜ |

## 5. 聊天与留言

| 需求 | 实现 | 验证 | 状态 |
|---|---|---|---|
| 文字 + Emoji | `ChatMessage` + 快捷表情 | UI 已接 | ✅ |
| 唯一消息 ID 去重 | `ChatStore.seenIds` | 单测（模型层） | ✅ |
| 频率/长度限制 | `ChatRateLimiter`（8 条 / 5s）+ 200 码点 | 单测 | ✅ |
| 三种显示模式 | LIVE / DANMAKU / OFF | 模拟器观看页可切换 | ✅ |
| 弹幕渲染 | Compose Canvas + 分轨 + 出界回收 | 观看页布局预览 | ✅ |
| 弹幕参数 | 字号/不透明度/速度/密度/区域/昵称 | `DanmakuSettingsSheet` | ✅ |
| 偏好本地保存 | `UserStore` | 重启保留 | ✅ |
| 环形缓冲 200 条 | `ChatStore(capacity=200)` | 单测 | ✅ |
| 默认不永久保存 | 纯内存 | 代码审阅 | ✅ |
| 输入法不破坏布局 | `imePadding()` | 模拟器可用 | ✅ |

## 6. 采集与编码

| 需求 | 实现 | 验证 | 状态 |
|---|---|---|---|
| MediaProjection 授权 | `ScreenCaptureController.createCaptureIntent()` | 模拟器与 OnePlus 真机均授权成功 | ✅ |
| API 34+ 每次重新授权 | 每次新建 Intent，不复用 | 代码审阅；真机（API 36）每次共享都重新弹授权 | ✅ |
| 前台服务时序 | `ScreenShareService` 先 `startForeground`，再取 MediaProjection | 模拟器与真机均未出现 `SecurityException`；真机 `dumpsys` 可见前台服务类型 `mediaProjection` | ✅ |
| VirtualDisplay | `createVirtualDisplay()` | 模拟器与真机编码器都收到真实画面 | ✅ |
| MediaCodec InputSurface | `COLOR_FormatSurface` + `createInputSurface()` | 模拟器与真机实际编码（真机计数到 75,465 帧） | ✅ |
| 禁止 ImageReader / Bitmap 中转 | 无相关代码 | 全仓 grep 无 | ✅ |
| 内部音频采集 | `AudioPlaybackCaptureConfiguration` | 模拟器启动两个音频源 | ✅（启动） |
| 默认不采集麦克风 | 只匹配 USAGE_MEDIA/GAME/UNKNOWN | 代码审阅 | ✅ |
| 48kHz 优先 | `pickSampleRate()` | 模拟器协商 48kHz | ✅ |
| 编码器配置回退 | `configureWithFallback()`：完整参数失败时退最小参数 | **修复了模拟器上的 IllegalArgumentException** | ✅ |
| H.264 / H.265 | `VideoCodecPreference` + 能力查询 | 模拟器 H.264；真机 H.265（1920×1080@60）与 H.264（1920×1080@44）均跑通 | ✅ |
| 真实参数回读 | `SharingState` 上报宽度/高度/帧率/码率 | 模拟器显示 `1920×1080`、`49 FPS`、`12 Mbps`；真机显示协商后的实际值 | ✅ |
| 动态分辨率/码率 | `AdaptiveQuality`（5% 丢弃降档 / 1% 恢复升档，4s 窗口、5s 冷却、下限 1.5Mbps）+ `ScreenSharePipeline.changeQuality()`（重建编码器与 VirtualDisplay，保留授权与音频） | 单测 8 项；模拟器共享无观看者，未触发实际升降档 | 🔵 单机 |
| FLAG_SECURE / DRM 黑屏提示 | `BlackScreenHeuristic` 只看编码帧大小（4s 窗口、≥24 帧）；房间页显示黄色提示 | 单测 5 项；模拟器正常画面未误报 | ✅ 启发式，**不绕过内容保护** |
| 动态画质失败回退 | 切换失败 → 回退启动参数；回退也失败 → 停止共享并提示 | 代码审阅 | 🔵 |

> 模拟器上的 `49 FPS` 是编码器协商后的实际上报值，不是配置值；真机上的数值会不同。

## 7. 媒体传输与接收

| 需求 | 实现 | 验证 | 状态 |
|---|---|---|---|
| 一次编码多端分发 | `MediaSender` 单帧广播给所有观众 | 代码审阅 | 🔵 |
| 每观看者独立队列 | 独立 `Channel`，容量 30 | 代码审阅 | 🔵 |
| 慢速端不阻塞他人 | 每 viewer 独立协程 | 代码审阅 | 🔵 |
| 分片/重组 | `Fragmenter` + `Reassembler` | 单测 9 项 | ✅ |
| 媒体票据校验 | `MediaHub` 每房间 token + 连接地址校验 | 代码审阅 | 🔵 |
| 关键帧请求 | `requestKeyFrame()` | 代码审阅 | 🔵 |
| 硬件解码 | `VideoDecoder`，Surface 输出 | **无第二台设备，未验证** | 🔵 |
| 解码器渲染时间戳 | `releaseOutputBuffer(index, presentationNanos)` | 代码审阅 | 🔵 |
| 音频输出 | `AudioTrack` + `AudioTimestamp` | **未验证** | 🔵 |
| CSD（SPS/PPS）传递 | 编码配置帧随流下发，解码器重建 | 代码审阅 | 🔵 |
| 加密 | 控制与媒体均明文（票据只做授权） | — | ⚪ |
| 浏览器观看（实验性） | `BrowserStreamServer`（fMP4 + MSE，令牌 `?t=`） + 邀请页开关；共享前请求浏览器模式会强制 H.264 | 真机 Wi-Fi 实测：`init.mp4` 200 / 649B（含 `avcC`）、`live.mp4` 6 秒约 2.53MB，PC Edge 解码 1920×1080、`readyState=4`、播放时间前进；非法令牌 403；无音频。模拟器 Chrome 经 `adb forward` 亦出画面；单测 2 项 | 🔵 延迟/兼容矩阵未测 |

## 8. 同步引擎

| 需求 | 实现 | 验证 | 状态 |
|---|---|---|---|
| 单调时钟 | `AndroidMonotonicClock` | 单测 | ✅ |
| 四时间戳时钟同步 | `ClockSync`（min-RTT + ppm 回归） | 单测 7 项 | ✅ |
| 漂移估算 | `estimateDriftPpm()` | 单测 | ✅ |
| 音频主时钟 | `AudioClock` | 单测 7 项 | ✅ |
| 视频调度四决策 | `VideoScheduler`（WAIT / RENDER_NOW / DROP / RESYNC） | 单测 8 项 | ✅ |
| 实际调度接线 | `MediaSession.renderTimestampFor()` 按音频时间戳给出渲染时刻 | 代码审阅 | 🔵 |
| 房间媒体时钟 | `RoomClock` | 代码审阅 | 🔵 |
| 多端同步 | 以共享者音频为主时钟，观看者统一换算 | **未联调** | 🔵 |
| 三种延迟模式 | `SyncProfile` 三套参数 + 设置页 | UI 已接 | ✅ |
| 手动音画校准 | 未实现 | — | ⬜ |
| 蓝牙输出延迟 | 不可测、不补偿 | — | ⚪ |

## 9. UI

| 页面 | 实现 | 模拟器验证 | 状态 |
|---|---|---|---|
| 首页 | 品牌、资料、网络状态、附近房间、快捷入口；顶部暖光、眉题、投影仪插画 | ✅ 截图 | ✅ |
| 创建房间 | 名称、密码、人数上限 | ✅ | ✅ |
| 加入房间 | 地址解析、密码弹窗、扫码入口 | ✅ 界面 | ✅ |
| 房间页 | 幕布状态、共享申请、成员、聊天、邀请、离开/关房 | ✅ | ✅ |
| 观看页 | SurfaceView、自动隐藏控制、音量、比例、三种留言模式、成员、诊断 | 布局预览（debug） | 🔵 无真实画面 |
| 设置 | 资料、同步模式、画质、编码、音频、留言、主题、局域网、诊断 | ✅ | ✅ |
| 诊断 | 真实指标、来源标签、原始报告、导出/复制 | ✅ 导出到系统分享面板 | ✅ |
| 扫码 | CameraX + ZXing，只接受 `locoview://` | 模拟器无相机 | 🔵 |
| 主题 | 暗色「墨色影厅」（更深底色、卡片顶部高光）+ 浅色「纸张」+ 跟随系统 | ✅ 深浅色截图 | ✅ |
| 视觉打磨 | 统一 15sp 正文、4px 间距节奏；卡片/按钮按压微缩放；状态胶囊；邀请/创建/加入弹层加眉题 | ✅ 模拟器截图 | ✅ |
| 无障碍 | 图标按钮有 `contentDescription`，`CircleIconButton` 保证 ≥48dp 触控区域；正文对比度 ≥4.5:1 | 代码审阅 + 对比度计算 | 🔵 未跑 TalkBack |
| 平板 / 长屏 | 响应式布局，未做专门双栏 | — | 🔵 |
| i18n | 默认简体中文；文案目前直接写在 Compose 中 | — | ⚪ 英文未接 |

## 10. 诊断

| 需求 | 实现 | 验证 | 状态 |
|---|---|---|---|
| 指标区分实测/估算/目标 | `SyncMetrics.Kind` | 诊断页标签 | ✅ |
| 真实接收端指标 | 解码帧数、丢帧、端到端延迟、时钟可信 | 无观看会话时显示空状态 | 🔵 |
| 报告生成 | `DiagnosticsCollector` + 会话上下文头 | 模拟器生成并导出 | ✅ |
| 报告导出 | FileProvider + `ClipData` 授权 + 系统分享面板 | 修复 Permission Denial 后验证成功 | ✅ |
| 隐私 | 报告不含聊天、密码、媒体数据 | 代码审阅 | ✅ |
| 性能曲线 | 未实现 | — | ⬜ |

## 11. 性能目标

| 指标 | 优先目标 | 基础验收 | 实测 | 状态 |
|---|---|---|---|---|
| 视频画质 | 1080P60 | 1080P30 | — | 🔵 未测 |
| 视频码率 | 15–30 Mbps | 8 Mbps | — | 🔵 未测 |
| 实时模式延迟 | 100–200ms | ≤500ms | — | 🔵 未测 |
| 同步模式延迟 | 200–350ms | ≤600ms | — | 🔵 未测 |
| 单端音画偏差 | ≤20ms | ≤50ms | — | 🔵 未测 |
| 观众间偏差 | ≤30ms | ≤80ms | — | 🔵 未测 |
| 房间发现 | ≤2s | ≤5s | — | 🔵 未测 |
| 加入后首帧 | ≤1s | ≤3s | — | 🔵 未测 |
| 断网恢复 | ≤2s | ≤5s | — | 🔵 未测 |
| 同时观看 | 8 人 | 4 人 | — | 🔵 未测 |
| 连续稳定 | 4h | 2h | — | 🔵 未测 |

模拟器上观察到的是编码器协商参数与进程存活情况，不是上述任何一项性能指标。

## 12. 单元测试

当前工作副本本地执行 `./gradlew testDebugUnitTest`，**138 项唯一测试方法全部通过**。
alpha.2 时曾执行 `./gradlew test`（debug 与 release 两个变体），下表为当时清单；
旧的 `BrowserStreamServerTest`（2 项）已随房间级浏览器模式删除：

| 模块 | 测试类 | 项数 |
|---|---|---|
| `core:model` | `EmojiAvatarTest` | 14 |
| `core:network` | `LanAddressTest` | 5 |
| `media:transport` | `TransportTest` | 10 |
| `media:transport` | `FragmentedMp4MuxerTest` | 13 |
| `media:transport` | `AnnexBTest` | 6 |
| `sync:clock` | `ClockSyncTest` | 7 |
| `sync:audio` | `AudioClockTest` | 7 |
| `sync:video` | `VideoSchedulerTest` | 8 |
| `app` | `QrPayloadTest` | 6 |
| `media:encoder` | `AdaptiveQualityTest` | 8 |
| `media:encoder` | `BlackScreenHeuristicTest` | 5 |
| `media:transport` | `FragmentedMp4AvMuxerTest` | 16 |
| `media:transport` | `FragmentedMp4AudioMuxerTest` | 6 |
| `media:transport` | `FrameOrdererTest` | 9 |
| `core:network` | `LlmnrAnswerTest` | 8 |
| `media:source` | `TestPatternTest` | 6 |
| `core:diagnostics` | `DiagnosticsCollectorTest` | 4 |
| **合计（按 138 项复跑的工作副本）** | **17 个测试类** | **138** |

覆盖：四时间戳 offset/RTT、min-RTT 滤波、ppm 回归；分片/重组（乱序/丢片/重复/回绕/畸形包）；
fMP4（含音视频合流）初始化段与时序；Annex-B 起始码；音频时钟锚定；视频调度四决策；
IPv4/IPv6 地址格式化与网段粗判；二维码编解码（含密码不入码、拒绝外部 scheme）；
自适应画质升降档/冷却/多观看者；黑屏启发式窗口与阈值；乱序帧排序
（顺序零延迟、空洞等待与跳过、迟到关键帧、缓冲上界）；LLMNR 查询/应答报文
（ID 回显、类型过滤、带后缀名字不应答、畸形包）；测试图样合成音
（跨块相位连续、整秒滴声、幅度不削顶、440Hz 周期数）；诊断采集器
（分位数、计数器/瞬时值进导出报告、`reset()` 清空、窗口丢弃最旧样本）。

另有 **3 项 instrumented 测试**，均在 Android 14 AVD 上通过：
- `media:source` 的 `TestPatternPipelineTest`：在模拟器上真实启动编码器，把合成
  图样画进 InputSurface，断言 6 秒内至少 20 帧视频、10 块音频并包含配置帧与
  关键帧（3.7 秒）；
- `media:renderer` 的 `AudioPlayerTest`：音频写队列不阻塞调用方、不丢块，超限时
  丢最旧块（2 项）。

本地执行 `./gradlew :media:source:connectedDebugAndroidTest :media:renderer:connectedDebugAndroidTest`。

**未覆盖**：`room:server`、`room:client`、`room:discovery`、`media:capture`、
`media:decoder`、`ui`（依赖 Android framework、socket、MediaCodec，需 instrumented test 或真机）。

## 13. 构建结果

| 项 | 结果 |
|---|---|
| 命令 | `./gradlew :app:assembleDebug test`、`lintDebug`、`:app:assembleRelease`（**本地**执行） |
| 结果 | **BUILD SUCCESSFUL**；Lint **0 error / 33 warning** |
| 产物 | `app/build/outputs/apk/debug/app-debug.apk`（70,288,580 字节）<br>`app/build/outputs/apk/release/app-release.apk`（52,633,903 字节，已签名） |
| 大小 | debug 约 67 MB，含 CameraX / ZXing / 图标库；release 约 50 MB（未压缩资源） |
| SHA-256 前缀 | `b82cf603e01c9a0b…`（debug，alpha.2 构建）<br>`37fe71173181694f…`（release，alpha.2 构建） |
| 包名 | `com.jzh.locoview` |
| versionName | `0.1.0-alpha.2`（versionCode 2）；alpha.3 为 `0.1.0-alpha.3`（versionCode 3） |
| minSdk / targetSdk | 29 / 36 |
| 签名 | release 使用仓库外固定证书（`CN=LoCoView, OU=Release…`，证书 SHA-256 `b370f5dd5025ed8e…`）；`apksigner verify` 通过。密钥与口令存于 `~/.locoview/`，不入库 |

**alpha.3 构建结果**（2026-12-01，本地）：

| 项 | 结果 |
|---|---|
| 命令 | `./gradlew :app:assembleRelease :app:testDebugUnitTest lintDebug` |
| 结果 | BUILD SUCCESSFUL；120 项单测 0 失败 |
| release 产物 | `app-release.apk`，**7,240,475 字节**，已签名 |
| SHA-256 | `374731c034906857284a2da1ee4d9a1c5a91050254eeceaf5c6be3e349d84071` |
| 签名证书 | SHA-256 `b370f5dd5025ed8ec4f0c9e75fbb3ee733631f2d04cde096be1d851fc2d73526` |
| R8 | `isMinifyEnabled=true`、`isShrinkResources=true`；为规避原生崩溃加 `-dontoptimize` |

**alpha.4 构建结果**（域名简化 + LLMNR + 延迟修复之后，2026-12-01 本地）：

| 项 | 结果 |
|---|---|
| 命令 | `./gradlew testDebugUnitTest :app:lintDebug :app:assembleDebug`、`:app:assembleRelease` |
| 结果 | **BUILD SUCCESSFUL**；128 项单测 0 失败；Lint 0 error / 34 warning |
| release 产物 | `app-release.apk`，**7,256,859 字节**，`versionCode=4` / `versionName=0.1.0-alpha.4` |
| SHA-256 | `bf0bccbc3478a1f18cf9d0ee872c91edcc6b7343d1a46c15ddea8a7de156de74` |
| 签名 | 与 alpha.3 同一证书（SHA-256 `b370f5dd5025ed8e…`），`apksigner verify` 通过 |

**云端 CI 未在本轮重做后执行**；工作流文件保留，推送后需重新确认。

**真机接入（2026-12-01）**：先接入一台 Samsung SM-G9500，系统为 **Android 9（API 28）**，
低于 `minSdk 29`，安装返回 `INSTALL_FAILED_OLDER_SDK`；不为它下调 minSdk
（内部音频采集 `AudioPlaybackCapture` 从 API 29 起可用）。
随后换用 **OnePlus GM1911（Android 16 / API 36）**，`adb install` 成功，
验证结果见 §16。

## 14. 本轮重做修复的关键问题

| 问题 | 处理 |
|---|---|
| 房主无法批准/发起共享、共享者地址错误 | 补 `hostSelfStartSharing` / `respondShare` 路径，共享状态带 `sharerAddress` / `mediaPort` |
| 发现列表使用过期房间 | 广播与扫描按 revision/时间更新 |
| 非房主共享者的媒体票据被拒 | 每房间 `mediaToken` 随 `RoomState` 下发，`MediaHub` 按房间校验 |
| 音画同步"假调度"（WAIT/RENDER 都立即渲染） | `VideoDecoder` 支持 `renderAtProvider` + 本地呈现时间戳，按音频主时钟调度 |
| 解码器没有 CSD | 编码配置帧保存并下发，解码器重建 |
| 编码器配置在模拟器崩溃 | 移除 `KEY_MAX_INPUT_SIZE=0`，CBR 仅在支持时设置，增加最小参数回退 |
| 诊断导出 `Permission Denial` | 分享 Intent 增加 `ClipData` URI 授权 |
| 整体 UI 推翻重做 | 新主题、组件与六个页面；深浅色、状态栏、安全区、空状态全部重做 |
| IPv4 发现实际不可用 | `DatagramSocket(null).apply { bind(InetSocketAddress(port)) }` 里 `port` 被解析成 socket 自身端口（-1），改为局部变量后正常绑定 47810 |
| DRM 检测导致投屏被杀 | 试图为检测建第二个 VirtualDisplay，Android 14 直接停止 MediaProjection；改为编码帧大小启发式，不再多建显示 |
| 浏览器播放黑屏 | 页面硬编码 `avc1.42E01F`，实际 `avcC` 为 `42C02A`；改为从 init 段读取 profile/compat/level 生成 codec 字符串 |
| 浏览器流 0 字节 | `acceptLoop` 的 `finally` 无条件关闭已登记的流 socket；改为仅关闭未登记连接 |
| 浏览器模式入口缺失 | 邀请页新增开关、地址与复制；仅在共享时可用，关闭即停服务 |

## 15. 结论

**第一阶段的可运行原型已经完成**：应用能在模拟器与 OnePlus 真机上安装运行、
创建/加入房间、启动屏幕与内部音频采集、显示真实编码参数、导出诊断报告；
浏览器观看在真机 + 真实 Wi-Fi + PC 浏览器上跑通。UI 已按新设计重做。

**仍未完成、且不得声称已完成的**：

1. **第二台 Android 设备上的观看链路未跑通**：接收端解码、音频输出、音画同步、
   观众间同步都没有在第二台手机上看到画面。真机 ↔ 模拟器的媒体订阅被模拟器 NAT
   挡住（见 §16.5 与 KNOWN_ISSUES K-MEDIA-13），不是应用内已验证的失败，也不是成功。
2. **没有端到端性能数据**：所有延迟与同步数字仍是设计目标；真机只测到编码侧。
   动态画质也只在单测里验证过决策，未触发真实升降档。
3. **扫码加入未验证**（模拟器无相机，真机未走到扫码）；mDNS / IPv6 发现只在
   模拟器 ↔ 真机之间成功发现过一次，稳定性未测。
4. **浏览器门户是实验性**：真机 + PC Edge 能找房间、加入、出画面，
   但没有音频，延迟、长时间稳定性与浏览器兼容矩阵未测。
5. **DRM 黑屏只是启发式提示**：依据编码帧大小，可能误报或漏报；绝不绕过内容保护。
6. **i18n 未接线**：界面文案直接写在 Compose 中，默认只有简体中文。

下一步仍是准备**两台同网段真机**（最好再有一台低端机），按 `docs/TEST_PLAN.md`
跑端到端链路与性能矩阵。

## 16. 真机验证记录（2026-12-01，alpha.2）

### 16.1 设备与环境

| 项 | 值 |
|---|---|
| 设备 | OnePlus GM1911（OnePlus 7 Pro） |
| 系统 | Android 16，API 36 |
| 屏幕 | 1440×3120，dpi 560 |
| 网络 | Wi-Fi `192.168.31.60`（与 PC 同网段） |
| 安装 | `adb install app-debug.apk` 成功，包名 `com.jzh.locoview` |
| 观看端 | Windows PC，Microsoft Edge（headless + CDP 检查 `<video>` 状态） |
| 对端 | Android 模拟器 Pixel 6 API 34（另有 PC 浏览器） |

### 16.2 已验证

- 浅色主题首页、房间页、邀请面板、设置页在 1440×3120 / 560dpi 下正常渲染，
  状态栏与安全区无重叠；截图见 `docs/images/real-device-home.png`、
  `real-device-room.png`、`real-device-invite-browser.png`。
- 通知权限、麦克风权限、MediaProjection「整个屏幕」授权流程正常；
  Android 16 的屏幕共享隐私指示器出现，证明是真实采集。
- `ScreenShareService` 以前台服务运行，`dumpsys activity services` 中
  `foregroundId=1001`、`types=0x20`（`mediaProjection`）。
- 真实编码：
  - `AUTO` 偏好下协商为 **H.265 / 1920×1080 / 60 FPS**；
  - 浏览器模式（强制 H.264）下为 **H.264 / 1920×1080 / 44 FPS**；
  - 编码器计数到 75,465 帧，`MediaCodec` 输出真实 `video/avc` / `video/hevc` 数据。
- 浏览器观看（同网段 PC Edge）：
  - `GET /stream/init.mp4` → 200，649 字节，含 `avcC`；
  - `GET /stream/live.mp4?t=<token>` → 持续输出，6 秒约 2.53MB；
  - `<video>`：`readyState=4`、`videoWidth×videoHeight=1920×1080`、
    `currentTime` 持续前进、`error=null`；页面显示房间名与共享者信息；
  - 错误令牌 → 403；
  - `GET /api/room` 返回真实房间数据。
- 房间控制链路：模拟器与真机互相加入，双方成员列表一致（2/8），
  聊天与共享状态可下发；重启后按 IP:端口手动加入稳定。

### 16.3 本轮真机测试发现并修复的问题

| 问题 | 根因 | 修复 |
|---|---|---|
| 打开浏览器模式后初始化返回 503 | 共享已是 H.265，而 fMP4/MSE 只打包 H.264 | 共享前请求浏览器模式 → 自动改用 H.264；共享中再开 → 明确提示需重新开始共享；桥接层对 HEVC 配置帧只记一次警告 |
| 加入房间后成员列表只有自己、日志报「帧过大: 1635017074」 | 加入阶段与读循环各自 `buffered()`，加入阶段的读前缓冲被丢弃，读循环从帧中间开始 | 两个阶段共用同一个 `BufferedInputStream`（`RoomClient.input`） |
| 点「观看」必定失败/崩溃 | `MediaSubscriber.subscribe()` 在主线程做 UDP 收发，抛 `NetworkOnMainThreadException` | `SessionViewModel.startWatching()` 把 `MediaSession.start()` 放到 `Dispatchers.IO` |
| 订阅异步启动时 Surface 已就绪，解码器没初始化 | `MediaSession.start()` 末尾没有补初始化 | Surface 已存在时在 `start()` 末尾调用 `initDecoder()` |

### 16.4 未验证 / 受限

- **第二台 Android 设备的解码与音频输出**：没有第二台 Android 手机，
  模拟器作为观看端时媒体订阅超时（原因见 16.5），因此不能声称端到端播放通过。
- 音画同步、观众间同步、动态画质实际升降档、扫码加入、DRM 黑屏提示的真机表现均未验证。
- 浏览器模式**无音频**；延迟与长时间稳定性未测。
- H.265 浏览器模式不支持，这是设计限制而非缺陷。

### 16.5 测试环境限制：模拟器收不到局域网 UDP 回包

真机作为共享者时，模拟器发出的 LCVS 订阅包能到达真机（真机日志可见订阅，
并向订阅源地址发送了约 390KB / 349 个媒体包），但模拟器始终收不到 ACK 与媒体包。
用 Windows 上的 UDP 中继与 `iptables` DNAT 均未打通（模拟器 slirp 不回送入站 UDP）。
这是 **Windows 上 Android 模拟器的 NAT 限制**，不是应用逻辑的验证结论：
应用侧已在真机上确认订阅包格式、源端口与发送行为正确。
`KNOWN_ISSUES.md` 中记为 K-MEDIA-13。

## 17. alpha.3 增量验收（2026-12-01）

### 17.1 浏览器观看改为应用级门户

| 项 | 实现 | 验证 | 状态 |
|---|---|---|---|
| 应用级开关 | 设置页「允许浏览器观看」，启动 `WebPortalServer`（默认 45763，占用时随机端口） | 真机设置页显示 `http://192.168.31.60:45763/` | ✅ 真机 |
| 全网房间列表 | 门户持续运行 `RoomScanner`；`/api/rooms` 合并扫描结果与本机当前房间 | 真机房间 + PC 伪造 `LCVD` 房间同时出现 | ✅ 真机 + 伪造节点 |
| 加入观看 | 每个浏览器会话建立独立 `RoomClient` + `MediaSubscriber` + 原始样本视频/音频编码器 + `FragmentedMp4AvMuxer` | PC Edge 加入后 App 成员列表出现观众；`readyState=4`、1920×1080、播放时间前进 | ✅ 真机画面 |
| 浏览器声音 | 门户把共享者 PCM 转 AAC，与 H.264 合流进同一个 fMP4；页面只挂一条 SourceBuffer、只用 `<video>` | 模拟器 + PC Edge：`addSourceBuffer` 仅 1 次、`webkitAudioDecodedByteCount=141075`、`muted=false`、页面无 `<audio>`；服务端 `segments≈200`、`droppedOld=0` | 🟡 模拟器 + PC Edge（真机合流待复测） |
| 局域网域名 | 门户发布 mDNS `A` 记录（当时主机名 `locoview-xxxxxx.local`；现已固定为 `locoview.local` 并增加 LLMNR，见 §18） | 真机日志发布成功；PC 查询到 `A 192.168.31.60` | 🟡 名字已简化，Windows 走 LLMNR |
| 只读观众 | 页面与服务端均无共享入口 | 代码审阅 | ✅ |
| 聊天 / 资料 / 弹幕 | `/api/chat`、`/api/profile`、页面弹幕模式与透明度 | 中文留言与「电脑观众」昵称在 App 侧同步 | ✅ 真机 |
| 播放器 | 标准 `<video controls muted playsinline>`；全屏 + 横屏锁定；画中画 | `requestFullscreen` / `requestPictureInPicture` 接口存在；实际横竖屏/PiP 交互未逐项截图 | 🟡 部分验证 |
| 会话治理 | HttpOnly `lv_sid`；30s 闲置回收；最多 8 会话；`pagehide` beacon 离开 | 关闭页面后会话与媒体订阅回收 | ✅ 真机 |

### 17.2 alpha.3 修复

| 问题 | 根因 | 修复 |
|---|---|---|
| 开热点时显示 `127.0.0.1` | 热点/AP 接口未纳入候选，失败后回退回环地址 | 补全接口判定；无地址时返回空串，由 UI 提示 |
| 浏览器「无法订阅媒体流」 | 订阅 ACK 固定 10 字节，校验条件要求 ≥11 | 改为 ≥6 并校验 magic/type |
| 共享者出现幽灵观众 | 订阅失败只关 socket，不发 UNSUBSCRIBE | 失败路径先发 UNSUBSCRIBE 再关闭 |
| 停止共享时偶发原生崩溃 | 订阅与接收共用 socket，停止阶段重复 close fd | 接收端只关闭自己创建的 socket；订阅发送/关闭加互斥 |
| 媒体每秒重建 | `startMedia` 先 `stopMedia` 清空 `sharingKey`，随后读到空 key | 停止后重新计算 key |
| init 段每秒重发 | 重复 SPS/PPS 触发 muxer 重建 | 配置未变化时复用 |
| 改头像重置昵称输入 | 身份渲染覆盖输入框 | 拆分选择同步与文本赋值 |
| 长连接导致门户不可达 | 按 IP 连接数上限误伤长流 | 移除按 IP 上限，改为会话闲置回收 |
| 浏览器音频帧全部丢弃 | 视频用 CLOCK_BOOTTIME，`AudioRecord` 用 CLOCK_MONOTONIC，差约 27 小时 | `InternalAudioCapture` 把音频时间戳换算到 BOOTTIME |
| 浏览器只请求 init、不出画面 | `startPlayer` 入口就置 `S.started`，拿到 init 段后误判为已启动直接返回 | 增加独立 `starting` 状态，成功后置 `started` |

### 17.3 release R8 与原生崩溃（未完全解决）

- 开启 R8 优化（4,565,638 字节）时，浏览器关闭页面触发 `/api/leave` 后，
  进程在 `locoview-portal` 线程出现 SIGSEGV（可复现，无 tombstone）。
- 已加入 socket 互斥仍未消除；debug 构建连续 5 次关闭页面稳定。
- 当前发布版使用 `-dontoptimize`（7,240,475 字节），连续 3 次关闭页面稳定；
  仍保留裁剪与资源压缩。
- **根因尚未定位**，不能声称该崩溃已修复；只是当前构建未复现。

### 17.4 alpha.3 未验证

- 浏览器首帧/持续延迟、>30 分钟稳定性、Safari / Firefox / 移动浏览器；
- 两台真实 Android 手机同时开房间、由一个门户跨节点加入；
- 真机开热点（AP）后的实际地址与跨设备访问；
- 浏览器横屏全屏与画中画的真实交互（仅确认 API 存在）；
- 真机上的音视频合流播放（本轮真机离线，合流只在模拟器 + PC Edge 验证）；
- H.265 不支持（设计限制）；源 App 禁止采集或无 AAC 编码器时自动降级纯视频。

### 17.5 去中心化架构结论

浏览器门户不是中心服务器：每台 App 都可以独立开启门户，门户只代理
**单个浏览器会话**的加入与订阅；房间列表来自各 App 原有的广播发现，
因此在任意节点打开门户都能看到全网房间。浏览器除不能共享外，
在房间内与 App 观众等价。浏览器入口可用 `IP:45763`，门户同时发布
`locoview.local`（mDNS）与 `locoview`（LLMNR）两个名字；macOS / iOS / 多数
Linux 用前者，Windows 用后者，Android 浏览器两者都不解析、只能用 IP。
详见 `docs/BROWSER_MODE.md` §2 与本文 §18。

## 18. 局域网域名简化与 LLMNR（alpha.4，2026-12-01）

### 18.1 改动

| 项 | 之前 | 现在 |
|---|---|---|
| mDNS 名 | `locoview-<短ID>.local`（每次安装不同） | `locoview.local`；启动时探测到重名才退化为 `locoview-<短ID>.local` |
| Windows 入口 | 无（文档要求用 IP 或改 hosts） | `http://locoview:45763/`，App 内置 LLMNR 响应器（UDP 5355） |
| Android 浏览器 | 文档曾写「通常可解析 `.local`」 | 明确不支持：Android 解析器既不做 mDNS 也不做 LLMNR，只能用 IP |
| `locoview.com` | — | 2007 年已被第三方注册（现挂 Afternic 出售），`.com` 只能走 DNS，mDNS/LLMNR 都无法接管；App 不声称支持 |

设置页同时显示「局域网域名」（`locoview.local`）与「Windows 地址」
（`locoview`），IP 始终保留为兜底。

### 18.2 验证

**已做**：
- `LlmnrAnswer`（`core:network`）报文级单测 8 项：ID 回显、大小写不敏感、
  `ANY` 应答、`AAAA`/别的名字/带后缀名字不应答、响应报文不再应答、畸形包不崩；
- 在本机 Windows 11 上跑一个 Node 版 LLMNR 响应器，观测到系统确实为单段名字
  发出 LLMNR 查询（`A` 与 `AAAA`，源端口为临时端口），应答后
  `ping locoview` 解析成功；`nslookup locoview` 返回 NXDOMAIN
  （`nslookup` 只查单播 DNS，属预期，不代表 LLMNR 失败）；
- 全量 JVM 单测与 `:app:lintDebug`、`:app:assembleDebug` 本地复跑通过
  （数量见 §12、§13）。

**未验证（不得当作已通过）**：
- **App 自身**在真机上对 mDNS / LLMNR 查询的应答：测试机 `192.168.31.60`
  本轮离线，模拟器的 NAT 不转发多播，无法在本地完成；
- Windows Edge 实际用 `http://locoview:45763/` 打开门户的端到端流程；
- 两台手机同时开门户时的撞名行为（mDNS 会退化；LLMNR 无协商，取先应答者）。

## 19. 测试图样共享（alpha.5，诊断）

### 19.1 它做什么

房间页新增「用测试图样共享（诊断）」：不申请投屏授权、不采集屏幕，
`ScreenSharePipeline.startTestPattern()` 直接把合成图样画进编码器
InputSurface，并用 `TestPattern` 合成 440Hz 底噪 + 每秒 80ms 的「滴」声。
编码、UDP、解码、渲染、浏览器门户与真实共享走同一段代码，只有「采集」
被换掉。目的是做对照：**图样流畅 → 卡顿来自采集；图样仍卡 → 来自编码/
传输/解码/渲染**。它不是绕过内容保护，也不产生真实屏幕内容，共享提示条
会明确标注「当前共享的是测试图样」。

### 19.2 在模拟器上已验证

- **instrumented 测试**（`TestPatternPipelineTest`，Android 14 AVD）通过：
  启动 720p30 后 3.7 秒内收到 ≥20 帧视频与 ≥10 块音频，且包含配置帧与
  关键帧；证明「Canvas 画 encoder InputSurface」这条路在真实编码器上可用。
- 本地 `./gradlew testDebugUnitTest :app:lintDebug :app:assembleDebug`
  通过：**134 项单测 / 0 失败**，Lint 0 error / 35 warning。
- **UI 路径**：房间里点按钮后日志为
  `测试图样已启动 1920x1080@49（未采集屏幕）`、`测试音已启动 48000Hz x2`；
  局域网广播里的房间摘要为 `sharing.active=true`、`hasAudio=true`、
  `codecMime=video/avc`、`captureFps=49`；23 秒后关闭房间，
  日志 `屏幕共享管线已停止`，无异常。
- 测试期间模拟器被另一个项目的前台任务反复抢占（`monkey` 启动了别的 App），
  因此**没有**完成浏览器 MSE 播放测试图样的验证。

### 19.3 构建与发布（alpha.5）

| 项 | 结果 |
|---|---|
| release 产物 | `app-release.apk`，**7,273,243 字节**，`versionCode=5` / `versionName=0.1.0-alpha.5` |
| SHA-256 | `9385240d968fb349bae41bd7c90c0b26d2bb774095c46d33a078843824cc5046` |
| 签名 | 与 alpha.4 同一证书（SHA-256 `b370f5dd5025ed8e…`），`apksigner verify` 通过 |

### 19.4 未验证

- 浏览器门户播放测试图样（单条 SourceBuffer、帧号是否连续）；
- 第二台 Android 设备接收测试图样；
- 真机上 1080p60 时 Canvas 绘制的开销（模拟器协商为 49fps）；
- 真实采集与测试图样的同机对照结论——需要在用户的设备上各跑一次。

## 20. 分段诊断指标（alpha.6，诊断）

### 20.1 为什么改

用户在 OPPO PKJ110 上用 alpha.5 的测试图样复现了卡顿（"用测试片段也一样会卡顿"），
这排除了屏幕采集，把范围收窄到编码 / 传输 / 解码 / 渲染调度。但 alpha.5 导出的
报告不足以定位：`render.fps` 是每解码一帧写死的 `1.0`（min=p50=max=1），
`count.droppedFrames=91` 与 `count.videoFramesSent=1545` 又因为计数器从不重置而
跨会话累积（报告里角色是"观众"，却带着发送端计数）。仅凭这份数据无法判断
91 帧是在解码侧被打断还是在渲染调度里被丢弃。

### 20.2 改了什么

- **每秒采样代替逐帧写常量**（观看端）：`render.fps`（每秒解码输出帧数）、
  `recv.fps`（每秒收齐的完整视频帧）、`recv.bitrateBps`、`sched.dropFps`
  （调度器每秒判定丢弃）、`audio.bufferMs`。
- **补上此前只存在内存里的指标**：`sync.e2eLatencyMs`（采集时刻 → 本机收到，
  误差约时钟 RTT/2）、`sync.avSkewMs`（每帧带符号的音画偏差）、
  `sched.waitMs`（视频提前时要求等待的毫秒）。
- **新增计数器**：`count.videoFramesDecoded`、`count.recvIncomplete`
  （重组器因分片缺失丢弃的整帧）、`count.resyncs`。
- **共享端每秒采样**：`encode.fps`、`send.queue`（各观看者发送队列最大深度）、
  `send.bitrateBps`、`count.sendDropped`。
- **计数器按会话重置**：开始观看（`MediaSession.start`）与开始共享
  （`RoomController.startSharingInternal`）时调用 `DiagnosticsCollector.reset()`。
- 判读表写进 `docs/SYNC_ENGINE.md` §6；新增 `DiagnosticsCollectorTest`（4 项）
  覆盖分位数、导出文本内容、`reset()` 与窗口淘汰。

### 20.3 本地验证

- `./gradlew testDebugUnitTest :app:lintDebug :app:assembleDebug` 通过：
  **138 项单测 / 0 失败（17 个测试类）**，Lint **0 error / 35 warning**，
  debug 包构建成功。
- 新增 `DiagnosticsCollectorTest` 4 项（分位数、导出内容含计数器与瞬时值、
  `reset()` 清空、窗口丢弃最旧样本）。
- **未做**：真实设备上的一轮采样——本版本就是为此交给用户复测。

### 20.4 构建与发布（alpha.6）

| 项 | 结果 |
|---|---|
| release 产物 | `app-release.apk`，**7,273,243 字节**，`versionCode=6` / `versionName=0.1.0-alpha.6` |
| SHA-256 | `bbd8462b5a8d2f7033e1d0806531d0af2b15c71609f81c8bf7351843ffb8c3b3` |
| 签名 | 与 alpha.5 同一证书（SHA-256 `b370f5dd5025ed8e…`），`apksigner verify --print-certs` 通过 |
| 备注 | 体积与 alpha.5 恰好相同属实（本轮只改诊断采样，未增删资源）；SHA-256 不同，可覆盖安装 |

### 20.5 未验证

- **真实设备上的分段数据**——这正是 alpha.6 的目的，需要用户在共享端与观看端
  各导出一份报告；
- 判读表里的阈值（`send.queue` > 6、`render.fps` 明显低于 `recv.fps` 等）
  是先验经验，尚未用一次真实卡顿报告校准。

## 21. 音频写线程解耦（alpha.7，修复）

### 21.1 证据链

用户 alpha.6 实测（OPPO PKJ110，1080p60）：**测试图样流畅**；**屏幕采集仍卡顿**
（声音流畅，主观"像帧率低"），**声音偶尔爆音**。共享端诊断报告：

| 指标 | 值 | 结论 |
|---|---|---|
| `encode.fps` | 58.94 / 60 / 60.94（min/p50/p95，23 个样本） | 编码器稳定 60fps |
| `send.queue` | 24 个样本全为 0 | 发送队列无积压 |
| `send.bitrateBps` | p50 9.07 Mbps，max 10.12 Mbps | 发送端持续出流 |
| `count.keyframeRequests` | 7（约 23 秒内） | 观看端参考链反复断裂 / 关键帧反复请求 |

发送端没有瓶颈，问题只能出在接收、解码或调度。代码审查发现接收侧有一个
明确的阻塞点：`AudioPlayer.write()` 在 **UDP 接收线程**上直接调用阻塞的
`AudioTrack.write`，而 `InternalAudioCapture` 每次最多读 4096 帧
（48kHz ≈ 85ms）。屏幕采集的音频块大、到达不均匀，一次写入就把接收线程
占住数十毫秒，期间到达的视频包滞留在 socket 缓冲里，处理时已晚于音频，
被 `VideoScheduler` 当作过期帧丢弃。测试图样的合成音固定 20ms 一块，
所以同一台设备上看图样不明显。

### 21.2 改动

- `AudioPlayer`：`write()` 改为**入队即返回**；独立线程 `locoview-audio-out`
  做阻塞写入并更新 `AudioClock` 锚点。队列上限 0.5 秒，超出丢最旧的整块并计数；
  写线程使用 `THREAD_PRIORITY_AUDIO`，降低被系统调度挤开造成的欠载。
- `InternalAudioCapture`：单次读取从固定 4096 帧改为 `Config.bufferFrames`
  （默认 1024 帧，约 21ms）。
- 诊断：新增 `count.underruns`（AudioTrack 欠载，爆音的直接证据）、
  `count.audioDropped`（音频队列溢出丢帧）、`count.streamBroken`
  （参考链断裂，与关键帧请求分开计数）。
- 新增 2 项 instrumented 测试 `AudioPlayerTest`。

### 21.3 验证

- `./gradlew testDebugUnitTest :app:lintDebug :app:assembleDebug`：
  **138 项单测 / 0 失败（17 个测试类）**，Lint **0 error / 35 warning**。
- `./gradlew :media:renderer:connectedDebugAndroidTest`（Android 14 AVD）：
  `AudioPlayerTest` **2 项通过**（57 秒，含重新编译与安装）——
  1.2 秒墙钟内突发写入 1.6 秒音频，入队耗时不随音频时长增长且不丢块；
  持续超量写入时丢最旧块并计数。
- 真机未验证。

### 21.4 构建（alpha.7）

| 项 | 结果 |
|---|---|
| release 产物 | `app-release.apk`，7,273,243 字节，`versionCode=7` / `versionName=0.1.0-alpha.7` |
| SHA-256 | `9a23e12d593c054cfbd96c8155b614123e7ef9151fe2d904c51b8fd318c7532f` |
| 签名 | 与 alpha.6 同一证书（SHA-256 `b370f5dd5025ed8e…`），`apksigner verify` 通过 |
| 内容核对 | 解包 `classes.dex` 后能搜到 `locoview-audio-out`、`count.audioDropped`、`count.streamBroken`，确认打进去的是本版代码 |

### 21.5 未验证

- 真机上是否消除"采集卡顿、声音流畅"与爆音——需要用户在两台设备上复测；
- 若仍卡顿，下一层怀疑对象是 Wi-Fi 丢包导致的 IDR 反复请求（`count.streamBroken`
  与观看端 `count.recvIncomplete` 可区分），而不是接收线程阻塞。

## 22. 接收端 PCM 录音（alpha.8，诊断工具；alpha.10 已移除）

> 本节是 alpha.8 的历史记录。该调试开关、WAV 落盘与 `PcmWavRecorder`
> 已在 alpha.10 随「播放测试视频 / 录音」一并移除，当前版本不再提供。

### 22.1 目的

用户反馈 alpha.7 仍有"偶尔爆音"。诊断计数器（`count.underruns`、
`count.audioDropped`）只能说明 AudioTrack 是否欠载，无法区分爆音来自
**网络丢包/重组**还是**播放链路**。新增调试开关把收到的 PCM（送入 AudioTrack
之前）原样写成 WAV，交给 Audacity 等工具看波形/频谱。

### 22.2 改动

- `core/diagnostics/PcmWavRecorder`：16-bit PCM → 标准 RIFF/WAV；自带队列
  （约 2 秒）与写线程 `locoview-wav-rec`，不阻塞网络/播放线程；WAV 头每秒
  回填长度（进程被杀仍可播放，最多丢最后 1 秒）；默认 5 分钟上限
  （48kHz 立体声约 57.6MB）；队列溢出、超限与停止后的写入都计入
  `count.wavDroppedBytes`。
- `MediaSession.handleAudioFrame`：在 `AudioPlayer.write` **之前**取样；
  观看中打开开关立即生效；`stop()` 时收尾并回填最终长度。
- 设置 → 播放与同步：新增「录制接收音频（调试）」开关与「分享最近的接收录音」。
  文件位于应用专属目录 `Android/data/com.jzh.locoview/files/recordings/`
  （无需存储权限，卸载即清除），也可 `adb pull`。
- 诊断新增 `wav.bytes`（已写入字节数）与 `count.wavDroppedBytes`。

### 22.3 验证

- `./gradlew testDebugUnitTest :app:lintDebug :app:assembleDebug`：
  **142 项单测 / 0 失败（18 个测试类）**，Lint **0 error / 35 warning**。
  新增 4 项 `PcmWavRecorderTest`：RIFF 头逐字段校验、样本原样落盘、
  达到时长上限后拒收、停止后拒收。
- Android 14 模拟器（debug 包做交互冒烟，release 包做启动冒烟）：
  - 设置页正确显示两个新行；开关点击后状态变化，`am force-stop` 后重启应用
    仍保持开启（DataStore 持久化）；
  - 无录音时点「分享最近的接收录音」出现提示；放入一个测试 WAV 后，
    系统分享面板能收到 `audio/wav` 文件（FileProvider `external-files-path`
    映射正确）；
  - 测试文件已删除、开关已恢复关闭；
  - 与 §22.4 同一 release 产物：安装、启动成功，设置页两个新行正常显示，
    进程无崩溃/异常日志。

### 22.4 构建（alpha.8）

| 项 | 结果 |
|---|---|
| release 产物 | `app-release.apk`，7,289,719 字节，`versionCode=8` / `versionName=0.1.0-alpha.8` |
| SHA-256 | `f12ae185d253d1590d6952c9fb94a3b1d64cf9d73f868de98b54166c449ec762` |
| 签名 | 与 alpha.7 同一证书（SHA-256 `b370f5dd5025ed8e…`），`apksigner verify` 通过 |
| 内容核对 | 解包 `classes.dex` 后能搜到 `locoview-wav-rec`、`wav.bytes`、`count.wavDroppedBytes`、`record_received_audio`，确认打进去的是本版代码 |

### 22.5 未验证

- 真实共享会话中的录音内容：模拟器无法同时扮演共享端与观看端；
- 用 Audacity 分析真实爆音来源（需要用户两台真机复测并回传 WAV）；
- 5 分钟上限仅由单测以 10ms 上限等价覆盖，未跑满真实时长。

## 23. 浏览器网页端卡顿修复与系统缺陷修复（alpha.9）

### 23.1 背景

用户实测「网页端看手机分享录屏视频依然卡」，按现象与代码路径整理为
issue #1（阻塞式推流写卡住 UDP 收包、无 ABR、MSE 追帧策略、fMP4 分段与
缓冲裁剪）。修复分支 `fix/system-wide-bugs` 包含 5 个 commit、
55 个文件（+3179 / −784），覆盖 issue #1 与一批房间/同步/媒体缺陷。
本版以 fast-forward 合入 `main`（`7efddee`）后构建发布。

### 23.2 改动

- **浏览器推流**：每流独立有界队列（24 段）+ 写线程，慢浏览器不再阻塞 UDP
  接收线程；AAC 编码移到独立线程 `locoview-web-aac`；队列溢出按完整 fMP4
  段丢最旧；区分 `onNeedKeyFrame` 与 `onVideoStreamBroken`，普通丢帧不再
  拆掉完好的参考链。
- **多观看者**：`MediaSender` 为每个观看者独立持有 video/audio Fragmenter，
  修复并发发送时 frameId/seq 串号与 `FrameOrderer` 空洞；音频队列溢出不再
  误触发视频 IDR。
- **fMP4 时间轴**：音频 `mdhd` 改用采样率作 timescale、每帧严格 1024 ticks；
  视频用 1 帧前瞻拼接 VFR 时间轴；音视频各自独立切段窗口，消除段间空洞/
  重叠与跨轨时差击穿 100ms 窗口。
- **MSE 播放器**：按 `moof`+`mdat` 重组完整段后再 append、按完整段丢弃；
  裁剪至少保留播放头前 5 秒；`QuotaExceededError` 先裁剪再重试；中度落后
  用 `playbackRate=1.08` 平滑追帧；新增 `window.__lvStats` 诊断。
- 另修 `StreamClient.close` 死锁、origin 前迟到音频漂移、High Profile
  avcC、MSE flush 卡死、门户开启时 H.264 配置未传入管线的死代码，以及
  主线程网络 IO、鉴权绕过/冒充房主/重连自踢、`leave` 非局部 return、丢 P 帧
  不补 IDR、ABR 单位错配、迟到 IDR 缺口、音频时钟时基错配、A/V 锚点语义、
  `VideoDecoder` 崩溃/泄漏、诊断刷新线程安全、幽灵观众、NSD 并发解析/BYE
  复活、门户多标签会话、重开共享冻帧、扫码 Y 平面与相机泄漏等。

### 23.3 验证

- `./gradlew testDebugUnitTest :app:lintDebug :app:assembleDebug`：
  **169 项单测 / 0 失败（23 个测试类）**，Lint **0 error / 35 warning**。
  alpha.8 为 142 项 / 18 个测试类，本版新增 27 项；新增 `MediaSenderTest`、
  `WebStreamClientTest`、`InternalAudioCaptureTest`、`RoomProtocolTest`、
  `JsonExtTest` 等测试类，并扩充 fMP4 合流、`AudioClock`、`ClockSync`、
  `FrameOrderer`、`AdaptiveQuality` 用例。
- release 构建与 APK 核对见 §23.4。
- Android 14 模拟器（release 包）：`adb install -r` 成功，启动后首页正常渲染，
  `logcat -b crash` 无输出。真机不在线，本版未做真机安装冒烟。

### 23.4 构建（alpha.9）

| 项 | 结果 |
|---|---|
| release 产物 | `app-release.apk`，7,322,491 字节，`versionCode=9` / `versionName=0.1.0-alpha.9` |
| SHA-256 | `2b4c97996578cafb706ab5edae5d4fcf99064b01351c7e142cf41555910a920c` |
| 签名 | 与 alpha.8 同一证书（SHA-256 `b370f5dd5025ed8e…`），`apksigner verify` 通过 |
| 内容核对 | 解包 `classes.dex` 后能搜到 `locoview-web-aac`（AAC 线程名）与 `__lvStats`（MSE 诊断脚本），确认打进去的是本版代码 |

### 23.5 未验证

- 浏览器网页端卡顿是否消除——需按 issue #1 的方法用真机 + PC 浏览器复测，
  并观察 `window.__lvStats`（缓冲、追帧、丢段）；
- 多观看者并发、长时间稳定性、真机音视频合流同步；
- 本版房间/同步/媒体修复多数只有单测，未重新做双机联调。

## 24. alpha.10 开发构建：界面、返回层级、悬浮窗与横竖屏验证（模拟器）

### 24.1 设备与构建

- Android 14 模拟器 `emulator-5554`（`sdk_gphone64_x86_64`，1080×2400，420dpi）；
  本轮无真机在线，所有结论仅代表模拟器 + PC Edge（headless，1280×900）。
- 界面/门户/旋转的功能验证使用 debug 构建，门户开启后通过
  `adb forward tcp:45763 tcp:45763` 用 headless Edge 的 CDP 驱动；
  release 构建另做安装、启动与门户 HTTP 冒烟，见 §24.5。

### 24.2 已验证

- **首页**：身份区移到品牌行下方并水平居中，长昵称在 240dp 限宽内省略；
  房间页不再出现「用测试图样共享（诊断）」入口。
- **设置**：新增「共享时显示聊天悬浮窗」开关；授予系统「显示在其他应用上层」
  权限后，共享期间悬浮窗显示在 App 与桌面之上，浏览器聊天同步为最近 3 条；
  停止共享或关闭开关后移除。
- **返回层级**：房间页返回先弹离开确认，离开/关房后回首页；观看页返回房间；
  设置、诊断、扫码返回上一级。加入他人房间时返回不再直接退回桌面。
- **浏览器门户**：首页房间列表每 3 秒自动刷新，无需手动点刷新；加入后为
  「上方播放器 + 下方聊天」单列布局；适应 / 填充 / 拉伸、100%–200% 缩放、
  只放大播放器的全屏均实测生效（`object-fit` 与 `transform` 实际变化，
  `fullscreenElement` 为播放器卡片）；开播后等待遮罩自动收起；聊天双向同步。
  画中画按钮在 headless 中可见，但点击激活会让 headless Edge 的 CDP 无响应，
  未完成激活验证。
- **横竖屏切换（固定 1080P）**：竖屏开播 1080×1920 → 横屏 1920×1080 →
  再切回竖屏 1080×1920，Android 14 上 MediaProjection 授权未丢失
  （VirtualDisplay 原地 `resize` + 换 Surface）；浏览器 `<video>` 的
  `videoWidth/videoHeight` 随门户广播同步变化，旋转前后播放均持续推进，
  横屏画面不再被塞进竖屏画布。
- **横竖屏切换（原画）**：用户反馈的实际档位也单独验证。模拟器编码器能力
  上限内协商为 920×2048@53，横屏后原地重配为 2048×920，再切回 920×2048；
  三次重配均未丢失 MediaProjection，日志见 `VirtualDisplay 已重配`。

### 24.3 单测与 Lint

- `./gradlew testDebugUnitTest :app:lintDebug`：
  **167 项单测 / 23 个测试类 / 0 失败**；Lint **0 error / 38 warning**。
  alpha.9 的 169 项包含已删除的 `PcmWavRecorderTest`（4 项）；本版新增
  `RotationSizingTest`（2 项），净数为 167。

### 24.4 未验证

- 真机旋转、各家 ROM 的悬浮窗权限与后台限制；
- 浏览器声音延迟、音画同步与长时间稳定性；
- headless 自动化里由脚本触发的「加入」不算用户手势，带声自动播放会被浏览器
  拦截；用真实鼠标事件点击后播放正常。真实用户点击加入本身即构成手势。

### 24.5 release 构建（alpha.10）

| 项 | 结果 |
|---|---|
| release 产物 | `app-release.apk`，7,322,519 字节，`versionCode=10` / `versionName=0.1.0-alpha.10` |
| SHA-256 | `1f3860b88636c369155b89026c85794164459bdcaee03727a5df52ecda2af4dd` |
| 签名 | 与 alpha.9 同一证书（SHA-256 `b370f5dd5025ed8e…`），`apksigner verify` 通过 |
| 内容核对 | 解包 `classes.dex` 后能搜到「VirtualDisplay 已重配」「共享时显示聊天悬浮窗」「聊天 · 浏览器观众」「屏幕旋转，采集已重配为」，确认打进去的是本版代码 |
| debug 产物 | `app-debug.apk`，70,600,012 字节，SHA-256 `52c61661aac1ec654e810fb5ea80ea3c3e95b9ac7b2e19a1442ed36c7010bf62`；发布时重命名为 `LoCoView-v0.1.0-alpha.10-debug.apk` |
| 安装冒烟 | Android 14 模拟器卸载 debug 后 `adb install` release 成功；启动首页正常渲染（身份区居中），设置页显示 `0.1.0-alpha.10`；开启门户后 `http://10.0.2.16:45763/` 返回 200、`/api/rooms` 返回合法 JSON；`logcat -b crash` 无输出 |

release 包的门户/浏览器视频与旋转未单独复跑，相关功能验证基于同一代码的
debug 构建（§24.2）。

## 25. 首页身份行与移除 Windows 地址（alpha.11，2026-12-03）

alpha.10 之后先做了两处收尾，随后并入去中心化门户（§26），一起随 alpha.11 发布：

- **首页头部**：品牌字标、身份胶囊（头像 + 昵称）与设置按钮收进同一行，
  身份不再单独占一行；昵称过长时在胶囊内省略，`BrandWordmark` 固定单行，
  不再把品牌字标挤成两行。
- **移除 Windows 地址**：删除 `LlmnrPortalResponder`、`LlmnrAnswer` 与
  `LlmnrAnswerTest`（8 项），`WebPortalServer` 不再发布 LLMNR 名字；
  设置页只保留 `locoview.local` 与 `IP:45763`。Windows 11 + Edge 实测不支持
  `.local`（`ERR_NAME_NOT_RESOLVED`），且此前新增的 LLMNR 入口没有完成
  Windows 端到端验证，因此按产品决定不再保留。

### 25.1 构建与测试

- `./gradlew :app:assembleDebug testDebugUnitTest :app:lintDebug`：
  **159 项单测 / 22 个测试类 / 0 失败**；Lint **0 error / 38 warning**。
  （这是这两项收尾单独构建时的结果；并入 §26 后总数为 165 项 / 23 个测试类。）
- Android 14 模拟器安装 debug 包复验：
  - 首页品牌 `LoCoView` 与身份胶囊、设置按钮在同一行，身份胶囊显示正常；
    更早用 16 字符昵称验证过胶囊内省略、品牌不换行，`HomeScreen` /
    `BrandWordmark` 此后未再改动；
  - 设置页开启门户后只显示 `http://10.0.2.16:45763/` 与
    `http://locoview.local:45763/`，不再出现「Windows 地址」；
  - 日志：`mDNS 门户已发布 http://locoview.local:45763/`、
    `浏览器门户已启动 http://10.0.2.16:45763/`；关闭后两行均正常停止。

### 25.2 未验证

- 本轮没有新的真机测试（测试时真机离线），首页头部与设置页只在
  Android 14 模拟器上检查；
- `locoview.local` 在 Windows / Android 浏览器上仍不可用（K-ROOM-10），
  移除 LLMNR 后没有新增解析能力，Windows 与 Android 继续使用 `IP:45763`。

## 26. 去中心化浏览器门户与图标（alpha.11，2026-12-03）

### 26.1 合并内容

从 `origin/feat/decentralized-web-portal` 合并 3 个提交
（`5d4337b` / `db6da42` / `7368c86`）：

- 每台 Android 端默认启动轻量门户并广播 `PortalPeer`；UDP 发现报文新增
  `PORTAL_ANNOUNCE` / `PORTAL_BYE`，收到 `QUERY` 时立即补发；
- 按「默认端口 45763 优先 + `nodeId` 字典序」确定性选主，只有主节点发布
  mDNS `locoview.local`；主节点 BYE 或超时后其余节点自动接管；
- 浏览器从前端缓存所有在线节点，当前入口失联时自动切换备用节点；
- 加入房间优先直连共享者 / 房主的门户，失败再回退当前入口代理；
- 浏览器成员在协议层标记 `isBrowser`，共享申请返回 `UNSUPPORTED`；
- 房间摘要新增 `portalPort` / `sharerPortalPort`，供浏览器直连；
- 新自适应图标（前景 / 背景 / Android 13 单色层）与网页 favicon。

### 26.2 合并冲突处理

- `SettingsScreen` / `WebPortalServer` 与「移除 Windows 地址」冲突：保留
  去中心化节点、统一域名与选主状态，删除 LLMNR / `alias` 行与响应器；
  设置页不再出现「Windows 地址」。
- `WebPortalServer` 与 alpha.10 浏览器房间页冲突：保留适应 / 填充 /
  拉伸与缩放、房间信息条、3 秒自动刷新，合并多节点列表、直连标记与故障切换。
- `ScreenSharePipeline`：保留 alpha.10 的 `@Synchronized`，同时接收 `codec`
  参数，供浏览器观众加入时热切换 H.264。
- `SessionViewModel`：保留 alpha.10 已移除的测试图样入口，不恢复。
- 删除合并后残留的 `st.alias` 等引用；`LlmnrPortalResponder` /
  `LlmnrAnswer` 保持删除。

### 26.3 验证

- `./gradlew testDebugUnitTest`：**165 项 / 23 个测试类 / 0 失败**。新增
  `PortalMeshDiscoveryTest` 4 项（含真实 UDP loopback）、`RoomProtocolTest`
  1 项（浏览器成员与门户端口）与 `WebStreamClientTest` 1 项（origin 格式化）。
- Android 14 模拟器（debug 包）：
  - 门户按默认偏好自动启动，日志 `去中心化浏览器门户已启动`；选主窗口后
    当选唯一主节点并发布 `http://locoview.local:45763/`；
  - 设置页显示「入口主节点 · 局域网共 1 台在线」「统一局域网域名」与 IP，
    不再显示「Windows 地址」；
  - `adb forward` 后 `/api/rooms` 返回 `rooms`、`peers` 与
    `self.isLeader=true`；`OPTIONS /api/join` 返回 204 与 CORS 头；
  - 内嵌门户 JS 通过 `node --check`。
- 未验证：两台真机同时开门户时的选主 / 接管与直连切换；合并后未用真实
  浏览器复跑「加入 → 出画面」；真机合流音频与延迟仍未测。

### 26.4 release 构建（alpha.11）

| 项 | 结果 |
|---|---|
| 构建 | `./gradlew :app:lintDebug :app:assembleRelease`：BUILD SUCCESSFUL（23m 2s）；Lint **0 error / 39 warning** |
| release 产物 | `app-release.apk`，7,360,295 字节，`versionCode=11` / `versionName=0.1.0-alpha.11` |
| SHA-256 | `df7c0b3a26706109f40a52dc17e6b07811a7599e21b753ec338c0a066694ba21` |
| 签名 | 与 alpha.10 同一证书（SHA-256 `b370f5dd5025ed8e…`），`apksigner verify` 通过 |
| 安装冒烟 | Android 14 模拟器卸载 debug 后 `adb install` release 成功；冷启动后门户自动开启并当选唯一主节点；设置页显示「入口主节点 · 局域网共 1 台在线」「统一局域网域名」与 `0.1.0-alpha.11`，无「Windows 地址」；`http://10.0.2.16:45763/` 返回 200，`/api/rooms` 含 `peers` 与 `self.isLeader=true`，`OPTIONS /api/join` 返回 204 与 CORS 头；`logcat -b crash` 无输出 |
| debug 产物 | `app-debug.apk`，70,654,964 字节，SHA-256 `fd18fd181bbe5697c78da12636e374e7ad5ed993329e9930436ab1b39bb3668d`；发布时重命名为 `LoCoView-v0.1.0-alpha.11-debug.apk` |

release 包的门户房间页与浏览器加入出画面未单独复跑，相关功能验证基于同一代码的
debug 构建（§26.3）；多真机选主 / 接管仍未测。
