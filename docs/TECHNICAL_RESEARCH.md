# LoCoView 技术调研汇总（需求 4.7）

> **文档定位**：本文是需求 4.7「技术调研」的正式交付文档，汇总自 `docs/research/` 下的三份源码调研分册（R01 / R02 / R03）。
> **撰写纪律**：只做汇总与交叉核对，不引入分册之外的新结论。所有数字均可回落到分册的「仓库 + commit + 文件 + 行号」。
> **总结论口径**：本文不含任何运行期验收性质的结论。凡涉及运行期表现，一律标注【待验证】或注明「参考项目自述数据」。
> **LoCoView 工程约束**（引自分册所依据的任务书）：Android 原生（Kotlin + Compose + MD3），`minSdk 29` / `targetSdk 36`；仅普通权限 + MediaProjection，**禁 root / ADB / Shizuku / 无障碍**；**无中心服务器**（房主手机即服务端）、无公网、Socket 直连；**屏幕共享是唯一媒体源**（架构预留本地/网络/NAS 视频源）；禁逐帧 Bitmap、禁 ImageReader、禁 CPU 像素拷贝。

---

## 0. 汇总说明（含对分册的复核与纠正）

### 0.1 分册与本文的映射

| 分册 | 主题 | 覆盖项目 | 对应本文章节 |
|---|---|---|---|
| `docs/research/R01_VIEWER_AND_ROOM.md` | 房间/身份/聊天弹幕/屏幕共享/同步/断线重连 | ZViewer、SyncWatch | §3 §4 §5 §6 §7 §10 |
| `docs/research/R02_CAPTURE_AND_TRANSPORT.md` | MediaProjection / 内部音频 / MediaCodec / 推流传输 | ScreenStream、RootEncoder | §3 §4 §5 §6 §8 §9 §10 §11 |
| `docs/research/R03_LOWLATENCY_AND_SYNC.md` | 低延迟管线 / 编码器参数 / 时间戳 / 缓冲调度 / 时钟同步 | scrcpy、webscreen、PushMi、Air2Mi、FusionPlay | §3 §4 §5 §6 §9 §10 §11 |

### 0.2 汇总时发现并处理的四处问题

| # | 问题 | 处理方式 |
|---|---|---|
| P1 | `docs/research/README.md` 的表格列了第四份分册 **`R04_PLATFORM_AND_LICENSE.md`**，但该文件**在目录中不存在**（`find docs -type f` 只有 R01/R02/R03 + README） | 第 8 章「Android 平台限制」与第 7 章「许可证」的素材全部来自 R02/R03 正文 + 各仓库 LICENSE 原文，不依赖 R04。README 的表格属**待补**状态。 |
| P2 | R01 §2.1 称上行事件 **78 个**；同仓库 `backend-go/MIGRATION.md`「一、总体进度」称**上行业务事件 65 个**；两处口径不一致 | 本文不复述单一数字，改为在本行给出**本次复核口径**：`grep -ho 'sc\.On("[^"]*"' internal/room/*.go` 管道 `sort -u` 管道 `wc -l` = **71**（该集合含 music / live2d / CLI / 字幕 等与观影无关的事件）。分册的 78 与 65 均可复现为不同统计范围，**以 71 + 范围说明为准**。 |
| P3 | R01 §2.6 称下行事件去重 **46 个**；本次复核 `Emit` 系列（`Room` / `RoomExcept` / `To` / `RoomNoArgs` / `RoomExceptNoArgs`）后接事件名的去重计数（剔除 `message`/`mode`/`movies` 等载荷键）= **46** | 一致，采信 46。 |
| P4 | R02 §9 待验证清单第 6 条称「scrcpy 的 LICENSE 原文本报告只核实了 ScreenStream/RootEncoder」 | 已由 R03 §13 补齐：scrcpy `LICENSE` = 204 行 Apache-2.0（`LICENSE:190-191` 版权行为 `Copyright (C) 2018 Genymobile` / `2018-2026 Romain Vimont`）。该项关闭。 |

### 0.3 证据分级（全文统一，引用分册原约定）

| 标记 | 含义 |
|---|---|
| **【源码实证】** | 直接读到参考仓库的代码事实，附 `file:line` 或函数名 |
| **【官方文档】** | Android / AOSP 官方文档或 SDK 声明 |
| **【文档】** | 参考仓库自带的 README / NOTICE / MIGRATION / 评审记录 |
| **【推断】** | 由代码或文档推出、**未在运行中验证** |
| **【待验证】** | 没有读到足够证据，或需真机/真机日志才能定论；**不得当结论用** |

### 0.4 仓库现状核实（本次汇总核对）

| 项 | 结论 |
|---|---|
| LoCoView 模块骨架 | `settings.gradle.kts` 已 include 26 个模块（`:app` + `core:*` 5 个、`room:*` 5 个、`media:*` 6 个、`sync:*` 4 个、`feature:*` 5 个）。`find` 结果显示各模块**只有 `build.gradle.kts` 与 `consumer-rules.pro`，无任何源码**。故本文所有「落地模块」均为**约定**，不代表现状。 |
| LoCoView 许可证文件 | 仓库根目录**不存在** `LICENSE` / `NOTICE` / `THIRD_PARTY_NOTICES.md`（详见 §7.4 待办） |
| 参考仓库 commit | 9 个仓库的 `git log -1` 均与分册声明一致（见 §2） |

---

## 1. 调研范围与方法

### 1.1 范围

| 维度 | 覆盖内容 |
|---|---|
| 参考项目 | 9 个（浏览器/Node/Go 全栈 2 个、Android 3 个、跨端 4 个），清单见 §2 |
| 调研主题 | 房间与身份模型、聊天弹幕可靠性、屏幕采集与编码、内部音频采集、媒体传输与分发、时间戳与时钟同步、低延迟缓冲调度、许可证边界、Android 平台限制 |
| 未覆盖 | ZViewer 的音乐 / 语音 RTC / Live2D 子模块（与产品定位无关，只读入口用于列举事件）；ZViewer `internal/store` 的 16 张表结构；ScreenStream 的 WebRTC 运行时细节；各项目的构建与运行 |
| 有意不做 | 未修改任何参考仓库、未执行任何构建、未在真机运行任何参考实现 |

### 1.2 方法

| 步骤 | 做法 | 产物 |
|---|---|---|
| 1 | 读 `LICENSE` / `NOTICE` / `README` 原文，逐字确认许可证并统计行数 | §7 |
| 2 | 按「协议层 → 采集层 → 编码层 → 传输层 → 时钟层」逐层读源码 | §3 §4 |
| 3 | 每条结论记到 `file:line` 或函数名，无法落到行号的立刻降级为【推断】 | 分册全文 |
| 4 | 交叉验证：同一结论在两处独立实现中出现才提升可信度；出现反向证据则改为「冲突」记录 | §6 §10.6 |
| 5 | 对任务书给定的技术前提做**证伪检查**（见 §1.3） | §1.3 |
| 6 | 无法判定的一律进「待验证」清单，不进选型结论 | §11 |

### 1.3 对任务书既有前提的证伪结果（**必须保留的三条纠正**）

| # | 原前提 | 核实结果 | 证据 |
|---|---|---|---|
| C1 | 「ScreenStream 是 GPL-3.0」 | ❌ **错误。ScreenStream 是 MIT**（`LICENSE` 21 行，首行 `The MIT License (MIT)`，`Copyright (c) 2016 Dmytro Kryvoruchko`） | R02 §1、§8【源码实证】 |
| C2 | 「ZViewer 房主心跳是 2s」 | ⚠️ **过时。房主心跳现为 5s**（`HEARTBEAT_INTERVAL_MS = 5000`，注释写明「v3：从 2s 提升至 5s」）；**2s 的是服务端心跳** `sync-heartbeat(source=server)` | R01 §6.2【源码实证】`frontend/src/modules/sync-playback/constants.ts:110`、`backend-go/internal/room/broadcaster.go:16` |
| C3 | 「scrcpy 有 `SC_FRAME_FLAG_*` 帧标志」 | ❌ **该常量在本 commit 不存在**（全仓 `grep SC_FRAME_FLAG` = 0 命中，属 scrcpy 1.x 旧协议）。2.x/3.x 用 `sc_frame_sink` trait + `frame_buffer` | R03 §0-4、§3.3【源码实证】`trait/frame_sink.h:17-38`、`app/src/frame_buffer.c:22-63` |

> 另有两处**方向性纠正**（不影响许可证与参数，但影响架构判断）：
> - **C4**：scrcpy 的**音频侧完全没有时钟模型**（`grep -n "clock" audio_regulator.c audio_player.c` 只有 2 处注释、无 `sc_clock_*` 调用）→ 「scrcpy 做了音画同步」是错的，它只做「两条流各自压到最小延迟」。（R03 §3.6【源码实证】）
> - **C5**：Air2Mi 仓库内**没有任何**多设备时钟同步实现（引擎为二进制引用，源码在未纳入的 `AirPlay2-MiPlay-Bridge`）→ 它在本次调研中**不构成同步方案的证据源**。（R03 §8【文档】）

---

## 2. 参考仓库与对应 Commit

> 核查命令：`git -C <repo> log -1 --format='%H %ad' --date=short`。9 个仓库全部与分册声明一致。

| # | 仓库 | URL | commit SHA | 提交日期 | 许可证 | 可复制代码？ |
|---|---|---|---|---|---|---|
| 1 | ZViewer | <https://github.com/Zero-wyc/ZViewer> | `35f312cc102fa4e4812523129ec943c85f96943d` | 2026-11-29 | **MIT**（20 行，`Copyright (c) 2025 Zero-wyc`） | ✅ 可以 |
| 2 | SyncWatch | <https://github.com/xuange6610/SyncWatch> | `fc6409ab47994581b9051a79d13101de2b9edd20` | 2026-09-22 | **Apache-2.0**（201 行 + `NOTICE`） | ✅ 可以 |
| 3 | ScreenStream | <https://github.com/dkrivoruchko/ScreenStream> | `0fa3b05e46023fc549ebd9ccae8b8ee0450211e5`（Release 4.5.3） | 2026-11-28 | **MIT**（21 行，`Copyright (c) 2016 Dmytro Kryvoruchko`） | ✅ 可以 |
| 4 | RootEncoder | <https://github.com/pedroSG94/RootEncoder> | `5dcb864caf813e91d18462f6e4bb9a514a250b30` | 2026-11-25 | **Apache-2.0**（201 行，各文件头带 `Copyright (C) 2024 pedroSG94`） | ✅ 可以 |
| 5 | scrcpy | <https://github.com/Genymobile/scrcpy> | `c939183a7cdca4599cee337e60bc0e147b6c9828` | 2026-11-19 | **Apache-2.0**（204 行，`LICENSE:190-191`） | ✅ 可以 |
| 6 | webscreen | <https://github.com/huonwe/webscreen> | `fd319d38aabd37901df72a712317fe8a607c5463` | 2026-10-09 | **AGPL-3.0**（660 行） | ❌ **不可以** |
| 7 | PushMi | <https://github.com/youyoudezhuzhu/PushMi> | `6331a3a05571d3a92b300974600790df4599a16e` | 2026-11-18 | **专有 / All rights reserved**（根目录无 `LICENSE`；`native/LICENSE-PROPRIETARY` 25 行） | ❌ **不可以** |
| 8 | Air2Mi | <https://github.com/youyoudezhuzhu/AirPlay2-MiPlay-Bridge> | `ab0b9960dc5d556e30f1d7a28030123d765ef400` | 2026-11-14 | **MIT**（9 行，`Copyright (c) 2026 Air2Mi contributors`） | ⚠️ 可以，但**仓库内无相关算法** |
| 9 | FusionPlay | <https://github.com/rosienosiesie/FusionPlay-Android> | `a56726a8d90b1c4099d0d7cca2c09250fe54bccf` | 2026-11-28 | **AGPL-3.0-only**（661 行；`vendor/shairplay` = LGPL-3.0-or-later） | ❌ **不可以** |
| — | **LoCoView（本方）** | 本仓库 | 尚无提交（`git log` 为空） | — | **Apache-2.0**（选型，见 §7.4） | — |

> 仓库本地路径：ZViewer / SyncWatch / ScreenStream / RootEncoder / scrcpy / webscreen 在 `../locoview-work/<name>/`；PushMi / Air2Mi / FusionPlay 在 `../<name>/`。

---

## 3. 实际阅读的源码文件清单

> 只列**真正读到的**主要文件。行号范围见分册；此处只保证路径真实存在。路径相对各仓库根目录。

### 3.1 ZViewer（commit `35f312c`）

| 层 | 文件 |
|---|---|
| 房间事件与应答 | `backend-go/internal/room/handlers.go`、`viewer_handlers.go`、`sync_handlers.go`、`settings_handlers.go`、`name_handlers.go` |
| 权限与身份 | `backend-go/internal/room/permission.go`、`moderator_guest.go`、`session.go`、`backend-go/internal/auth/tokens.go`、`backend-go/internal/api/sio.go` |
| 播放同步 | `backend-go/internal/room/{playback,playback_handlers,playback_write,transport_delay,state,broadcaster,broadcast}.go` |
| 实时层 | `backend-go/internal/realtime/siohub.go`、`backend-go/internal/sio/packet.go` |
| 房间成员 / 评论 | `backend-go/internal/room/members.go`、`comment_handlers.go` |
| 屏幕共享信令 | `backend-go/internal/room/webrtc_handlers.go`、`frontend/src/modules/piik-signal/protocol.ts`、`frontend/src/modules/screen-sharing/core/quality.ts`、`frontend/src/modules/screen-sharing/hooks/useJoinRoom.ts` |
| 前端同步 | `frontend/src/modules/sync-playback/constants.ts`、`suppression.ts`、`services/{state-merge,seek-service,seek-strategy}.ts`、`hooks/{useHostBroadcast,useHostHeartbeat,useViewerStateSync,useViewerList}.ts`、`frontend/src/modules/playback-memory/hooks/useServerHeartbeat.ts`、`frontend/src/modules/room/RoomPage.tsx`、`frontend/src/components/CommentPanel.tsx`、`frontend/src/hooks/useSocket.ts` |
| 文档 | `backend-go/MIGRATION.md`、`THIRD-PARTY-NOTICES.md`、`LICENSE` |

### 3.2 SyncWatch（commit `fc6409a`）

| 层 | 文件 |
|---|---|
| 服务端（单体 15731 行） | `server/index.js` |
| 前端（原生 JS 17479 行） | `public/js/app.js`、`public/js/media-network-recovery.js`、`public/js/network-quality-policy.js` |
| Android 壳 | `mobile/app/src/main/java/com/xuan/syncwatch/MainActivity.java`、`MobileServerService.java`、`ScreenCaptureService.java`、`mobile/app/src/main/cpp/native-node.cpp` |
| 文档 | `LICENSE`、`NOTICE` |

### 3.3 ScreenStream（commit `0fa3b05`，Release 4.5.3）

