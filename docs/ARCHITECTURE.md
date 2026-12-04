# 架构设计

> 原则：模块化、可替换、可测试、不过度工程化。
> 首要解耦目标：房间系统 ↔ 媒体系统；采集 ↔ 传输；编解码 ↔ 协议；同步引擎独立接口；UI ↔ 后台服务。

## 1. 模块图

```mermaid
graph TD
  app --> room
  app --> media
  app --> sync
  app --> core
  room --> core
  media --> core
  sync --> core

  subgraph core[core]
    model[model]
    common[common]
    network[network]
    storage[storage]
    diagnostics[diagnostics]
    update[update]
  end
  subgraph room[room]
    discovery[discovery]
    server[server]
    client[client]
    membership[membership]
    chat[chat]
  end
  subgraph media[media]
    source[source]
    capture[capture]
    encoder[encoder]
    transport[transport]
    decoder[decoder]
    renderer[renderer]
  end
  subgraph sync[sync]
    clock[clock]
    audio[audio]
    video[video]
    multidevice[multi-device]
  end
```

## 2. 依赖方向（单向）

```
app  →  room:* / media:* / sync:*  →  core:*
```

`app` 同时承担 UI 与装配：`MainActivity` 只做导航，`SessionViewModel` 持有会话状态，
`RoomController` 把房间客户端、共享管线与媒体订阅接在一起。UI 代码全部在
`app/src/main/java/com/jzh/locoview/ui/`，不单独拆 feature 模块——单人项目里这层拆分
只会增加依赖配置成本。

- `core:model` 不依赖任何其他业务模块（纯数据）。
- `media:transport` 不依赖 `media:encoder`（只吃 `ByteArray` + 时间戳）。
- `sync:*` 不依赖 `media:*`（只依赖时钟与诊断接口）——这让同步算法可以纯 JVM 单测。
- `room:server` / `room:client` 共享 `core:network` 的线协议，但**不共享状态类**。

## 3. 关键接口

### 3.1 MediaSource（媒体来源抽象）

```kotlin
interface MediaSource {
    val type: MediaSourceType          // SCREEN / LOCAL_FILE / NETWORK / NAS / EXTERNAL_STREAM
    val seekable: Boolean
    val durationMs: Long?
    val timeline: TimelineKind          // MONOTONIC_ABSOLUTE / MEDIA_RELATIVE
    suspend fun start(config: SourceConfig): SourceInfo
    suspend fun stop()
    suspend fun reconfigure(config: SourceConfig)
    val state: StateFlow<SourceState>
}
```

第一阶段实现 `ScreenCaptureSource`，其余三个为显式空实现（抛
`UnsupportedOperationException`），保证编译期可见扩展点。

### 3.2 Transport（媒体传输抽象）

```kotlin
interface MediaTransport {
    suspend fun open(ticket: MediaTicket): Unit
    suspend fun send(track: Track, bytes: ByteArray, captureNanos: Long, keyFrame: Boolean)
    fun requestKeyFrame()
    val stats: StateFlow<TransportStats>
    suspend fun close()
}
```

实现：`UdpMediaTransport`（信封 + 分片 + 重组 + FEC/重传策略预留）。
**协议与编解码解耦**：transport 只见字节与时间戳，不认识 H.264 的 NAL。

### 3.3 SyncEngine（同步引擎）

```kotlin
interface SyncEngine {
    val mode: SyncMode                 // REALTIME / SYNC_WATCHING / STABLE
    suspend fun start(role: SyncRole)  // SHARER / VIEWER
    fun onAuthoredFrame(track: Track, captureNanos: Long)      // 发送侧
    fun onDeliveredFrame(frame: Frame): Long                   // 接收侧：返回"应在何时呈现"
    fun onAudioAnchor(mediaNs: Long, monoNs: Long)             // 音频时钟锚点
    fun setRoomClock(clock: RoomClock)                         // 房间媒体时钟
    val metrics: StateFlow<SyncMetrics>
}
```

## 4. 数据流

### 4.1 发送侧

```
MediaProjection → VirtualDisplay → MediaCodec.InputSurface
                                      │
                            output buffer (Annex-B, presentationTimeUs)
                                      │  ← 打上 captureNanos（见 §6）
                                      ▼
                              Fragmenter → 每观看者独立发送队列
                                      │
                                      ▼
                              UDP media : mediaPort
```

- 编码器**只有一个**，所有观看者共享同一份编码数据（需求 11）。
- 每个观看者有自己的有界队列（容量 12 帧，30fps 约 400ms），满了丢**最旧的帧**
  （丢到关键帧则补一次 IDR 请求）——丢新帧会让队列一直保持满，延迟永远下不来。
- 新观看者加入 → 请求关键帧（`FLAG_KEY_FRAME`），不等自然 GOP。

### 4.2 接收侧

```
UDP → Reassembler（TTL 200ms）→ FrameOrderer（按 frameId 排序，最多等 30ms）
                                   │
                    视频 → 解码器（MediaCodec）→ SurfaceView/TextureView
                    音频 → AudioTrack（按 AudioClock 锚定）
```

- **为什么要排序**：分片收齐顺序 ≠ 发送顺序。关键帧分片最多、常常最后收齐，
  若按收齐顺序解码，P 帧会先于参考帧进解码器，画面花屏/拖影并一直传播到
  下一个 IDR。`FrameOrderer` 对顺序到达的帧零延迟，仅对乱序帧等最多 30ms；
  出现空洞则跳过并通知上层「参考链已断」→ 重置解码器 + 请求 IDR。
