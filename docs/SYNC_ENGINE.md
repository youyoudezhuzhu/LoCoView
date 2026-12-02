# 同步引擎设计

> 需求 12 的落地设计。三层必须分开：**单端音画同步**、**多端播放同步**、**相对共享者的端到端延迟**。

## 1. 时钟体系

| 时钟 | 基准 | 用途 | 实现 |
|---|---|---|---|
| **本地单调钟** | `SystemClock.elapsedRealtimeNanos()`（含深睡、不受校时影响） | 所有调度的唯一坐标系 | `AndroidMonotonicClock` |
| **房间媒体时钟** | 房主单调钟 + 采集时刻 | 定义"第 X 纳秒的采集内容应在何时呈现" | `RoomClock`（offset + drift） |
| **音频播放时钟** | `AudioTrack` 帧位置 → 单调钟 | 单端音画的主时钟 | `AudioClock` |
| ~~墙钟~~ | `System.currentTimeMillis()` | **禁止**参与任何同步计算 | — |

为什么禁用墙钟：NTP 步进、用户改时间、休眠恢复都会让它跳变；一次跳变
就能让整个房间的时间轴错乱（MiPlay 早期就踩过，见 TECHNICAL_RESEARCH §5）。

## 2. 多端时钟同步（四时间戳）

```
Viewer                       Host
t1 = clock.nanos()
   ──── PING{t1} ────────────▶  t2 = clock.nanos()
                                  t3 = clock.nanos()
   ◀── PONG{t1,t2,t3} ─────────
t4 = clock.nanos()

RTT    = (t4 - t1) - (t3 - t2)
offset = ((t2 - t1) + (t3 - t4)) / 2      // 房主钟 - 本地钟
```

工程细节（`sync/clock/ClockSync.kt`）：

| 机制 | 参数 | 理由 |
|---|---|---|
| **min-RTT 滤波** | 窗口 8 个样本，取 RTT 最小者 | 排队只会让 RTT 变大，最小 RTT 最接近真实偏移（NTP 标准做法） |
| **漂移 ppm 回归** | 窗口内 offset-时间 线性回归，剔除 >500ppm 的异常 | 晶振差 20–100ppm，10 分钟就能超 40ms 预算，必须预测而非事后纠正 |
| **样本过期** | 60s | 网络切换后旧样本失效 |
| **不确定度** | `max(1ms, RTT/2)` | 上下行不对称时误差上界 |
| **重置** | 网络切换/重连时 `reset()` | 路径完全变了 |

预期精度【待真机验证】：同 LAN 1–3ms；家用 Wi-Fi 5–30ms；跨网 20–100ms。

## 3. 单端音画同步（音频为主时钟）

### 3.1 为什么以音频为主时钟

- 人耳对音频空隙/跳变极敏感（几十 ms 的 underrun 就能听出来），视频丢一两帧几乎不可见；
- 音频硬件输出时钟匀速且不可加速，视频可以等、可以丢；
- 专业播放器（ffplay/mpv/ExoPlayer）通用做法。

### 3.2 音频时钟锚定

```kotlin
// AudioTrack 写入后取 timestamp
audioTrack.getTimestamp(ts)          // ts.nanoTime 是 TIMEBASE_MONOTONIC
audioClock.onTimestamp(ts.framePosition, ts.nanoTime)
// 之后任意时刻
val nowMediaNs = audioClock.mediaTimeNanos()
```

关键点：

1. **写入 ≠ 出声**：`AudioTrack` 有 buffer，必须用 `AudioTimestamp.framePosition` 锚定；
2. **锚点会漂**：`AudioClock` 持续统计 `driftPpm`；
3. **设备切换必须重锚**：拔耳机/蓝牙切换会重建 AudioTrack，旧锚点作废；
4. **首帧不卡**：没有 timestamp 时先用"写入即播放"乐观锚定，拿到 timestamp 后纠正。

### 3.3 视频调度（`VideoScheduler`）

| 条件 | 决策 | 说明 |
|---|---|---|
| `frameMedia - audioMedia > 0` | `WAIT` | 视频提前 → 等到目标时刻再渲染 |
| `0 ≥ 落后 > -maxLateMs` | `RENDER_NOW` | 轻微落后 → 立即渲染 |
| `落后 > maxLateMs`（40ms） | `DROP` | 超过一帧的落后 → 丢弃过期帧 |
| `落后 > 400ms` 或连续丢 >12 帧 | `RESYNC` | 严重失步 → 重锚（回关键帧/重置解码器） |

