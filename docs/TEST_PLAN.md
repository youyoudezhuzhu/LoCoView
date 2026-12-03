# 测试计划

> 本文件定义 LoCoView 第一阶段的测试分层、测试方法、验收判定与回归策略。
> 数值权威来源是 `docs/PRODUCT_REQUIREMENTS.md` §15「性能目标（研发目标，需真机验证）」。
>
> **纪律（不可违反）**：
> 1. 本文件**不记录任何测试结果**。所有「结果 / 当前状态」只允许是 **未测** 或 **待测**；
>    真实结论只写进 `docs/ACCEPTANCE_REPORT.md`，且必须有可复现的测量记录。
> 2. 数字要么来自需求文档（标注章节），要么标注「经验值」或「需本次实测确认」。
> 3. 音画同步与多端同步**不得只凭软件时间戳**判定（需求 §15 末段明文要求）。
> 4. 编译通过、单测通过都**不等于**功能验收（需求 §17 末段）。

## 0. 引用编号核对（诚实说明）

任务描述里提到的「需求 17 异常处理 / 需求 18 测试要求」在权威文档中**不存在对应章节**（`PRODUCT_REQUIREMENTS.md` 只到 §17「开发阶段」）。实际对齐位置：

| 任务里的说法 | 当前权威文档中的实际位置 |
|---|---|
| 需求 15 性能目标 | `PRODUCT_REQUIREMENTS.md` §15（11 项指标，本文 §7 逐条展开） |
| 需求 17 异常处理 | `PRODUCT_REQUIREMENTS.md` §8.5「系统限制」+ `ARCHITECTURE.md` §8「错误与降级」 |
| 需求 18 测试要求 | 无独立章节；散落在需求 §15 末段、§17 末段、`CONTRIBUTING.md`「提交前」 |

本文按**实际章节号**引用，不按任务描述里的编号引用，避免以后对不上。

## 1. 测试分层

| 层 | 运行环境 | 覆盖对象 | 当前状态 | 触发频率 |
|---|---|---|---|---|
| L1 单元测试（纯 JVM） | 本机 / CI，无 Android runtime | `sync:*`、`media:transport`（含媒体发送/浏览器推流）、`media:capture` 时间戳、`core:model`、`core:network`、二维码编解码、诊断采集器、房间协议、门户公告与选主 | **已实现 165 项**（23 个测试类） | 每次提交（CI） |
| L2 集成测试（loopback socket） | 本机 / CI，真实 `Socket` + `DatagramSocket` | `room:server` + `room:client` 握手、`room:discovery` 收发、`core:network` 分帧 | 未测（无测试文件） | 每次提交（CI） |
| L3 真机端到端 | 2–8 台 Android 设备 | 采集→编码→传输→解码→渲染全链路 | **真机（OnePlus GM1911）验证采集/编码/浏览器播放与房间链路**；第二台 Android 接收端未测（见 §10） | 每个版本 |
| L4 压力与长稳 | 真机，≥2h / ≥4h | 连续运行、内存泄漏、发热降频、编码器重建 | 未测 | 每个里程碑版本 |
| L5 弱网 | 真机 + 可控损伤（丢包/延迟/限速） | 抖动缓冲、RESYNC 频率、公平性 | 未测 | 每个里程碑版本 |
| L6 兼容性矩阵 | 多档真机 | OEM/API/编解码器差异 | 未测 | 版本候选期 |

分层原则与 `ARCHITECTURE.md` §9 一致：**同步与传输算法必须能在纯 JVM 跑**（注入 `FakeMonotonicClock`），
否则会出现「只能在真机上测」的黑盒，回归成本不可控。

### 1.1 L1 当前的硬约束

`core/common/MonotonicClock.kt` 提供 `FakeMonotonicClock`（可手动 `advanceMs/advanceNanos`），这是 L1 可行的前提。但 `core/common/Log.kt` 与 `core/storage/UserStore.kt` 直接依赖 `android.util.Log` / DataStore，**这两个类无法在纯 JVM 单测里用**（未配置 Robolectric），所以依赖 `L.*` 的模块要么拆出纯逻辑类，要么进 L2。

## 2. 单元测试清单

### 2.1 已实现（已读代码确认，非推测）

本地复跑 `./gradlew testDebugUnitTest` 通过，**165 项 / 0 失败**（23 个测试类）。
旧的房间级 `BrowserStreamServerTest`（2 项）随 `BrowserStreamServer` 删除；
应用级门户 `WebPortalServer` / `WebRoomSession` 目前没有 JVM 单测。
测试文件：

