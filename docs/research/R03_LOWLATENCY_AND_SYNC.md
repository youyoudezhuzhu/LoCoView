# R03 低延迟管线、时间戳与同步：scrcpy / webscreen / PushMi / Air2Mi / FusionPlay 源码级调研

> 只读调研，未修改任何参考仓库，未跑构建。
>
> | 项目 | 路径 | commit | LICENSE 原文 |
> |---|---|---|---|
> | scrcpy | `../locoview-work/scrcpy` | `c939183a7cdca4599cee337e60bc0e147b6c9828` | 204 行 = **Apache-2.0**（`:190-191` `Copyright (C) 2018 Genymobile` / `2018-2026 Romain Vimont`） |
> | webscreen | `../locoview-work/webscreen` | `fd319d38aabd37901df72a712317fe8a607c5463` | 660 行 = **AGPL-3.0** |
> | PushMi | `../pushmi` | `6331a3a05571d3a92b300974600790df4599a16e` | **根目录无 LICENSE**；`native/LICENSE-PROPRIETARY` = **专有** |
> | Air2Mi | `../Air2Mi` | `ab0b9960dc5d556e30f1d7a28030123d765ef400` | 9 行 = **MIT**；**但音频算法不在本仓库** |
> | FusionPlay | `../FusionPlay-Android` | `a56726a8d90b1c4099d0d7cca2c09250fe54bccf` | 661 行 = **AGPL-3.0-only**；`vendor/shairplay` = LGPL-3.0-or-later |
>
> 证据等级：**【源码实证】** 代码行｜**【文档】** 仓库自带文档｜**【推断】** 由代码/文档推得，未实测。
> API 级别一律以本机 `/opt/android-sdk/platforms/android-34/data/api-versions.xml` 为据，标【官方文档】。
> LoCoView 约束：minSdk 29 / targetSdk 36（`app/build.gradle.kts:13-14`）、仅普通权限 + MediaProjection、无 root/ADB/Shizuku、禁逐帧 Bitmap/ImageReader。

---

## 0. 结论速览

1. **scrcpy 的"设备侧"本身就是纯 Java**（`server/src/main/java/`，98 个 `.java`），编码器配方可 1:1 照搬；**不可复用的只有三处**：shell 权限建 VirtualDisplay、`output`/`playback` 音频源、C/FFmpeg/SDL 的 PC 端渲染调度。【源码实证】
2. **scrcpy 最有效的三个低延迟手段**：① 编码器 `KEY_LATENCY=1` + `KEY_PRIORITY=0` + `KEY_REPEAT_PREVIOUS_FRAME_AFTER=100ms`（`SurfaceEncoder.java:320-330`）；② **接收端默认零缓冲**，收到即渲染，用 1 深帧缓冲把"来不及渲染"退化成**丢帧**而非**排队**（`screen.c:486-505` + `frame_buffer.c:47-63`）；③ **背压而非无限队列**：video regulator 队列超 8 帧就阻塞生产者（`scrcpy.c:52`、`video_regulator.c:257-274`）。
3. **`--video-buffer` / `--audio-buffer` 语义完全不同**：前者是"延迟投递"（带时钟模型 `sc_clock_update`，`video_regulator.c:75/190`）；后者是"目标缓冲水位"（**无时钟模型**，靠重采样补偿把水位拉回目标，`audio_regulator.c:321-361`）。默认 `video_buffer=0`、`audio_buffer=-1`（实际 50ms）、`audio_output_buffer=10ms`（`options.c:70-72`、`cli.c:3094-3098`）。
4. **`SC_FRAME_FLAG_*` 在本 commit 不存在。** 全仓 `grep SC_FRAME_FLAG` = 0 命中（那是 scrcpy 1.x 旧协议）。2.x/3.x 用 `sc_frame_sink` trait（`trait/frame_sink.h:17-38`）+ `frame_buffer`。任务里的这个名字应按"**帧丢弃/合并策略**"理解，见 §3.3。
5. **时间戳真相**：**scrcpy 的视频与音频 PTS 不在同一时钟基准上**——视频 PTS 由 Surface 编码输入自动产生、客户端**只在启用 `--video-buffer` 时才**用 `recv_date` 反推时钟偏移；音频侧**完全没有时钟模型**（`grep clock audio_regulator.c audio_player.c` 只有注释）。两条流各自用缓冲/重采样吸收偏差，**从不做跨流时钟对齐**。这是"单端音画偏差 ≤20ms"最需要警惕的一点。
6. **PushMi 最有价值的是"采集时间戳不进媒体时间轴"这条实测教训**：PTS 必须由**样本计数**产生（`AudioPipeline.kt:258-273`、`AacEncoder.kt:281-282`），墙钟只用于**检测缺口、补静音、推进 offset**——判**可用**。其 `D=150ms 发送提前量` 有真实音箱遥测支撑但**声学未验证**，判**存疑**。
7. **PushMi/Air2Mi 不可照抄**：`START_LEAD_US=800ms`/`JOIN_LEAD_US=900ms`/`MAX_START_WAIT_US=2.5s`（`timeline.rs:36-44`）是"起播/加入"体验参数，不是稳定延迟；`rtsp.rs` 的 2.5s 无条件等待是**已确认缺陷**（`ONE_SECOND_JOIN_REVIEW_20261114.md:5-11`）。
8. **Air2Mi 无同步算法可抄**：仓库只有 Engine 的**二进制引用与管理端**（`engine/README.md:1-6`、`docs/ENGINE_CAPABILITIES.md:1`），时钟/River 全在未纳入的 `AirPlay2-MiPlay-Bridge`（`engine/manifest.json` `engine_source_commit: 5c612247...`）。
9. **FusionPlay 的 MiPlay 接收端时钟是所有参考里最完整的**：40 字节定时包 + 中位裁剪 + 32 点线性回归估**相位与频偏** + 0.25 平滑（`media.rs:498-580`、`723-885`）。但它是**接收端**，LoCoView 是**发送端**，只能借鉴"如何估时钟"。
10. **许可证：只有 scrcpy（Apache-2.0）可以复制代码**。webscreen 与 FusionPlay 是 AGPL-3.0（传染整包），PushMi 专有，Air2Mi MIT 但其内无音频算法。见 §13。

---

## 1. scrcpy 设备侧：编码器配方（可直接照搬）

### 1.1 采集→编码的接线（纯 Java）

`SurfaceEncoder.java:127-134`【源码实证】：

```java
mediaCodec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
surface = mediaCodec.createInputSurface();
capture.start(surface);      // VirtualDisplay 直接画到编码器输入 Surface
mediaCodec.start();
```

`ScreenCapture.java:133-134`【源码实证】把 VirtualDisplay 绑到同一 Surface：

```java
virtualDisplay = ServiceManager.getDisplayManager()
        .createVirtualDisplay("scrcpy", inputSize.getWidth(), inputSize.getHeight(), displayId, surface);
```

**关键点：零 CPU 像素拷贝、零 ImageReader、零 Bitmap。** 屏幕 → VirtualDisplay → 编码器输入 Surface，全程 GPU 内部。LoCoView 不可用的只是 `DisplayManager` 反射（shell 权限）；`MediaProjection.createVirtualDisplay(name, w, h, dpi, flags, surface, cb, handler)` 可得到**完全等价**的直连。`ScreenCapture.java:136-158` 的 SurfaceControl 兜底同样需 shell 权限，LoCoView **不需要**。

`SurfaceEncoder.java:352-355`【源码实证】有个必抄的坑：

```java
// Some devices (Meizu) deadlock if the video encoding thread has no Looper
Looper.prepare();
```

### 1.2 `createFormat()` 逐字段（`SurfaceEncoder.java:310-348`）

| 行 | 字段 | 值 | 注释/意图 |
|---|---|---|---|
| 312 | `KEY_MIME` | `video/avc` | 由 `VideoCodec.H264` 决定（`VideoCodec.java:9`） |
| 313 | `KEY_BIT_RATE` | 默认 **8_000_000** | `Options.java:36` `videoBitRate = 8000000` |
| 315 | `KEY_FRAME_RATE` | **固定 60** | "must be present to configure the encoder, but **does not impact the actual frame rate, which is variable**" |
| 316 | `KEY_COLOR_FORMAT` | `COLOR_FormatSurface` | Surface 模式 |
| 318 | `KEY_COLOR_RANGE` | `COLOR_RANGE_LIMITED`（API24+） | 避免编码器全/限幅推断出错 |
| 320 | `KEY_I_FRAME_INTERVAL` | **10**（秒） | `DEFAULT_I_FRAME_INTERVAL = 10`（`:31`） |
| 322 | `KEY_REPEAT_PREVIOUS_FRAME_AFTER` | **100_000 µs** | `REPEAT_FRAME_DELAY_US`（`:32`）；"display the very first frame, and recover from bad quality when no new frames" |
| 325 | `KEY_PRIORITY` | **0**（API23+） | "real-time priority" |
| 329 | `KEY_LATENCY` | **1**（API26+） | "output 1 frame as soon as 1 frame is queued" |
| 335 | `max-fps-to-encoder` | 用户 `--max-fps` | 私有 key，Android 10 前已存在（`:332-334` 给 AOSP 与 issue 链接） |

