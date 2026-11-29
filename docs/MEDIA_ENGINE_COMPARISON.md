# 媒体引擎方案对比与选型

> 结论先行：**第一阶段采用「原生媒体管线」**（MediaCodec 硬编 + MediaPacket 自研传输 + MediaCodec 硬解），
> 不引入 WebRTC。
>
> 状态说明：本文的对比依据是**源码级调研**（`docs/TECHNICAL_RESEARCH.md`），
> **尚未进行真机 A/B 实测**。标记【待真机验证】的条目必须在实施前补齐实测数据。

## 1. 候选方案

| 方案 | 组成 | 主要依赖 |
|---|---|---|
| **A. WebRTC** | libwebrtc 屏幕共享 + 内部音频注入，PeerConnection 直连 | vendored libwebrtc（~15MB/ABI）、SDP/ICE 信令 |
| **B. 原生媒体管线** | MediaProjection → MediaCodec → 自研 MediaPacket → MediaCodec | 仅 Android 平台 API |
| C. RTSP/RTP | ScreenStream 式 RTSP 服务端 + RFC 6184 打包 | 需要自己实现 RTP/RTCP |

## 2. 逐维对比

| 维度 | A. WebRTC | B. 原生管线 | 依据 |
|---|---|---|---|
| 一次编码多端分发 | ❌ 每个 PeerConnection 独立编码（调研结论：不得假设共享编码器）；可绕开为单编码 + 多 PeerConnection 注入，但需 hack | ✅ 天然共享 | R03 §1 |
| 精确播放调度 | ❌ 播放由接收端 jitter buffer + NetEQ 决定，无法按"房间时间轴"精确调度 | ✅ 完全可控 | R03 §2.3 |
| 多端同步 | ❌ WebRTC 的 RTCP SR/NTP 只保证单会话内音画同步，跨接收端不保证 | ✅ 自己实现四时间戳 + 统一时间轴 | R01 §6、R03 |
| 系统内部音频 | ⚠️ 需自定义 AudioDeviceModule 注入 AudioPlaybackCapture | ✅ AudioRecord 直读 | R02 §4 |
| 高码率（15–30Mbps） | ⚠️ 需改 SDP/带宽估计/拥塞控制，默认会限速 | ✅ MediaCodec 设多少就是多少 | R02 §5 |
| 延迟下限 | 受 jitter buffer（默认 100–300ms）限制 | ✅ 可控到 1 帧 | R03 §2 |
| 弱网能力 | ✅ 强（FEC/NACK/拥塞控制/带宽自适应） | ❌ 需自建（首期只做关键帧请求 + 队列丢帧） | — |
| APK 体积 | ❌ +15–25MB/ABI | ✅ 0 | R02 §1 |
| 无公网 STUN/TURN | ⚠️ 需完全禁用 ICE，仅 host candidate；局域网可用但边界情况多 | ✅ 不涉及 | 需求 3 |
| 开发成本 | 中（集成 + 调试 SDP/ICE） | 中高（自己写打包/重传/抖动缓冲） | — |
| 可维护性 | 依赖第三方二进制 | 全自有代码 | — |
| 许可证 | BSD-3（libwebrtc） | — | — |

## 3. 关键否决理由（针对 WebRTC）

1. **无法精确多端同步**（需求 12 的核心）。WebRTC 的接收端播放时刻由内部
   jitter buffer 与 NetEQ 决定，应用层拿不到"这一帧何时上屏"的控制权。
   要满足"观众之间 ≤30ms"，必须由应用层按房间时间轴调度——这正是 WebRTC 拿走的。
2. **一次编码多端分发不成立**。调研结论明确：多个 PeerConnection **不会**自动共享
   同一个硬件编码器。8 人房间会创建 8 个编码器 → 硬件编码器数量有限（通常 1–2 个）→ 必然失败。
3. **默认行为与"局域网高码率低延迟"冲突**：带宽估计会把 20Mbps 压到几 Mbps。

## 4. 采用的方案 B（原生媒体管线）

```
发送侧                                       接收侧
MediaProjection                              UDP :mediaPort
  ↓                                            ↓
VirtualDisplay                              Reassembler
  ↓                                            ↓
MediaCodec.InputSurface                     MediaCodec（硬解）
  ↓ H.264/H.265 ES（Annex-B）                   ↓
captureNanos 打点                            VideoScheduler ──→ SurfaceView
  ↓                                            ↑
Fragmenter（≤1200B/包）                     AudioClock（主时钟）
  ↓                                            ↑
每观看者独立有界队列 → UDP                    AudioTrack
```

### 4.1 传输层：自定义 UDP 信封