| 层 | 文件 |
|---|---|
| 采集授权与生命周期 | `streaming/core/src/main/kotlin/io/screenstream/core/capture/ScreenCaptureAccessImpl.kt`、`streaming/core/src/main/kotlin/io/screenstream/core/module/StreamingModuleService.kt`、`streaming/core/src/main/kotlin/io/screenstream/core/permission/RuntimePermissions.kt` |
| 采集引擎 | `screen-capture-engine/src/main/kotlin/io/screenstream/capture/internal/capture/{ProjectionOwner,TargetOwner}.kt`、`.../session/SessionCoordinator.kt`、`.../session/topology/SessionTopology.kt`、`.../encoding/{FrameworkJpegProduction,EncodingContract}.kt` |
| 编码 | `streaming/rtsp/src/main/java/info/dvkr/screenstream/rtsp/internal/video/{VideoEncoder,EglRenderer}.kt`、`.../rtsp/internal/MasterClock.kt` |
| 内部音频 | `streaming/rtsp/src/main/java/info/dvkr/screenstream/rtsp/internal/audio/{AudioCapture,InternalAudioSource,AudioSource,AudioEncoder}.kt` |
| RTSP 服务端与分发 | `streaming/rtsp/src/main/java/info/dvkr/screenstream/rtsp/internal/rtsp/server/{RtspServer,RtspServerConnection,Blobs}.kt` |
| RTP 打包 | `.../rtsp/packets/{BaseRtpPacket,H264Packet,AacPacket,OpusPacket}.kt` |
| 服务编排 | `streaming/rtsp/src/main/java/info/dvkr/screenstream/rtsp/internal/RtspStreamingService.kt` |
| manifest / 文档 | `streaming/rtsp/src/main/AndroidManifest.xml`、`screen-capture-engine/README.md`、`screen-capture-engine/docs/usage.md`、`LICENSE` |

### 3.4 RootEncoder（commit `5dcb864`）

| 层 | 文件 |
|---|---|
| 编码器 | `encoder/src/main/java/com/pedro/encoder/video/VideoEncoder.java`、`encoder/src/main/java/com/pedro/encoder/audio/AudioEncoder.java`、`encoder/src/main/java/com/pedro/encoder/TimestampMode.kt` |
| 采集源 | `encoder/src/main/java/com/pedro/encoder/input/sources/video/ScreenSource.kt`、`encoder/src/main/java/com/pedro/encoder/input/sources/audio/InternalAudioSource.kt`、`encoder/src/main/java/com/pedro/encoder/input/audio/MicrophoneManager.java` |
| GL 与时间戳 | `encoder/src/main/java/com/pedro/encoder/input/gl/SurfaceManager.java`、`library/src/main/java/com/pedro/library/view/GlTimestamp.kt`、`library/src/main/java/com/pedro/library/base/DisplayBase.java` |
| 传输（客户端侧） | `library/src/main/java/com/pedro/library/generic/GenericStream.kt`、`udp/src/main/java/com/pedro/udp/{UdpClient,UdpSender}.kt`、`udp/src/main/java/com/pedro/udp/utils/UdpSocket.kt` |
| 公共 | `common/src/main/java/com/pedro/common/TimeUtils.kt` |
| 文档 | `LICENSE.txt` |

### 3.5 scrcpy（commit `c939183`）

| 层 | 文件 |
|---|---|
| 设备侧视频 | `server/src/main/java/com/genymobile/scrcpy/video/SurfaceEncoder.java`、`.../video/ScreenCapture.java`、`.../device/Streamer.java`、`.../Options.java`、`.../model/CodecOption.java`、`.../util/CodecUtils.java` |
| 设备侧音频 | `server/src/main/java/com/genymobile/scrcpy/audio/{AudioConfig,AudioRecordReader,AudioEncoder,AudioDirectCapture,AudioPlaybackCapture}.java` |
| PC 端调度 | `app/src/{scrcpy.c,decoder.c,demuxer.c,clock.c,video_regulator.c,audio_regulator.c,audio_player.c,frame_buffer.c,screen.c}` |
| 文档 | `LICENSE`、`doc/video.md`、`doc/develop.md` |

### 3.6 其余四仓库

| 仓库 | 文件 |
|---|---|
| webscreen | `sdriver/scrcpy/{config,driver}.go`、`streamAgent/streaming.go`、`webservice/webRTCManager.go`、`README.md`、`doc/fnos-fpk.md`、`doc/android-apk.md`、`LICENSE` |
| PushMi | `app/src/main/java/com/pushmi/app/audio/{AacEncoder,AudioPipeline}.kt`、`app/src/main/java/com/pushmi/app/capture/AudioCapture.kt`、`app/src/main/java/com/pushmi/app/service/CaptureService.kt`、`native/src/{session,timeline,rtsp}.rs`、`docs/{ANDROID_CAPTURE,PLAYBACK_LATENCY_ANALYSIS,AUDIO_LATENCY_SYNC_REVIEW_20261111,CAPTURE_BACKLOG_FIX_20261114,ONE_SECOND_JOIN_REVIEW_20261114,REVIEW_20261118,OPEN_SOURCE_PLAN}.md`、`native/LICENSE-PROPRIETARY` |
| Air2Mi | `engine/README.md`、`engine/manifest.json`、`docs/ENGINE_CAPABILITIES.md`、`docs/TEST_REPORT.md`、`LICENSE` |
| FusionPlay | `src/FusionPlay.MiPlaySdk/src/media.rs`、`docs/MIPLAY_CLOCK_OBSERVER.md`、`docs/MULTIROOM_SYNC_NOTES.md`、`THIRD_PARTY_NOTICES.md`、`LICENSE` |

### 3.7 三份分册本身的规模

| 分册 | 行数 | 主要内容 |
|---|---|---|
| `R01_VIEWER_AND_ROOM.md` | 406 | ZViewer 房间协议 18 条事件表、四档退化、断线重连坑清单、17 条可借鉴（B1–B17）/ 10 条必须改（X1–X10） |
| `R02_CAPTURE_AND_TRANSPORT.md` | 599 | MediaProjection 全流程、AudioPlaybackCapture 六项细则、RTP 打包、多客户端 fan-out、14 条借鉴（§7.1）/ 9 条不适用（§7.2） |
| `R03_LOWLATENCY_AND_SYNC.md` | 648 | scrcpy 编码器配方逐字段、时间戳链路 11 步总表、30 条低延迟手段可用性（§10）、6 条最小实现集结论（§14） |

---

## 4. 各项目技术架构

### 4.1 ZViewer — 浏览器 + Go 单体 + SQLite 的**中心服务器**模型

- **是什么**：局域网/公网观影房，浏览器前端 + Go 服务端，支持多人同步看片、屏幕共享、弹幕、字幕、音乐。
- **分层**：前端 React/TS/Vite（`socket.io-client` 4.8.x）→ 自研 Socket.IO v4 协议层（`internal/sio`，不引第三方）→ `internal/{room,sio,realtime,share,store}`；`room` 包 48 个 `.go`（非测试 32 个）。
- **关键类/包**：`room.Service.AttachSocket` 集中注册 17 个 `bind*` 子模块；`realtime.SocketHub` 提供三态广播；`permission.go` 权限判定；`state.go` 房间状态机；`broadcaster.go` 服务端心跳。
- **共享链路**：socket.io 已完全退出共享信令，信令走自研 Piik `/signal`（`piik-v24`），服务端 `internal/share/{forwarding,sfu}` 只转发 RTP 不转码。
- **演进**：原 Node/Express 已 100% 迁到 Go（`MIGRATION.md`：代码行 ~66,300、HTTP 端点 182、实时事件 65、16 张表）。
- **对 LoCoView**：服务端事件表、状态机、权限判定式**几乎可整表翻译成 Kotlin**；但中心服务器 / DB / JWT / WebRTC 四件套必须剥离（§6）。

### 4.2 SyncWatch — Node 单体 + Android WebView 壳 + `nodejs-mobile`

- **是什么**：同步观影 App，Node/Express + Socket.IO 单体（`server/index.js` 15731 行）+ 原生 JS 前端（`public/js/app.js` 17479 行）。
- **Android 方案**：**不是原生播放器**——`WebView` 壳 + `nodejs-mobile` 运行时，**在手机上跑同一套 Node 服务**（`MobileServerService.nativeStartNode`）；Kotlin/Java 仅 3 个文件（2367 / 1056 / 743 行）。
- **屏幕共享**：WebRTC 优先 + **JPEG 帧中继兜底**（`screen-share-frame`，base64 JPEG，单帧上限 `1500 * 1024` 字节，最小帧间隔 70ms ≈ 14fps 上限）；采集用 `ImageReader(RGBA_8888)` + `Bitmap.compress(JPEG)`，**纯软件编码、无 MediaCodec**。
- **音频**：裸 PCM 帧 `screen-share-audio`（f32/s16、8k~96kHz、1~2 声道、单帧 ≤256KB），服务端透传。
- **对 LoCoView**：Android 部分**不可照抄**（与「Kotlin + Compose + MediaCodec 原生」完全相反）；可抄的只有**协议字段、背压模型、断线补发策略**。

### 4.3 ScreenStream — 模块化 RTSP/WebRTC 屏幕推流服务端

- **是什么**：把 Android 屏幕以 RTSP（也支持 MJPEG/WebRTC）对外服务的 App + 可独立复用的采集 SDK。
- **模块**（`settings.gradle.kts`）：`:app :streaming:{core,mjpeg,rtsp,webrtc,webrtc-runtime} :screen-capture-engine :foundation :analytics`。
- **两条采集链路（必须分清）**：① `screen-capture-engine` = `VirtualDisplay → SurfaceTexture → GL → glReadPixels → JPEG`（**有 CPU 读回**）；② `streaming/rtsp` = `VirtualDisplay → SurfaceTexture → GL → 编码器 InputSurface`（H.264/H.265/AV1 硬编，`MediaCodec.createInputSurface()`）。
- **关键类**：`ScreenCaptureAccessImpl`（授权）、`ProjectionOwner`（projection 所有权）、`SessionCoordinator`（状态收口）、`VideoEncoder`/`EglRenderer`（编码）、`MasterClock`（时间基准）、`RtspServer`/`RtspServerConnection`（多客户端分发）、`Blobs.SharedBuffer`（引用计数零拷贝）。
- **全仓不用 ImageReader**（`grep ImageReader` 在 `.kt/.java` 中 = 0 命中）。
- **对 LoCoView**：**传输层架构最值得借鉴**（每客户端独立队列 + 关键帧优先驱逐 + 新客户端等首个 IDR）；采集层的所有权模型属过度工程（§6）。

### 4.4 RootEncoder — 多协议推流客户端库

- **是什么**：Android 推流 SDK，`:app :rtmp :encoder :rtsp :library :srt :udp :common :extra-sources :whip`。
- **分层**：`common`（`BaseSender`/`TimeUtils`）→ `encoder`（`VideoEncoder`/`AudioEncoder`/GL/采集源）→ `library`（`GenericStream` 统一门面）→ 协议模块（`RtmpClient`/`RtspClient`/`SrtClient`/`UdpClient`）。
- **时间戳**：`TimestampMode{CLOCK, BUFFER}`，默认 CLOCK；Surface 模式下走 `rebaseSurfacePts`，**运行时探测** codec PTS 是否与 `elapsedRealtimeNanos` 同源（1 秒容差）；GL 层另有正确路径——`GlTimestamp` + `SurfaceManager.setPresentationTime`（即 `eglPresentationTimeANDROID`），带**双向漂移钳制**（默认 100ms，按 fps 收紧）。
- **音频**：`AudioEncoder` 按包长累加推 PTS（比每包软件打点平滑）；buffer = `inputSize * 5`。
- **传输层**：`GenericStream` 是**纯推流客户端**（只连一个服务端），UDP 模块走 MPEG-TS 封装（`Constants.MTU = 1500`、TS 包 188 字节）。
- **对 LoCoView**：编码器参数与 GL 时间戳钳制可借鉴；**传输层不可用**（方向相反、无服务端能力）。

### 4.5 scrcpy — 设备侧纯 Java 采集编码 + PC 端零缓冲渲染

- **是什么**：Android 投屏工具；设备侧 `server/src/main/java`（91 个 `.java`；含 `server/src/test` 共 98 个）负责采集+编码+打包，PC 端 C 程序负责解码+渲染。
- **设备侧接线**：`MediaCodec.configure(…CONFIGURE_FLAG_ENCODE)` → `createInputSurface()` → `VirtualDisplay.create(…, surface)` → `codec.start()`，**零 CPU 像素拷贝、零 ImageReader、零 Bitmap**。
- **编码器配方**：`KEY_LATENCY=1`、`KEY_PRIORITY=0`、`KEY_REPEAT_PREVIOUS_FRAME_AFTER=100ms`、`KEY_I_FRAME_INTERVAL=10s`、`KEY_COLOR_RANGE=LIMITED`、`KEY_FRAME_RATE=60`（仅占位）、`MAX_FPS_TO_ENCODER`；**未设**：B 帧 / CBR / operating-rate / intra-refresh / prepend-sps。
- **PC 端三个低延迟手段**：接收端**默认零缓冲**（收到即渲染）；**1 深帧缓冲**把「来不及渲染」退化成**丢帧**而非排队；**背压**（video regulator 队列 > 8 帧阻塞生产者）。
- **音频**：`48000 / stereo / PCM16`，读块固定 `4096 字节 = 1024 帧 = 21.33ms`（「系统按 1024 块采集，读更小不会更低延迟」）；PTS 用 `getTimestamp(TIMEBASE_MONOTONIC)` + 去重 + 兜底 + 强制单调。
- **重要缺口**：音频侧**无时钟模型**，视频侧只在开 `--video-buffer` 时才估时钟偏移 → **scrcpy 不做音画同步**。
- **对 LoCoView**：设备侧编码层**可 1:1 照搬**（只需把 `DisplayManager` 反射换成 `MediaProjection.createVirtualDisplay`、音频源换成 `AudioPlaybackCaptureConfiguration`）。

### 4.6 webscreen — 把 scrcpy-server 塞进 Go 后端再重打成 WebRTC

- **是什么**：NAS 侧网页投屏；`SCRCPY_VERSION = "5.0.1"`，采集全靠 scrcpy-server（依赖 shell/adb/root），再把裸 H.264/H.265/Opus 重打成 WebRTC RTP。
- **采集层价值**：**零**（无 MediaProjection 直采）。
- **默认参数取向偏离上游**：`max_size=3840`、`max_fps=120`、`video_bit_rate="4M"`——「高帧率低码率」，**不要照抄**。
- **唯一必抄的教训**：`README.md:107` 记录自定义设备上 MediaCodec `0x80001001` 崩溃（硬编码 H.264 High Profile 所致），解法 `video_codec_options` 设 `profile=1`（Baseline）。
- **时间戳是明确的反面教材**：视频 RTP 时间戳二选一（墙钟 / `PTS*90/1000`），音频**完全不看 PTS**（固定 `+= 960`，偏差 >100ms 才硬重置）；`AVSync` 开关只是把两条 track 的 `streamID` 改成同一字符串——**不是时间戳对齐**。
- **对 LoCoView**：AGPL-3.0，**只读设计、不抄行**；可用结论仅「别硬编码 High Profile」与「音频不能不看 PTS」。