`--video-codec-options` 机制：`CodecOption.parse()`（`CodecOption.java:23-111`）解析 `key:type=value`（默认 `int`）；`CodecUtils.setCodecOption()`（`CodecUtils.java:17-27`）按类型落到 `MediaFormat`。**scrcpy 把"要不要设某 key"完全交给用户。**

### 1.3 ⚠️ scrcpy **没有**设置的 key（必须说清）

全仓 `grep -rn "max-bframes|max_b_frames|intra-refresh|intra_refresh|KEY_OPERATING_RATE|bitrate-mode|BITRATE_MODE|prepend-sps"` 在设备侧 **0 命中**。【源码实证】

即业界常见低延迟配方里，**`KEY_MAX_B_FRAMES=0`、`KEY_BITRATE_MODE=CBR`、`KEY_PREPEND_HEADER_TO_SYNC_FRAMES=1`、`KEY_OPERATING_RATE`、`KEY_INTRA_REFRESH_PERIOD` scrcpy 一个都没用**。`bitrate-mode` 唯一痕迹是 webscreen 的**注释**（`sdriver/scrcpy/driver.go:362` `// bitrate-mode=2 to enable CBR`），且只在用户显式填 `video_codec_options` 时生效（`driver.go:347-351`）。**这些属"需在 LoCoView 真机再验证"，不能宣称 scrcpy 实证。**

### 1.4 音频采集

`AudioConfig.java:6-16`【源码实证】：48000 Hz、`CHANNEL_IN_STEREO`、`ENCODING_PCM_16BIT`，`MAX_READ_SIZE = 1024*2*2 = 4096` 字节。`:13-15` 注释：

> "Never read more than 1024 samples, even if the buffer is bigger (that would increase latency). A lower value is useless, since **the system captures audio samples by blocks of 1024**"

**硬事实：48 kHz 下"块"就是 1024 帧 = 21.33 ms，读更小不会更低延迟。** PushMi 独立得出同一结论（`AudioCapture.kt:510-514`），互相印证。

两个后端：`AudioDirectCapture.java:39-54` 用 `AudioRecord.Builder` + `setBufferSizeInBytes(8 * minBufferSize)`，注释 **"This buffer size does not impact latency"**（`:49`）；`AudioPlaybackCapture.java:33-127` 反射 `AudioMixingRule`/`AudioMix`/`AudioPolicy` + `registerAudioPolicyStatic`，**需 shell/system 权限**，且 `checkCompatibility()` 要求 **API 33+**（`:131-135`）。**LoCoView 只能用普通 `AudioPlaybackCaptureConfiguration` + `addMatchingUsage`/`addMatchingUid`（PushMi 做法，`AudioCapture.kt:256-270`），API 29 即可用。**

---

## 2. scrcpy 设备侧：时间戳是怎么产生的

### 2.1 视频 PTS：原样透传，不做任何加工

`SurfaceEncoder.java:257-275`【源码实证】——`dequeueOutputBuffer(bufferInfo, -1)` 后**立刻**整包写 socket，`releaseOutputBuffer(id, false)`：

```java
int outputBufferId = codec.dequeueOutputBuffer(bufferInfo, -1);   // 阻塞，无人为等待
...
streamer.writePacket(codecBuffer, bufferInfo);                     // presentationTimeUs 原样发走
```

`Streamer.java:84-89` 取 `bufferInfo.presentationTimeUs` / `BUFFER_FLAG_CODEC_CONFIG` / `BUFFER_FLAG_KEY_FRAME`；`Streamer.java:107-124` 打位标记（bit62 = config、bit61 = keyframe，低位为 PTS 微秒）；`demuxer.c:12-17` 客户端反向解析。

**结论：scrcpy 对 Surface 编码出的 `presentationTimeUs` 不做加工、不做单调化、不重定基。** 它的可信度就是 Android `Surface` 的 queueBuffer 时间戳（BOOTTIME 域），**不是"这一帧内容被采样的时刻"**。

### 2.2 音频 PTS——`AudioRecordReader.java:29-66`（最值得抄的一段）

```java
int r = recorder.read(outDirectBuffer, AudioConfig.MAX_READ_SIZE);
int ret = recorder.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_MONOTONIC);
if (ret == AudioRecord.SUCCESS && timestamp.nanoTime != previousRecorderTimestamp) {
    pts = timestamp.nanoTime / 1000;              // 直接取框架时间戳
    previousRecorderTimestamp = timestamp.nanoTime;
} else {
    if (nextPts == 0) {
        Ln.w("Could not get initial audio timestamp");
        nextPts = System.nanoTime() / 1000;
    }
    pts = nextPts;                                 // 兜底：外推
}
long durationUs = r * 1000000L / (CHANNELS * BYTES_PER_SAMPLE * SAMPLE_RATE);
nextPts = pts + durationUs;
if (previousPts != 0 && pts < previousPts + ONE_SAMPLE_US) {
    pts = previousPts + ONE_SAMPLE_US;              // 强制单调
}
outBufferInfo.set(0, r, pts, 0);
```

四个要点全部可移植：① `TIMEBASE_MONOTONIC`（`AudioRecord.getTimestamp` since API 24，minSdk 29 满足）→ 拿到**设备 CLOCK_MONOTONIC 微秒**，与 `System.nanoTime()` 同基准；② `nanoTime != previousRecorderTimestamp` 判断框架是否真给了新时间戳，否则外推；③ 用**字节数/采样率**算时长，不读墙钟；④ **强制单调**（+1 sample），因为两路来源混用会破坏单调性。

### 2.3 音频 PTS 的"重造"补丁

`AudioEncoder.java:222-226`【源码实证】：

```java
// The default OPUS and FLAC encoders overwrite the input PTS with a value that matches the number
// of samples. This is not the behavior we want: it ignores any audio clock drift and hard silences.
String codecName = mediaCodec.getCanonicalName();
recreatePts = "c2.android.opus.encoder".equals(codecName) || "c2.android.flac.encoder".equals(codecName);
```

`AudioEncoder.java:134-151`：`presentationTimeUs = System.nanoTime()/1000 - duration`。**这是"编码器会篡改你喂进去的 PTS"的实证。LoCoView 若用 AAC，必须真机验证 `c2.android.aac.encoder` 是否保真透传（V1，待验证）。**

`AudioEncoder.java:61-64`【源码实证】还有一条：`// Capacity of 64 is in practice "infinite" (it is limited by the number of available MediaCodec buffers, typically 4).` —— **异步回调模式下真正的队列深度由 MediaCodec 可用 buffer 数（典型 4）决定，Java 侧排多深都没用。** 这是"低延迟必须靠 codec 参数而非自己的队列"的直接证据。

---

## 3. scrcpy 接收端：缓冲语义与帧调度

### 3.1 `--video-buffer` 到底是什么

- 默认 **0**：`options.c:70` `.video_buffer = 0`。`doc/video.md:272`："By default, there is no video buffering, to get the lowest possible latency."【文档】
- 语义：解码之后、渲染之前**延迟投递**，用延迟换抖动平滑。`doc/develop.md:22-25`："decodes the video frames, and **displays them as soon as possible, without buffering** (unless `--video-buffer=delay` is specified)"【文档】
- 开关串联：`scrcpy.c:595-607` `has_video_buffer = options->video_buffer`（含 v4l2）；只有它为真，demuxer 才 `set_recv_date=true`；`scrcpy.c:868-869` 才 `copy_opaque=true`。
- **零缓冲路径根本不测时钟。** 只有开了缓冲才记录"收到时刻"并估设备→主机偏移。

### 3.2 时钟模型：`clock.c`（32 点加权平均，不估频偏）

`clock.c:9-32`【源码实证】：

```c
#define SC_CLOCK_RANGE 32
sc_tick offset = system - stream;                       // = recv_date - pts
unsigned clock_weight = clock->range - 1;
unsigned value_weight = SC_CLOCK_RANGE - clock->range + 1;
clock->offset = (clock->offset * clock_weight + offset * value_weight) / SC_CLOCK_RANGE;
```

`sc_clock_to_system_time()`（`:34-38`）= `stream + offset`。