- **音频为主时钟**：`AudioClock.mediaTimeNanos()` 是唯一权威。音频输出缓冲
  按同步模式取 60/80/120ms，这个值直接计入端到端延迟。
- 视频帧到达后先入 1 帧深的调度缓冲，由 `VideoScheduler.decide()` 决定
  WAIT / RENDER_NOW / DROP / RESYNC。

### 4.3 控制面

```
受控 TCP 长连接（长度前缀帧）
 ├─ 文本 JSON：加入/聊天/共享/设置/踢人/关房
 ├─ PING/PONG：四时间戳时钟同步（sync:clock）
 └─ 媒体票据：加入后签发，连媒体端口时校验
```

## 5. 房间与媒体的解耦

| 关注点 | room | media |
|---|---|---|
| 谁在看 | ✅ 成员表 | ❌ 只知道"有多少连接" |
| 谁在共享 | ✅ 共享者 ID + 参数摘要 | ✅ 只关心自己的采集/编码状态 |
| 权限 | ✅ 密码、角色、票据 | ❌ 只校验票据 |
| 传输 | ❌ 不碰媒体数据 | ✅ 独立端口、独立线程 |

媒体端口**只认票据**，不认房间密码——票据由房间服务签发，
所以"知道房间密码"才能拿到票据（需求 12）。

## 6. 时间戳真相（关键设计决策）

调研结论（`docs/TECHNICAL_RESEARCH.md` §5、V26）：**MediaCodec 通过 InputSurface
输出的 `presentationTimeUs` 不能等同于"采集时刻"**，不同设备/编码器行为不一致，
且 `eglPresentationTimeANDROID` 的注入是否原样透传尚未验证。

因此 LoCoView 的策略：

1. **发送侧**在编码器 `onOutputBufferAvailable` 回调里用
   `SystemClock.elapsedRealtimeNanos()` 打点，记为 `captureNanos`（近似采集时刻，
   误差 = 编码器流水线延迟，量级 1–3 帧）。
2. 若启用 GL 路径，则用 `SurfaceTexture.getTimestamp()` → `eglPresentationTimeANDROID`
   注入，并把 flag `FLAG_TIMESTAMP_IS_INJECTED` 随帧下发，让接收侧知道
   这个时间戳的可信度档次。
3. **不对外声称"视频 PTS = 采集时刻"**，只声称"相对同一时钟基准的稳定映射"——
   同步算法需要的是**一致性**，不是绝对精度；绝对延迟由诊断系统单独测量。

## 7. 三种同步模式的真实差异

| 参数 | 实时 REALTIME | 同步 SYNC（默认） | 稳定 STABLE | 是否生效 |
|---|---|---|---|---|
| 接收侧抖动缓冲（时钟信任门槛） | 30ms | 80ms | 200ms | ✅ |
| 视频晚到阈值 | 25ms | 40ms | 80ms | ✅ |
| 重锚阈值 | 250ms | 400ms | 800ms | ✅ |
| 音频输出缓冲 | 60ms | 80ms | 120ms | ✅ |
| 发送侧队列 `sendQueueFrames` | 20 | 30 | 60 | ⚪ 未接入（固定 12 帧） |
| 速率消化（音频） | 关闭 | ±3% | ±1% | ⚪ 未接入 |
| 多端对齐策略 | 最小等待 | 中位对齐 | 最慢者对齐 | ⚪ 未接入 |

这些参数在 `sync/multi-device/SyncProfile.kt` 中集中定义，
**UI 切换模式会真实改变标 ✅ 的行**，诊断面板展示当前生效值（需求 12.5）。
未接入的字段登记在 `docs/KNOWN_ISSUES.md`。

## 8. 错误与降级

| 失败 | 降级 |
|---|---|
| 无法采集内部音频 | 只共享画面 + 明确提示 |
| 硬件编码器初始化失败 | 换备选编码器 → 软编（降分辨率） → 报错 |
| 硬件解码器不支持 | 软解（性能受限，提示用户） |
| 时钟同步不可用 | 退化为"只用本地时钟"，多端同步精度下降并在诊断中标注 |
| 网络抖动大 | 自动切 STABLE 模式或提示用户 |
| 观看者落后过多 | 单独重锚，不拖慢其他人 |

## 9. 测试策略

- `sync:clock` / `sync:audio` / `sync:video` / `media:transport` **纯 JVM 单测**
  （注入 `FakeMonotonicClock`，不依赖 Android runtime）。
- `room:server` 用本地 loopback 做集成测试（真实 Socket）。
- 端到端需要真机（见 `docs/TEST_PLAN.md`）。

## 10. 并发模型

| 线程/调度器 | 用途 |
|---|---|
| `Dispatchers.IO` | Socket、NSD、文件 |
| `Dispatchers.IO.limitedParallelism(2)` | MediaCodec 阻塞 drain 循环 |
| 编码器 HandlerThread | `MediaCodec.setCallback` 回调线程 |
| `Dispatchers.Main` | UI 状态收集 |
| `AudioTrack` 内部线程 | 音频输出 |

规则：**编码回调线程不做任何阻塞操作**（只做分片+入队）；
发送由每观看者独立协程从队列取包发送。