### 4.7 PushMi — 发送端主导时间轴的多音箱推送（批判性阅读）

- **是什么**：Android → 多台 MiPlay 音箱的音频推送 App + Rust 原生协议核心（`native/`，专有）。
- **可用结论（源码 + 其自述实测双重支撑）**：① **PTS 必须由样本计数产生，不能用墙钟**（`ptsUs = (index*PCM_FRAMES_PER_CHUNK + offsetSamples) * 1e6 / 48000`）；② `getTimestamp` **只做健康度测量**（`captureLagMs`/`backlogFrames`/`mediaLagMs`），不做时间轴；③ 有界队列 + 丢最旧 + 计数；④ **丢帧必须同时推进时间轴 offset**（否则永久落后）。
- **其自述真机数字**（仅为其文档记录，非本次实测）：`captureLagMs` 0/0.4/22 ms（min/avg/max）、`backlogFrames` 恒 3072 帧 = 64 ms、`mediaLagMs` 平均 −11 ms。
- **存疑项**：`SEND_LEAD_US = 150ms`、三档投影预留（250/400/600ms）——均为**调度公式差值 / 音箱自报遥测**，作者本人声明「不是声学测量」。
- **已知缺陷**：`rtsp.rs` 在 `want == 0` 时无条件跑满 2.5s；`AudioRecord` 缩容反射在公开 SDK **不存在**；灭屏后**静默少给帧**（媒体时间落后墙钟 4.6s，根因未定位）。
- **对 LoCoView**：**代码不可复制**（专有 + 仓库私有）；但其 `docs/*.md` 的实测记录与踩坑是可引用的「事实」。

### 4.8 Air2Mi — 只有管理端，无算法

- **是什么**：AirPlay2 → MiPlay 桥接的**分发/管理侧**；`engine/` 只有 metadata、`engine_source_commit`、sha256 与公钥（`engine/README.md:1-6` 明示「No Engine Python business source, River, Sender or receiver source is copied here」）。
- **可用内容**：`docs/ENGINE_CAPABILITIES.md` 的「真值/未知/不支持」三态能力表——对 LoCoView 的**诊断模块**有借鉴价值。
- **唯一数值**：`docs/TEST_REPORT.md:36`「首个实时 AAC 为 82.3 ms…不代表硬件音频已验证」。
- **对 LoCoView**：**无同步算法可抄**；MIT 只覆盖管理端。

### 4.9 FusionPlay — 最完整的时钟估计，但方向相反（接收端）

- **是什么**：Rust 实现的 AirPlay/MiPlay **接收端**，闭环做接收端到发送端的时钟跟随。
- **时钟链路**：UDP **40 字节定时包**（客户端写 `client_send`/`sequence`，服务端回填 `server_send`/`server_receive`）→ 每轮 10 样本、间隔 10ms → **中位裁剪**（取中间 50%）→ **32 点最小二乘直线**估相位与频偏（clamp ±500ppm）→ **至少 20 轮且跨度 ≥5s** 才拟合 → deadband 2ms、漂移修正窗 12s、速率修正上限 0.25% → 相位/速率各 0.25 平滑。
- **排程与丢帧**：`err = pts + TimeOffset − (server_now + output_latency)`；迟到丢帧门限起播 2ms / 运行中 25ms；缓冲目标 `max(800 − output_latency, 650)ms`。
- **自己声明的边界**：`MIPLAY_CLOCK_OBSERVER.md:45` 明确「算数残差为 0 只验证了内部字段自洽，**未建立声学多设备同步精度**」；且 Android 端**不做**桌面那套速率控制器、不硬丢运行中音频。
- **对 LoCoView**：「定时包 + 中位裁剪 + 线性回归估频偏 + 双平滑」是可复用的**通用时钟估计骨架**（自己实现）；但 `800/650ms`、`±0.25%`、`25ms` 等参数是为音箱调的，**参数完全重定**。

---

## 5. 可借鉴的设计

> 每条格式：**来源（仓库 + 文件 + 行/函数）→ 设计要点 → LoCoView 落地模块与做法**。全部为**设计借鉴**，不要求复制代码。

### 5.1 房间与身份

| # | 来源 | 设计要点 | LoCoView 落地 |
|---|---|---|---|
| B1 | ZViewer `backend-go/internal/room/handlers.go:87-130`（`AckResponse` + `ackRaw`） | 统一应答四字段 `success/message/code/data`；`data:null` 与「键缺失」是两件事，为此专门开旁路函数 | `core/network`：`sealed class Reply<T>`，必须支持**三形态**（有 data / `data=null` / 无 data）；`ErrCode` 用 enum，UI 文案从 enum 映射（**不要**比中文字符串） |
| B2 | ZViewer `internal/realtime/siohub.go:29-52` | 广播三态语义：`EmitRoom`（含发送者）/ `EmitRoomExcept`（不含）/ `EmitTo`（定向）；注释记录「用 EmitRoom 会让发起端收到自己刚发的状态，前端做乐观更新时来回抖」 | `room/server`：`enum class Scope { ALL, EXCEPT_SENDER, DIRECT(id) }`，**强制每个 send 调用点显式选 Scope**；聊天/弹幕 `ALL`、播放态/控制 `EXCEPT_SENDER`、审批回应 `DIRECT` |
| B3 | ZViewer `internal/room/handlers.go:586-613` | `request-join` 里按 `OwnerUserID` 直接恢复成房主，否则「房主刷新一次就变观众、房间里没人能控播」 | `room/membership`：`joinRoom(roomCode)` 时若本机 `hostToken` 匹配 → 走 `becomeHost()`；**必须支持房主回来夺回主控** |
| B4 | ZViewer `permission.go:40-52` + `playback_handlers.go:394-422` | 双闸 `requireHost` / `requireInRoom`，**一律从会话表反查，不读消息体里的 role** | `room/membership`：`PermissionGate.canHost(socketId)`；会话 = `socketId → RoomRole{Host,CoHost,Viewer}` 内存表 |
| B5 | ZViewer `state.go:627-681`（`permCacheTTL = 5s`）+ `permission.go:301-307`（变更即失效） | 权限缓存 5s，且 session 一变必须主动失效（注释：不失效则「撤了房管还能点 5s」） | `room/membership`：用 `MutableStateFlow<Set<Capability>>` 每会话一份，任命/转让/踢人时**同步**更新；**不要**引入 TTL 缓存 |
| B6 | ZViewer `useViewerStateSync.ts:283-296`（跳号检测）+ `useHostBroadcast.ts:46-49`（发送侧写 seq） | 单调 `seq`，`seq > lastSeq + 1` 即认定丢广播 → 用全量 state 覆盖并 `RequestState` 拉最新 | `core/network`：`SyncEnvelope(seq: Long, payload)`；TCP 不丢包但**会丢连接**，重连窗口内的广播必丢，这条是必需品 |
| B7 | ZViewer `useViewerStateSync.ts:297-310`（`isForceSync = payload.diff === undefined`）+ `services/state-merge.ts:18-41`（`restoreStateSnapshot`） | 全量 state + `diff` 双写；`diff` 字段**缺失**语义固定为「全量权威快照」；快照必须**整体替换而非 merge** | `core/network`：字段只增不改；Kotlin 用显式三态（缺键=不变 / `null`=清空），**不能靠 `null` 兼表两义** |
| B8 | ZViewer `useViewerList.ts:53-149` | 成员快照 + 事件增量兜底 + 30s 轮询 + `visibilitychange` 触发重拉 | `room/membership`：`MemberSnapshot(viewers, coHosts, mutedIds)`；Android 对应 `Lifecycle.Event.ON_RESUME` 重拉（比定时轮询省电） |
| B9 | ZViewer `viewer_handlers.go:139-147` + `moderator_guest.go:1-10` | 审批白名单持久化（批准过的设备免二次审批）；游客房管按 `socketId` 记账、断线即失效 | `room/membership`：`Set<DeviceFingerprint>` 存房主 DataStore；LoCoView **全员都是「游客」**，按 socketId/指纹记账是主路径 |
| B10 | SyncWatch `public/js/app.js:10807-10828` | 断线补发按 id 重叠**分页**（300 条/页、最多 10 页直到命中已知 id），比「固定重试 5 次」可靠 | `room/chat`：房主进程保留最近 N 条环形缓冲（N=200 对局域网足够），重连后 `pullSince(lastSeq)` 分页到重叠 |
| B11 | SyncWatch `public/js/network-quality-policy.js:8-46` | 网络质量状态机带**滞回**：连续 3 次异常才降级 / 连续 2 次正常才恢复；500ms 延迟阈值 | `core/diagnostics`：`QualityTracker`，**别用单次采样**判断质量 |

### 5.2 采集与编码

| # | 来源 | 设计要点 | LoCoView 落地 |
|---|---|---|---|
| B12 | scrcpy `video/ScreenCapture.java:133-134` + `video/SurfaceEncoder.java:127-134` | `configure(…ENCODE)` → `createInputSurface()` → `VirtualDisplay.create(…surface)` → `start()`；**零 CPU 拷贝、零 ImageReader、零 Bitmap** | `media/capture`：完全照做，只把 shell 用的 `DisplayManager` 反射换成 `MediaProjection.createVirtualDisplay` |
| B13 | scrcpy `SurfaceEncoder.java:352-355` | `Looper.prepare()`（注释：Some devices **Meizu** deadlock if the video encoding thread has no Looper） | `media/encoder`：**编码线程内必须调**（这条是硬坑，不是可选优化） |
| B14 | scrcpy `SurfaceEncoder.java:310-348` | 编码器配方：`KEY_LATENCY=1`、`KEY_PRIORITY=0`、`KEY_REPEAT_PREVIOUS_FRAME_AFTER=100ms`、`KEY_COLOR_RANGE=LIMITED`、`KEY_FRAME_RATE=60`（仅占位） | `media/encoder`：参数表见 §10.5 |
| B15 | ScreenStream `video/VideoEncoder.kt:86-102, 142-149, 245-249` | 设参数前先**探测能力**：`isBitrateModeSupported(CBR)` 再设 CBR，profile/level 设失败**重试 AUTO**；码率先 `coerceIn(bitrateRange)` 再下发 | `media/encoder`：`EncoderCapability` 探测层，避免设备差异导致 `configure` 失败 |
| B16 | RootEncoder `video/VideoEncoder.java:176-178` | 色彩三件套 `KEY_COLOR_STANDARD=BT709` / `KEY_COLOR_TRANSFER=SDR_VIDEO` / `KEY_COLOR_RANGE=LIMITED`（不设会变 smpte170m/bt470bg 导致播放器判错） | `media/encoder`：显式设置；同时**不要**依赖 `KEY_ROTATION`（同文件 `:162` 注释「ignored by most encoders」） |
| B17 | ScreenStream `RtspStreamingService.kt:279-288` | Surface 重配六步：`surface=null` → `stop` → `prepare` → `resize` → 重新 attach → `release` 旧 Surface → `start` | `media/capture`：旋转/分辨率变化不黑屏的标准序列 |
| B18 | ScreenStream `audio/AudioCapture.kt:92-113, 246-277` | 音频**预检**（同 config 建临时 `AudioRecord` 验 `STATE_INITIALIZED`）；运行中错误分级：`ERROR_BAD_VALUE` 重建重试一次、`ERROR_DEAD_OBJECT` 上报退出、teardown 期间直接 break | `media/capture`：提前失败优于运行中崩 |
| B19 | ScreenStream `session/topology/SessionTopology.kt:871` | `onCapturedContentResize` 的权威性**按 API 版本区分**（`>= UPSIDE_DOWN_CAKE` 才可信） | `media/capture`：API 34+ 用回调几何；API 33 及以下用 `DisplayManager` metrics |
| B20 | ScreenStream `audio/AudioCapture.kt:40-54` / RootEncoder `InternalAudioSource.kt:70-73` | `AudioPlaybackCaptureConfiguration.Builder(projection).addMatchingUsage(MEDIA/GAME/UNKNOWN)` | `media/capture`：必须这三种 usage 全加（播放器 `USAGE_UNKNOWN` 很常见） |

### 5.3 传输与分发

| # | 来源 | 设计要点 | LoCoView 落地 |
|---|---|---|---|
| B21 | ScreenStream `rtsp/server/RtspServerConnection.kt:180-228` | **每客户端独立有界队列 + 独立序列号**；`trySend` 失败时：关键帧**清空队列硬插**、非关键帧直接丢；音频**总是驱逐最老**保证不断流 | `media/transport`：这是「无中心服务器 + 局域网多观看者」唯一现成范式 |
| B22 | ScreenStream `rtsp/server/Blobs.kt:6-48` | `SharedBuffer` 引用计数（`AtomicInteger` + CAS 归零回收）+ `ByteArrayPool` 按 4K/8K/…/2M 分桶、每桶上限 32 | `media/transport`：一份编码数据喂 N 个观看者、避免 N 倍拷贝；分桶降 GC |
| B23 | ScreenStream `RtspServerConnection.kt:466-470, 508, 597-600` | 新客户端 `waitingForKeyframe=true` → 丢非关键帧直到首个 IDR → 主动 `requestKeyFrame()`；参数变化时清 packetizer/队列并重置该标志 | `media/transport` + `media/encoder`：观看者 join 不花屏 |
| B24 | SyncWatch `server/index.js:4700-4745`（`queueScreenFrameForSocket`） | **单帧 in-flight + 新帧覆盖待发帧**（`delivery.pending = packet`）+ ack 超时 | `media/transport`：TCP/UDP 上都**不要**用无界队列；`Channel(capacity = 1, onBufferOverflow = DROP_OLDEST)` |
| B25 | scrcpy `app/src/scrcpy.c:52` + `video_regulator.c:257-274` | 背压：`SC_BACKPRESSURE_THRESHOLD 8`，队列超 8 帧**阻塞生产者**；`decoder.c:193-196` 在解包前就反压 | `media/transport`：端到端延迟有上限的根本机制，否则观看者端延迟随抖动累积 |
| B26 | scrcpy `app/src/frame_buffer.c:22-63` + `screen.c:481-507` | **1 深帧缓冲**：`swap_frames` 覆盖未消费帧；UI 来不及渲染 → 静默丢帧并计入 skipped，**不重复投递事件** | `media/renderer`：`SurfaceView` + 单槽 + `requestRender` |
| B27 | scrcpy `video_regulator.c:64-99` | 延迟投递的 `deadline` 有 `now + delay` **上限**（落后帧不排长队），且首帧 `first_frame_asap` 绕过延迟 | `sync/video`：两种模式（实时/同步）都能用 |

### 5.4 时间戳与同步