| 测试文件 | 项数 | 覆盖点 |
|---|---|---|
| `sync/clock/src/test/.../ClockSyncTest.kt` | 9 | 对称链路 offset 精确等于真实偏移；min-RTT 滤波挑最干净样本；8 样本回归估出 50ppm（±8ppm 容差）；样本过期后 `estimate().valid=false`；`reset()` 后必须重新同步；未同步时 `toLocalNanos` 退化为恒等；`DriftMath` 预算换算（30ppm≈108ms/h、40ms 预算≈1333s） |
| `media/transport/src/test/.../TransportTest.kt` | 10 | 分片→重组内容一致；帧长恰好等于一片时单片传输；丢片时重组不出帧并计入 `droppedIncomplete`；乱序分片仍能重组；重复分片被忽略且不重复拼接；畸形包（magic 错/版本错/`fragCount=0`）不崩；seq 回绕不影响 1000 帧连续重组；`frameId` 单调递增；500KB 超大帧分片后单片 ≤ `MAX_DATAGRAM_BYTES` |
| `sync/audio/src/test/.../AudioClockTest.kt` | 8 | 未写入时媒体时间为 0；按采样率推进；媒体时间不超已写入量；`onTimestamp` 锚定后统计 reanchor 次数；缓冲深度由写入与已播放差计算；`resetFrames()` 回到未锚定；underrun 计数 |
| `sync/video/src/test/.../VideoSchedulerTest.kt` | 8 | 视频提前 → `WAIT` 且 `waitMs` 正确；轻微落后 → `RENDER_NOW`；落后 > 40ms → `DROP` 且计入统计；落后 > 400ms → `RESYNC`；连续丢 13 帧 → `RESYNC`；渲染成功后连续丢帧计数清零；统计能反映渲染/丢弃数量；恰好等于阈值边界按渲染处理 |
| `core/model/src/test/.../EmojiAvatarTest.kt` | 14 | Emoji 头像合法性、昵称裁剪与默认值 |
| `core/network/src/test/.../LanAddressTest.kt` | 5 | IPv4 / IPv6 的 `host:port` 格式化（含重复方括号）、`likelySameSubnet` 的 /24 粗判与 IPv6 放行 |
| `media/transport/src/test/.../FragmentedMp4MuxerTest.kt` | 13 | fMP4 初始化段 box 结构、`trun.dataOffset`、分片序号与解码时间 |
| `media/transport/src/test/.../AnnexBTest.kt` | 6 | 3 字节 / 4 字节起始码切分与 AVCC 长度前缀 |
| `app/src/test/.../QrPayloadTest.kt` | 6 | 二维码编解码往返、密码不入码、IPv6、拒绝外部 scheme / 非法端口 |
| `media/encoder/src/test/.../AdaptiveQualityTest.kt` | 9 | 降档/升档阈值、4s 窗口、5s 冷却、多观看者取最差、下限 1.5Mbps |
| `media/encoder/src/test/.../BlackScreenHeuristicTest.kt` | 5 | 4s 窗口、≥24 帧门槛、均值阈值、正常画面不误报 |
| `media/transport/src/test/.../FrameOrdererTest.kt` | 10 | 顺序到达零延迟、空洞等待与超时跳过、迟到关键帧作为新基准、缓冲上界 |
| `media/transport/src/test/.../FragmentedMp4AvMuxerTest.kt` | 23 | 音视频合流初始化段、两条轨同一时间轴、分片时序 |
| `media/transport/src/test/.../FragmentedMp4AudioMuxerTest.kt` | 6 | AAC 单轨 muxer 的 box 与时序 |
| `media/source/src/test/.../TestPatternTest.kt` | 6 | 测试图样合成音：跨块相位连续、整秒滴声高于底噪、幅度不削顶、0.5 秒内 440Hz 周期数（图样入口已移除，合成器内部代码保留） |
| `media/source/src/test/.../RotationSizingTest.kt` | 2 | 屏幕旋转后的编码目标：原画保持 0×0 按当前屏幕协商，固定档位交换长短边 |
| `media/transport/src/test/.../MediaSenderTest.kt` | 5 | 多观看者独立分片、发送队列背压与丢弃策略 |
| `media/capture/src/test/.../InternalAudioCaptureTimestampTest.kt` | 2 | `AudioRecord` 单调时间戳换算到 BOOTTIME |
| `core/diagnostics/src/test/.../DiagnosticsCollectorTest.kt` | 5 | 诊断指标聚合与实测 / 估算标记 |
| `core/network/src/test/.../JsonExtTest.kt` | 1 | JSON 取值扩展 |
| `app/src/test/.../RoomProtocolTest.kt` | 5 | 加入 / 聊天 / 票据；浏览器成员标记、禁止共享申请与门户端口广播 |
| `app/src/test/.../WebStreamClientTest.kt` | 3 | fMP4 初始化段与流关闭；门户 origin 的 IPv4 / IPv6 格式化与链路本地过滤 |
| `room/discovery/src/test/.../PortalMeshDiscoveryTest.kt` | 4 | 门户公告编解码、摘要携带门户端口、确定性选主与主节点下线接管、真实 UDP 收发 / BYE / QUERY |

### 2.2 待补（按模块，读代码确认「有类无测试」）