`video_regulator.c:184-196`【源码实证】完整语义：

```c
sc_tick recv_date = *(const sc_tick *) frame->opaque_ref->data;   // demuxer 收到包的本地单调时刻
sc_tick pts = SC_TICK_FROM_US(frame->pts);
sc_clock_update(&vr->clock, recv_date, pts);
...
if (vr->first_frame_asap && vr->clock.range == 1) {            // 第一帧不等，立刻出
    return sc_frame_source_sinks_push(&vr->frame_source, frame);
}
```

`video_regulator.c:64-99`【源码实证】投递线程：

```c
sc_tick max_deadline = sc_tick_now() + vr->delay;               // 上限：现在 + delay
sc_tick deadline = sc_clock_to_system_time(&vr->clock, pts) + vr->delay;
if (deadline > max_deadline) deadline = max_deadline;           // 落后帧不会排长队，直接催
timed_out = !sc_cond_timedwait(&vr->wait_cond, &vr->mutex, deadline);
```

**两个可抄的设计点：① `deadline` 有 `now + delay` 上限，天然防止旧帧排队导致延迟无限增长；② 首帧 `first_frame_asap` 绕过延迟，避免起播多等一个 delay。**

### 3.3 帧调度：不是 `SC_FRAME_FLAG_*`，是"1 深缓冲 + 事件合并"

`frame_buffer.c:22-23, 47-63`【源码实证】：`sc_frame_buffer_push()` 用 `swap_frames` **覆盖**上一帧未消费的 `pending_frame`——**深度恒为 1**。

`screen.c:481-507`【源码实证】：

```c
bool previous_skipped = sc_frame_buffer_has_frame(&screen->fb);
bool ok = sc_frame_buffer_push(&screen->fb, frame);
...
if (previous_skipped) {
    sc_fps_counter_add_skipped_frame(&screen->fps_counter);
    // The SC_EVENT_NEW_FRAME triggered for the previous frame will consume this new frame instead
} else {
    bool ok = sc_push_event(SC_EVENT_NEW_FRAME);
}
```

**这就是 scrcpy 的丢帧策略：UI 线程来不及渲染时帧被静默丢弃（计入 skipped），且不重复投递事件。渲染永远追最新帧，永不为旧帧排队。**

消费端：`screen.c:1192-1198` 收事件 → `sc_screen_update_frame`（`:994-1021`）→ `sc_screen_apply_frame`（`:952-992`）→ `sc_screen_render` 立即 `SDL_RenderTexture` + `sc_sdl_render_present`（`:343`）。事件循环是 `scrcpy.c:123` `while (SDL_WaitEvent(&event))`——**事件驱动，无定时器、无 vsync 对齐、无帧率整形**。`screen.c:616` `SDL_CreateRenderer(screen->window, NULL)` 用 SDL3 默认（默认 vsync 开）。

### 3.4 背压：`SC_BACKPRESSURE_THRESHOLD 8`

`scrcpy.c:52`【源码实证】`#define SC_BACKPRESSURE_THRESHOLD 8 // in-flight frames in video regulator`；`scrcpy.c:904-921` 传入 `sc_video_regulator_init(...)`；`video_regulator.c:257-274`：

```c
while (!vr->stopped && sc_vecdeque_size(&vr->queue) > vr->backpressure_threshold) {
    sc_cond_wait(&vr->backpressure_cond, &vr->mutex);
}
```

`decoder.c:193-196` 在**解包前**就反压：

```c
// Do not decode more packets before the frame sinks are ready
sc_frame_source_sinks_apply_backpressure(&decoder->frame_source);
```

**这是"端到端延迟有上限"的根本机制：队列满就反压到解码器，而不是继续吞包。LoCoView 在 LAN 直连下同样需要，否则观看者端延迟会随抖动累积。**

### 3.5 `--audio-buffer` / `--audio-output-buffer`

| 选项 | 默认 | 位置 | 语义 |
|---|---|---|---|
| `--audio-buffer` | `-1` → **50 ms**（FLAC **120 ms**） | `options.c:71`、`cli.c:3094-3098` | **目标缓冲水位**（不是延迟投递） |
| `--audio-output-buffer` | **10 ms** | `options.c:72` | 声卡输出缓冲（`SDL_HINT_AUDIO_DEVICE_SAMPLE_FRAMES`） |

`cli.c:3094-3098`【源码实证】理由：`// Use 50 ms audio buffer by default, but use a higher value for FLAC, which is not low latency (the default encoder produces blocks of 4096 samples, which represent ~85.333ms).`

`audio_player.c:66-71`：`target_buffering_samples = target_buffering_delay * sample_rate / SC_TICK_FREQ`。

`audio_regulator.c:63-120`【源码实证】`pull()`：起播前缓冲 < 目标就**灌静音**（`:74-91`）；欠载时**补静音、永不丢样本**（`:97-117`），理由在 `:48-57`——丢样本会加剧欠载、产生明显 glitch。

`audio_regulator.c:241-285` 超水位丢弃：**播放中**上限 = `target*1.1 + 60ms`；**未起播** = `target + 10ms`，超出直接 skip。

`audio_regulator.c:321-361`【源码实证】补偿环：每 **1 秒**重算；`diff = target_buffering - avg_buffering`；**门限开启 ±4 ms、关闭 ±1 ms**；`distance = 4 秒`，**补偿速率上限 2%**（`distance/50`）；通过 `swr_set_compensation()` 做重采样。

`audio_regulator.c:147-169` 还有**不连续检测：PTS 跳变 > 100 ms 就重建缓冲并清补偿**（"typically because silence packets were not captured"）——**对 LoCoView 很重要：静音不产生音频包时音频 PTS 会天然跳变，必须显式处理。**

### 3.6 音频侧**没有**时钟模型（重要负面结论）

`grep -n "clock" audio_regulator.c audio_player.c` 只有两处注释（`:102`、`:177`），**没有任何 `sc_clock_*` 调用**。【源码实证】

含义：**scrcpy 的音频根本不关心设备时钟与主机时钟的偏移**，只做两件事：维持目标水位 + 用重采样吃掉速率差；视频侧也只在开了 `--video-buffer` 才估偏移。

**所以 scrcpy 不做"音画同步"，它做的是"两条流各自把延迟压到最小、各自把缓冲稳住"。启示：若要求单端音画偏差 ≤20ms，光靠"各自最小延迟"不成立，必须显式引入统一时间轴（§14）。**

---

## 4. 逐条"纯 Java（MediaProjection）能否复现"

| # | scrcpy 做法 | 位置 | 可复现？ | 说明 |
|---|---|---|---|---|
| 1 | `createInputSurface()` + `CONFIGURE_FLAG_ENCODE` | `SurfaceEncoder.java:127-128` | ✅ | 公开 API |
| 2 | VirtualDisplay 直画编码器 Surface | `ScreenCapture.java:133-134` | ⚠️ 换 API | 用 `MediaProjection.createVirtualDisplay(..., surface, cb, handler)` |
| 3 | `KEY_LATENCY`/`KEY_PRIORITY`/`KEY_REPEAT_PREVIOUS_FRAME_AFTER`/`KEY_I_FRAME_INTERVAL` | `SurfaceEncoder.java:320-330` | ✅ | 公开 key，minSdk 29 全覆盖 |
| 4 | `KEY_COLOR_RANGE=COLOR_RANGE_LIMITED` | `:318` | ✅ | |
| 5 | `max-fps-to-encoder` | `:335` | ✅ | = `MediaFormat.KEY_MAX_FPS_TO_ENCODER`（since 29） |
| 6 | `dequeueOutputBuffer(info, -1)` 无等待 | `:257` | ✅ | |
| 7 | 编码线程 `Looper.prepare()` | `:352-355` | ✅ **必须抄** | 魅族死锁 |
| 8 | `getTimestamp(TIMEBASE_MONOTONIC)` 取音频 PTS | `AudioRecordReader.java:38-41` | ✅ | since API 24 |
| 9 | 音频读块 1024 帧 | `AudioConfig.java:13-16` | ✅ | |
| 10 | 音频 PTS 强制单调 | `AudioRecordReader.java:54-62` | ✅ | |
| 11 | 公开 `AudioRecord.Builder` + 大缓冲 | `AudioDirectCapture.java:39-54` | ✅ | 但普通权限须用 `AudioPlaybackCaptureConfiguration` |
| 12 | `output` 源（REMOTE_SUBMIX） | `AudioSource.java:8` | ❌ | 需 shell/root |
| 13 | `playback` 源（AudioPolicy 反射） | `AudioPlaybackCapture.java:99-122` | ❌ | 需 shell 权限 + API33 |
| 14 | `createDisplay(secure)` / SurfaceControl | `ScreenCapture.java:210-226` | ❌ 不需要 | shell 专用 |
| 15 | 32 点加权平均时钟模型 | `clock.c:18-32` | ✅ 数学 | 前提两端时钟可读 |
| 16 | 延迟投递 + `now+delay` 上限 | `video_regulator.c:64-99` | ✅ | 用 `System.nanoTime()` |
| 17 | 1 深帧缓冲 + 事件合并丢帧 | `frame_buffer.c:47-63`、`screen.c:486-505` | ✅ | `SurfaceView` + 单槽 + `requestRender` |
| 18 | 背压（队列 >8 阻塞生产者） | `scrcpy.c:52`、`video_regulator.c:257-274` | ✅ | 有界 queue + 阻塞读 |
| 19 | 音频水位补偿（`swr_set_compensation`） | `audio_regulator.c:321-361` | ⚠️ 要另找实现 | FFmpeg 专属；Java 侧只能自写重采样 |
| 20 | SDL 渲染 + vsync | `screen.c:616` | ⚠️ 语义可复现 | 用 `SurfaceView` + `Choreographer` |