| # | 来源 | 设计要点 | LoCoView 落地 |
|---|---|---|---|
| B28 | scrcpy `audio/AudioRecordReader.java:29-66` | 音频 PTS：`getTimestamp(TIMEBASE_MONOTONIC)` → 纳秒/1000；**去重**（`nanoTime != previous`）→ **失败用 `nextPts` 递推兜底** → 按字节数算时长 → **强制单调**（至少 +1 样本） | `media/capture` + `sync/clock`：四个细节全部要抄（缺任一条都会导致时间轴停滞或倒流） |
| B29 | RootEncoder `audio/AudioEncoder.java:161-162` | 音频 PTS 按包长**逐包累加**（`size/(rate*channels*2)*1e6`），误差 >500ms 才重置——比每包软件打点平滑 | `sync/audio`：包级平滑的首选做法 |
| B30 | PushMi `audio/AudioPipeline.kt:258-273` + `AacEncoder.kt:281-282` | **PTS 由样本计数产生**（`(index*CHUNK + offsetSamples)*1e6/48000`），墙钟不参与时间轴 | `sync/audio`：发送端主导时间轴的正确形态（与 scrcpy 相反，见 §10.4 说明） |
| B31 | PushMi `audio/AudioPipeline.kt:240-254, 308-323, 336-369` | **丢帧必须记账**：捕获层丢弃 → `timelineOffsetSamples`；编码层丢弃 → CAS 只计一次并推进 offset；`fillTimelineGap()` 补缺口 | `sync/audio`：只要允许丢任何一段音频，就必须把「丢了多少采样」记进时间轴——否则永久落后（分册记录曾差 1024ms） |
| B32 | PushMi `capture/AudioCapture.kt:438-456` | `getTimestamp` **只做健康度**：`lastCaptureLagMs`、`lastBacklogFrames = framePosition − framesReadTotal` | `core/diagnostics`：把「采集是不是延迟主因」变成可观测指标 |
| B33 | ZViewer `playback-memory/hooks/useServerHeartbeat.ts:275-320` + `services/seek-strategy.ts:15-49` | 四档退化 `0 忽略 / 1 软同步(+0.1 封顶 2.0) / 2 硬 seek(>6s) / 3 重建(15s 零推进, 30s 冷却)`；阈值按倍速自适应 `max(3, rate*0.5)` | `sync/video`：`sealed class SyncAction`，判定做成**纯函数**便于单测 |
| B34 | scrcpy `app/src/clock.c:9-38` | 32 点加权平均估「收到时刻 − 流 PTS」偏移（只估相位、**不估频偏**） | `sync/clock`：最小可用版本；要估频偏需上 FusionPlay 的线性回归 |
| B35 | FusionPlay `media.rs:498-580, 723-843` | **四时间戳定时包**（client_send / server_receive / server_send / client_recv）+ 中位裁剪（中间 50%）+ 32 点最小二乘 + 至少 20 轮且跨度 ≥5s + 相位/速率双平滑 | `sync/clock`：LoCoView 跨设备时钟的骨架（**参数全部重定**） |
| B36 | scrcpy `audio_regulator.c:321-361` | 水位补偿环：每 1 秒重算，`diff = target − avg`；门限开 ±4ms、关 ±1ms；`distance = 4s`、**速率补偿上限 2%**，靠重采样实现 | `sync/audio`：**漂移用速率消化**的直接依据（Java 侧需自写重采样，见 §11-V6） |
| B37 | scrcpy `audio_regulator.c:147-169` | **不连续检测：PTS 跳变 > 100ms 就重建缓冲并清补偿**（「typically because silence packets were not captured」） | `sync/audio`：静音时 PlaybackCapture 不产生包 → 音频 PTS 天然跳变，必须显式处理 |
| B38 | ZViewer `transport_delay.go:17-59` | 传输延迟补偿 `clamp(0, 1.5s, now − srcTs) * rate`（仅播放中），防时钟跳变导致进度回拨 | `sync/clock`：**语义要改**——LoCoView 无「客户端→服务器」RTT，改为补「采集→编码→发送」本机管线延迟，仍要 clamp |

### 5.5 UI 交互

| # | 来源 | 设计要点 | LoCoView 落地 |
|---|---|---|---|
| B39 | ZViewer `sync_handlers.go:39-58, 183-235, 255-256` | 观众申请 / 房主审批三类同构（seek / pause / play）；**房主同意时房主端已自己执行并广播 control，服务端只转发结果、不再动播放状态** | `room/membership` + `sync/video`：避免服务端与房主**双写**；Compose 侧申请按钮 → 等 `*-response` |
| B40 | ZViewer `components/CommentPanel.tsx:184-215` | 自己回显用「同文 + 10s TTL」吞掉自己那条；前端按 `id` 去重 | `room/chat` + `feature:room`：Compose 消息列表按 `(senderId, seq)` 去重（无需 UUID） |
| B41 | ZViewer `playback-memory/hooks/useServerHeartbeat.ts:159-193` | 房主重连过渡：`diff > 10s` 提示「即将同步」并**延迟 2s 再 seek**（避免突兀），`≤10s` 走软同步 | `sync/video` + `feature:player`：重连 UX 三态（追击中/已同步/重建中） |
| B42 | ZViewer `playback-memory/hooks/useServerHeartbeat.ts:232-256` | 卡死看门狗：15s 零推进 → 重载，30s 冷却（防「心跳反复硬 seek 无限转圈」） | `sync/video`：必须有冷却，否则重载风暴 |

---

## 6. 不适合 LoCoView 的设计

> 每条给出**具体约束**（无中心服务器 / 无 root / 无 WebRTC / 浏览器语义 / 许可证 / 过度设计），并给替代方案。

| # | 不适用项 | 来源 | 为什么不适合 | LoCoView 替代 |
|---|---|---|---|---|
| X1 | **中心服务器 + 多房间 + 管理端**：`create-room` 落库、`admin-close-room`、`internal/{instance,nms,store}`、16 张表 | ZViewer | **无中心服务器**；房主手机即服务端，物理上只有 1 个房间。DB 会让 APK 变重、增加闪存写入寿命与清理负担 | 房间对象是**进程内单例** `RoomSession`；无 admin/root 角色、无 OBS/NMS/多实例；状态纯内存 + 可选 DataStore 崩溃快照 |
| X2 | **JWT / httpOnly cookie / bcrypt / 注册登录 / 游客 token** | ZViewer `auth/tokens.go`、`handlers.go:280-289` | 无注册登录、无公网、无中心鉴权；JWT 的密钥/刷新/吊销在「同一 WiFi 下当面扫码」场景是纯负担 | 6 位房间码（去易混字符）+ **一次性握手 nonce**（房主屏幕/二维码）；口令只做「防隔壁误连」，用 MessageDigest+salt 或明文对比 |
| X3 | **WebRTC / Piik / LiveKit / SDP·ICE·STUN 信令** | ZViewer `internal/share/{forwarding,sfu}`、`piik-signal/protocol.ts`；ScreenStream `streaming/webrtc*` | **无公网、无 STUN/TURN、无 SFU**；Android 上要么带 libwebrtc（几十 MB），要么走 ExoPlayer 接不上。ScreenStream 的 `AGENTS.md` 直接把 WebRTC 标为需信令服务器的 "Global" 模式 | 自建二进制帧协议（长度前缀 + 类型 + 序号 + 时间戳）；**星型拓扑**天然成立（房主是唯一上行源） |
| X4a | `window.location.reload()` 恢复房主身份 | ZViewer `screen-sharing/hooks/useJoinRoom.ts:154-164` | **浏览器语义**；Android 单 Activity + Compose，reload = 进程重启，丢采集会话 | `ViewModel` 持 `RoomUiState`；身份恢复走 `RoomSession.restore()`，**不重建 Activity** |
| X4b | `sessionStorage.getItem('zcontrol-host-room')` | ZViewer `RoomPage.tsx:54-75` | **浏览器专有** | DataStore + 本机 `hostToken`（参考 SyncWatch `MobileServerService.ensureHostToken`） |
| X4c | `restoreStateSnapshot` 依赖 JS `undefined` 语义 | ZViewer `services/state-merge.ts:1-41` | Kotlin 的 `null` 同时承担「缺失」与「清空」 | 显式三态 `Field.Absent / Cleared / Value(v)`；或简单点：**全量快照 + 版本号**，永不做 diff 合并 |
| X4d | 计数式 `suppressEventsRef` + 5 分钟租约安全阀 | ZViewer `suppression.ts:1-78` | 为绕开 JS 单线程 ref 与 hooks 生命周期；手工计数是**事故来源**（注释记录过「永久抑制 → 观众不再跟随房主」） | Kotlin **结构化并发**：抑制 = 持有一个 `Mutex`，`withLock` 自动释放，超时用 `withTimeout`。**不要移植手工计数** |
| X5 | **DB 持久化播放状态**（2s/10s 双节流） | ZViewer `playback_write.go:17-23` | 房主手机不需要跨重启记住「看到第几秒」，写 DB 只增加故障面 | 播放状态纯内存；仅 `onStop`/崩溃前写一次 DataStore 供 UX 提示，**不参与同步逻辑** |
| X6 | 每 2s 向全房间序列化**全量 state** | ZViewer `broadcaster.go:123-158` | 浏览器 + N 观众下是热点；LoCoView 观众 ≤ 10、局域网带宽够，**问题在 CPU 与 GC** | 心跳**只发轻量三元组** `(isPlaying, positionMs, rate)`；全量 state 只在「源变化/强制同步」时发 |
| X7 | 观众互助转发 / 拓扑优化 / SFU 中转 | ZViewer `share/forwarding`、`protocol.ts:100-120` | 树形转发省房主上行，但**每个中继观众要解码再编码**（手机 CPU/电量），故障传播难排查 | 房主单上行直发所有观众；带宽不够**先降码率/帧率**，不做拓扑 |
| X8 | libass / JASSUB wasm 字幕渲染（FriBiDi **LGPL-2.1-or-later**） | ZViewer `THIRD-PARTY-NOTICES.md` | ① 引入 LGPL 义务；② wasm 在 Android 上既慢又无意义 | 屏幕共享场景**没有独立字幕轨**（已烧进画面）；预留本地视频源时用 Compose `Canvas`/`Text` 或 ExoPlayer 字幕 API |
| X9 | Live2D 15Hz 指针广播 / 一起听 / 语音 RTC / CLI 代理 | ZViewer `live2d_state.go`、`music_handlers.go`、`voice_handlers.go` | 与产品定位无关 | 直接删除。若将来做「表情弹幕」，可回看 `live2d_state.go` 的合并下行思路 |
| X10 | `roomPermissionMatrix` 四级角色矩阵 | ZViewer `permission.go:210-266` | 无账号体系 → 没有 admin/user/guest 之分 | 三级能力：`Host` / `CoHost` / `Viewer`，用 `Set<Capability>` |
| X11 | `screen-capture-engine` 的 **JPEG + `glReadPixels`** 主路径 | ScreenStream `FrameworkJpegProduction.kt` | **有 CPU 像素读回**，违反「禁 CPU 像素拷贝」；JPEG 不适观影 | 走 H.264 硬编 + Surface 直通 |
| X12 | **ImageReader 逐帧** | 两仓 0 命中（本来就是被禁路径） | 违反硬约束；且 `Image.getTimestamp` 路径不可用 | `VirtualDisplay` + `InputSurface` 直通（§10.1） |
| X13 | RootEncoder `GenericStream` 传输层 | RootEncoder `generic/GenericStream.kt`、`RtspClient.kt` | **纯推流客户端**，只连一个服务端，无多客户端能力 | 参考 ScreenStream 的 `RtspServer` + `RtspServerConnection` 架构 |
| X14 | PlaybackCapture 的 `AudioRecord` 上启用 **AEC/NS/AGC** | ScreenStream `AudioCapture.kt:328-343`、RootEncoder `MicrophoneManager.java:168-170` | 这些 effect 为麦克风设计，挂在 PlaybackCapture 上**通常无效**，且初始化异常会让**整个内部音频启动失败**（ScreenStream 直接抛 `IllegalArgumentException`） | 内部音频路径**默认不启用** AEC/NS/AGC，做成可选开关（与两参考项目默认行为不同，属本方改进） |
| X15 | ScreenStream 的模块化结构与「证明式」所有权模型（`VirtualDisplayDetachProof`/`ReleaseProof`、`SessionCoordinator` 数千行） | ScreenStream `SessionCoordinator.kt`、`ProjectionOwner.kt` | 过度工程：为可测试性付出巨大复杂度 | 自有骨架 + 简单状态机 + **幂等 stop** |
| X16 | `MTU = 1028` | ScreenStream `rtsp/packets/BaseRtpPacket.kt:15` | 过保守（成本 = 包数变多）；RootEncoder 的 UDP/TS 路径用 `Constants.MTU = 1500` | 局域网先按 **1200–1400** 起步，按实测丢包再调【推断】 |
| X17 | 复用 consent Intent | ScreenStream `ScreenCaptureAccessImpl.kt:112, 198` | **API 34+ 平台不允许**（每次 session 必须重新授权） | 每次采集会话都走授权流程（§8.2） |
| X18 | ScreenStream 音频「每 buffer 打一次软件时间戳」 | `audio/AudioCapture.kt:232` | 粒度约一个 buffer（40ms）、阻塞 `read()` 抖动直接污染 PTS | 用 scrcpy 的 `getTimestamp` + 包长累加（§5.4 B28/B29） |
| X19 | PushMi 的 `AudioRecord` **buffer 缩容反射** | PushMi `CAPTURE_BACKLOG_FIX_20261114.md:8-15` | 反射的 `available`/`getBufferCapacityInFrames`/`setBufferSizeInFrames` 在标准 SDK 与真机探测中**均不存在**，「缩缓冲」静默失效 | **不要写这套反射**。`javap android.media.AudioRecord` 只有 `getBufferSizeInFrames`（since 23），无 setter |
| X20 | PushMi 的 2.5s 级握手等待（`rtsp.rs` 在 `want == 0` 时跑满 50×50ms） | PushMi `ONE_SECOND_JOIN_REVIEW_20261114.md:5-11` | **已确认缺陷**；观看者加入会直接吃 2.5s | 加入流程必须有显式超时上限与「先给关键帧」路径 |
| X21 | FusionPlay 的 `800/650ms` 缓冲目标、`±0.25%` 速率修正、`25ms` 运行中迟到丢帧门限 | FusionPlay `media.rs:2213-2232` | 为「MiPlay 音箱 + 音频接收」调的，与「20ms 音画 + 局域网视频」不是一个量级 | 只借骨架，参数完全重定 |
| X22 | webscreen 的 `useLocalTimestamp` / 音频固定 `+= 960` / `AVSync` 只统一 streamID | webscreen `streamAgent/streaming.go:52-130`、`webRTCManager.go:628-639` | 音视频是**两套互不相关的时间轴**，`AVSync` 不是时间戳对齐 | 判「不可用」；必须单一媒体时间轴（§10.4） |
| X23 | webscreen 默认参数 `max_size=3840 / max_fps=120 / video_bit_rate=4M` | webscreen `sdriver/scrcpy/driver.go:200-225` | 「高帧率低码率」取向偏离上游，会牺牲画质与稳定性 | 按 §10.5 的参数表 |
| X24 | 硬编码 H.264 High Profile | webscreen `README.md:107`（`0x80001001` 崩溃） | 自定义设备上 `MediaCodec` 直接崩 | **默认 Baseline**，profile/level 设失败重试 AUTO（§10.5） |
| X25 | 引入 `--video-buffer` 式大缓冲 | scrcpy 选项 | 与 20/50ms 目标冲突 | 实时模式零缓冲；仅「同步模式」可考虑，且必须带 `now+delay` 上限 |

