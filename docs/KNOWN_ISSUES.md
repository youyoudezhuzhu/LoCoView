# 已知问题

> 诚实清单。**未修复的问题不会因为没写在这里就消失。**
> 编号规则：`K-<领域>-<序号>`；状态：🔴 阻塞 / 🟡 影响体验 / 🔵 待验证 / ⚪ 已知限制

## 1. 媒体与传输

| # | 问题 | 状态 | 影响 | 计划 |
|---|---|---|---|---|
| K-MEDIA-1 | 自定义 UDP 信封**未在真机验证**丢包/乱序/拥塞行为 | 🔵 | 弱网可能花屏/卡顿 | 先 TCP 跑通再切 UDP A/B（见 MEDIA_ENGINE_COMPARISON §4.1） |
| K-MEDIA-2 | `presentationTimeUs` 不能等同于采集时刻（各厂商行为不同） | 🔵 | 端到端延迟测量有 1–3 帧误差 | 用采集侧打点为主；V26 待真机验证 |
| K-MEDIA-3 | 无 FEC、无 NACK 重传 | ⚪ | 丢包即花屏，只能等下一个关键帧（≤2s） | 二期：选择性重传 + 关键帧请求 |
| K-MEDIA-4 | GOP 固定 2s | 🟡 | 新加入者最多等 2s 才出画面 | 已在加入时主动请求 IDR（部分编码器支持） |
| K-MEDIA-5 | 硬件编码器数量有限（通常 1–2 个），不支持同时开多路 | ⚪ | 无法多人同时共享（第一阶段本就不做） | — |
| K-MEDIA-6 | API 29 上 `AudioPlaybackCapture` 兼容性未验证 | 🔵 | minSdk 29 设备可能采集不到音频 | 真机验证；必要时提示用户升级系统 |
| K-MEDIA-7 | DRM / 声明禁止截屏的 App 采集结果为黑屏或静音 | ⚪ | 用户会以为"坏了" | 检测全黑/静音时提示"该内容受保护，无法共享" |
| K-MEDIA-8 | 单 APP 共享（Android 14+）时尺寸随选中应用变化 | 🟡 | 切换应用可能导致分辨率突变 | 监听 VirtualDisplay 尺寸变化并重配编码器 |

## 2. 同步

| # | 问题 | 状态 | 影响 | 计划 |
|---|---|---|---|---|
| K-SYNC-1 | 多端同步**未做真机验证**（需 ≥3 台设备 + 外部测量） | 🔵 | 不知道实际能否达到 30ms | 见 TEST_PLAN §5 |
| K-SYNC-2 | 音频输出链路延迟（蓝牙 100–300ms）不可测、不补偿 | ⚪ | 蓝牙用户"看着同步、听着不同步" | 二期：手动校准滑杆 + `AudioContext.outputLatency` 等价物 |
| K-SYNC-3 | 时钟未同步时退化为"立即播放" | 🟡 | 极端网络下多人不同步且无提示 | 诊断面板显示"时钟不可信" |
| K-SYNC-4 | `AudioTrack.getTimestamp` 在部分低端机返回失败 | 🔵 | 音频主时钟失准 | 已有退化路径（写入即播放），但精度下降 |
| K-SYNC-5 | 视频侧**不做速率消化**，只有丢帧与等待 | ⚪ | 小幅持续漂移只能靠丢帧处理 | 调研结论：无 Android 参考实现在视频侧做速率消化，先不做 |
| K-SYNC-6 | 共享者本机与观看者之间必然存在延迟（无法控制原始播放器） | ⚪ | 共享者看到的内容总比观看者早 | 需求 12.4 明确接受，不虚假承诺 |

## 3. 房间与网络