**净结论：设备侧 10 条关键做法里 9 条纯 Java 可复现；唯一硬缺口是音频源（须换 `AudioPlaybackCaptureConfiguration`）与重采样补偿（须自写）。**

---

## 5. 时间戳链路总表（LoCoView 视角）

| 步骤 | API（Java 层可得） | 时间基准 | 精度/限制 | 证据 |
|---|---|---|---|---|
| ① 屏幕内容产生 | 无 Java API | — | 系统内部，不可观测 | 【推断】 |
| ② VirtualDisplay → 编码器输入 Surface | `createInputSurface()` 后无法挂 `OnFrameAvailableListener` | Surface 内部 | **拿不到"这一帧何时被合成"** | 【源码实证】`SurfaceEncoder.java` 全文无时间戳采集 |
| ③ 编码输出 PTS | `dequeueOutputBuffer` → `info.presentationTimeUs` | **BOOTTIME 系**（`nanoTime` 家族） | Surface 模式下由 queueBuffer 时刻决定；**不是渲染/采样时刻**；`c2.android.*` 编码器**可能改写**（`AudioEncoder.java:222-226` 对 opus/flac 已实证） | 【源码实证】`SurfaceEncoder.java:257-275`、`Streamer.java:84-89` |
| ④（可选）预览端 buffer 时间戳 | `SurfaceTexture.getTimestamp()`（since 14） | **BOOTTIME，ns** | 是"该 buffer 被 queue 的时刻"，可作**自建视频时间轴**的锚点 | 【官方文档】 |
| ④' 渲染完成回调 | `MediaCodec.setOnFrameRenderedListener` | 同上 | 只有渲染回调；`MediaCodec$Callback` **无** `onFrameRendered` | 【官方文档】`javap MediaCodec$Callback` |
| ⑤ 音频采集 PTS | `AudioRecord.getTimestamp(ts, TIMEBASE_MONOTONIC)` | **CLOCK_MONOTONIC**（ns） | since API 24；`framePosition` 可推 backlog；**可能失败**，必须外推兜底 | 【源码实证】`AudioRecordReader.java:38-49` |
| ⑤' 音频软时钟 | `System.nanoTime()/1000` | **CLOCK_MONOTONIC**（µs） | 与 ⑤ **同基准**，可直接混用 | 【源码实证】`AudioRecordReader.java:45`、`AudioEncoder.java:144` |
| ⑥ 编码/打包 | 无额外时间戳 | — | 编码器可能覆盖 PTS | 【源码实证】`AudioEncoder.java:222-226` |
| ⑦ socket 发送 | 无 | — | 只有排队/写阻塞 | 【推断】 |
| ⑧ 观看者收到包 | `System.nanoTime()`（自建） | CLOCK_MONOTONIC | **跨设备不可比**（两台手机 MONOTONIC 原点不同） | 【源码实证】scrcpy 只算本机 offset（`clock.c:23`）+ `demuxer.c:158` |
| ⑨ 解码 | `dequeueOutputBuffer` 的 `presentationTimeUs` 透传 | 同 ③ | 解码器一般透传 | 【推断】待真机验证 |
| ⑩ 渲染 | `Choreographer.postFrameCallback` → `frameTimeNanos` | BOOTTIME | "下一 vsync 时刻"，**可用于渲染侧对齐** | 【官方文档】 |
| ⑪ 出声 | `AudioTrack.getTimestamp(AudioTimestamp)`（since 19） | `TIMEBASE_MONOTONIC` 或 `BOOTTIME` | 给 `framePosition + nanoTime`，即"已播到第几帧、对应哪一时刻"——**唯一能估"实际出声时刻"的公开 API** | 【官方文档】 |

### 5.1 三条必须写进设计的结论

1. **设备内视频与音频的 PTS 基准不同**：视频走 Surface/BOOTTIME 系，音频走 `TIMEBASE_MONOTONIC`。二者在同一台设备内都源于 `CLOCK_MONOTONIC`，但**视频 PTS 不是由 Java 代码产生的**，中间隔着 SurfaceFlinger 的 queueBuffer 时刻。【源码实证 + 官方文档】
2. **`System.nanoTime()` 跨设备不可比。** scrcpy 从不跨设备比时间（`clock.c` 只做"本机收到时刻 vs 设备 PTS"）；PushMi 也只用 `CLOCK_MONOTONIC` 做**本机**发送排程（`rtsp.rs:64-83`）。**LoCoView 若要求"观看者之间 ≤30 ms"，必须自建跨设备可比时钟域（房主授时或 RTT 偏移估计），不能直接用 `nanoTime()`。**【推断，由两项目实际做法强支撑】
3. **"实际出声时刻"只有 `AudioTrack.getTimestamp` 近似可得**，精度受输出缓冲限制；20 ms 目标下该缓冲必须很小（scrcpy 默认 10 ms，`options.c:72`）。【推断】

---

## 6. webscreen（AGPL-3.0，只借鉴设计）

**它是什么**：把 **scrcpy-server 原样塞进 Go 后端**（`sdriver/scrcpy/config.go:19` `SCRCPY_VERSION = "5.0.1"`），再把裸 H.264/H.265/Opus 重打成 WebRTC RTP。**没有任何 MediaProjection 直采**——采集全靠 scrcpy-server（依赖 shell/adb/root）。【源码实证】因此**"采集+编码"层它对 LoCoView 毫无可用之物**，可看的只有"如何打 RTP / 如何给浏览器时间戳"。

**编码器默认值明显偏离上游**（`driver.go:200-225`）：`max_size = 3840`、`max_fps = 120`、`video_bit_rate = "4M"`。对比 scrcpy 上游 8 Mbps、无 max-size——**这是"高帧率低码率"取向，不要照抄。**

**唯一值得注意的实践：按 SDP 反推 profile**（`driver.go:328-343`）——`profile-level-id=42` → `profile=1`（Baseline）、`4d` → `profile=2`（Main）、`64` → `profile=8`（High）。`README.md:107` 把踩过的坑写成 FAQ【文档】：**自定义 Android 设备上 MediaCodec `0x80001001` 崩溃**（硬编码 H.264 High Profile 所致），解法是把 `video_codec_options` 设为 `profile=1`。**LoCoView 必抄这条：不要硬编码 High Profile，用 Baseline 作默认。**

**时间戳是明确的反面教材**（`streamAgent/streaming.go:52-72`）【源码实证】：视频 RTP 时间戳二选一——`useLocalTimestamp=true` 用"服务端进程启动以来墙钟"，否之才用 `(vBox.PTS*90)/1000`（PTS 为微秒，`driver.go:579-583`）。音频则**完全不看 PTS**（`streaming.go:97-130`）：固定 `currentAudioRTP += 960`（20 ms），偏差超 100 ms（±4800 采样）才硬重置。**故 `useLocalTimestamp=true` 时音视频是两套互不相关的时间轴；`AVSync` 开关（`webRTCManager.go:628-639`）只是把两条 track 的 `streamID` 改成同一字符串，指望浏览器按同 stream 对齐——这不是时间戳对齐。判"不可用"。**【源码实证+推断】

**已知问题（作者自述）**：`doc/fnos-fpk.md:141-156`【文档】仅 x86_64、H.265 在 Chrome/Chromium 自动回退 H.264、多路并发受 NAS CPU 限制；`doc/android-apk.md:192-197`【文档】**未验证**——浏览器端 Audio/鼠标/键盘/触摸/剪贴板均未逐项实测，仅 arm64-v8a。另外 WebRTC `playout-delay` header extension **被注释掉**（`webRTCManager.go:135-140`），即**没用显式延迟控制**。