---

## 7. 许可证及代码复用限制

### 7.1 许可证全表（逐字核实）

| 项目 | 文件 / 行数 | 首行原文要点 | SPDX | 可复制代码？ |
|---|---|---|---|---|
| **ScreenStream** | `LICENSE` / 21 | `The MIT License (MIT)`；`Copyright (c) 2016 Dmytro Kryvoruchko` | **MIT** | ✅ **可以**（含商用、闭源） |
| **RootEncoder** | `LICENSE.txt` / 201 | `Apache License Version 2.0, January 2004`；各文件头 `Copyright (C) 2024 pedroSG94` | **Apache-2.0** | ✅ **可以** |
| **scrcpy** | `LICENSE` / 204 | `Apache License`；`:190-191` `Copyright (C) 2018 Genymobile` / `2018-2026 Romain Vimont`；仓库根无独立 `NOTICE` | **Apache-2.0** | ✅ **可以** |
| **ZViewer** | `LICENSE` / 20 | `MIT License`；`Copyright (c) 2025 Zero-wyc` | **MIT** | ✅ **可以** |
| **SyncWatch** | `LICENSE` / 201 + `NOTICE` / 5 | `Apache License Version 2.0`；`NOTICE`：`SyncWatch同步观影 / Copyright 2026 xuan` | **Apache-2.0** | ✅ **可以** |
| **webscreen** | `LICENSE` / 660 | `GNU AFFERO GENERAL PUBLIC LICENSE / Version 3` | **AGPL-3.0** | ❌ **不可以** |
| **FusionPlay** | `LICENSE` / 661 | `GNU AFFERO GENERAL PUBLIC LICENSE / Version 3`；自述 `AGPL-3.0-only`；`vendor/shairplay` = LGPL-3.0-or-later（个别文件 `GPL-3.0-only`） | **AGPL-3.0-only** | ❌ **不可以** |
| **PushMi** | 根目录**无** `LICENSE`；`native/LICENSE-PROPRIETARY` / 25 | `PushMi Native Core — Proprietary License` / `All rights reserved` / `They are NOT open source.` / 禁止 `copy, modify, distribute, sublicense, reverse engineer` | **Proprietary** | ❌ **不可以** |
| **Air2Mi** | `LICENSE` / 9 | `MIT License`；`Copyright (c) 2026 Air2Mi contributors` | **MIT** | ⚠️ 可以，但**仓库内无相关算法**（引擎为二进制引用） |

### 7.2 各许可证下的具体义务

| 项目 | copyleft？ | 若复制代码，LoCoView 必须做什么 |
|---|---|---|
| MIT（ScreenStream、ZViewer） | **否** | 保留版权声明 + 许可全文；文件头注明 `Portions derived from <项目> (c) <年份> <作者>, MIT License` |
| Apache-2.0（RootEncoder、scrcpy、SyncWatch） | **否** | ① 保留版权与许可副本；② **保留 `NOTICE` 原文**（SyncWatch 有 NOTICE；scrcpy/ RootEncoder 根目录无独立 NOTICE，按 `LICENSE` 版权行署名）；③ **修改过的文件需显著标注**（§4(b)）；④ 不得暗示商标授权（§6） |
| AGPL-3.0（webscreen、FusionPlay） | **是（网络交互亦触发）** | AGPL §13 要求「通过网络交互的用户可获取源码」，**传染整个 LoCoView 分发形态**。即使只复制 20 行也可能被认定衍生作品。**必须完全隔离**（不复制任何代码行、不复制注释/常量名/函数结构） |
| Proprietary（PushMi） | — | **不可复制任何实现**（Kotlin 与 Rust 都不行）；`docs/*.md` 中的实测数字与踩坑记录属「事实」，**可引用并注明来源** |
| MIT 但无算法（Air2Mi） | **否** | 复制也无收益（仓库不含音频引擎源码，MIT 只覆盖管理端） |

> **ZViewer 的例外**：其主许可 MIT，但字幕链路的 **FriBiDi = LGPL-2.1-or-later**（`THIRD-PARTY-NOTICES.md`「LGPL 义务如何履行」一节）。**只要不搬字幕渲染那套 wasm，就没有 LGPL 牵连**。LoCoView 已决定不搬（§6 X8）。

### 7.3 三条必须写进开发纪律的结论

| # | 结论 | 依据 |
|---|---|---|
| L1 | **协议与交互设计（事件表、字段名、状态机、阈值）本身不受版权保护**（思想/接口/事实），借鉴无需署名 —— 但仍建议在本文与 `THIRD_PARTY_NOTICES.md` 列出处 | R01 §9 结论 1【推断】 |
| L2 | **一旦复制代码（哪怕 20 行由 Go / Java / Rust 翻译成 Kotlin）**，就落进对应许可的署名义务。MIT 与 Apache-2.0 **兼容**（MIT 代码可并入 Apache-2.0 项目，反之不行） | R01 §9 结论 2【推断】 |
| L3 | **代码来源只认可复制的那 5 个仓库**：ScreenStream / RootEncoder / scrcpy / ZViewer / SyncWatch。**Snippet 级复用收敛在少数工具类**（FU-A 分片、STAP-A 组装、`GlTimestamp` 钳制、音频 PTS 修正），便于审计 | R02 §8、R03 §13.1 |

### 7.4 LoCoView 许可证结论与待办

| 项 | 结论 |
|---|---|
| **主许可选择** | **LoCoView 采用 Apache-2.0**。理由：① 要并入 Apache-2.0 的 SyncWatch/ RootEncoder/ scrcpy 片段；② 未来可能引入 Apache 系依赖（Media3 等）；③ Apache-2.0 可吸收 MIT 代码（单向兼容），反之不行【推断】 |
| **必须交付的三个文件** | ① `LICENSE`（Apache-2.0 全文）；② `NOTICE`（含 SyncWatch NOTICE 原文 + ZViewer/ScreenStream 版权行）；③ **`THIRD_PARTY_NOTICES.md`**（列 Media3 / Compose / 以及所有「借鉴设计」的来源仓库与 commit） |
| **`THIRD_PARTY_NOTICES.md` 必列内容** | 9 个参考仓库的「仓库 URL + commit + 许可证 + 引用方式（复制代码 / 仅借鉴设计 / 仅引用文档）」；即使**不复制代码也建议写** |
| **绝对不要引入** | webscreen、FusionPlay（AGPL）；PushMi（专有）；ZViewer 的 `jassub-worker*.wasm`（LGPL 链）；任何 GPL 组件 |
| **当前状态（本次核实）** | 仓库根目录**尚无** `LICENSE` / `NOTICE` / `THIRD_PARTY_NOTICES.md` → **待补** |

---

## 8. Android 平台限制

### 8.1 权限矩阵（源：ScreenStream `streaming/rtsp/src/main/AndroidManifest.xml`）

| 权限 | API | 授予方式 | LoCoView 是否需要 | 缺了会怎样 |
|---|---|---|---|---|
| `INTERNET` | 1 | 普通 | ✅ 必需 | 无法建 socket |
| `ACCESS_LOCAL_NETWORK` | **36** | **运行时**（Android 16 新增） | ✅ 必需（targetSdk 36） | 局域网收发被拒（**bind vs connect 的实际行为待验证**，见 §11-V5） |
| `ACCESS_NETWORK_STATE` | 1 | 普通 | ✅ 建议 | 无法判断网络类型/状态 |
| `CHANGE_WIFI_MULTICAST_STATE` | 1 | 普通 | 视发现方案（mDNS/组播） | 组播发现可能失效 |
| `POST_NOTIFICATIONS` | 33 | **运行时** | ✅ 必需 | 前台服务通知不可见（用户无法感知正在采集） |
| `FOREGROUND_SERVICE` | 28 | 普通 | ✅ 必需 | 无法起前台服务 |
| `FOREGROUND_SERVICE_MEDIA_PROJECTION` | **34** | 普通 | ✅ **必需** | `createVirtualDisplay` 抛 `SecurityException` |
| `FOREGROUND_SERVICE_MICROPHONE` | 34 | 普通 | 仅麦克风模式 | 声明 `microphone` type 却缺此权限 → 启动失败 |
| `FOREGROUND_SERVICE_SPECIAL_USE` | 34 | 普通 + `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` 说明 | 视是否需要「后台继续监听局域网端口」 | 后台常驻受限 |
| `RECORD_AUDIO` | 1 | **运行时** | ✅ 内部音频采集**必需** | 无法建 `AudioRecord` |
| `MODIFY_AUDIO_SETTINGS` | 1 | 普通 | ✅ 建议 | 音频路由/策略调整受限 |
| `WAKE_LOCK` | 1 | 普通 | ✅ 建议 | 长时推流易被休眠打断 |
| `TURN_SCREEN_ON` | 1 | 普通（特殊用途受限） | 可选 | 无法亮屏 |

> `startForeground` 的类型位组合（ScreenStream `StreamingModuleService.kt:139-143`【源码实证】）：`FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION`，按需 or 上 `FOREGROUND_SERVICE_TYPE_MICROPHONE`（API 30+）。**`mediaProjection` type + `FOREGROUND_SERVICE_MEDIA_PROJECTION` 是采集前置条件。**

### 8.2 MediaProjection 各版本差异（**顺序不可颠倒**）

| API / 版本 | 关键差异 | 证据 |
|---|---|---|
| 29（minSdk） | `getMediaProjection` 可用；`AudioPlaybackCaptureConfiguration` 可用；`getTimestamp(TIMEBASE_MONOTONIC)` 可用（API 24+） | R02 §2.1、§5.4【官方文档】 |
| 30–33 | **可复用已保存的 consent Intent** 再次 `getMediaProjection()`（`SDK_INT in N..TIRAMISU` 分支） | R02 §2.2【源码实证】`ScreenCaptureAccessImpl.kt:112, 198` |
| **34（Android 14）** | ① **每次 capture session 必须重新授权**，consent 结果不得留给下一 session；② **一个 projection 实例只能建一个 VirtualDisplay**；③ manifest 必须声明 `FOREGROUND_SERVICE_MEDIA_PROJECTION` + `foregroundServiceType="mediaProjection"`；④ 必须「先征得同意 → 起前台服务 → 再 `getMediaProjection()`」；⑤ 无参 `createScreenCaptureIntent()` 已默认允许用户选「整个屏幕 / 单个应用窗口」 | R02 §0-6、§2.2、§2.3【官方文档】+【源码实证】 |
| **35（Android 15）** | ① **锁屏会自动停止正在进行的屏幕投影** → 必须处理 `MediaProjection.Callback.onStop()` 并引导重授权；② 应用窗口共享全面可用；③ 兼容性开关 `OVERRIDE_DISABLE_MEDIA_PROJECTION_SINGLE_APP_OPTION` 可强制只给全屏（**不建议开**） | R02 §2.5【官方文档】 |
| **36（targetSdk）** | 新增**运行时**权限 `ACCESS_LOCAL_NETWORK` | R02 §0-8、§2.3【源码实证】 |

**授权与获取的正确序列**（R02 §2.6 给出 LoCoView 版代码）：`createScreenCaptureIntent()`（34+ 传 `createConfigForUserChoice()`）→ 用户同意 → **先 `startForegroundService` 并在服务内 `startForeground(id, n, MEDIA_PROJECTION)`** → 再 `getMediaProjection()` → `registerCallback` → `createVirtualDisplay`。ScreenStream 对「前台刚起来、`getMediaProjection` 被 `SecurityException` 拒」提供 **500ms 级重试窗口**。

**收尾顺序**：`display.release()` → `unregisterCallback` → `projection.stop()`（`ProjectionPlatform.kt:57-67`）【源码实证】。

**回调驱动 + 幂等**：ScreenStream 的 `onStop` 用 `callbacksAllowed: AtomicBoolean` 丢弃陈旧回调，再由 `SessionCoordinator` 统一收口（`ProjectionOwner.kt:118-127`）。

**几何变化**：`onCapturedContentResize(w,h)` 仅 API 34+ 权威；`onCapturedContentVisibilityChanged(isVisible)` 可感知被共享窗口是否可见（用于暂停推流）。

### 8.3 内部音频采集限制（Android 平台的硬规则）

| 限制 | 内容 | 依据 |
|---|---|---|
| **USAGE 白名单（平台固定）** | 只有 `USAGE_UNKNOWN` / `USAGE_GAME` / `USAGE_MEDIA` 三种可被捕获；`USAGE_VOICE_COMMUNICATION`、`USAGE_ALARM`、`USAGE_NOTIFICATION` 等**永远抓不到** | R02 §5.5(1)【官方文档】 |
| **三条同时满足才能捕获** | ① 播放器 `usage` ∈ 白名单；② App 级或单播放器级 `allowedCapturePolicy` 为 `ALLOW_CAPTURE_BY_ALL`（**取最严格者**）；③ manifest `android:allowAudioPlaybackCapture="true"`（或未设置且 targetSdk ≥ Q） | R02 §5.5(6)【官方文档】 |
| **必须同一用户配置文件** | 工作资料 ↔ 个人资料互相抓不到 | 同上 |
| **已知抓不到** | Netflix / Spotify 等 DRM 内容、多数视频通话、`USAGE_VOICE_COMMUNICATION` 类 | R02 §5.5(6) |
| **失败是静默的** | `AudioRecord` 能起，但 `read()` 返回全 0 或极小音量 → **必须做能量检测**并提示「该应用禁止被捕获」 | R02 §5.5(6)【推断】 |
| **不自激** | PlaybackCapture 捕获的是「其他 App（及自己）的播放混音」，**不是麦克风**；仅「共享观影 + 本机不外放」时无需 AEC | R02 §5.5(5) |
| **防自激（另一侧）** | 房主若边采集边本机播放，需对自身播放器设 `ALLOW_CAPTURE_BY_NONE` | R02 §5.5(5)【官方文档+推断】 |
| **前置条件** | `RECORD_AUDIO` + `mediaProjection` 前台服务类型 | R02 §2.3 |

### 8.4 FLAG_SECURE 与受保护内容

| 项 | 内容 | 依据 |
|---|---|---|
| 平台行为 | 「Android may omit protected content, including windows marked `FLAG_SECURE`」，ScreenStream 在文档中明示这是**采集引擎的能力边界**（不是 bug） | ScreenStream `screen-capture-engine/README.md:88`、`docs/usage.md:31`【文档】 |
| 对 LoCoView 的影响 | 被共享窗口若带 `FLAG_SECURE`（部分播放器/DRM 页），`VirtualDisplay` 输出会**缺帧或黑屏**，且是**静默的** | 【推断】 |
| 需要的产品处理 | 采集后做「全黑 / 极低熵」检测并提示；`onCapturedContentVisibilityChanged` 可作辅助信号 | 【推断】 |
| 具体表现（哪些播放器会带、缺帧还是黑屏） | **待验证** | §11-V12 |

### 8.5 后台与生命周期限制