| 模块 | 现有类 | 待补测试点 |
|---|---|---|
| `core:network` | `FrameCodec`、`WireProtocol`、`JsonExt` | 长度前缀半包读取、`len > 256KiB` 直接抛异常且不分配内存（需求 §12 防耗尽）、`len <= 0` 视为违规、PING/PONG 编解码往返（`LanAddress` 已覆盖） |
| `core:model` | `Room`、`Chat` | 序列化往返、聊天文本上限 200、`RoomState.revision` 单调（Emoji 头像已覆盖） |
| `room:membership` | `PasswordGate` | PBKDF2 相同密码相同 salt 结果一致、错误密码返回 false、长度 4–32 校验、控制字符拒绝、**日志不得出现明文**（需配合 `L.redact`） |
| `room:chat` | `ChatRateLimiter`、`ChatStore` | 8 条/5s 滑动窗口边界（第 8 条允许、第 9 条拒绝）、窗口滑过后恢复、`ChatStore` 200 条环形裁剪、按 `id` 去重、`recent(n)` 顺序 |
| `room:server` | `RoomServer`、`TicketRegistry`、`Encoders` | 票据签发/校验/过期/吊销（`revokeAll(userId)`）、`MAX_SESSIONS=16` 拒绝、非房主发 `share_response` 被拒（需求 §12 T5）、`captureNanos` 打点编解码 |
| `room:discovery` | `RoomBeacon`、`RoomAdvertiser`、`RoomScanner` | beacon 编解码往返、**报文里不得出现密码或哈希**（只有 `hasPassword`）、超 1200 字节拒绝、`BYE` 立即移除卡片、6s 过期 |
| `room:client` | `RoomClient` | 重连退避序列（500/1000/2000/4000/8000ms 上限）、重连时 `clockSync.reset()` 被调用、`RoomClosed/Rejected` 不再重连 |
| `app:web` | `WebPortalServer`、`WebRoomSession` | 路由与 Cookie 会话、房间列表合并、加入结果映射（401/409/410/502）、会话闲置回收、`/api/leave` 幂等、fMP4 init 就绪前的 503；需把 HTTP 处理与 `AppContainer` 解耦或使用 loopback 集成测试 |
| `media:source` | `MediaSource`、`ScreenCaptureSource` | 状态机 `Idle→Starting→Running→Stopped`、启动失败进 `Failed` 且带用户可读文案、`reconfigure` 不支持时抛 `UnsupportedOperationException` |
| `media:transport`（新增部分） | `MediaSender`、`MediaReceiver` | 多观看者独立队列：单慢端不阻塞他人、队列满丢最旧非关键帧（需求 §11）、`addViewer/removeViewer` 后计数与资源释放、关键帧请求的置位-消费语义、`measuredBitrate()` 统计口径 |
| `media:encoder` | `VideoEncoderConfig` | `negotiate()` 的降级链（1080P60 不支持时的真实回退值，需求 §8.3「不得只改 UI」）、`buildFormat` 字段映射、profile/level 失败重试 AUTO |
| `media:decoder` | `VideoDecoder` | `submitFrame` 在未 configure 时的行为、`requestKeyFrame`/`reset` 后的状态、`drain()` 幂等 |
| `media:renderer` | `AspectRatioCalc`、`AspectRatioMode` | 原始宽高比计算、`fromName` 未知值回退、各模式在横竖屏下的输出矩形 |
| `sync:multi-device` | `SyncProfile`、`RoomClock`、`SyncMetrics` | 三种模式的参数表差异、`RoomClock` 的 offset+drift 换算、公平性：慢端不拖慢全房间（需求 §10） |
| `core:diagnostics` | `DiagnosticsCollector` | 指标类型标记（实测/估算/配置/模拟，需求 §14）不得混淆 |

> **注意（会随时间失效）**：上表与 §10 B1 的「空/非空」判断取自本次写文档时的代码快照。
> `media/capture|encoder|decoder|renderer`、`media:transport` 的 `MediaSender/MediaReceiver` 正在被并行开发，
> **实施前必须重新 `find <module> -name "*.kt"` 核对**，不要照抄本表。

优先级：`core:network` > `room:server` > `room:discovery` > `room:membership` > `room:chat` > 其余。
理由：前三者是「不测就会在真机上以偶发问题出现」的网络边界代码。

### 2.3 L2 集成测试（loopback socket）

`RoomServer` 的 `controlPort` 支持传 0 让系统分配（`start()` 返回实际端口），所以 L2 不需要固定端口，
也不会和 CI 上并发任务冲突。计划用例：

1. 启动 → 客户端 `join` → 收到 `join_result{ok:true}` 与 `room_state`；
2. 密码房间：错误密码只回 `wrong_password`（不回长度提示），正确密码通过；
3. `PING{t1}` → `PONG{t1,t2,t3}`，用 `FakeMonotonicClock` 断言 offset 公式；
4. 8 人依次加入 → `memberCount` 正确 → 第 9 人被拒（`MAX_SESSIONS=16` 与 `maxMembers` 分别测）；
5. 有人共享时第二人 `share_start` 被拒（需求 §6 并发共享只允许一个源）；
6. `close_room` → 所有连接收到 `room_closed` 并断开；
7. 发 4GiB 声称长度的帧头 → 服务端断开且进程不 OOM；
8. `RoomAdvertiser` 与 `RoomScanner` 在同一 loopback/UDP 上完成 ANNOUNCE→列表出现→BYE→列表移除。

## 3. 真机测试矩阵

### 3.1 设备档位

| 档位 | 代表配置 | 关键验证点 |
|---|---|---|
| 低端 | 4GB RAM、中低端 SoC、1080P 屏 | 1080P60 能否硬编（预计降级）、`AudioTrack.getTimestamp` 是否返回 `ERROR_INVALID_OPERATION`（SYNC_ENGINE 盲区 S1）、硬解 H.265 可用性 |
| 中端 | 8GB RAM、中端 SoC | 默认路径（1080P60 超清）能否稳定、双设备同时解码 |
| 旗舰 | 12GB+、高刷屏 | 1440P60/原画档、90/120fps 研究项、8 人并发 |

### 3.2 Android 版本