**AGPL-3.0，代码不可复制。以上只作设计参考。**

---

## 7. PushMi：批判性阅读

> 前提：`native/` 有 `src/*.rs` 与 `LICENSE-PROPRIETARY`，根目录**无 LICENSE**。`docs/OPEN_SOURCE_PLAN.md:9-12`【文档】明确"Rust MiPlay 协议核心源码继续闭源""当前仓库仍然私有"。**以下引用仅为合规的技术判断，不构成可复用授权。**

### 7.1 判"可用"（源码 + 实测双重支撑）

**U1. PTS 必须由样本计数产生，不能用墙钟。**

`AudioPipeline.kt:258-273`【源码实证】：

```kotlin
val index = frameIndex.getAndIncrement()
val offsetSamples = timelineOffsetSamples.get()
val ptsUs = (index * AacEncoder.PCM_FRAMES_PER_CHUNK + offsetSamples) * 1_000_000L / AacEncoder.SAMPLE_RATE
engine.pushFrame(data, ptsUs)
```

`AacEncoder.kt:281-282` 给编码器输入的 PTS 用同一公式。文档 `docs/ANDROID_CAPTURE.md:247-250`【文档】：

> 不能把 `System.nanoTime()` 或 AudioRecord 的墙钟时间直接当 PTS：网络阻塞、GC、调度抖动会让时间轴漂移，最终导致多音箱不同步/断流（参考实现在 `official-experimental` 分支踩过这个坑并修正）。

**判"可用"。** 注意这与 scrcpy 做法**相反**（scrcpy 直接拿 `getTimestamp` 当 PTS）——不矛盾：scrcpy 是"实时转发 + 客户端补偿"，PushMi 是"发送端主导时间轴"。**LoCoView 应选后者（需跨设备对齐），但要吸收 scrcpy 的一点：用 `getTimestamp` 的 `framePosition` 做校验（PushMi 也这么用，见 U2）。**

**U2. 用 `getTimestamp` 只做"健康度测量"，不做时间轴。**

`AudioCapture.kt:438-456`【源码实证】：

```kotlin
val status = rec.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_MONOTONIC)
lastCaptureLagMs = ((nowNanos - timestamp.nanoTime) / 1_000_000L).coerceAtLeast(0L)
lastBacklogFrames = timestamp.framePosition - framesReadTotal.get()
```

`docs/ANDROID_CAPTURE.md:132-152`【文档】给了真机数字（平衡采集）：`captureLagMs` = 0/0.4/22 ms（min/avg/max）、`backlogFrames` 恒 **3072 帧 = 64 ms**、`mediaLagMs` 平均 **−11 ms**、live-edge guard **0 次触发**。

**判"可用"**——这是"采集不是延迟主因"最有价值的真机证据；**同时说明 `AudioRecord` 读缓冲本身就有 ~64 ms 稳态驻留**。

**U3. 有界队列 + 丢最旧，绝不无限增长。** `AacEncoder.kt:135-160`【源码实证】：`pcmQueue.offer` 失败就 `poll()` 丢最旧并计数；`QUEUE_CAPACITY = 64`（`:296`，"~1.3 s of PCM buffered"）。

**判"可用（设计），但容量别照抄**：1.3 s 容量对 20 ms 目标毫无意义（稳态驻留应为 0）。**LoCoView 应设成"能吸收抖动的最小值"，并用 `queuedPcmMs`（`AacEncoder.kt:74-75`）持续观测。**

**U4. 丢帧必须同时推进时间轴（"记账"）。** `AudioPipeline.kt:240-254`（捕获层丢弃 → `timelineOffsetSamples`）、`:308-323` `compensateEncoderDrops()`（编码层丢弃，CAS 只计一次 + 推进 offset）、`:336-369` `fillTimelineGap()`。

这是**经过三轮 review 才收敛的正确设计**：`AUDIO_LATENCY_SYNC_REVIEW_20261111.md:111-135`（F1 重复补偿）、`:230-262`（G2 编码队列丢帧未记录）记录了两轮先做错、后修正【文档】。

**判"可用"，且是本次调研最有价值的工程经验：只要允许丢任何一段音频，就必须把"丢了多少采样"记进时间轴，否则会永久落后（一度实测差 1024 ms）。**

### 7.2 判"存疑"（有数据但不构成声学证据）

**Q1. `SEND_LEAD_US = 150 ms` 发送提前量。** `native/src/session.rs:41`；`session.rs:1703-1717`【源码实证】：

```rust
let target_wall = gate.start_wall_us
    .saturating_add(pts_us.saturating_sub(gate.start_pts_us) as i64)
    .saturating_sub(SEND_LEAD_US);
let wait_us = target_wall - monotonic_micros();
if wait_us > 0 { thread::sleep(Duration::from_micros(wait_us.min(2_000_000) as u64)); }
```

测量依据 `docs/PLAYBACK_LATENCY_ANALYSIS.md:101-119`【文档】：

| 配置 | 音箱上报延迟（中位数） | 稳定性 |
|---|---|---|
| 修复前 均衡 | **893 ms** | 会话内涨到 1648 ms |
| 修复前 低延迟 | 898 ms | ~2.5 min 后涨到 ~1640 ms |
| 修复后 均衡（send lead 150, delay 400） | **206 ms** | 2 min 稳定 170–218 ms |
| 修复后 低延迟（send lead 150, delay 250） | **52 ms** | 稳定 44–62 ms |
| 修复后 单音箱 低延迟 | 121 ms | 稳定 80–133 ms |

**为什么只判"存疑"：** ① 上表是**音箱自己上报的 `VIDEO_LATENCY`**，作者在 `CAPTURE_BACKLOG_FIX_20261114.md:44-45`【文档】警告"44–62ms `VIDEO_LATENCY` is **sink telemetry, not a measured phone-to-acoustic latency**"；② 同文档 `:46-48`【文档】纠正了上一版因果解释："Its claim that increasing the presentation delay makes AAC available before the nominal send deadline is **incorrect**: the nominal send formula is independent of that delay."；③ `PLAYBACK_LATENCY_ANALYSIS.md:77-80`【文档】"未验证（NOT RUN）"列出：真实三档延迟对比、声学/唇音同步测量、不同固件对二次 `TIME_OFFSET` 的采纳情况——**全部未做**。

**Q2. 三档投影预留（低延迟 250 / 均衡 400 / 稳定 600 ms）。** `CaptureService.kt:458-482`【源码实证】两个独立旋钮：`presentationLeadMs`（丢帧阈值）与 `presentationDelayMs`（`TIME_OFFSET` 附加延迟）。作者在 `PLAYBACK_LATENCY_ANALYSIS.md:9-18`【文档】自认第一版**只改丢帧阈值、用户"三档没区别"的反馈是对的**。

**判"存疑"：绝对值来自调度公式差值，不是声学测量。** `AUDIO_LATENCY_SYNC_REVIEW_20261111.md:54-58`【文档】："低延迟、均衡和稳定档对应的公式差值分别为 400/550/750 ms。**这些是调度公式差值，不能直接作为实际播放延迟。**"

**Q3. 起播/加入参数**：`timeline.rs:36-44`【源码实证】`START_LEAD_US=800_000`、`JOIN_LEAD_US=900_000`、`MAX_START_WAIT_US=2_500_000`（注释 `:27-33` "queue and leads are bounded"）。这些**只影响"点开始到出声"和"新音箱加入"体验**，不影响稳态延迟（作者在 `AUDIO_LATENCY_SYNC_REVIEW_20261111.md:81`【文档】要求分开测）。

**判"存疑（不可照抄为延迟预算）"。且 `ONE_SECOND_JOIN_REVIEW_20261114.md:5-11`【文档】确认了一个真 bug：`rtsp.rs:1198-1227` 在 `want == 0` 时**无条件跑满 50×50 ms = 2.5 s** 才回退。LoCoView 的"观看者加入"若抄这结构会直接吃 2.5 s。**

### 7.3 判"不可用 / 已知有问题"（不要抄）