| 限制 | 内容 | 依据 |
|---|---|---|
| **前台服务类型必填** | 采集必须有 `mediaProjection` type；缺失即 `SecurityException` | R02 §2.3【官方文档】 |
| **锁屏停止投影** | Android 15 起锁屏会自动停止 → 必须处理 `onStop` + 引导重授权 | R02 §2.5【官方文档】 |
| **后台继续监听端口** | 需 `specialUse` type + `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` 说明字符串 | R02 §2.3【源码实证】 |
| **灭屏少给帧** | PushMi 观测到灭屏约 6 分钟后 `mediaLagMs` 从 0 涨到 **+4598ms**，同时 `dropped=0`、`fedFrames==encodedFrames`、`capDroppedFrames=0`；**根因至今未定位** | PushMi `PLAYBACK_LATENCY_ANALYSIS.md:82-97`、`AUDIO_LATENCY_SYNC_REVIEW_20261111.md:62-68`【文档】 |
| **采集线程 Looper** | 编码线程无 Looper 时部分设备（魅族）死锁 → 必须 `Looper.prepare()` | scrcpy `SurfaceEncoder.java:352-355`【源码实证】 |

### 8.6 电量与热

| 项 | 现状 |
|---|---|
| 分册中与功耗相关的**唯一**实质结论 | ① ScreenStream 的分发架构支持「一份编码喂 N 客户端」，避免 N 倍编码（间接省电）；② 观众互助/中继转发会让**中继观众解码再编码**，是明确的耗电与发热代价，故不采用（§6 X7） |
| **明确缺失** | 三份分册**均未提供**功耗（mA）、温控阈值、长时间推流的热降频数据。任何「XX 分钟温控」「功耗 ≤ XX」的说法都**无出处** |
| 处理 | 列为 §11 待验证项（需要真机验证）；诊断模块（`core/diagnostics`）应把 `thermal status`、编码器实际帧率、丢帧率、码率一起上报，而不是只报帧率 |

---

## 9. 候选技术方案

### 9.1 媒体传输：WebRTC vs 原生 RTP vs 自定义信封（含 TCP 兜底）

| 维度 | WebRTC | 原生 RTP（RTSP/RTP over TCP） | **自定义 UDP 信封** | 自定义 TCP 信封（分册原建议） |
|---|---|---|---|---|
| 参考实现 | ZViewer（Piik + SFU）、ScreenStream `streaming/webrtc`、SyncWatch | ScreenStream `streaming/rtsp` | 无（**分册无 UDP 实证**） | 分册 R01 §8.2 X3 原文建议 |
| 依赖 | libwebrtc（几十 MB）或浏览器 | 无（自写打包） | 无 | 无 |
| 是否需要信令/SFU | **需要**（ScreenStream 标 "Global"，需信令服务器） | 客户端需 RTSP 客户端 | 不需要 | 不需要 |
| 是否满足「无中心服务器 + 星型」 | ❌（需信令；SFU 违背） | ⚠️（RTSP 服务端可行，ScreenStream 架构经源码核读） | ✅ | ✅ |
| 丢包恢复 | 自带 NACK/FEC/拥塞控制 | 无（TCP 重传由内核做） | **要自建**（NACK/FEC/重传窗口） | 内核重传（但会**队头阻塞**） |
| 分片重组 | 自带 | RTP 打包自带（FU-A/STAP-A） | **要自建** | 要自建（ScreenStream 有现成范式） |
| 分册证据强度 | 强（但都被判不适用） | **强**（ScreenStream 全链路实证） | **零**（无任何参考仓库在 UDP 上做分片重组） | 强（R01 建议 + ScreenStream/RootEncoder 均 TCP） |
| 延迟特性 | 低（但 playout-delay 模型复杂） | 低 | 理论最低（无队头阻塞） | 有队头阻塞，靠「关键帧优先驱逐」缓解 |
| 关键帧请求 | 自带（PLI/FIR） | 需自建（ScreenStream `onRequestKeyFrame` → `PARAMETER_KEY_REQUEST_SYNC_FRAME`） | 需自建（同上） | 需自建（同上） |
| 判定 | ❌ **排除**（X3） | ⚠️ 备选 | ✅ **选定**（但见 §10.2 冲突说明） | ⚠️ 退路 |

### 9.2 音频：PCM 直传 vs Opus vs AAC

| 维度 | **PCM 直传** | Opus | AAC（LC） |
|---|---|---|---|
| 分册实证载体 | ① **scrcpy `--audio-codec=raw`**（未压缩 PCM 16-bit LE，官方选项）；② SyncWatch `screen-share-audio`（裸 PCM，`f32`/`s16`、8k~96kHz、1~2 声道、单帧 ≤256KB），服务端透传 | ScreenStream `AudioSource.DEFAULT_OPUS`（48000）、`OpusPacket.kt`；**scrcpy 默认就是 opus**（`Options.java:32`） | **主流**：ScreenStream `AudioEncoder.kt:116-118`（AAC LC）、PushMi `AacEncoder.kt:98-104`（AAC-LC）、scrcpy `--audio-codec=aac` |
| 码率（48k stereo PCM16） | 约 **1.536 Mbps**（未压缩；局域网可承受） | 128kbps 起（ScreenStream `DEFAULT_OPUS` = `128 * 1000`） | 128kbps（ScreenStream `DEFAULT` = `128 * 1000`） |
| 编码器 PTS 改写风险 | **无编码器 → 无风险**（scrcpy 的 raw 路径直接用 `AudioRawRecorder` 把 `AudioRecordReader` 产出的 buffer 原样写走，`Server.java:131`） | **有**：scrcpy 实证 `c2.android.opus.encoder` **会覆盖输入 PTS**（`AudioEncoder.java:222-226` 注释：overwrite the input PTS with a value that matches the number of samples） | **未知**：`c2.android.aac.encoder` 是否保真透传**待真机验证**（§11-V1） |
| 采样率约束 | 任意（建议 48000） | **必须 48000**（ScreenStream 用 44100 做默认、48000 单列 opus） | 任意（SoundPool/编码器常 44100） |
| Java 侧实现成本 | **最低**（无编码器，直接封包） | 需 MediaCodec 编码器 + 期望 SPS/PPS 等价配置 | 需 MediaCodec 编码器 |
| 丢包/卡顿表现 | 单帧大（21.33ms ≈ 4096 字节），丢一帧听感损失小 | 帧小、依赖解码器状态 | 同 Opus |
| 分册建议 | —（分册未把 PCM 列为首选；raw 路径为本次汇总补证） | scrcpy 默认编码器 | **R03 §11.3 推荐 AAC-LC** |
| 平台门槛 | scrcpy 的 raw 路径显式判 `SDK_INT < API_30_ANDROID_11` 即禁用音频（`AudioRawRecorder.record()` 开头，`AudioEncoder.java:207` 同判据）→ **Android 11 以下 scrcpy 不做音频**；LoCoView minSdk 29 需自行覆盖 API 29 | 同左（`AudioEncoder.java:207` 同一判据） | 同左 |
| 判定 | ✅ **首选**（理由见 §10.3） | ✅ 备选 | ⚠️ 第三 |

### 9.3 采集：ImageReader vs Surface 直通 vs SurfaceTexture + GL

| 维度 | **ImageReader 逐帧** | **InputSurface 直通** | SurfaceTexture + GL → InputSurface |
|---|---|---|---|
| 参考实现 | SyncWatch `ScreenCaptureService`（`ImageReader(RGBA_8888)` + `Bitmap.compress(JPEG)`） | **scrcpy**（`ScreenCapture.java:133-134` + `SurfaceEncoder.java:127-134`） | **ScreenStream RTSP 链路**（`RtspStreamingService.kt:280-281,1344-1353`）、RootEncoder `ScreenSource.kt:63-74` |
| CPU 像素拷贝 | **有**（每帧读回 + JPEG 编码） | **零** | 零（GPU 内） |
| 是否需要 GL 上下文 | 否 | **不需要** | 需要（EGL + OES 纹理） |
| 分辨率/旋转/裁剪变换 | 自己做 | **不能做**（只能靠 `resize()`） | 可做 |
| 帧率主动节流 | 自己控制 | 靠 `KEY_MAX_FPS_TO_ENCODER` / 送帧速度 | **可精确节流**（`EglRenderer` 用 `MasterClock` 定速） |
| **能否注入 `eglPresentationTimeANDROID`** | 不适用 | ❌ **不能**（丢失 PTS 注入机会） | ✅ **能**（RootEncoder `SurfaceManager.setPresentationTime`） |
| 每帧可得时间戳 | `Image.getTimestamp()`（**违反约束，禁用**） | 编码输出 PTS（**非采集时刻**） | `SurfaceTexture.getTimestamp()`（最接近采集点） |
| 代码复杂度 | 中（但要 Bitmap/JPEG） | **最低** | 高（ScreenStream 为此写了数千行所有权模型） |
| 分册判定 | ❌ **禁用**（硬约束 + 违反「禁 CPU 拷贝」） | ✅ **选定** | ⚠️ 备选（PTS 注入需求出现时） |

---

## 10. 技术选型依据

> 每条给：**选了什么 / 为什么不选另一个 / 依据哪条证据 / 还有哪些未验证**。

### 10.1 采集：VirtualDisplay + InputSurface 直通（**禁 ImageReader**）

| 项 | 内容 |
|---|---|
| **选定** | `MediaCodec.configure(…CONFIGURE_FLAG_ENCODE)` → `createInputSurface()` → `MediaProjection.createVirtualDisplay(…, surface, cb, handler)` → `codec.start()`；编码线程内 `Looper.prepare()` |
| **不选 ImageReader** | ① 违反「禁逐帧 Bitmap / 禁 CPU 像素拷贝」硬约束；② SyncWatch 的 ImageReader+JPEG 路径帧率上限约 10~14fps（由 70ms 帧间隔闸推导，**【推断】未实测**）；③ `Image.getTimestamp()` 虽是真采集时刻，但该路径本身被禁 |
| **不选 SurfaceTexture + GL** | 直连省一次 GPU 拷贝与整套 EGL 状态机；ScreenStream 夹 GL 的收益是「分辨率/旋转/裁剪 + 帧率节流 + PTS 注入」，LoCoView 首期**无旋转需求**、帧率由 `KEY_MAX_FPS_TO_ENCODER` 控 |
| **依据** | 【源码实证】scrcpy `ScreenCapture.java:133-134`、`SurfaceEncoder.java:127-134, 352-355`；【源码实证】ScreenStream 全仓 `ImageReader` 0 命中（`.kt/.java`） |
| **未验证** | 直连方案下 `presentationTimeUs` 是否与 `elapsedRealtimeNanos` 同源（§11-V3）；直连 vs GL 的实际端到端延迟差（§11-V4） |
| ⚠️ **冲突记录** | **本节与 R02 §4.4 的建议存在冲突**：R02 推荐「采集侧 `t_capture = surfaceTexture.getTimestamp()` → `eglPresentationTimeANDROID` 注入 → 输出侧信任注入后的 PTS」。**直连方案丢失了这条注入通道**，因此**不得声称视频 PTS = 采集时刻**（scrcpy 也只把它当 queueBuffer 时刻）。处理：首期直连 + 视频侧按「承载时刻」语义处理（§10.4）；若真机发现 PTS 抖动不可用，退回 GL 路径作为 B 计划（代价见 §9.3） |

### 10.2 媒体传输：自定义 UDP 信封 + 分片重组 + 关键帧请求

| 项 | 内容 |
|---|---|
| **选定** | 自建二进制信封：长度前缀 + 类型 + 帧序号 + 媒体时间戳 + 分片索引/总数；UDP 承载；**每客户端独立序列号与队列**；关键帧优先驱逐；新客户端 `waitingForKeyframe` + 主动 `requestSyncFrame()` |
| **不选 WebRTC** | 无公网、无 STUN/TURN/SFU；需信令服务器（与「无中心服务器」直接冲突）；Android 侧要么带 libwebrtc（几十 MB）要么接不上 |
| **不选原生 RTP/RTSP** | 协议栈（RTSP 会话、RTP-Info、SDP）对「单上行源 + 星型」是纯开销；ScreenStream 的 RTSP 服务端虽可跑，但其价值点在**架构**（每客户端队列/零拷贝 fan-out/关键帧驱逐）而不在 RTSP 协议本身 |
| **依据** | 【源码实证】ScreenStream `RtspServerConnection.kt:180-228`（关键帧硬插 + 音频驱逐最老）、`Blobs.kt:6-48`（引用计数 + 分桶）、`:466-470,508,597-600`（等首个 IDR + 主动请求）；【源码实证】`VideoEncoder.kt:265-267`（`PARAMETER_KEY_REQUEST_SYNC_FRAME`）；【源码实证】SyncWatch `index.js:4700-4745`（单帧 in-flight + 新帧覆盖） |
| **未验证** | UDP 分片重组在真机局域网下的丢包率与重组乱序率；NACK/FEC 是否必需；MTU 取值（1200 还是 1400）（§11-V7/V8） |
| ⚠️ **冲突记录（重要）** | **三份分册全部没有 UDP 承载的实证**：ScreenStream 的 RTSP 服务端是 `aSocket(selectorManager).tcp().bind(...)`；PushMi 的 MiPlay RTSP 用 `RTP/AVP/TCP;interleaved`；scrcpy 走 adb 隧道（TCP）；RootEncoder 的 UDP 模块是 **MPEG-TS 封装 + 单播/组播客户端**（`Constants.MTU = 1500`、TS 包 188 字节），**无分片重组、无重传、无关键帧请求**。R01 §8.2 X3 的原文建议也是「…**跑在 TCP 上**」。<br>**因此「自定义 UDP 信封」是一项新增设计，分册只能提供概念级依据（信封字段、每客户端队列、关键帧优先、单帧 in-flight），不能提供 UDP 可行性实证。**<br>**处理**：① 信封层设计成**传输无关**（同一套 frame/分片语义，可切 UDP 或 TCP 承载）；② 先在 TCP 上打通（ScreenStream 范式可直接照抄），再切 UDP 并把「丢包 → 关键帧重请求」作为降级路径；③ UDP 落地前必须有真机局域网实测（§11-V7） |

### 10.3 音频：PCM 直传优先，Opus 备选

