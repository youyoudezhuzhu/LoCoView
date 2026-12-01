# 局域网浏览器模式（实验性）

> **当前状态：入口与链路已接通，已在模拟器（`adb forward`）和
> OnePlus GM1911 真机 + 真实 Wi-Fi + PC Edge 上验证过画面渲染
> （`readyState=4`、1920×1080、播放时间前进）；延迟、长时间稳定性和
> 浏览器兼容矩阵仍未测。浏览器端**无音频**。**
>
> 入口：房间页 →「邀请朋友入座」→「浏览器观看（实验性）」开关。
> 开关打开后，手机上会显示带令牌的地址，同一 Wi-Fi 下的电脑/手机浏览器打开即可。

> 让**浏览器**作为观看者加入房间：不用装 APK，同一个 Wi-Fi 下打开一个网址就能看。

## 1. 为什么做这个

用户实际场景里，房间里总有几个人：
- 用的是 iPhone / iPad（LoCoView 只有 Android 客户端）
- 手机存储满了不想装 APK
- 用的是电脑 / 平板浏览器

一个"局域网观影"工具如果只能 Android 看，就永远凑不齐人。
浏览器模式把门槛降到零：**发一个网址**。

## 2. 技术路线（以及为什么不用 WebRTC）

```
手机端                                        浏览器
MediaCodec(H.264) ──► Annex-B ES
                        │
                        ▼
                  FragmentedMp4Muxer  ──► HTTP chunked ──► MSE SourceBuffer ──► <video>
```

| 方案 | 结论 |
|---|---|
| **WebRTC** | ❌ 需要信令/ SDP / ICE。局域网直连的场景里这些全是额外复杂度，而且拿不到精确播放调度（见 `docs/MEDIA_ENGINE_COMPARISON.md` §3） |
| HLS 切片 | ❌ 至少 2–6 秒延迟，且要维护切片列表 |
| **fMP4 + MSE** | ✅ 延迟 ~100–300ms，浏览器原生支持，无第三方依赖 |

关键点：**不用 HLS**。HLS 的延迟来自"等切片完成"，我们直接推 chunked
流，浏览器 `appendBuffer` 边收边播。

## 3. 数据格式：fMP4 是怎么拼出来的

实现：`media/transport/web/FragmentedMp4Muxer.kt`（从零写，依据 ISO/IEC 14496-12 与 14496-15）。

```
初始化段（只发一次）      媒体段（持续）
┌──────────────┐      ┌──────────────┬──────────────┐
│ ftyp │ moov  │      │ moof │ mdat  │ moof │ mdat  │  ...
└──────────────┘      └──────────────┴──────────────┘
```

| Box | 作用 | 我们怎么填 |
|---|---|---|
| `ftyp` | 声明兼容品牌 | `isom/iso2/avc1/mp41` |
| `moov/mvhd` | 影片头 | timescale 1000（毫秒） |
| `moov/trak/tkhd` | 轨道尺寸 | 来自编码器真实分辨率 |
| `moov/trak/mdia/mdhd` | 媒体时间基 | 1000 |
| `moov/trak/mdia/hdlr` | 轨道类型 | `vide` |
| `moov/trak/mdia/minf/stbl/stsd/avc1/avcC` | **解码器配置** | SPS/PPS + `lengthSizeMinusOne=3` |
| `moov/mvex/trex` | 分片默认值 | 默认采样时长 |
| `moof/mfhd` | 分片序号 | 单调递增 |
| `moof/traf/tfhd` | 轨道 + `default-base-is-moof` | — |
| `moof/traf/tfdt` | `baseMediaDecodeTime` | 累计时长（毫秒） |
| `moof/traf/trun` | 样本列表 | 时长/大小/标志 + **dataOffset** |
| `mdat` | 实际编码数据 | AVCC 格式（4 字节长度前缀） |

### 两个真实踩过的坑（都有单测锁住）

1. **`trun.dataOffset` 必须指向 mdat payload 起点**，而它的值又依赖 moof 的长度。
   第一版实现里"探测长度时省略 dataOffset 字段"，导致算出的 moof 比实际小 4 字节，
   整个偏移错位 → 浏览器黑屏且无有用报错。
   → 修法：**永远写出该字段**，尺寸恒定，两遍构造结果一致。

2. **Annex-B 起始码有 3 字节（`00 00 01`）与 4 字节（`00 00 00 01`）两种**。
   切分时若只匹配 3 字节，4 字节版本的前导 `00` 会被算进上一个 NAL，
   导致 AVCC 长度与内容全部错位。
   → 修法：优先匹配 4 字节，并向前吃掉紧邻的多余 `00`。

## 4. HTTP 接口

| 路径 | 方法 | 说明 |
|---|---|---|
| `/` | GET | 播放页（单文件 HTML，内嵌 CSS/JS，**无 CDN 依赖**） |
| `/api/room` | GET | 房间信息 JSON |
| `/api/chat` | GET | 聊天（SSE，每秒推一次快照） |
| `/api/chat/send` | POST | 浏览器发消息 |
| `/stream/init.mp4` | GET | fMP4 初始化段 |
| `/stream/live.mp4` | GET | fMP4 媒体段（chunked 持续推送） |

所有接口都要 `?t=<ticket>`，非法令牌返回 403。

## 5. 浏览器端播放策略

播放页在 `BrowserStreamServer.PLAYER_HTML`（单文件，约 300 行）。