| 编号 | 问题 | 证据 | 状态 |
|---|---|---|---|
| X1 | **灭屏后采集静默少给帧**，媒体时间落后墙钟 **4.6 s**（2 分钟内） | `PLAYBACK_LATENCY_ANALYSIS.md:82-97`【文档】：灭屏约 6 分钟后 `mediaLagMs` 从 0 涨到 **+4598 ms**，同时 `dropped=0`、`fedFrames==encodedFrames`、`capDroppedFrames=0` | **根因未定位**。`AUDIO_LATENCY_SYNC_REVIEW_20261111.md:62-68`（R3）："灭屏采集短缺属于系统侧行为……仍需真机采集链路定位" |
| X2 | **`AudioRecord` buffer 扩容 API 不在公开 SDK** | `CAPTURE_BACKLOG_FIX_20261114.md:8-15`【文档】：反射 `available`/`getBufferCapacityInFrames`/`setBufferSizeInFrames` 在标准 SDK 与真机探测中**均不存在**，"缩缓冲"静默失效 | **已确认。LoCoView 不要写这套反射。** 本机 `javap android.media.AudioRecord` 只有 `getBufferSizeInFrames`（since 23），无 setter【官方文档】 |
| X3 | **暂停期间计时跨越暂停**（新 generation 误判超时） | `AUDIO_LATENCY_SYNC_REVIEW_20261111.md:209-228`（G1）【文档】 | 已修（`:266-274`），属易错点，LoCoView 做暂停/恢复需重验 |
| X4 | `TIME_OFFSET` 写入成功 ≠ 音箱已采纳 | `:36-38`【文档】"返回值只说明本地写入结果，没有证明接收端已经采用更新" | **协议侧未解决** |
| X5 | 32 位 ARM `timespec` 布局踩坑 | `REVIEW_20261118.md:12`【文档】"原生代码用两个 `i64` 读取系统 `timespec`，在 armeabi-v7a 上与 Android C ABI 布局不同" | 已改用 `libc::timespec`。**提醒：ARM32 上任何原生时间代码都要用 ABI 类型** |

### 7.4 唯一"完全可用"的底层设施：`CLOCK_MONOTONIC` 绝对值

`native/src/rtsp.rs:64-83`【源码实证】`monotonic_micros()` 用 `libc::clock_gettime(CLOCK_MONOTONIC)`，注释："matching Python's `time.monotonic_ns() // 1000` used by the reference timer server"。

**要点：PushMi 的时钟是"绝对单调微秒"（与 Python `time.monotonic_ns()` 对齐），不是"进程启动以来的相对值"。** Android Java 的 `System.nanoTime()` 就是 `CLOCK_MONOTONIC` 绝对值（同一台设备上多次进程启动可比），但**跨设备不可比**（§5.1）。

---

## 8. Air2Mi：没有可抄的同步算法

- `engine/README.md:1-6`【文档】："Engine source remains exclusively in AirPlay2-MiPlay-Bridge. This directory stores only metadata, its fixed source SHA, hashes and the public update trust anchor. **No Engine Python business source, River, Sender or receiver source is copied here.**"
- `engine/manifest.json`：`engine_source_commit: 5c61224765c0b3c0c0517d9a1cc3bf2ae0d1ff24`、`kernel_version: 0.3.11`，只有 sha256 与公钥。
- 全仓 `grep -rn "同步|时钟|offset|漂移" docs/*.md` 只命中一处，且是**否定句**：`docs/ENGINE_CAPABILITIES.md:19`【文档】"提供诊断；**不冒充实机同步验收**"。
- `docs/ENGINE_CAPABILITIES.md:1-3`【文档】"多台真实音箱测试通过"指的是**接收端 AirPlay 音量/输出观测**，不是发送端时钟。

**唯一有数值的实测**：`docs/TEST_REPORT.md:36`【文档】"doctor成功，首个实时AAC为82.3ms，且在PCM输入关闭前输出；**不代表硬件音频已验证**"。

**结论（判"不可用"）：Air2Mi 仓库里没有任何多设备时钟同步实现。** 它的价值在于演示"管理端/分发端"与"音频引擎"必须解耦（`docs/ENGINE_CAPABILITIES.md:5-30` 的能力表把"真值/未知/不支持"三态分得很干净）——对 LoCoView 的诊断模块有借鉴价值，与低延迟无关。

---

## 9. FusionPlay：最完整的时钟估计，但方向相反

### 9.1 它做的事（接收端闭环）

`src/FusionPlay.MiPlaySdk/src/media.rs`【源码实证】：

| 环节 | 位置 | 做法 |
|---|---|---|
| 定时包 | `:723-843` | UDP 40 字节（`MIPLAY_TIMER_PACKET_BYTES = 40`，`:2233`）；客户端写 `client_send`（byte0..8）与 `sequence`（byte32..36），服务端回填 `server_send`/`server_receive` |
| 采样节奏 | `:2234-2240` | 每轮 10 样本、间隔 10 ms，一轮完再等 |
| 单轮滤波 | `:498-514` `trimmed_clock_offset` | 排序后取中间 50%（<6 个时丢 1 个），**中位裁剪抗离群** |
| 频偏估计 | `:516-555` `fit_clock_line` | 32 点历史（`:2236`）**最小二乘直线**，斜率即频偏，clamp ±500 ppm（`:2243`） |
| 收敛保护 | `:2217-2222, 2242` | 至少 20 轮且跨度 ≥5 s 才拟合；deadband 2 ms；漂移修正窗 12 s；速率修正上限 0.25% |
| 平滑 | `:557-580` `smooth_clock_model` | 相位步长 0.25 且每步 ≤5 ms；速率步长 0.25 |
| 排程 | `:2134-2142` `presentation_schedule_error_micros` | `err = pts + TimeOffset − (server_now + output_latency)` |
| 迟到丢帧 | `:2161-2175` `should_hard_drop_late_frames` | 起播默认 **2 ms**、运行中默认 **25 ms** 门限（`:2227-2228`），clamp 1..500 ms |
| 缓冲目标 | `:2023-2027` `synchronized_buffer_frames` | `max(800 − output_latency, 650)` ms |
| 速率微调（仅桌面） | `:1889-1910` | `error_frames / (48000 × 12 s)`，clamp ±0.25% |

### 9.2 它自己声明的边界（重要）

`docs/MIPLAY_CLOCK_OBSERVER.md:45`【文档】：

> "The successful NAS run produced 239 JSONL records, including 60 timer samples and 82 complete `M+O-(T+L)` snapshots, with zero queue-lost records. **Their arithmetic residual was 0; this only validates internal field consistency. No acoustic multi-device synchronization precision, firmware self-recovery, or network impairment tolerance is established.**"

`:43`【文档】还说明 Android 与桌面策略**不同**："Android **does not hard-drop running audio** or use the desktop rate controller."

### 9.3 对 LoCoView 的价值

- **可借鉴（设计）**："定时包 + 中位裁剪 + 线性回归估频偏 + 相位/速率双平滑"是可用的**通用时钟估计骨架**；LoCoView 若在房主与观看者间做授时，可直接用这模型（自己实现，不复制代码）。
- **不能照抄**：`800/650 ms` 缓冲目标、`±0.25%` 速率修正、`25 ms` 运行中迟到丢帧门限——为"MiPlay 音箱 + 音频接收"调的，与"20 ms 音画同步 + 局域网视频"不是一个量级。
- **注意方向**：它是"接收端追发送端的 `TimeOffset`"；LoCoView 是"发送端（房主）决定一个所有观看者共同的时间轴"。**LoCoView 需要"房主作时间权威 + 观看者估偏移"，比它简单一层，但比 scrcpy 复杂一层。**

`docs/MULTIROOM_SYNC_NOTES.md:1-34`【文档】另记录了**外部**逆向结论（`esp-sonic-sync`，MIT）：MiPlay 原生固件用 **4 档漂移状态机 + Sonic 时间伸缩**（<100 ms deadzone / ≤300 ms 温和 / ≤600 ms 激进 / >600 ms 丢弃重建），且 **±0.5% 内要旁路 Sonic**（look-ahead 会造成 I2S 欠载）。这是"漂移控制分档"的实证参考，但同属接收端。

---

## 10. 低延迟手段清单（含 LoCoView 可用性判定）