| API | 版本 | 专项 |
|---|---|---|
| 29 | Android 10 | minSdk 底线；`AudioPlaybackCapture` 在 API 29 的兼容性（MEDIA_ENGINE_COMPARISON V6）；scrcpy 的 raw PCM 路径在 <30 被禁用，需自行实现 |
| 31/32 | Android 12 | 前台服务与 `FOREGROUND_SERVICE_MEDIA_PROJECTION` 限制、`NEARBY_WIFI_DEVICES` 权限 |
| 34 | Android 14 | MediaProjection 每次采集都要重新授权、部分截屏限制 |
| 35/36 | Android 15 / 16 | 最新行为变更、`targetSdk=36` 的兼容要求 |

### 3.3 网络

| 网络 | 场景 | 关注 |
|---|---|---|
| 5GHz Wi-Fi | 主用场景 | 20Mbps+ 稳定、RTT 1–3ms |
| 2.4GHz Wi-Fi | 干扰多、带宽低 | 1080P60 是否撑得住、是否自动降档 |
| 手机热点 | 房主开热点 | 多网卡广播（`RoomAdvertiser` 必须在每个局域网接口广播）、NAT 后设备互访 |
| 开启 AP 隔离 | 运营商/公共路由器常见 | 预期发现失败 → 必须能退回二维码/手动 IP（需求 §5） |
| 无互联网 Wi-Fi | 纯局域网 | 不得依赖公网 DNS/STUN（需求 §3） |
| Wi-Fi 与热点切换 | 播放中切换 | `ClockSync.reset()`、重连 ≤2s（优先）/≤5s（验收） |

### 3.4 场景组合

| 维度 | 取值 |
|---|---|
| 人数 | 2 / 4 / 8 人（8 人为需求优先目标，4 人为基础验收） |
| 方向 | 横屏共享 → 竖屏观看、竖屏共享 → 横屏观看、播放中旋转 |
| 生命周期 | 锁屏、切后台、切前台、来电、授权撤销、系统回收 |
| 音频输出 | 扬声器 / 有线耳机 / 蓝牙耳机（蓝牙延迟必须外部测量，SYNC_ENGINE 盲区 S2）/ HDMI |
| 同步模式 | REALTIME / SYNC(默认) / STABLE，三模式必须能被统计观察到差异（需求 §10） |

## 4. 音画同步测试方法

> 需求 §15 原文：**「音画同步验收必须使用带闪光与声音标记的测试视频；多端同步建议至少 3 台设备
> 并用外部摄像等方式验证；不能只凭软件内部时间戳相同就认定同步。」**
>
> 本节参数来自作者此前 MiPlay 实践，**全部标注「经验值 / 需本次实测确认」**，不得当作已证实结论。

### 4.1 测试素材规格

要求：逐帧编号 + 每帧闪光 + 每 2 秒一个 1kHz 脉冲音。

已在本机 `ffmpeg 8.1.1` 实测跑通的生成命令（生成 30s / 60fps / 1080P 素材）：

```bash
# A. 主素材：奇数帧闪白 + 帧号/时间码叠加 + 每 2s 的 1kHz 脉冲（10ms 门控）
# 注意：脉冲必须用 aevalsrc 在采样域生成，不能用 volume+eval=frame（见下方陷阱）
ffmpeg -y -hide_banner -loglevel error \
  -f lavfi -i "color=c=0x101010:s=1920x1080:r=60:d=30" \
  -f lavfi -i "aevalsrc='0.6*sin(2*PI*1000*t)*lt(mod(t\,2)\,0.01)':s=48000:d=30" \
  -filter_complex "\
    [0:v]drawbox=x=0:y=0:w=1920:h=1080:color=white:t=fill:enable='eq(mod(n\,2)\,1)',\
         drawtext=text='F%{frame_num}':x=60:y=940:fontsize=72:fontcolor=lime:box=1:boxcolor=black@0.85,\
         drawtext=text='T%{pts\:hms}':x=520:y=940:fontsize=72:fontcolor=cyan:box=1:boxcolor=black@0.85[v]" \
  -map "[v]" -map 1:a -c:v libx264 -preset veryfast -crf 16 -g 60 -pix_fmt yuv420p \
  -c:a pcm_s16le -shortest AVSYNC_main_60fps.mp4

# B. 帧号码条素材：6 位二进制码条，可程序化解出帧号（比 OCR 数字更稳）
ffmpeg -y -hide_banner -loglevel error \
  -f lavfi -i "color=c=0x101010:s=1920x1080:r=60:d=30" \
  -filter_complex "\
    [0:v]drawbox=x=40:y=60:w=100:h=100:color=white:t=fill:enable='eq(bitand(n\,1)\,1)',\
         drawbox=x=180:y=60:w=100:h=100:color=white:t=fill:enable='eq(bitand(floor(n/2)\,1)\,1)',\
         drawbox=x=320:y=60:w=100:h=100:color=white:t=fill:enable='eq(bitand(floor(n/4)\,1)\,1)',\
         drawbox=x=460:y=60:w=100:h=100:color=white:t=fill:enable='eq(bitand(floor(n/8)\,1)\,1)',\
         drawbox=x=600:y=60:w=100:h=100:color=white:t=fill:enable='eq(bitand(floor(n/16)\,1)\,1)',\
         drawbox=x=740:y=60:w=100:h=100:color=white:t=fill:enable='eq(bitand(floor(n/32)\,1)\,1)'[v]" \
  -map "[v]" -c:v libx264 -preset veryfast -crf 16 -g 60 -pix_fmt yuv420p \
  AVSYNC_codebar_60fps.mp4

# C. 双频标记音轨（测量方法 B 用）：800/1600Hz 交替、10ms 脉冲、每 0.5s 一次
ffmpeg -y -hide_banner -loglevel error \
  -f lavfi -i "aevalsrc='0.6*sin(2*PI*(800+800*gte(mod(floor(t/0.5)\,2)\,1))*mod(t\,0.5))*lt(mod(t\,0.5)\,0.01)':s=48000:d=30" \
  -c:a pcm_s16le MARKER_dual_800_1600.wav
```