| 项 | 内容 |
|---|---|
| **选定** | 48 kHz / stereo / PCM16 采集（`AudioRecord` 固定读 1024 帧 = 21.33 ms），**裸 PCM 直传**（不进编码器），PTS 由**样本计数 + 丢帧记账**产生 |
| **为什么不直接上 Opus** | ① `c2.android.opus.encoder` **会覆盖输入 PTS**（scrcpy 实证）；② Opus 强制 48kHz，与「想采 44.1kHz 播放器音源」冲突；③ 按 48000×2ch×2B 算得 PCM 裸流约 **1.536 Mbps**（本方算术，非分册数字），局域网下不构成瓶颈（观众 ≤ 10、房主单上行） |
| **为什么不选 AAC** | AAC 也要过编码器，且 `c2.android.aac.encoder` 的 PTS 保真性**尚待验证**（§11-V1）；R03 §11.3 推荐 AAC-LC 是为了「跨网络/带宽受限」场景，LoCoView 是局域网直连 |
| **为什么 PCM 能规避最大风险** | 无编码器 → **不存在「编码器改写 PTS」这一类问题**，音频时间轴完全由本方样本计数掌控（PushMi 的核心结论） |
| **依据** | 【源码实证】scrcpy `AudioConfig.java:6-16`（48000/stereo/PCM16，`MAX_READ_SIZE = 1024*2*2`，注释「系统按 1024 块采集，读更小不会更低延迟」）；【源码实证】**scrcpy `--audio-codec=raw` 是官方支持的未编码 PCM 路径**（`doc/audio.md:110-118` 列出 `opus`/`aac`/`flac`/`raw`，`Server.java:131` 走 `AudioRawRecorder`，其 PTS 仍来自 `AudioRecordReader`）；【源码实证】PushMi `AudioPipeline.kt:258-273` + `AacEncoder.kt:281-282`（PTS 由样本计数）；【源码实证】scrcpy `AudioEncoder.java:222-226`（opus/flac 改写 PTS）；【源码实证】SyncWatch `index.js:13048-13065`（裸 PCM 帧透传先例） |
| **未验证** | PCM 直传在「多观看者 + 1080p 视频并存」时的总带宽与 Wi-Fi 抖动表现；`AudioRecord` 读缓冲的稳态驻留（PushMi 自述 3072 帧 = 64 ms）（§11-V9） |
| ⚠️ **冲突记录与补充** | ① **分册把它写弱了**：R03 §11.3 推荐 AAC-LC、R02 未提 raw 选项，读起来像「分册主流 = 编码后传输」。**实际 scrcpy 提供官方 `--audio-codec=raw`**（`doc/audio.md:110-118`、`Server.java:131`、`AudioRawRecorder.java`），且该路径**就是「PCM 直传」的现成实现**——这是汇总时新增的证据，使 K3 冲突降级。<br>② **仍然存在的差异**：scrcpy 的 raw 路径仍带 `AudioRecordReader` 的 `getTimestamp` PTS，而本方案要求「PTS 由样本计数 + 丢帧记账」（PushMi 模型）——二者不矛盾但需组合。<br>③ **平台门槛**：scrcpy 在 `SDK_INT < API 30` 时直接禁用音频，LoCoView minSdk 29 必须自己承担 API 29 的验证。<br>④ 「PCM 优先」的主要依据仍是**风险规避（无编码器 = 无 PTS 改写）**，属【推断】级决策 → 仍需真机对比 PCM vs Opus 的端到端同步残差（§11-V10） |

### 10.4 同步：四时间戳时钟同步 + 单一媒体时间轴 + 音频主时钟 + 漂移用速率消化

| 子项 | 选定 | 为什么不选另一个 | 依据 | 未验证 |
|---|---|---|---|---|
| **四时间戳时钟同步** | NTP 式四时间戳：`t1` 房主发送 / `t2` 观看者收到 / `t3` 观看者回送 / `t4` 房主收到；`offset = ((t2−t1)+(t3−t4))/2`，`RTT = (t4−t1)−(t3−t2)`；多轮后取中位裁剪 + 线性回归估相位与频偏 | 不选「直接用 `System.nanoTime()` 跨设备比较」——**跨设备不可比**（两台手机 MONOTONIC 原点不同）；不选 scrcpy 的 32 点加权平均单机模型——它只在**本机**估「收到时刻 − 流 PTS」，不跨设备 | 【源码实证】FusionPlay `media.rs:723-843`（40 字节定时包双向回填）+ `:498-580`（中位裁剪 + 32 点最小二乘 + 20 轮/5s 门限 + 0.25 平滑）；【源码实证】scrcpy `clock.c:9-38`；【源码实证】R03 §5.1 结论 2（scrcpy/PushMi 都不跨设备比时间） | 局域网下四时间戳估计的实际残差；目标 ≤30ms 是否可达（§11-V11） |
| **单一媒体时间轴** | 房主侧建**一条**媒体时间轴（单位：媒体微秒），音视频共用；观看者把本机时钟映射到房主时间轴后**只做一次换算** | 不选「音视频各自一条时间轴各自最小延迟」——scrcpy 就是这么做的，其结论是**「单端音画偏差 ≤20ms 光靠各自最小延迟不成立」** | 【源码实证】scrcpy 音频侧**无时钟模型**（`grep clock audio_regulator.c audio_player.c` 仅 2 处注释）；【源码实证】webscreen `useLocalTimestamp` 下音视频两套时间轴 = **反面教材** | 单一时间轴在「音频先到、视频后到」时的缓冲策略（§11-V13） |
| **音频主时钟** | 以**音频播放位置**为主时钟（`AudioTrack.getTimestamp` 近似「实际出声时刻」），视频渲染向音频对齐（丢帧/等待） | 不选「视频主时钟」——视频帧有 PTS 但**不可注入**（§10.1 直连），且视频有可变帧率；不选「服务端主时钟」——无中心服务器 | 【官方文档】`AudioTrack.getTimestamp`（since 19）是**唯一**能估「实际出声时刻」的公开 API（R03 §5 表⑪）；【源码实证】PushMi 音频时间轴主导 + 样本计数 | ⚠️ **退化路径必须设计**：静音/无音频源/DRM 抓不到时音频**不产生包**，此时「音频主时钟」没有输入（§11-V14） |
| **漂移用速率消化** | 小漂移（≤ 数十 ms）用**重采样/速率微调**消化，不做 seek、不丢帧；参考环：每 1s 重算，门限开 ±4ms/关 ±1ms，速率上限 2%（音频；视频侧不适用，见 K5） | 不选「漂移就硬 seek/重同步」——会周期性可听见的断裂；不选「超大缓冲吸收」——与 20/50ms 目标冲突 | 【源码实证】scrcpy `audio_regulator.c:321-361`（1s 重算、±4/±1ms 门限、`distance=4s`、速率上限 2%、`swr_set_compensation`）；【源码实证】FusionPlay `media.rs:2213-2232`（`DRIFT_CORRECTION_SECONDS=12`、`MAX_RATE_CORRECTION=0.0025`，**但该速率控制器 `#[cfg(not(target_os = "android"))]`，Android 端关闭**） | Java 侧重采样实现（scrcpy 用 FFmpeg 的 `swr_set_compensation`，Java 侧**必须自写**，§11-V6）；**视频侧速率消化**在 Android 上无分册证据（见 K5） |
| **不连续保护** | 音频 PTS 跳变 > 100ms 即重建缓冲并清补偿；静音期不产生包导致的跳变必须显式处理 | — | 【源码实证】scrcpy `audio_regulator.c:147-169` | PlaybackCapture 场景下静音缺包的频率与幅度（§11-V15） |
| ⚠️ **冲突记录** | **「音频主时钟」与 scrcpy 的实证方向相反**：scrcpy 明确**不做音画同步**、音频无时钟模型（R03 §3.6）。本选型跟随 **PushMi 的发送端主导 + 音频时间轴**思路，但 PushMi 的场景是「纯音频推音箱」，**没有视频**。因此「音频主时钟」在「音频视频同时存在且音频可能缺失」的 LoCoView 里是**未经任何参考项目验证的组合** → 必须真机验证，并实现音频缺失时的视频自走兜底 | — | — | — |

### 10.5 编码器参数（H.264 硬编 + Surface 输入）

| 参数 | 选定值 | 分册证据等级 | 依据 / 备注 |
|---|---|---|---|
| `KEY_MIME` | `video/avc` | 【文档】scrcpy `doc/video.md:92` | 「H265 may provide better quality, but H264 should provide lower latency」 |
| `KEY_COLOR_FORMAT` | `COLOR_FormatSurface` | 【源码实证】scrcpy `SurfaceEncoder.java:316` | 必须，否则 `createInputSurface()` 失败 |
| `KEY_COLOR_RANGE` | `COLOR_RANGE_LIMITED` | 【源码实证】scrcpy `:318` | 避免全/限幅推断出错 |
| `KEY_COLOR_STANDARD` / `KEY_COLOR_TRANSFER` | `BT709` / `SDR_VIDEO` | 【源码实证】RootEncoder `VideoEncoder.java:176-177` | 不设会变 smpte170m/bt470bg |
| `KEY_FRAME_RATE` | `60`（仅占位） | 【源码实证】scrcpy `:315` | 注释明确「does not impact the actual frame rate, which is variable」 |
| `KEY_MAX_FPS_TO_ENCODER` | = 屏幕刷新率 | 【源码实证】scrcpy `:335` | API 29+ |
| `KEY_I_FRAME_INTERVAL` | **2 秒** | scrcpy 用 10 秒【源码实证】`:320` | **偏离 scrcpy**：观看者随时加入，GOP 太长会让新加入者等关键帧很久（ScreenStream 写死 1 秒，`VideoEncoder.kt:132`）→ 1~2s 之间**待真机权衡** |
| `KEY_REPEAT_PREVIOUS_FRAME_AFTER` | `100_000` µs | 【源码实证】scrcpy `:322` | ① 首帧立即显示；② 静止画面下持续出帧，**对静止画面音画对齐很关键** |
| `KEY_PRIORITY` | `0`（实时） | 【源码实证】scrcpy `:325` | API 23+ |
| `KEY_LATENCY` | `1` | 【源码实证】scrcpy `:329` | API 26+，「output 1 frame as soon as 1 frame is queued」 |
| `KEY_BIT_RATE` | **4 Mbps 起**，按分辨率真机调 | scrcpy 默认 8 Mbps【源码实证】`Options.java:36` | **偏离 scrcpy**：8 Mbps 面向高分辨率桌面镜像；LoCoView 目标 100–200ms、≤1080p。ScreenStream 会 `coerceIn(bitrateRange)` 后下发 |
| `KEY_BITRATE_MODE` | `BITRATE_MODE_CBR` | ❌ **scrcpy 未用**（仅 webscreen 注释 `driver.go:362`） | VBR 让关键帧码率尖峰 → 排队 → 抖动。**待真机验证编码器是否接受**（§11-V2） |
| `KEY_MAX_B_FRAMES` | `0` | ❌ **scrcpy 未用**；ScreenStream 用（`VideoEncoder.kt:139-141`，API 29+） | B 帧带重排序延迟。**待真机验证** |
| `KEY_PREPEND_HEADER_TO_SYNC_FRAMES` | `1` | ❌ **scrcpy 未用** | **多观看者随机加入必需**（否则中途加入者解不出首帧）。**待真机验证** |
| `KEY_OPERATING_RATE` | = `KEY_FRAME_RATE` | ❌ **scrcpy 未用** | 部分芯片据此决定内部流水深度。**待真机验证** |
| `KEY_INTRA_REFRESH_PERIOD` | **不设** | ❌ scrcpy 未用 | Intra-refresh 消除 IDR 尖峰但牺牲随机接入点，与「观看者随时加入」冲突【推断】 |
| `KEY_MAX_INPUT_SIZE` | `0`（Surface 模式无意义） | 【源码实证】两仓都设 0 | — |
| `KEY_PROFILE` / `KEY_LEVEL` | **先试 Baseline**，失败重试 AUTO | webscreen `README.md:107`（High Profile 硬编码导致 `0x80001001` 崩溃） | 颜色：`profile-level-id=42` → Baseline（webscreen `driver.go:328-343` 的 SDP 反推） |
| `KEY_ROTATION` | **不设** | 【源码实证】RootEncoder `VideoEncoder.java:162` 注释 | 「ignored by most encoders, producing different results on different devices」 |
| 运行时：请求关键帧 | `setParameters(Bundle{ PARAMETER_KEY_REQUEST_SYNC_FRAME })` | 【源码实证】`VideoEncoder.kt:265-267`、`VideoEncoder.java:272` | 观看者加入必需（scrcpy 靠 10s 固定 GOP 从不请求） |
| 运行时：动态码率 | `setParameters(Bundle{ PARAMETER_KEY_VIDEO_BITRATE })` | 【源码实证】`VideoEncoder.kt:252` | 仅 `RUNNING` 态下发 |

### 10.6 选型与分册证据的冲突总表（**必须与开发决策一起看**）

| # | 选型 | 冲突对象 | 冲突内容 | 处置 |
|---|---|---|---|---|
| K1 | 自定义 **UDP** 信封 | 全部分册 | 无任何参考仓库在 UDP 上做分片重组；ScreenStream/PushMi 都是 TCP；R01 §8.2 X3 原文建议「跑在 TCP 上」 | 信封层传输无关；先 TCP 后 UDP；UDP 前必须真机局域网实测 |
| K2 | **InputSurface 直通** | R02 §4.4 | 直连丢失 `eglPresentationTimeANDROID` 注入通道，视频 PTS 不可信 | 首期直通 + 视频按「承载时刻」语义；B 计划退回 GL 路径 |
| K3 | **PCM 直传优先** | R03 §11.3（推荐 AAC-LC）、ScreenStream/RootEncoder（AAC） | 分册文字面把编码后传输写成主流；但 scrcpy 官方 `--audio-codec=raw` 即未编码 PCM 路径（汇总时补证） | 冲突**已降级**：以 scrcpy raw 路径为实现参照；差异在 PTS 策略（raw 仍用 `getTimestamp`，本方案用样本计数）；仍需真机对比 PCM vs Opus |
| K4 | **音频主时钟** | scrcpy §3.6 | scrcpy 明确不做音画同步、音频无时钟模型 | 跟随 PushMi（但其场景无视频）；必须实现音频缺失时的视频自走兜底 |
| K5 | **视频侧速率消化** | 全部分册 | 无任何参考项目在 Android 上做「视频渲染速率微调」；scrcpy 用丢帧/延迟投递，FusionPlay 的速率控制器**仅桌面且 Android 端关闭** | 首期视频侧只用「丢帧 + 等待」；速率消化仅用于音频 |
| K6 | `KEY_I_FRAME_INTERVAL = 2s`、`KEY_BIT_RATE = 4Mbps` | scrcpy 默认（10s / 8Mbps） | 偏离参考实现 | 明确标注「偏离」，列为真机调参项 |

### 10.7 次要选型（房间与权限）

| 项 | 选定 | 依据 |
|---|---|---|
| 房间模型 | 进程内单例 `RoomSession`，无 roomId 主键（6 位房间码仅用于发现） | R01 X1 |
| 身份 | 6 位房间码 + 一次性握手 nonce；口令防误连 | R01 X2 |
| 角色 | `Host` / `CoHost` / `Viewer` 三级 + `Set<Capability>` | R01 X10 |
| 权限判定 | 一律从会话表反查，**不读消息体里的 role**；`Scope` 显式三态广播 | R01 B2/B4 |
| 身份恢复 | `hostToken` + DataStore；`RoomSession.restore()`，不重建 Activity | R01 B3/X4a/X4b |
| 心跳 | 轻量三元组 `(isPlaying, positionMs, rate)`；全量 state 仅源变化/强制同步时发 | R01 X6 |
| 聊天 | 无 DB，`(senderId, seq)` 复合主键；环形缓冲 N=200；`pullSince` 分页补发 | R01 B10 |
| 限流 | **必须自建**（ZViewer 房间事件层无通用限流） | R01 §4【推断】 |