| # | 手段 | 归属 | NDK/特殊权限？ | LoCoView 可用？ |
|---|---|---|---|---|
| 1 | `createInputSurface()` 直连 VirtualDisplay（零拷贝） | scrcpy | 否 | ✅ |
| 2 | `KEY_LATENCY = 1`（API26+） | scrcpy | 否 | ✅（minSdk 29） |
| 3 | `KEY_PRIORITY = 0`（API23+） | scrcpy | 否 | ✅ |
| 4 | `KEY_REPEAT_PREVIOUS_FRAME_AFTER = 100ms` | scrcpy | 否 | ✅ |
| 5 | `KEY_I_FRAME_INTERVAL = 10s` | scrcpy | 否 | ✅（LoCoView 可能要更短，§11） |
| 6 | `KEY_FRAME_RATE = 60` 仅占位 | scrcpy | 否 | ✅ |
| 7 | `KEY_COLOR_RANGE = LIMITED` | scrcpy | 否 | ✅ |
| 8 | `max-fps-to-encoder` 限帧 | scrcpy | 否 | ✅ |
| 9 | 编码线程 `Looper.prepare()` | scrcpy | 否 | ✅ **必须** |
| 10 | 接收端零缓冲 + 收到即渲染 | scrcpy | 否 | ✅ |
| 11 | 1 深帧缓冲 → 来不及就丢帧（不排队） | scrcpy | 否 | ✅ |
| 12 | 背压：队列 >8 阻塞上游解码 | scrcpy | 否 | ✅ |
| 13 | 延迟投递 + `now+delay` 上限 | scrcpy | 否 | ✅ |
| 14 | 32 点加权平均估时钟偏移 | scrcpy | 否 | ✅（数学） |
| 15 | `getTimestamp(TIMEBASE_MONOTONIC)` | scrcpy/PushMi | 否 | ✅（API24+） |
| 16 | 音频读块固定 1024 帧（21.33 ms） | scrcpy/PushMi | 否 | ✅ |
| 17 | 音频 PTS 强制单调 | scrcpy | 否 | ✅ |
| 18 | PTS 由样本计数产生（不用墙钟） | PushMi | 否 | ✅ 推荐 |
| 19 | 丢帧必须记账到时间轴 offset | PushMi | 否 | ✅ 推荐 |
| 20 | live-edge guard（backlog >250 ms 才丢） | PushMi | 否 | ✅ 安全网 |
| 21 | 有界 PCM 队列 + 丢最旧 + 计数 | PushMi | 否 | ⚠️ 容量要改（64 chunk=1.3 s 太大） |
| 22 | 音频水位补偿（`swr_set_compensation`） | scrcpy | FFmpeg | ⚠️ 须自研 |
| 23 | 定时包 + 中位裁剪 + 线性回归估频偏 | FusionPlay | 否 | ✅（自己实现） |
| 24 | 4 档漂移状态机 + 时间伸缩 | MiPlay 固件 | 需 DSP | ⚠️ 20 ms 目标下过重，不建议 |
| 25 | `output` 音频源（REMOTE_SUBMIX） | scrcpy | **shell/root** | ❌ |
| 26 | `playback` 音频源（AudioPolicy 反射） | scrcpy | **shell + API33** | ❌ |
| 27 | `DisplayManager.createVirtualDisplay` 反射 | scrcpy | **shell/root** | ❌ 用 MediaProjection 替代 |
| 28 | `AudioRecord.setBufferSizeInFrames` 反射 | PushMi（已废弃） | 反射未公开 API | ❌ **公开 SDK 不存在**（X2） |
| 29 | `--video-buffer` 式大缓冲 | scrcpy 选项 | 否 | ❌ 与 20/50 ms 目标冲突；仅"同步模式"可考虑 |
| 30 | WebRTC playout-delay 显式延迟控制 | webscreen（已注释） | 需 WebRTC | ❌ LoCoView 不用 WebRTC |

---

## 11. 编码器默认参数建议（H.264 硬编 + Surface 输入）

### 11.1 建议值（分三档标注依据）

`MediaFormat` key 的 API 级别均来自 `/opt/android-sdk/platforms/android-34/data/api-versions.xml`【官方文档】，minSdk 29 全部满足。

| 参数 | 建议值 | API | 依据 |
|---|---|---|---|
| `KEY_MIME` | `video/avc` | 1 | scrcpy 默认 H.264；`doc/video.md:92` "H265 may provide better quality, but H264 should provide lower latency"【文档】 |
| `KEY_COLOR_FORMAT` | `COLOR_FormatSurface` | 18 | **scrcpy 实证** `SurfaceEncoder.java:316` |
| `KEY_COLOR_RANGE` | `COLOR_RANGE_LIMITED` | 24 | **scrcpy 实证** `:318` |
| `KEY_BIT_RATE` | **4 Mbps 起，按分辨率真机调** | 1 | scrcpy 默认 8 Mbps（`Options.java:36`）面向高分辨率桌面镜像；LoCoView 目标 100–200 ms、≤1080p 建议 4 Mbps 起。**偏离 scrcpy 默认，需真机验证** |
| `KEY_FRAME_RATE` | **60（仅占位）** | 1 | **scrcpy 实证** `:315`，注释明确不影响实际帧率 |
| `KEY_I_FRAME_INTERVAL` | **2（秒）** | 1 | scrcpy 用 10 s（`:31,320`）是桌面镜像场景；LoCoView 观看者可能随时加入，**GOP 太长会让新加入者等关键帧很久**。建议 1–2 s，**待真机权衡** |
| `KEY_REPEAT_PREVIOUS_FRAME_AFTER` | **100_000 µs** | 19 | **scrcpy 实证** `:322`。作用：① 首帧立即显示；② 画面静止时持续出帧，让接收端有稳定节拍（**对静止画面下音画对齐很关键**） |
| `KEY_PRIORITY` | **0**（实时） | 23 | **scrcpy 实证** `:325` |
| `KEY_LATENCY` | **1** | 26 | **scrcpy 实证** `:329` |
| `KEY_MAX_FPS_TO_ENCODER` | 屏幕刷新率（如 60.0） | 29 | **scrcpy 实证** `:335`（私有 key 名 `max-fps-to-encoder`，公开常量同名） |
| `KEY_MAX_B_FRAMES` | **0** | 29 | ❌ **scrcpy 未用**。B 帧带来重排序延迟，理论上必设 0，但**必须真机验证编码器是否接受** |
| `KEY_BITRATE_MODE` | `BITRATE_MODE_CBR`（2） | 21 | ❌ **scrcpy 未用**（仅 webscreen 注释提及 `driver.go:362`）。VBR 让关键帧瞬间码率尖峰→排队→延迟抖动；CBR 更可预测。**待真机验证** |
| `KEY_OPERATING_RATE` | = `KEY_FRAME_RATE` | 23 | ❌ **scrcpy 未用**。告诉编码器实际运行帧率，部分芯片据此决定内部流水深度。**待真机验证** |
| `KEY_PREPEND_HEADER_TO_SYNC_FRAMES` | **1** | 29 | ❌ **scrcpy 未用**。让每个 IDR 前自动带 SPS/PPS——**LoCoView 多观看者随机加入必需**（否则中途加入者解不出首帧）。**强烈建议加，待真机验证** |
| `KEY_INTRA_REFRESH_PERIOD` | **不设** | 24 | ❌ **scrcpy 未用**。Intra-refresh 消除 IDR 码率尖峰，但牺牲随机接入点——与"观看者随时加入"冲突。**推断：不适合首期** |

### 11.2 `configure()` / 运行时顺序

```kotlin
// 【scrcpy 实证】SurfaceEncoder.java:127-134 的顺序
codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
val surface = codec.createInputSurface()          // 必须在 configure 之后、start 之前
mediaProjection.createVirtualDisplay("locoview", w, h, dpi,
    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, cb, handler)
codec.start()
// 【scrcpy 实证】SurfaceEncoder.java:352-355
Looper.prepare()                                   // 编码线程内，规避魅族死锁
```

运行时（**均为 LoCoView 新增，scrcpy 不用，需真机验证**）：
- 请求关键帧：`codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })`（since 19）——"观看者加入"必需；scrcpy 靠 10 s 固定 GOP 从不请求。
- 动态码率：`PARAMETER_KEY_VIDEO_BITRATE`（since 19）。
- 低延迟提示：`PARAMETER_KEY_LOW_LATENCY`（since 30），minSdk 29 需运行时判断。

### 11.3 音频编码建议

| 参数 | 建议 | 依据 |
|---|---|---|
| 采样率/声道/位深 | 48000 / stereo / PCM16 | **scrcpy 实证** `AudioConfig.java:6-11` |
| 读块 | **4096 字节 = 1024 帧 = 21.33 ms** | **scrcpy 实证** `AudioConfig.java:13-16` + PushMi `AudioCapture.kt:510-514` 独立印证 |
| 输入 PTS | `getTimestamp(TIMEBASE_MONOTONIC).nanoTime/1000`，失败外推，强制单调 | **scrcpy 实证** `AudioRecordReader.java:29-66` |
| 编码器 | AAC-LC（`AACObjectLC`） | PushMi `AacEncoder.kt:98-104` |
| **PTS 策略** | **以样本计数为准；`getTimestamp` 只做健康度与缺口检测** | **PushMi 实证**（§7.1 U1/U2）+ scrcpy 时钟模型思想 |
| `KEY_MAX_INPUT_SIZE` | 4096 | PushMi `AacEncoder.kt:103` |
| 编码器 PTS 保真性 | **必须真机验证 `c2.android.aac.encoder` 是否改写 `presentationTimeUs`** | 【推断】由 scrcpy 对 opus/flac 的实证（`AudioEncoder.java:222-226`）外推 |
| 播放侧输出缓冲 | **≤10 ms** | **scrcpy 实证** `options.c:72` |