**已在本机踩到并复现的陷阱（务必写进脚本注释）**：
用 `-af "volume=volume='if(lt(mod(t,2),0.01),1,0)':eval=frame"` 生成门控脉冲时，
`eval=frame` 的包络是**按视频帧率量化**的（60fps → 16.7ms 一档，且不足一帧的门限可能被判为 0），
实测 8 秒素材只出 2 个脉冲、间隔 2.005s/5.995s 交替——**素材本身就是错的**。
改用 `aevalsrc` 在采样域门控后，实测脉冲严格落在 0/2/4/6/8s，间隔全为 2.000s。生成后必须自检。

**素材自检方法**（必须做，否则测出来的是素材的问题）：
- 视频：用 B 素材逐帧解码，断言帧号严格 `+1`（0..63 回绕）。本机 120 帧验证通过；**陷阱**：解码脚本必须采样**每个码条方块的中心**（本素材方块中心在 `x=40+140k+50`、`y=60+50`），采到方块之间的空隙会得到全 0 序列——这是采样几何错误，不是素材错误；
- 音频：用 RMS 包络过阈值检测脉冲起点，断言相邻间隔 2000ms（A 素材）/500ms（C 素材）。本机 60 个脉冲全部为 500.0ms 间隔；窗长越短定位越准（1/2/5ms 窗对同一已知位移的估计误差分别为 ≤0.5 / ≤1.4 / ≤2.5ms）——**这是分析脚本的合成信号自检，不是设备测量结果**；
- 视频闪光：本机验证过三档亮度（0/128/255）循环，可让高速相机/录屏更容易定位「哪一帧」；
- **素材时间基准必须先用 `ffprobe` 确认**（帧率、`nb_frames`、音频采样率、时长）。

### 4.2 测量方法 A：双设备同录 + 互相关

| 项 | 内容 |
|---|---|
| 做法 | 用**同一台录音设备**（单声道驻极体麦 + 手持录音机/手机录音 App）同时收录两台设备的扬声器输出；对两路录音做互相关，峰值位置即相对延迟 |
| 为什么必须同一台录音设备 | 两台录音设备各自的启动/采样时钟不同源，误差可轻易到几十 ms，直接掩盖待测目标 |
| 麦克风距离补偿 | **经验值**：声速 343m/s → **34.3cm ≈ 1ms**。两麦克风到两台设备扬声器的距离差必须实测并换算补偿；不补偿时该误差直接计入结果 |
| 能测什么 | 两台设备之间的音频输出相对偏差；单端音画（配合视频闪光时刻） |
| 精度 | **经验值 1–5ms**（受录音采样率与脉冲包络影响）；**需本次实测确认** |
| 局限 | 只能测「出声时刻」，测不到「上屏时刻」；需要安静环境；对蓝牙输出要额外考虑耳机自身延迟 |

### 4.3 测量方法 B：单设备双频标记音

| 项 | 内容 |
|---|---|
| 做法 | 只用**一台**设备外放/内录：播放交替的 800Hz / 1600Hz 短脉冲（10ms 脉冲、每 0.5s 一次），用一台录音设备收录，再用 Goertzel/FFT 判别每个脉冲的频率，从而确定「第几个脉冲」以及它的到达时刻 |
| 为什么用双频 | 单频脉冲只能测「有脉冲」，双频让每个脉冲自带序号（奇偶交替），**丢包/漏采后仍能对齐**，不会整体错拍 |
| 能测什么 | 单设备的音频输出链路延迟（软件时间戳 vs 真实出声时刻）；音频设备切换后的延迟变化 |
| 精度 | **经验值 1–3ms**；**需本次实测确认** |
| 局限 | 测不了视频；扬声器与录音设备距离必须固定 |
| 已做的脚本自检 | 生成本素材后，用 RMS 包络 + Goertzel 判别，60 个脉冲的起点间隔均为 500.0ms、频率严格 800/1600 交替；把序列整体平移 137.4ms 后脚本估出 137.0ms（误差 0.4ms）——**这只证明分析脚本可用，不构成任何设备测量结果** |

### 4.4 测量方法 C：高速摄像拍两个屏幕

| 项 | 内容 |
|---|---|
| 做法 | 手机/相机以 **240fps** 录制，把共享者屏幕与观看者屏幕放进同一画面（同一帧内）；逐帧看闪光次数差与帧号差 |
| 能测什么 | 端到端视觉延迟（共享者画面变化 → 观看者屏幕变化）；观众间播放偏差；两者可同时测 |
| 精度 | 240fps → 每帧 4.17ms；**经验值实际可达 ±1 帧（约 4ms）**；**需本次实测确认** |
| 局限 | 需要足够亮的屏幕与固定支架；滚动快门会造成斜纹；只能测到「屏幕上出现」，测不到音频；高帧率录制时长受限（几十秒量级），不适合长稳 |