关键的三处：

```js
// 0) 先从 init 段的 avcC 里读出真实 profile/compat/level，拼出 codec 字符串。
//    不能硬编码 avc1.42E01F：编码器实际输出可能是 42C02A 等，写错会直接黑屏。
const codec = /avc1\.\d{6}/.exec(bytesToLatin1(init))?.[0] ?? 'avc1.42E01F';
sb = ms.addSourceBuffer(`video/mp4; codecs="${codec}"`);

// 1) src 用 Blob URL 指向 MediaSource（不能直接给 mp4 URL，那是无限流）
ms = new MediaSource();
video.src = URL.createObjectURL(ms);

// 2) 每次 append 后裁剪旧缓冲，否则越播越落后
if (end - start > 2.5) sb.remove(start, end - 2.0);

// 3) 让播放头贴近直播边缘
if (end - video.currentTime > 1.2) video.currentTime = end - 0.35;
```

> 第 0 点是联调时真实踩到的坑：init 段里是 `42 C0 2A`（Baseline / constrained，
> level 4.2），硬编码 `42E01F`（level 3.1）时 Chrome 不上报错误，只是不显示画面。

第 2、3 点是"直播 fMP4"的核心——不裁剪缓冲的话，浏览器会一路播历史数据，
延迟从 200ms 涨到几十秒。

## 6. 安全边界

| 项 | 实现 |
|---|---|
| 令牌 | 与 App 内媒体票据同源；房主关房时一起失效 |
| 路径 | 严格白名单（`when (path)`），无目录遍历可能 |
| 连接数 | 单 IP 最多 3 个并发（防止误开一堆标签页拖垮手机） |
| 帧长 | HTTP 请求体上限 64KB |
| 信息暴露 | 只返回房间名/人数/画质，不暴露设备信息 |

**已知限制**：HTTP 是明文的。局域网内可被嗅探——这与 App 内媒体流明文
是同一个已知问题，见 `docs/KNOWN_ISSUES.md` K-SEC-2。

## 7. 当前限制（诚实清单）

| # | 限制 | 原因 | 计划 |
|---|---|---|---|
| B1 | **只推视频，无音频** | 音视频双轨 muxer + 浏览器端音画同步复杂度高一个量级 | 后续版本：独立 SourceBuffer + 时间戳对齐 |
| B2 | 强制 H.264 | 浏览器 MSE 基本不支持 H.265 | 共享时已强制切 H.264 |
| B3 | 延迟**未实测** | 真机 + 真实 Wi-Fi 已验证画面与播放推进，但没有测量首帧/持续延迟；模拟器的 `adb forward` 回环网络也不代表 Wi-Fi | 用浏览器 DevTools 测 `video.buffered` 与首帧时间 |
| B4 | 部分老浏览器不支持 MSE | 平台限制 | 页面已做检测并给出提示 |
| B5 | 浏览器端无弹幕/比例切换 | 第一版只做"能看" | 后续 |
| B6 | 开关关闭后服务立即停止 | 设计如此：只有房主在共享时才能开 | — |

**B1 是最重要的**：用户会期望"能看"就是"能听能看"。这一点必须在
README 与验收报告里明确说明，不能让人以为浏览器模式是完整功能。

## 8. 已验证的范围

**模拟器（Android 15 / API 35，Chrome）**

1. 房间页 →「邀请朋友入座」→ 打开「浏览器观看（实验性）」
2. logcat：`RoomController: 浏览器模式已开启 http://10.0.2.16:45763/?t=…`
3. `adb forward tcp:45763 tcp:45763` 后，在模拟器 Chrome 打开该地址
4. 播放页正常渲染房间名、画质、在线人数，`<video>` 显示出被镜像的屏幕内容
   （即编码→fMP4→MSE 全链路通）
5. 主机侧 `curl`：`/stream/init.mp4` 返回 655 字节，含 `ftyp` 与 `avcC`
   （`42C02A`）；`/stream/live.mp4` 持续返回 `moof/mdat`；非法令牌 403

**真机（OnePlus GM1911，Android 16 / API 36，Wi-Fi）**

1. 共享者手机与 PC 接入同一 Wi-Fi（`192.168.31.60` / 同网段 PC）
2. 共享前打开「浏览器观看」，共享自动改用 H.264、1920×1080@44
3. PC 上的 Microsoft Edge（headless + CDP）打开带令牌地址
4. 实测：`/stream/init.mp4` 200 / 649 字节（含 `avcC`）；
   `/stream/live.mp4` 6 秒约 2.53MB；`<video>`：`readyState=4`、
   `1920×1080`、`currentTime` 持续前进、`error=null`
5. 非法令牌 403；`/api/room` 返回真实房间信息
6. 截图见 `docs/images/real-device-browser-h265.png`（H.265 下的提示）与
   `docs/images/browser-viewer-pc.png`（PC 端播放）

**尚未验证（不得当作已完成）**

- 首帧延迟、持续延迟、丢包下的表现（真实 Wi-Fi 只验证了"能播"）
- Safari / Firefox 兼容性
- 长时间（>30 分钟）播放的内存与缓冲行为

如果黑屏：先看 Console 有没有 `appendBuffer` 报错，再看 Network 里
`init.mp4` 是否返回 200 且长度合理（应 > 500 字节），并确认页面拿到的
codec 字符串与 `avcC` 一致。