| # | 问题 | 状态 | 影响 | 计划 |
|---|---|---|---|---|
| K-ROOM-1 | 路由器 **AP 隔离** 时无法发现也无法连接 | ⚪ | 部分公共 Wi-Fi 不可用 | 二维码/手动 IP 兜底（已实现）；文档说明 |
| K-ROOM-2 | 无 mDNS/NSD 实现（只有 UDP 广播） | 🟡 | 部分路由器屏蔽广播则发现失败 | 二期补 NSD；当前靠二维码兜底 |
| K-ROOM-3 | IPv6 支持不完整（广播只做 IPv4） | 🟡 | 纯 IPv6 网络下发现失败 | 直连可用 IPv6；发现二期补 |
| K-ROOM-4 | 房主断线 = 房间消失（无自动迁移） | ⚪ | 房主退出需所有人重进 | 第一阶段明确不做，架构预留 |
| K-ROOM-5 | 成员掉线宽限期 30s，超时即移除 | 🟡 | 长时间锁屏会被踢 | 可配置；锁屏场景会提示 |
| K-ROOM-6 | 无 NAT 穿透（刻意） | ⚪ | 跨网不可用 | 第一阶段定位就是局域网 |

## 4. 安全

| # | 问题 | 状态 | 影响 | 计划 |
|---|---|---|---|---|
| K-SEC-1 | 控制通道明文 | 🟡 | 同网段可嗅探聊天 | 二期 Noise/TLS-PSK |
| K-SEC-2 | 媒体流明文 | 🟡 | 同网段可截取画面 | 二期票据派生密钥加密 |
| K-SEC-3 | 默认密码可 4 位 | ⚪ | 在线爆破风险 | UI 建议 6 位；PBKDF2 10 万次 |
| K-SEC-4 | 无房主身份密码学证明 | 🟡 | ARP 欺骗可伪造房间 | 二期显示房主指纹 |

## 5. 工程与验证

| # | 问题 | 状态 | 影响 | 计划 |
|---|---|---|---|---|
| K-ENG-1 | **所有性能指标均未经真机验证** | 🔵 | 文档中的"目标"不是"实测" | 见 ACCEPTANCE_REPORT |
| K-ENG-2 | ~~UI 仅骨架~~ **已实现**：首页/房间等待/观影/成员/邀请/IP 加入/资料/设置（Compose MD3，4000+ 行） | 🔵 | 未真机验证布局与交互 | 1F 真机 |
| K-ENG-3 | ~~媒体分发通道未接线~~ **已接线**：`ScreenSharePipeline.bindSink()` → `MediaHub`（订阅式 UDP + 票据校验）→ `MediaSubscriber` → `MediaReceiver` → 解码/播放。**但未真机验证** | 🔵 | 未验证真实链路 | 真机跑通 |
| K-ENG-4 | ~~缺少前台媒体投影服务~~ **已实现**（`service/ScreenShareService.kt`），未真机验证顺序约束 | 🔵 | 未验证 Android 14 行为 | 1B 真机 |
| K-ENG-5 | 单元测试 156 项全绿，但覆盖集中在 sync/media 算法与 UI 纯函数；`room:server`/`room:client`/`room:discovery`/`media:capture`/`media:encoder`/`media:decoder`/`app` 层无测试 | 🟡 | 协议与采集逻辑回归风险 | 见 TEST_PLAN §2.2 |
| K-ENG-6 | 无 UI 测试（Compose test） | 🟡 | 布局回归不可见 | 二期 |
| K-ENG-7 | 无性能基线（benchmark） | 🟡 | 无法检测性能回退 | 二期 |
| K-ENG-8 | i18n 只有 zh/en 的字符串文件占位 | 🟡 | 英文界面不完整 | 随 UI 完成 |

| K-ENG-9 | ~~房主自共享/踢人缺 API~~ **已补**：`RoomServer.hostSelfStartSharing()` / `hostSay()` / `hostKick()` / `hostSelfStopSharing()` | ✅ | — | 已验证编译 |
| K-ENG-10 | ~~密码房间加入未接 UI~~ **已接**：`JoinPasswordDialog` + `pendingPasswordRoom` 状态，卡片带锁时先弹密码框 | ✅ | — | 已编译验证 |
| K-ENG-11 | 设置页导航未接线（`SettingsScreen` 已实现，但首页齿轮目前打开的是诊断面板） | 🟡 | 设置页可达性差 | 1E 收尾 |
| K-ENG-12 | ~~诊断面板无入口~~ **已接**：首页齿轮 → `DiagnosticsScreen`，展示实测/估算/目标三类指标 + 计数器；导出仅生成文本（未写文件） | 🟡 | 导出到文件待实现 | — |