**三种方法的关系**：A 测音频对齐，B 测单设备音频链路，C 测视觉与多端对齐。
**验收音画偏差（≤20ms/≤50ms）必须 A 或 C 至少一种 + B 辅助**，不能用 A/B/C 任一单独覆盖全部结论。

## 5. 多端同步验证

### 5.1 摆位

- 至少 **3 台**设备（需求 §15 建议值），理想 4 台（1 台共享者 + 3 台观看者）；
- 全部设备屏幕朝上平放或同一角度立起，**屏幕中心大致在同一平面**，间距 ≥30cm 避免遮挡；
- 相机/手机架在设备阵列正前方 1–2m，**一帧内拍到全部屏幕**（240fps，见 §4.4）；
- 音频测量时，各设备扬声器到录音麦克风的距离**逐一实测并补偿**（34.3cm ≈ 1ms，经验值）；
- 所有设备先关闭自动亮度与自动旋转，避免画面亮度/方向变化干扰读数。

### 5.2 取数

1. 每台设备播放同一测试素材，录屏/相机录制；
2. 逐帧解出每台设备的帧号（B 素材的 6 位码条，或人工读 `F%{frame_num}`）；
3. 以「共享者发出的帧号 N」为基准，统计每台观看者**在同一相机帧内**显示的帧号；
4. 换算成时间：`偏差ms = 帧号差 × (1000 / fps)`；相机帧内不确定度按 ±1/2 相机帧计；
5. 单次会话取 ≥300 个样本点（跨 ≥5 分钟），逐点记录。

### 5.3 统计

- 对观看者两两求偏差，得到偏差样本集；
- 输出 **P50 / P95 / max**，并同时给出样本数与测量不确定度；
- 判定看 **P95**（需求 §15 的「观众间播放偏差」），同时记录 max 以便发现长尾；
- **同时记录软件侧 `clockOffsetMs`/`clockRttMs`/`driftPpm`/`framesDropped`**（SYNC_ENGINE §6），
  用于在结果异常时区分「同步算法问题」与「测量方法问题」；
- 软件指标与外部测量**必须分开列表**，不得把 `e2eLatencyMs`（估算值）写进「实测」栏（需求 §14）。

## 6. 性能指标采集方法

### 6.1 端到端延迟（视觉）

- 摄像机同框拍摄「共享者屏幕」与「观看者屏幕」，两者显示同一测试素材；
- 读同一相机帧内的两个帧号差 → 帧号差 × 帧时长；
- 记录模式（REALTIME / SYNC / STABLE）与档位，因为目标值不同（100–200ms vs 200–350ms）；
- **禁止**用 `captureNanos` 到渲染回调的时间差直接当结论（`ARCHITECTURE.md` §6 已说明
  `captureNanos` 误差为编码器流水线延迟 1–3 帧）；软件侧数字只作交叉参考。

### 6.2 码率核对

三条独立来源，必须至少两条吻合才认可：

| 来源 | 做法 | 注意 |
|---|---|---|
| 应用内统计 | 诊断面板的发送码率（`state` 中的 `sharing.bitrate` 与真实编码参数） | 需求 §8.3 要求「所有参数必须真正作用于编码器」，所以还要看 `SourceInfo` 的真实值而非配置值 |
| 路由器/AP | 路由器后台的接口流量统计，或 AP 侧客户端流量 | 需扣除同网段其他流量 |
| 抓包 | 在能镜像端口的设备上抓 UDP 媒体端口，按时间窗口累计字节数 | 见 §8.2 骨架命令 |

**必须区分**：配置目标值（如「超清 12–20Mbps」）、UI 显示值、实际编码器输出值。
需求 §8.3 明确禁止「只改 UI 不改编码器」。

### 6.3 CPU / 内存 / 温度

| 指标 | 取法 | 备注 |
|---|---|---|
| CPU | `adb shell top -H -p <pid>` 或 `dumpsys cpuinfo` | 要分线程看编码回调线程与发送协程 |
| 内存 | `adb shell dumpsys meminfo <pid>` | 关注 PSS 增长趋势（长稳泄漏） |
| 温度/降频 | `adb shell dumpsys thermalservice`，配合 `/sys/class/thermal/thermal_zone*/temp` | 低端机长稳必测，降频会直接导致丢帧 |
| 帧率/丢帧 | `dumpsys gfxinfo`、应用内 `VideoScheduler.stats()` | 软件计数只能作参考，需与录屏核实 |
| 电量 | `dumpsys batterystats` 前后差值 | 需求 §9 要求对比功耗 |

## 7. 验收判定表（需求 §15 逐项）

> **本表所有「当前状态」一律为「未测」**：当前仓库没有可运行的采集/编码/传输/渲染链路
> （见 §10），端到端无法执行。此列只允许被 `docs/ACCEPTANCE_REPORT.md` 的实测结论替换。