**为什么这样分层**：实时场景宁可少一帧也不要越走越慢；
而连续丢帧会破坏 P 帧依赖链，到一定程度必须重锚而不是继续丢。

**重锚的实际动作**（`MediaSession`）：`RESYNC` 只是标记，下一帧到来时才
`flush + start` 解码器（丢掉积压的输入与已解码未呈现的输出）、置
`waitingForKeyFrame`、通过订阅通道请求 IDR；关键帧到达后恢复。

**重锚冷却期**：`RESYNC` 之后 3 秒内，落后帧一律立即呈现。没有冷却期的话，
链路本身慢几百毫秒时每一帧都会再次触发重锚，表现为画面一直黑/一直不出。
冷却期只保证画面能恢复，真正的积压由解码器重置清除。

### 3.4 禁止的"伪同步"

- ❌ 给视频固定加 N 毫秒延迟"看起来对齐"——设备/内容一变就崩；
- ❌ 用网络到达时间当播放时刻；
- ❌ 只对齐 `currentTime` 而不管实际呈现时刻。

手动音画校准（±500ms 滑杆）只作为**兜底**，自动同步是主路径。

### 3.5 音频缺失时的兜底

调研发现 scrcpy **音频侧没有时钟模型**，而 PushMi 场景**没有视频**。
LoCoView 两者都有，所以需要一套兜底：当音频不可用（用户关闭/采集失败）时，
`VideoScheduler` 改用**本地单调钟自走**（`wallClockAnchor + elapsed`），
并标记 `audioMaster = false`（诊断可见）。此时单端音画偏差不适用（无音频），
但多端同步仍然有效（都走房间时间轴）。

## 4. 多端播放同步

### 4.1 目标定义

```
同一观众设备：|实际呈现帧时刻 - 房间时间轴目标时刻| ≤ 30ms（目标）/ 80ms（验收）
```

### 4.2 机制

```
房主时间轴            viewer A                  viewer B
captureNanos ──► RoomClock.toLocal(captureNanos) ──► 目标本地时刻
                        │                            │
                   VideoScheduler               VideoScheduler
                        │                            │
                   AudioClock（主）             AudioClock（主）
```

- 每个观看者独立把"采集时刻"换算成本地时刻（`offset` + `drift`）；
- 音频以本地 `AudioTrack` 为准，**不强行重采样**（除非偏差 > 阈值）；
- 视频按 `VideoScheduler` 调度；
- 观看者之间的偏差 ≈ 各自时钟同步误差 + 各自音频输出链路差异。

### 4.3 公平性（需求 12.3）

- **慢网络观众不得拖慢全房间**：接收侧缓冲独立，房主不因某观众卡而等待；
- **落后观众单独追赶**：`RESYNC` 只作用于该观众；
- **新加入者**：从当前时间轴位置起播（不回放历史缓冲），请求关键帧后立即追上；
- **稳定模式**：STABLE 目前只放宽丢帧/重锚阈值并加大音频输出缓冲；
  「以最慢者对齐」尚未接入（见下表），不得据此宣称已实现。

### 4.4 三种模式的实际参数（`SyncProfile`）

| 参数 | REALTIME | SYNC（默认） | STABLE | 现状 |
|---|---|---|---|---|
| 接收侧抖动缓冲（时钟信任门槛） | 30ms | 80ms | 200ms | ✅ 生效 |
| 视频晚到阈值 | 25ms | 40ms | 80ms | ✅ 生效 |
| 重锚阈值 | 250ms | 400ms | 800ms | ✅ 生效 |
| 音频输出缓冲 | 60ms | 80ms | 120ms | ✅ 生效（直接计入端到端延迟） |
| 发送侧目标缓冲 `sendQueueFrames` | 20 | 30 | 60 | ⚪ 未接入：队列在共享者侧，固定 12 帧 |
| 音频速率消化 `audioRateCorrectionPercent` | ✕ | ±3% | ±1% | ⚪ 未接入 |
| 多端对齐 `alignment` / `favorSlowest` | 最小等待 | 中位对齐 | 最慢者对齐 | ⚪ 未接入 |
| 丢帧倾向 | 激进 | 平衡 | 保守 | ✅ 由前两行阈值体现 |

切换模式会真实改变上表中标 ✅ 的行，诊断面板展示的是"当前生效值"。
未接入的字段在 `docs/KNOWN_ISSUES.md` 有登记。

## 5. 漂移与长时稳定性