---

## 12. 待验证清单（明确标注，不编数据）

| # | 待验证项 | 为什么必须真机 | 相关证据 |
|---|---|---|---|
| V1 | `c2.android.aac.encoder` 是否透传输入 `presentationTimeUs` | scrcpy 已实证 opus/flac 会**改写** | `AudioEncoder.java:222-226` |
| V2 | `MAX_B_FRAMES=0` / `BITRATE_MODE=CBR` / `OPERATING_RATE` / `PREPEND_HEADER_TO_SYNC_FRAMES` 是否被各家编码器接受 | scrcpy **全都没用**，无实证 | §11.1 grep |
| V3 | 视频 PTS 真实含义（queueBuffer 时刻 vs 合成时刻）与抖动 | 只能靠 `SurfaceTexture.getTimestamp()` 间接观测 | §5 |
| V4 | 单端音画偏差实测（≤20/≤50 ms） | 所有参考项目**都没做过**声学测量 | PushMi `PLAYBACK_LATENCY_ANALYSIS.md:77-80` "NOT RUN" |
| V5 | 观看者之间 ≤30 ms 需要什么跨设备时钟方案 | 无任何参考项目做过"多观看者对齐" | §5.1 结论 2 |
| V6 | Java 侧音频重采样实现与成本（替代 `swr_set_compensation`） | scrcpy 方案依赖 FFmpeg | `audio_regulator.c:354` |
| V7 | H.264 profile（Baseline=1 vs Main=2） | webscreen 踩过 `0x80001001` 崩溃 | `webscreen/README.md:107` |
| V8 | `AudioTrack` 小缓冲（≤10 ms）在目标机型的欠载率 | scrcpy 在 PC 上做的 | §11.3 |
| V9 | 灭屏/后台时是否出现 PushMi 观测到的"静默少给帧" | PushMi 根因**至今未定位** | X1 |
| V10 | `PARAMETER_KEY_REQUEST_SYNC_FRAME` 实际生效延迟 | scrcpy 不用；LoCoView 必须用 | §11.2 |

---

## 13. 许可证与"能否复制代码"结论

| 项目 | LICENSE 原文 | SPDX | 能复制代码进 LoCoView？ | 说明 |
|---|---|---|---|---|
| **scrcpy** | 204 行，首行 `Apache License` / `Version 2.0`；`:190-191` 两头版权声明 | Apache-2.0 | ✅ **可以** | 需保留版权（Apache-2.0 §4）；仓库根无独立 `NOTICE`，按 `LICENSE:190-191` 署名即可；派生文件头注明来源 |
| **webscreen** | 660 行，首行 `GNU AFFERO GENERAL PUBLIC LICENSE` / `Version 3, 19 November 2007`；`doc/fnos-fpk.md:160`、`doc/android-apk.md:199` 自述 AGPL-3.0 | AGPL-3.0 | ❌ **不可以** | AGPL §13 要求"通过网络交互的用户可获取源码"，**传染整个 LoCoView 分发形态**。只能读设计，不能抄行 |
| **PushMi** | 根目录**无 LICENSE**；`native/LICENSE-PROPRIETARY`：`Proprietary License` / `All rights reserved` / `They are NOT open source.` / 禁止 `copy, modify, distribute, sublicense, reverse engineer` | Proprietary | ❌ **不可以** | 另注意 `docs/OPEN_SOURCE_PLAN.md:9-12`：Kotlin 侧"计划开源"但**尚未公开授权**，"当前仓库仍然私有"。**只能读架构与自述实测文档，不能抄实现** |
| **Air2Mi** | 9 行，`MIT License` / `Copyright (c) 2026 Air2Mi contributors`；`Air2Mi-android/LICENSE` 同 | MIT | ⚠️ **可以（但没什么可抄）** | 仓库不含音频引擎源码（`engine/README.md:1-6`），MIT 只覆盖管理端 |
| **FusionPlay** | 661 行，`GNU AFFERO GENERAL PUBLIC LICENSE` / `Version 3`；`THIRD_PARTY_NOTICES.md:1`、`README.md:123` 自述 `AGPL-3.0-only`；`vendor/shairplay/LICENSE` = `GNU LESSER GENERAL PUBLIC LICENSE Version 3`，个别文件 `GPL-3.0-only` | AGPL-3.0-only | ❌ **不可以** | 同 webscreen；`vendor/shairplay` 的 LGPL/GPL 混合进一步加重义务 |

### 13.1 实操建议

1. **代码来源只认 scrcpy（Apache-2.0）**。可抄清单已列在 §4、§11。
2. **webscreen / FusionPlay 走"设计借鉴"**：读其文档与代码得出"该做什么/不该做什么"，**自己写实现**。§6.4、§9.1 的结论属"思想"，不受版权保护；但**不要复制注释、常量名、函数结构**。
3. **PushMi 走"仅读自述文档"**：`docs/*.md` 里的实测数字与踩坑记录是"事实"，可引用并注明来源；**其代码行（Kotlin 与 Rust）都不可复制**（专有 + 仓库私有）。
4. **AGPL 的污染边界**：即使只复制 20 行也可能被认定衍生作品。若 LoCoView 未来要闭源/商业化，**webscreen 与 FusionPlay 必须完全隔离**。

---

## 14. 给 LoCoView 的直接结论（最小实现集）

1. **采集/编码层：完全照 scrcpy 设备侧做**（§1.2 + §11.1 "scrcpy 实证"行），把 `DisplayManager` 换成 `MediaProjection.createVirtualDisplay(..., surface, ...)`，音频源换成 `AudioPlaybackCaptureConfiguration`。**这一层没有技术风险，只有真机调参。**
2. **音频时间轴：采用 PushMi 的"样本计数 + 记账"模型**（§7.1 U1/U4），用 scrcpy 的 `getTimestamp` 做**校验与缺口检测**（§7.1 U2）。这是本次调研最确定的一条结论。
3. **接收/渲染层：抄 scrcpy 的"零缓冲 + 1 深帧缓冲 + 背压"**（§3.3、§3.4）。**20 ms 目标下不允许任何形式的"排队等播"。**
4. **跨设备同步必须自研**：参考 FusionPlay 的时钟估计骨架（§9.1），但**参数完全重定**；绝不能用 `System.nanoTime()` 跨设备比较（§5.1）。
5. **`--video-buffer` 式延迟投递只在"同步模式（200–350 ms）"考虑**；"实时模式（100–200 ms）"必须零缓冲。scrcpy 的 `now+delay` 上限机制（§3.2）两种模式都能用。
6. **不要引入**：B 帧、intra-refresh、大音频缓冲、`AudioRecord` buffer 缩容反射、2.5 s 级握手等待。

---

## 附录 A：核查命令（可复现）

```bash
# 许可证逐字（含行数）
head -3 ../locoview-work/scrcpy/LICENSE;   wc -l ../locoview-work/scrcpy/LICENSE    # Apache-2.0 / 204
head -3 ../locoview-work/webscreen/LICENSE; wc -l ../locoview-work/webscreen/LICENSE # AGPL-3.0 / 660
head -3 ../FusionPlay-Android/LICENSE;     wc -l ../FusionPlay-Android/LICENSE      # AGPL-3.0 / 661
head -3 ../pushmi/native/LICENSE-PROPRIETARY   # 根目录无 LICENSE，此文件为 Proprietary
head -3 ../Air2Mi/LICENSE                      # MIT / 9
# scrcpy 设备侧编码器配方
sed -n '310,348p' ../locoview-work/scrcpy/server/src/main/java/com/genymobile/scrcpy/video/SurfaceEncoder.java
# 确认 scrcpy 未使用 bframes / bitrate-mode / operating-rate / intra-refresh / prepend-sps；SC_FRAME_FLAG 不存在
grep -rn "KEY_MAX_B_FRAMES\|BITRATE_MODE\|KEY_OPERATING_RATE\|INTRA_REFRESH\|PREPEND_HEADER" \
  ../locoview-work/scrcpy/server/src/main/java/     # → 0 命中
grep -rn "SC_FRAME_FLAG" ../locoview-work/scrcpy/   # → 0 命中（1.x 旧协议）
grep -n "clock" ../locoview-work/scrcpy/app/src/audio_regulator.c \
                 ../locoview-work/scrcpy/app/src/audio_player.c   # → 仅 2 处注释，无 sc_clock_*
```