| # | 指标 | 优先目标（需求 §15） | 基础验收（需求 §15） | 判定条件 | 测量方法 | 当前状态 |
|---|---|---|---|---|---|---|
| 1 | 视频画质 | 1080P60 | 1080P30 | 实际编码分辨率/帧率达到；`SourceInfo` 真实值 = 声明值 | 诊断面板真实参数 + 抓包解 SPS + 录屏核对 | 未测 |
| 2 | 视频码率 | 15–30 Mbps | 8 Mbps | 稳定段平均码率达到；无长时间掉到 0 | §6.2 三源核对 | 未测 |
| 3 | 实时模式端到端延迟 | 100–200ms | ≤500ms | 同框测得的视觉延迟 P95 达标 | §4.4 / §6.1 | 未测 |
| 4 | 同步模式端到端延迟 | 200–350ms | ≤600ms | 同上，模式为 SYNC | §4.4 / §6.1 | 未测 |
| 5 | 单端音画偏差 | ≤20ms | ≤50ms | 方法 A/B/C 测得的音画偏差 P95 达标 | §4.2 / §4.3 | 未测 |
| 6 | 观众间播放偏差 | ≤30ms | ≤80ms | ≥3 台设备的偏差 P95 达标 | §5 | 未测 |
| 7 | 房间自动发现 | ≤2s | ≤5s | 房间创建 → 其他设备列表出现，计时到出现为止 | 秒表 + 日志时间戳双记录 | 未测 |
| 8 | 加入后首帧 | ≤1s | ≤3s | 点「加入」→ 首个画面帧上屏 | 高速相机 + 日志交叉验证 | 未测 |
| 9 | 短暂断网恢复 | ≤2s | ≤5s | 断网 N 秒恢复后画面重新流动的时间 | 拔网/关 Wi-Fi 脚本 + 录屏 | 未测 |
| 10 | 同时观看人数 | 8 | 4 | 目标人数全部稳定观看且不互相拖慢 | §3.4 + 公平性观察 | 未测 |
| 11 | 连续稳定运行 | 4h | 2h | 全程无崩溃、无不可恢复漂移、内存无单调增长 | §6.3 + L4 长稳脚本 | 未测 |

补充判定（来自其他章节，容易被漏掉）：

| 项 | 依据 | 判定条件 | 状态 |
|---|---|---|---|
| 三种同步模式真实生效 | 需求 §10 | 切换 REALTIME/SYNC/STABLE 后抖动缓冲、阈值、丢帧统计**可观察到变化** | 未测 |
| 降级告知真实参数 | 需求 §8.3 | 设备不支持 1080P60 时必须显示真实生效值，不得静默 | 未测 |
| 密码不泄露 | 需求 §12 | 发现报文与日志中无密码/哈希（只有 `hasPassword`） | 未测（可 L1/L2 覆盖） |
| 无 Root/ADB/无障碍依赖 | 需求 §3 | 全新设备安装后仅授权即可使用 | 未测 |

## 8. 测试工具与脚本

### 8.1 素材生成

统一放 `scripts/gen_assets.sh`（本文 §4.1 三条命令的封装），输出到 `build/test-assets/`；要求脚本幂等、可用 `ffprobe` 自检，生成后打印每个文件的时长/帧率/采样率。

### 8.2 抓包与码率

```bash
# 建议骨架（tshark 段已用本机合成 UDP 流验证；adb 段需真机，未验证）
adb shell "tcpdump -i any -s 0 -w /data/local/tmp/media.pcap udp port 47811"  # 端口以实际 mediaPort 为准
adb pull /data/local/tmp/media.pcap
# 注意：ip.len 已含 IP(20)+UDP(8) 头，不要再 +28，否则每包多算 28 字节
tshark -r media.pcap -T fields -e frame.time_epoch -e ip.len \
  | awk '{t=int($1); b[t]+=$2} END{for(k in b) print k, b[k]*8/1e6" Mbps"}'
```

已在本机用 `tcpdump -i lo` 抓 60fps×1200B 合成 UDP 流验证过上述 `tshark`+`awk` 逻辑：
读出的每秒字节数与注入的 `包数 × 1228B` 一致（约 0.59 Mbps / 60 包每秒）。
**这是管线的算术自检，不是 LoCoView 的码率结果。**

注意：抓包本身会改变时序（尤其低端机），**抓包测得的延迟不能当验收数据**，只用于码率与包长分布。

### 8.3 日志与诊断导出

- 应用内建「性能统计 / 诊断日志导出」（需求 §14），导出内容必须带**指标类型标记**；
- 命令行辅助：`adb logcat -v time -s RoomServer RoomClient VideoScheduler AudioClock > run.log`；
- 接收端音质问题目前只能靠诊断指标定位（`count.underruns`、`count.audioDropped`、
  `sync.avSkewMs`）；alpha.8 的 PCM 录音调试工具已在 alpha.10 移除，不再提供 WAV 落盘；
- 每次真机测试必须记录：设备型号、API、ROM 版本、网络类型、档位、同步模式、测试时长、APK 版本号。

### 8.4 弱网/损伤注入

- 优先用路由器 QoS/限速做「真实弱网」，其次用 `tc netem`（需要 root 或有线桥接环境，**与「不需要 Root」约束冲突，只用于测试机**）；
- 参数档位建议：1% / 3% / 5% 丢包；20/50/100ms 延迟；2/5/10Mbps 限速；
- 每次只改一个维度，避免归因困难。

## 9. 回归策略

### 9.1 CI（每次提交）

现有 `.github/workflows/pr-check.yml` 与 `build.yml` 已执行：`./gradlew test lint`、`:app:assembleDebug`、`:app:assembleRelease -PskipSigning=true`，并检查 `docs/TEST_PLAN.md` 等文档非空（本文件即该检查的目标）。