| 源 | 量级 | 对策 |
|---|---|---|
| 晶振差 | 20–100 ppm = 72–360 ms/h | ppm 回归 + 预测补偿 |
| 音频输出时钟 vs 系统时钟 | 未知（【待真机验证】） | `AudioClock` 持续 reanchor + driftPpm 统计 |
| 编码器时间戳漂移 | 未知（【待真机验证】） | 用采集侧打点为主，不依赖 codec PTS |
| 房间时间轴漂移 | offset 漂移 | 60s 一次后台重同步 |

预算换算：40ms 预算 / 30ppm ⇒ **1333 秒**就会超标，所以必须持续闭环。

## 6. 诊断指标（必须区分类型）

| 指标 | 类型 | 来源 |
|---|---|---|
| `clockOffsetMs` | **实际测量值** | `ClockSync.estimate()` |
| `clockRttMs` | 实际测量值 | 同上 |
| `driftPpm` | 软件估算值 | 线性回归 |
| `audioBufferMs` | 实际测量值 | `AudioClock.bufferDepthMs()` |
| `avSkewMs` | 软件估算值 | `frameMedia - audioMedia` |
| `framesDropped` | 实际计数 | `VideoScheduler.stats()` |
| `e2eLatencyMs` | **估算值**（需外部设备验证） | captureNanos → 收到时刻，误差约时钟 RTT/2 |
| `targetLatencyMs` | **配置目标值** | `SyncProfile` |

诊断报告（alpha.6 起）按**每秒一次**采样，发送端与接收端都要看：

| 指标 | 端 | 含义 |
|---|---|---|
| `encode.fps` | 共享端 | 编码器每秒输出帧数（累计值差分 / 实际间隔） |
| `send.queue` | 共享端 | 各观看者发送队列的最大深度（帧） |
| `send.bitrateBps` | 共享端 | 实际发出的字节折算码率 |
| `recv.fps` | 观看端 | 每秒收齐的完整视频帧 |
| `render.fps` | 观看端 | 每秒被调度上屏（解码输出）的帧 |
| `sched.dropFps` | 观看端 | 调度器每秒判定丢弃的帧（落后音频超过阈值） |
| `recv.bitrateBps` | 观看端 | 实际收到的字节折算码率 |
| `sync.e2eLatencyMs` | 观看端 | 采集时刻 → 本机收到的估算延迟 |
| `sync.avSkewMs` | 观看端 | 每帧带符号的音画偏差（正=视频提前） |
| `sched.waitMs` | 观看端 | 视频提前时调度器要求等待的毫秒 |
| `wav.bytes` | 观看端 | 接收音频录音已写入的字节数（开启调试录音时） |
| `count.wavDroppedBytes` | 观看端 | 录音因停止/超时/队列溢出丢弃的字节数 |

**判读**：`encode.fps` 达标且 `send.queue` 接近 0 → 发送端正常；`recv.fps` ≈ `encode.fps`
但 `render.fps` 低且 `sched.dropFps` > 0 → 解码/调度跟不上；`recv.fps` 低且
`count.recvIncomplete` 增长 → 丢包/乱序导致整帧缺失；`count.streamBroken` 与
`count.keyframeRequests` 同步增长 → 参考链被丢包打断；听到爆音时看
`count.underruns`（AudioTrack 欠载）与 `count.audioDropped`（音频队列溢出丢帧）。
开启「录制接收音频（调试）」后，`wav.bytes` 应约以 `采样率 × 帧字节` 的速度增长
（48kHz 立体声为 192000 B/s）；`count.wavDroppedBytes` 必须为 0，否则录音本身
不完整，不能拿来判断音质。计数器在开始观看/共享时重置，报告只对应本次会话。

界面上必须用不同标识区分（例如实测带 `≈` 或不带）。**不得把配置值显示为实测值。**

## 7. 尚未验证（诚实清单）

| # | 事项 | 说明 |
|---|---|---|
| S1 | `AudioTrack.getTimestamp` 在各机型上的准确性 | 部分低端机返回 `ERROR_INVALID_OPERATION` |
| S2 | 蓝牙/HDMI 输出延迟实际值 | 只能在真机上用外部录音测 |
| S3 | 多端同步真实偏差 | 需 3 台设备 + 高速摄像/外部麦克风 |
| S4 | 编码器实际延迟（captureNanos 打点误差） | 需对比 `expectedPresentationTime` |
| S5 | 弱网下 `RESYNC` 的频率是否可接受 | 需真机弱网模拟 |

这些在 `docs/ACCEPTANCE_REPORT.md` 对应行标「待真机验证」。