## 4.1 浏览器模式

| # | 问题 | 状态 | 影响 | 计划 |
|---|---|---|---|---|
| K-WEB-1 | **只推视频，无音频** | 🔴 | 浏览器观众"能看不能听" | 后续版本：独立 SourceBuffer + 音画时间对齐 |
| K-WEB-2 | 强制 H.264 编码 | ⚪ | 共享时不能用 H.265 省带宽 | 已按设计处理（浏览器模式开启时切 H.264） |
| K-WEB-3 | HTTP 明文 | 🟡 | 同网段可嗅探 | 与 K-SEC-2 同源，二期一起加密 |
| K-WEB-4 | 延迟未实测 | 🔵 | 文档里 200–500ms 是估算 | 真机用 DevTools 测 `video.buffered` |
| K-WEB-5 | 浏览器端无弹幕/比例切换/音量 | 🟡 | 功能不完整 | 后续 |
| K-WEB-6 | 老浏览器不支持 MSE | ⚪ | 页面已检测并提示 | — |

## 5.1 CI 状态

| # | 问题 | 状态 | 说明 |
|---|---|---|---|
| K-CI-1 | ~~GitHub Actions 无法执行~~ **已解决**：仓库转 Public 后 Actions 免费额度可用 | ✅ | 私有期报 `recent account payments have failed or your spending limit needs to be increased`；转 Public 后正常 |
| K-CI-2 | ~~CI 有效性未验证~~ **已验证**：云端完整跑通 | ✅ | run `46335164232`：test/lint/assembleDebug/assembleRelease 全绿，release job 自动发布产物 |
| K-CI-3 | `android-actions/setup-android@v3` 在 ubuntu-26.04 runner 上崩溃 | ✅ 已绕过 | 该 action 把预装 cmdline-tools 20.0 判为"版本错误"，自行下载 16.0 后执行已移除的 `sdkmanager tools` 包，退出码 1。已改为直接用 runner 预装 SDK（`ANDROID_HOME=/usr/local/lib/android/sdk`）+ 显式补装 `platforms;android-36` |

## 6. 文档一致性

| # | 问题 | 状态 | 说明 |
|---|---|---|---|
| K-DOC-1 | `docs/TECHNICAL_RESEARCH.md` 引用的 `R04_PLATFORM_AND_LICENSE.md` 分册不存在 | ⚪ | 汇总稿已改用 R02/R03 + LICENSE 原文支撑，不依赖该文件 |
| K-DOC-2 | `docs/TECHNICAL_RESEARCH.md` 记录的是 LoCoView 早期快照（26 个空壳模块） | ⚪ | 代码已填充，文档 §0.4 的"现状"描述已过时 |
| K-DOC-3 | `docs/UI_DESIGN.md` 的截图尚未提供 | ⚪ | UI 实现后补到 `docs/images/` |
| K-DOC-4 | 需求文档 §17 是"开发阶段"，不含"异常处理/测试要求"独立章节 | ⚪ | TEST_PLAN 已按实际结构引用 |

## 7. 待真机验证清单（对应 TECHNICAL_RESEARCH §11）

V1 UDP 丢包/乱序 · V2 20Mbps 下 CPU 开销 · V3 presentationTimeUs 可信度 ·
V4 PCM 1.5Mbps × 8 人对 Wi-Fi 的影响 · V5 低端机 H.265/1080P60 · V6 API 29 AudioPlaybackCapture ·
V7 UDP 承载可行性 · V8 TCP 基线性能 · V14 无音频时视频自走 · V25 API<30 PCM 路径 · V26 eglPresentationTimeANDROID 透传

**以上任何一项未经真机验证，都不得在验收报告中标记为"已通过"。**