补充要求：
- 新增业务类**必须**带单测，否则 PR 不合入（`CONTRIBUTING.md`「提交前」）；
- 单测总时长控制在 5 分钟内（当前 165 项约 1–2 分钟，见本地复跑）；
- L2 loopback 集成测试落地后进 CI，但必须绑定动态端口，避免并发冲突。

### 9.2 真机（每次版本）

| 范围 | 频率 | 必测项 |
|---|---|---|
| 冒烟 | 每个版本 | 发现 → 加入 → 共享 → 2 人观看 → 聊天 → 退出（一台低端 + 一台中端） |
| 核心矩阵 | 版本候选 | §3.1 三档 × §3.3 主要网络 × 2/4 人 |
| 性能验收 | 里程碑（1F） | §7 全表 + §5 多端 |
| 长稳 | 里程碑 | 2h（基础）/ 4h（优先）连续运行 |

### 9.3 必须重测的情况

1. 编码/解码参数、GOP、码率策略改动 → §7 的 1/2/3/4/5 全部重测；
2. `ClockSync` / `AudioClock` / `VideoScheduler` 任一算法改动 → 单端音画与多端同步全部重测；
3. 传输层改动（分片、信封、FEC/重传、TCP/UDP 切换）→ 弱网 + 码率 + 长稳重测；
4. `SyncProfile` 参数改动 → 三种模式的差异必须重新举证（需求 §10）；
5. 同步模式默认值或 UI 切换逻辑改动 → 模式差异重测；
6. 新增 OEM/API 支持或 `targetSdk` 升级 → 兼容性矩阵重跑；
7. 任何「只改 UI 不改编码器」的怀疑 → 用 `SourceInfo` 真实值 + 抓包反查（需求 §8.3）。

## 10. 已知测试盲区（诚实清单）

| # | 盲区 | 说明 |
|---|---|---|
| B1 | **端到端链路仍缺第二台 Android 设备** | 采集 → 编码 → 分发 → 解码 → 渲染已全部接线；真机已验证采集/编码与浏览器 MSE 画面，浏览器音视频合流在模拟器 + PC Edge 验证，但应用内接收端解码、音频输出与同步必须在第二台 Android 设备上测。真机 ↔ 模拟器受模拟器 NAT 限制（K-MEDIA-13）。§3–§7 仍待双机执行 |
| B2 | 音画同步方法参数未定标 | 34.3cm≈1ms、1–3ms、1–5ms、±1 帧等均为 MiPlay 经验值，**需本次实测确认**；不同手机扬声器/麦克风频响差异会改变包络检测阈值 |
| B3 | 蓝牙/HDMI 输出延迟无法软件测 | 只能在真机上用外部录音测（SYNC_ENGINE 盲区 S2）；每款耳机延迟不同，不能给通用结论 |
| B4 | `AudioTrack.getTimestamp` 机型差异 | 部分低端机返回 `ERROR_INVALID_OPERATION`（SYNC_ENGINE 盲区 S1），此时音频时钟退化，音画偏差可能超验收 |
| B5 | 编码器 `captureNanos` 打点误差 | 误差 = 编码器流水线延迟（量级 1–3 帧），无法在应用层校准（ARCHITECTURE §6、盲区 S4） |
| B6 | AP 隔离 / 企业网多播过滤 | 无法在 CI 复现，只能靠真机现场验证；发现失败时的降级路径（二维码/手动 IP）必须人工验证 |
| B7 | FLAG_SECURE / DRM / 第三方禁止采集 | 按需求 §3 不绕过，只能验证「有明确提示」，**正确性无法验证**（本来就不该采集到） |
| B8 | 8 人并发的公平性 | 需要 8 台真机同时在线，实验成本高；短期内只能用「人为限速单台」近似，近似本身有偏差 |
| B9 | 长稳 4h 的自动化 | 目前无自动化长稳脚本；人工守 4h 不可持续，需补「自动跑 + 关键指标落盘 + 异常自动截图」的骨架 |
| B10 | 无 `androidTest` | 仓库无任何 instrumentation 测试目录，MediaCodec/MediaProjection/Surface 相关行为**全部只能人工真机验证** |
| B11 | 弱网注入与环境不一致 | `tc netem` 需要 root/桥接，与「不需要 Root」的发布约束不同；路由器 QoS 又难以精确复现同一损伤 |
| B12 | 测量工具本身未定标 | §4–§6 的脚本只做过**合成信号自检**（生成→解析一致），没有对真实设备做过已知偏差注入的校准实验 |
| B13 | 旧版本兼容 | 房间协议目前无版本协商字段，多版本混连行为未定义、未测 |

**结论**：当前能给出的可信结论只有 L1 单测层（23 个测试类、165 项，本地复跑通过），加上 3 项设备侧 instrumented 测试（`TestPatternPipelineTest` 验证测试图样持续出帧；`AudioPlayerTest` 验证音频写队列不阻塞、超限丢最旧块），以及模拟器与 OnePlus GM1911 真机上的 UI、采集、编码、应用级浏览器门户（找房间 / 加入 / MSE 播放）与房间控制链路；接收端解码、音频输出、音画同步、延迟与全部弱网/长稳/兼容矩阵仍然「未测」。任何把估算值、配置值、模拟值写成实测结论的做法都违反需求 §14 与 `CONTRIBUTING.md`「不虚构测试结果」。