**为什么不用标准 RTP**：
- RTP 的 SSRC/CSRC/RTCP 是为多方会议 + 跨网关设计，LoCoView 是房间内 1→N，
  房间 ID + 成员索引足够；
- 但**分片规则**沿用 RTP 的思路（每包带 frameId + fragIndex/fragCount），
  未来若要加 RTP 兼容层，编码侧不用改。

**信封格式**（`media/transport/MediaEnvelope.kt`，24 字节）：

| 偏移 | 字段 | 说明 |
|---|---|---|
| 0..3 | magic "LCV1" | |
| 4 | version:4 \| flags:4 | KEK_FRAME / CONFIG / DISCONTINUITY / END_OF_FRAME |
| 5 | track | 0=video, 1=audio |
| 6..7 | seq | 每 track 独立 |
| 8..11 | frameId | 同帧分片共享 |
| 12..13 | fragIndex | |
| 14..15 | fragCount | |
| 16..23 | captureNanos | 发送侧单调时钟 |

**风险（必须诚实记录）**：调研的三份分册中**没有任何项目用 UDP 承载自定义媒体包**
（ScreenStream 的 RTSP 服务端是 TCP、PushMi 用 RTP/AVP/TCP、scrcpy 走 adb）。
因此 UDP 路线的**丢包/乱序/拥塞行为未经验证**。
→ **实施策略：先跑通 TCP（同一信封格式，仅换承载），再切 UDP 做 A/B。**
（`docs/KNOWN_ISSUES.md` 列出该待办。）

### 4.2 音频：PCM 直传优先

| 方案 | 码率 | 延迟 | 音质 | 结论 |
|---|---|---|---|---|
| **PCM 16bit 48k 立体声** | 1.536 Mbps | 最低（无编解码） | 无损 | ✅ **默认** |
| Opus 128kbps | 128 Mbps→0.128 Mbps | +2.5–20ms | 很好 | 弱网备选（预留） |
| AAC-LC 192kbps | 0.192 Mbps | +20–40ms | 好 | ❌ 不采用（延迟大于 Opus） |

依据：局域网带宽充裕（1.5Mbps 可忽略），PCM 省掉编码器与解码器两个延迟源，
且**采样位置精确可数**（`AudioClock` 用帧计数而非到达时间）。
scrcpy 也有官方 `--audio-codec=raw`（未编码 PCM）路径作为先例，
但该路径在 API < 30 被禁用——LoCoView minSdk 29 需自行实现，已列为待验证项。

### 4.3 采集：VirtualDisplay + InputSurface 直通

对比：

| 采集路径 | CPU 开销 | 延迟 | 结论 |
|---|---|---|---|
| **VirtualDisplay → MediaCodec InputSurface** | 极低（GPU 直通） | 最低 | ✅ 采用 |
| VirtualDisplay → ImageReader → YUV → 软编 | 高（每帧拷贝 + 转换） | 高 | ❌ 需求明令禁止 |
| VirtualDisplay → SurfaceTexture → GL → 编码 Surface | 中（多一次 GL pass） | +1 帧 | ⚠️ 备选（需要注入 PTS 时） |

## 5. 与 WebRTC 的"共存"问题

需求要求"不得无必要地同时维护两套引擎"。本项目的做法：

- 正式 App 只打包方案 B；
- 技术验证阶段的 WebRTC Demo **只存在于 `experiments/` 分支/目录，不进 release**；
- `docs/MEDIA_ENGINE_COMPARISON.md` 保留验证结论供未来（如异地观影）决策。

## 6. 尚未验证的事项（不做假结论）

| # | 待验证 | 影响 | 验证方法 |
|---|---|---|---|
| V1 | UDP 丢包/乱序在真实家用 Wi-Fi 下的表现 | 决定是否需要重传/FEC | 2 台真机 + iperf 式压测 |
| V2 | 自定义信封在 20Mbps 下的 CPU 开销（分片+sendto） | 决定单核能否扛 8 人 | Profiler + 真机 |
| V3 | `presentationTimeUs` 在各厂商编码器上的可信度 | 决定时间戳策略 | 抓 log 对比 elapsedRealtimeNanos |
| V4 | PCM 1.5Mbps × 8 人对 Wi-Fi 的影响 | 决定音频是否需要压缩 | 真机带宽测试 |
| V5 | 低端机 H.265 硬编可用性与 1080P60 支持 | 决定默认 codec | 真机能力查询 |
| V6 | API 29 上 AudioPlaybackCapture 的兼容性 | 决定 minSdk 是否要提到 30 | 真机验证 |

未完成 V1–V6 前，`docs/ACCEPTANCE_REPORT.md` 中对应性能指标一律标「待真机验证」。