---

## 11. 尚未解决的技术问题

> 每条标注 **【需要真机验证】** 或 **【需要文档查证】**。这些项**不得**在开发中被当作已解决。

| # | 问题 | 为什么重要 | 验证方式 | 类型 |
|---|---|---|---|---|
| V1 | `c2.android.aac.encoder` 是否透传输入 `presentationTimeUs` | scrcpy 已实证 opus/flac 会**改写** PTS；决定 AAC 方案是否可用 | 编码后回读 PTS 与注入值逐帧比对 | 【需要真机验证】 |
| V2 | `KEY_MAX_B_FRAMES=0` / `BITRATE_MODE=CBR` / `KEY_OPERATING_RATE` / `KEY_PREPEND_HEADER_TO_SYNC_FRAMES` 是否被各家编码器接受 | scrcpy **全都没用**，无任何实证 | 逐机型 `logcat` 观察 + 编码输出验证 | 【需要真机验证】 |
| V3 | 未注入时 `BufferInfo.presentationTimeUs` 是否与 `elapsedRealtimeNanos` 同源 | 决定是否需要 `rebaseSurfacePts` 式运行时探测 | 打点对比，容差 1 秒（照 `VideoEncoder.java:456`） | 【需要真机验证】 |
| V4 | `VirtualDisplay` 直连 `createInputSurface()`（不经 GL）的可行性与延迟 | 少一次 GPU 拷贝，但丢失 PTS 注入（§10.1 冲突） | A/B 延迟与稳定性测试 | 【需要真机验证】 |
| V5 | Android 16 `ACCESS_LOCAL_NETWORK` 的实际拒绝行为（bind 还是 connect） | 直接决定局域网功能可用性 | 模拟未授权状态测收发 | 【需要真机验证】 |
| V6 | Java 侧音频重采样实现与成本（替代 `swr_set_compensation`） | 漂移用速率消化的前提；scrcpy 方案依赖 FFmpeg | 自研重采样 + 听感/延迟评估 | 【需要真机验证】 |
| V7 | 局域网 UDP 丢包率、乱序率与分片重组失败率 | 「自定义 UDP 信封」的核心前提，目前**零实证**（K1） | 真机 2~10 客户端压测 | 【需要真机验证】 |
| V8 | UDP 信封的 MTU 取值（1200 / 1400） | 影响分片数与重组开销 | 真机丢包对比（ScreenStream 用 1028 过保守） | 【需要真机验证】 |
| V9 | 播放器（被采集方）的 `AudioAttributes.USAGE` 实际分布 | 决定 PlaybackCapture 能否抓到目标内容 | 统计被测播放器的 usage | 【需要真机验证】 |
| V10 | PlaybackCapture 下 `getTimestamp(TIMEBASE_MONOTONIC)` 的 **SUCCESS 率与抖动** | 决定音频主时基能否用硬件时间戳（两参考项目均未验证） | 30 秒采样探针，统计 SUCCESS 率 + PTS 残差 | 【需要真机验证】 |
| V11 | 观看者之间 ≤30ms 需要什么跨设备时钟方案、能否达到 | 无任何参考项目做过「多观看者对齐」；scrcpy/PushMi 都不跨设备比时间 | 四时间戳实测残差统计 | 【需要真机验证】 |
| V12 | `FLAG_SECURE` / DRM 内容在 `VirtualDisplay` 下的具体表现（黑屏 vs 缺帧 vs 静音） | 决定是否需要「全黑/低熵检测」提示 | 逐播放器真机验证 | 【需要真机验证】 |
| V13 | 单端音画偏差实测（≤20ms / ≤50ms 目标是否可达） | **所有参考项目都没做过声学测量**（PushMi 明列 "NOT RUN"） | 高速相机 / 声学测量 | 【需要真机验证】 |
| V14 | 音频通道**无数据**（静音/无源/抓不到）时，「音频主时钟」如何退化 | 静音时音频不产生包，主时钟无输入（§10.6 K4） | 构造静音/无音源场景测同步 | 【需要真机验证】 |
| V15 | PlaybackCapture 下静音期缺包的频率与 PTS 跳变幅度 | scrcpy 有 >100ms 跳变即重建缓冲的保护，但那是 `output` 源 | 长时录制 + PTS 残差统计 | 【需要真机验证】 |
| V16 | 灭屏 / 后台是否出现 PushMi 观测到的「静默少给帧」（2 分钟落后 4.6s） | PushMi **根因至今未定位**，无解则后台场景不可用 | 灭屏长时运行 + `mediaLagMs` 监控 | 【需要真机验证】 |
| V17 | `AudioTrack` 小缓冲（≤10ms）在目标机型的**欠载率** | scrcpy 在 PC 上做（默认 10ms），Android 无实证 | 真机欠载计数 | 【需要真机验证】 |
| V18 | `PARAMETER_KEY_REQUEST_SYNC_FRAME` 的实际生效延迟 | scrcpy 从不用它；LoCoView 的「观看者加入」必须用 | 请求到首个 IDR 的时间统计 | 【需要真机验证】 |
| V19 | 设备功耗、热降频阈值、长时推流稳定性 | 三份分册**均无**此类数据；不可引用任何数字 | 真机长时运行 + `thermal status` 监控 | 【需要真机验证】 |
| V20 | H.264 profile 选择（Baseline=1 vs Main=2） | webscreen 踩过 `0x80001001` 崩溃 | 逐机型验证 | 【需要真机验证】 |
| V21 | ZViewer Piik 信令默认是否启用；观众端是否仍存在 socket.io 兜底信令 | 只影响「WebRTC 是否已被判排除」这一判断的彻底性（结论不依赖它） | 读 `piikbridge` 开关逻辑与部署默认值 | 【需要文档查证】 |
| V22 | SyncWatch 的 WebRTC 屏共享是否真跑通；`screen-share-frame` 实测帧率 | 仅影响「JPEG 中继」这条路线在 §6 中的定性硬度 | 读 `public/js/app.js` 的 `screen-share-signal` 处理 + 实测 | 【需要文档查证】 |
| V23 | `docs/research/README.md` 声称的第四份分册 `R04_PLATFORM_AND_LICENSE.md` 是否存在/是否需补写 | 本文第 7/8 章已由 R02/R03 覆盖，但 README 的表格现在指向一个不存在的文件 | 与文档负责人确认是否补写或修正 README | 【需要文档查证】 |
| V24 | LoCoView 当前仓库根目录缺 `LICENSE` / `NOTICE` / `THIRD_PARTY_NOTICES.md` | 分发合规前置条件（§7.4） | 补齐三个文件 | 【需要文档查证】 |
| V25 | API 29（Android 10）上的内部音频 + PCM 直传是否可用 | scrcpy 在 `SDK_INT < API 30` 直接禁用音频；LoCoView minSdk 29，这一段**无任何参考实现覆盖** | API 29 真机验证 `AudioPlaybackCaptureConfiguration` + `AudioRawRecorder` 等价路径 | 【需要真机验证】 |
| V26 | `eglPresentationTimeANDROID` 注入后各机型 codec 是否**原样透传** PTS | 这是 K2 的 B 计划（退回 GL 路径）能否成立的前提；R02 §9 第 3 条遗留 | 编码后回读 PTS 与注入值逐帧比对 | 【需要真机验证】 |

---

## 附录 A：可复现核查命令

```bash
# ---------- 仓库与 commit ----------
for d in ZViewer SyncWatch ScreenStream RootEncoder scrcpy webscreen; do
  printf "%-14s %s\n" "$d" "$(git -C ../locoview-work/$d log -1 --format='%H %ad' --date=short)"
done

# ---------- 许可证逐字 + 行数 ----------
head -2 ../locoview-work/ScreenStream/LICENSE;           wc -l < ../locoview-work/ScreenStream/LICENSE   # MIT / 21
head -2 ../locoview-work/RootEncoder/LICENSE.txt;       wc -l < ../locoview-work/RootEncoder/LICENSE.txt  # Apache-2.0 / 201
head -2 ../locoview-work/scrcpy/LICENSE;                wc -l < ../locoview-work/scrcpy/LICENSE           # Apache-2.0 / 204
head -2 ../locoview-work/webscreen/LICENSE;             wc -l < ../locoview-work/webscreen/LICENSE        # AGPL-3.0 / 660
head -2 ../locoview-work/ZViewer/LICENSE;               wc -l < ../locoview-work/ZViewer/LICENSE          # MIT / 20
head -2 ../locoview-work/SyncWatch/LICENSE;             wc -l < ../locoview-work/SyncWatch/LICENSE        # Apache-2.0 / 201
head -2 ../Air2Mi/LICENSE                                                                # MIT / 9
head -2 ../FusionPlay-Android/LICENSE;                  wc -l < ../FusionPlay-Android/LICENSE              # AGPL-3.0 / 661
ls ../pushmi/LICENSE 2>/dev/null || echo "no LICENSE";  head -3 ../pushmi/native/LICENSE-PROPRIETARY

# ---------- C3：scrcpy 没有 SC_FRAME_FLAG_* ----------
grep -rn "SC_FRAME_FLAG" ../locoview-work/scrcpy/ | wc -l                       # → 0
grep -rn "KEY_MAX_B_FRAMES\|BITRATE_MODE\|KEY_OPERATING_RATE\|INTRA_REFRESH\|PREPEND_HEADER" \
  ../locoview-work/scrcpy/server/src/main/java/ | wc -l                          # → 0

# ---------- C2：房主心跳 5s / 服务端心跳 2s ----------
grep -n "HEARTBEAT_INTERVAL_MS" ../locoview-work/ZViewer/frontend/src/modules/sync-playback/constants.ts
grep -n "serverHeartbeatInterval" ../locoview-work/ZViewer/backend-go/internal/room/broadcaster.go

# ---------- P2/P3：ZViewer 事件计数口径 ----------
cd ../locoview-work/ZViewer/backend-go
grep -ho 'sc\.On("[^"]*"' internal/room/*.go | sort -u | wc -l                    # 上行 → 71
grep -rhoE 'Emit(Room|RoomExcept|To|NoArgs|RoomExceptNoArgs)\([^)]{0,80}' internal/ \
  | grep -oE '"[a-z][a-z0-9:-]*"' | sort -u \
  | grep -vE '^"(code|error|kind|message|mode|movies|msg|hi)"$' | wc -l          # 下行 → 46

# ---------- 关键源码定位 ----------
sed -n '127,134p' ../locoview-work/scrcpy/server/src/main/java/com/genymobile/scrcpy/video/SurfaceEncoder.java  # InputSurface 直连
sed -n '310,348p' ../locoview-work/scrcpy/server/src/main/java/com/genymobile/scrcpy/video/SurfaceEncoder.java  # 编码器配方
sed -n '29,66p'   ../locoview-work/scrcpy/server/src/main/java/com/genymobile/scrcpy/audio/AudioRecordReader.java # 音频 PTS
sed -n '1,20p'    ../locoview-work/scrcpy/server/src/main/java/com/genymobile/scrcpy/audio/AudioConfig.java       # 48k/1024 帧
sed -n '180,228p' ../locoview-work/ScreenStream/streaming/rtsp/src/main/java/info/dvkr/screenstream/rtsp/internal/rtsp/server/RtspServerConnection.kt
grep -rn "ImageReader" ../locoview-work/ScreenStream/ --include=*.kt --include=*.java | wc -l   # → 0
grep -n "MTU" ../locoview-work/ScreenStream/streaming/rtsp/src/main/java/info/dvkr/screenstream/rtsp/internal/rtsp/packets/BaseRtpPacket.kt
grep -n "AcousticEchoCanceler\|Failed to initialize audio effects" \
  ../locoview-work/ScreenStream/streaming/rtsp/src/main/java/info/dvkr/screenstream/rtsp/internal/audio/AudioCapture.kt
grep -rn "aSocket(selectorManager).tcp().bind" \
  ../locoview-work/ScreenStream/streaming/rtsp/src/main/java/info/dvkr/screenstream/rtsp/internal/rtsp/server/RtspServer.kt
```

## 附录 B：官方文档引用（来自 R02 §10 / R03）

| 主题 | 链接 |
|---|---|
| `MediaProjectionConfig` / `createConfigForUserChoice()` | <https://developer.android.com/reference/android/media/projection/MediaProjectionConfig> |
| Android 14 前台服务类型必填 | <https://developer.android.com/about/versions/14/changes/fgs-types-required> |
| `ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION` | <https://developer.android.com/reference/android/content/pm/ServiceInfo> |
| Android 15 特性（锁屏自动停止投影、应用窗口共享） | <https://developer.android.com/about/versions/15/features> |
| 设备兼容性覆盖（`OVERRIDE_DISABLE_MEDIA_PROJECTION_SINGLE_APP_OPTION`） | <https://developer.android.com/guide/practices/device-compatibility-mode> |
| `AudioPlaybackCaptureConfiguration`（USAGE 白名单 / ALLOW_CAPTURE_BY_ALL / 同用户配置） | <https://developer.android.com/reference/android/media/AudioPlaybackCaptureConfiguration> |
| 音视频播放捕获指南 | <https://developer.android.com/media/platform/av-capture> |
| `AudioTimestamp`（`TIMEBASE_MONOTONIC` 与 `System.nanoTime` 同基、"best effort"） | <https://android.googlesource.com/platform/frameworks/base/+/refs/heads/master/media/java/android/media/AudioTimestamp.java> |
| 受限屏幕读取（Android 10 起需用户同意） | <https://source.android.com/docs/core/permissions/restricted-screen-reading> |

---

## 附录 C：本文与三份分册的差异清单（供 review）

| 类型 | 内容 |
|---|---|
| **保留的纠正** | C1（ScreenStream = MIT，非 GPL）；C2（房主心跳 5s，非 2s）；C3（scrcpy 无 `SC_FRAME_FLAG_*`）；C4（scrcpy 音频无时钟模型、不做音画同步）；C5（Air2Mi 无同步算法） |
| **新增的一致性处理** | P2（事件计数 78/65/71 三口径说明）；P4（scrcpy LICENSE 由 R03 补齐，关闭 R02 的待验证项） |
| **新增的补证** | ① **scrcpy 有官方 `--audio-codec=raw`（未编码 PCM 16-bit LE）路径**（`doc/audio.md:110-118`、`Server.java:131` → `AudioRawRecorder`），分册未提及 → 使 K3「PCM vs 编码主流」的冲突降级，PCM 选定从「单条先例」变为「有官方实现可参照」；② 该 raw 路径**在 `SDK_INT < API 30` 时直接禁用音频**，对 minSdk 29 是一个新发现的平台门槛 |
| **新增的冲突记录** | K1（UDP vs 分册全 TCP）、K2（直通 vs PTS 注入）、K3（PCM vs 分册编码主流，已降级）、K4（音频主时钟 vs scrcpy 无时钟模型）、K5（视频侧速率消化无任何参考证据）、K6（GOP/码率偏离 scrcpy 默认） |
| **未新增运行期结论** | 全文不含运行期验收结论；参考项目的自述数据均标注来源（PushMi `docs/*.md`、Air2Mi `docs/TEST_REPORT.md`） |
