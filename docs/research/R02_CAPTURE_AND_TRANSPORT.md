# R02 采集与传输：ScreenStream + RootEncoder 源码级调研

> 只读调研，未修改参考仓库。
> - **ScreenStream** = `../locoview-work/ScreenStream`，commit `0fa3b05e46023fc549ebd9ccae8b8ee0450211e5`（Release 4.5.3）
> - **RootEncoder** = `../locoview-work/RootEncoder`，commit `5dcb864caf813e91d18462f6e4bb9a514a250b30`
>
> 证据等级：**【源码实证】** 参考仓库代码行｜**【官方文档】** Android/AOSP 说明｜**【推断】** 推得未实测。
> LoCoView 约束：minSdk 29 / targetSdk 36、普通权限、禁 root/ADB/Shizuku/无障碍、禁逐帧 Bitmap/ImageReader、禁 CPU 像素拷贝、房主手机当服务端、局域网多观看者、需精确媒体时间戳与外部时钟。

---

## 0. 结论速览

1. **许可证：ScreenStream 是 MIT，不是 GPL；RootEncoder 是 Apache-2.0。** 均可复制代码（须履行署名/声明义务，见 §8）。
2. **ScreenStream 全仓不用 ImageReader**（`grep ImageReader` = 0，含 androidTest）【源码实证】，走 `VirtualDisplay → SurfaceTexture → GL → 编码器`，天然符合"禁逐帧 Bitmap"。
3. **4.5.3 的 `screen-capture-engine` 产出 JPEG**；出 H.264/H.265 的路径在 `streaming/rtsp`，用 `MediaCodec.createInputSurface()`（`VideoEncoder.kt:105`）。
4. **`presentationTimeUs` 不是可信的采集时刻。** 两项目都主动丢弃/重定基 codec PTS。
5. **`AudioRecord.getTimestamp(AudioTimestamp, TIMEBASE_MONOTONIC)` 可用**，是"与系统单调时钟对齐的采样位置"的唯一正路；**但两参考项目都没用它**（scrcpy 与 WebRTC 用了）。
6. **Android 14+ 硬约束**：manifest 需 `FOREGROUND_SERVICE_MEDIA_PROJECTION` + `foregroundServiceType="mediaProjection"`；**必须"先征得同意 → 起前台服务 → 再 getMediaProjection()"**；**一个 projection 只能建一个 VirtualDisplay**；**每次 session 都要重新授权**。
7. **ScreenStream 自带 RTSP 服务端** + 完整多客户端 fan-out（`SharedBuffer` 引用计数、每客户端队列、关键帧优先驱逐）——LoCoView 传输层最值得借鉴的**设计**。
8. **Android 16（API 36）新增 `ACCESS_LOCAL_NETWORK` 运行时权限**，ScreenStream 已适配（`CINNAMON_BUN`）；targetSdk 36 必须纳入权限矩阵。

---

## 1. 结构、许可证、以及"代码 vs 设计"的边界

**ScreenStream**（`settings.gradle.kts`）【源码实证】：`:app :streaming:core :streaming:mjpeg :streaming:rtsp :streaming:webrtc :streaming:webrtc-runtime :screen-capture-engine :foundation :analytics`

| 模块 | 职责 | 关键文件 |
|---|---|---|
| `streaming/core` | 生命周期、**采集授权**、权限、通知、前台服务 | `capture/ScreenCaptureAccessImpl.kt`、`module/StreamingModuleService.kt`、`permission/RuntimePermissions.kt` |
| `screen-capture-engine` | 独立 SDK：`VirtualDisplay → GL → JPEG` | `internal/capture/ProjectionOwner.kt`、`TargetOwner.kt`、`GLRenderer.kt`、`internal/encoding/*` |
| `streaming/rtsp` | **RTSP 服务端+客户端**、H.264/H.265/AV1 硬编、内部音频 | `internal/video/VideoEncoder.kt`、`EglRenderer.kt`、`internal/rtsp/server/RtspServer*.kt`、`internal/audio/*` |
| `streaming/webrtc` + `-runtime` | WebRTC 推流 + vendored libwebrtc | `internal/WebRtcProjection.kt`、`org/webrtc/ScreenCapturerAndroid.java`、`SurfaceTextureHelper.java` |

**RootEncoder**：`:app :rtmp :encoder :rtsp :library :srt :udp :common :extra-sources :whip`【源码实证】。分层：`common`（BaseSender/TimeUtils）→ `encoder`（VideoEncoder/AudioEncoder/GL/采集源）→ `library`（GenericStream）→ 协议模块。关键文件：`library/.../generic/GenericStream.kt`、`encoder/.../video/VideoEncoder.java`、`encoder/.../audio/AudioEncoder.java`、`encoder/.../sources/video/ScreenSource.kt`、`encoder/.../sources/audio/InternalAudioSource.kt`、`library/.../view/GlTimestamp.kt`、`encoder/.../gl/SurfaceManager.java`。

**许可证（逐字读原文）**：ScreenStream `LICENSE`（21 行）= **MIT**（`The MIT License (MIT)` / `Copyright (c) 2016 Dmytro Kryvoruchko`；`README.md:150-166` 同声明，`find -iname '*licen*'` 仅此一份）【源码实证】；RootEncoder `LICENSE.txt`（201 行）= **Apache-2.0**（各文件头带 `Copyright (C) 2024 pedroSG94 ... Apache License 2.0`）。

> **纠正任务前提：ScreenStream 不是 GPL-3.0。** 但 MIT 署名义务仍须履行，见 §8。

---

## 2. MediaProjection 全流程（含版本差异）

### 2.1 申请与获取 API 序列

权威实现 `streaming/core/src/main/kotlin/io/screenstream/core/capture/ScreenCaptureAccessImpl.kt`【源码实证】：

1. `context.getSystemService(MediaProjectionManager::class.java)`（`:61`）
2. `projectionManager.createScreenCaptureIntent()` → `Intent`（`:123`）
3. 交宿主 Activity（`ActivityResultLauncher`；`Request(key,intent)` + `mutableRequest: StateFlow`，`:40`/`:126-129`）
4. 授权回调取 `consentResultIntent`（`:112-118`）
5. **先起前台服务**（`prepareForeground`），再 `getMediaProjection(Activity.RESULT_OK, intent)`（`:158-162`）
6. `projection.registerCallback(cb, handler)`（`ProjectionOwner.kt:139-142`）
7. `projection.createVirtualDisplay(...)`（`ProjectionOwner.kt:157-184`）
8. 收尾：`display.release()` → `unregisterCallback` → `projection.stop()`（`ProjectionPlatform.kt:57-67`）

**顺序不可颠倒**【官方文档】。ScreenStream 对"前台刚起来、`getMediaProjection` 被 SecurityException 拒"提供 500ms 级重试窗口（`:164-176`）。

### 2.2 授权 token 复用规则（最易踩坑）

```kotlin
// ScreenCaptureAccessImpl.kt:112 —— 只有 API 24..33 才允许复用已保存的 consent Intent
val saved = savedConsentIntent?.takeIf {
    Build.VERSION.SDK_INT in Build.VERSION_CODES.N..Build.VERSION_CODES.TIRAMISU
}
// :198 —— 保存侧同样限制
if (Build.VERSION.SDK_INT in Build.VERSION_CODES.N..Build.VERSION_CODES.TIRAMISU) {
    savedConsentIntent = completed.consentResultIntent
}
```

- **≤ API 33**：**可**复用同一 Intent 再次 `getMediaProjection()`（`:112`、`:198`）【源码实证】。
- **≥ API 34**：**不可**，每次 capture session 必须重新授权（同上分支 +【官方文档】"targeting Android 14+ must request user consent for every MediaProjection capture session"）。

Android 14+ 另两条【官方文档】：**一个 projection 实例只能创建一个 VirtualDisplay**；consent 结果不得留给下一 session。

### 2.3 manifest 与前台服务类型

`streaming/rtsp/src/main/AndroidManifest.xml`【源码实证】：

```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.ACCESS_LOCAL_NETWORK" />  <!-- API 36 -->
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE" />
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
<uses-permission android:name="android.permission.CHANGE_WIFI_MULTICAST_STATE" />
<uses-permission android:name="android.permission.RECORD_AUDIO" />
<uses-permission android:name="android.permission.MODIFY_AUDIO_SETTINGS" />
<uses-permission android:name="android.permission.TURN_SCREEN_ON" />
<uses-permission android:name="android.permission.WAKE_LOCK" />

<service android:name=".RtspModuleService" android:exported="false"
    android:foregroundServiceType="specialUse|mediaProjection|microphone">
    <property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
        android:value="In RTSP server mode, keeps the user-selected server listening for client requests." />
</service>
```

`startForeground` 的类型位组合（`StreamingModuleService.kt:139-143`）【源码实证】：

```kotlin
val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
    if (requiresMicrophoneType && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
startForeground(id, notification, types)   // 三参版本
```

**要点**：`mediaProjection` type + `FOREGROUND_SERVICE_MEDIA_PROJECTION` 是采集前置条件，缺失则 `createVirtualDisplay` 抛 `SecurityException`；`RECORD_AUDIO` 亦是内部音频必需（§5）；声明 `microphone` type 时 API 30+ 还须 `FOREGROUND_SERVICE_MICROPHONE`；`specialUse` 用于后台继续监听局域网端口。

### 2.4 Android 14 partial screen share

**关键事实：两参考仓库都未使用 `MediaProjectionConfig`**（`createConfigForUserChoice` 全仓 0 命中），只用无参 `createScreenCaptureIntent()`【源码实证】。无参版本在 Android 14+ **默认已允许用户选择"整个屏幕"或"单个应用窗口"**【官方文档】。显式写法（API 34+）：

```java
Intent i = mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForUserChoice());
```

对 LoCoView 的影响【官方文档+推断】：观影用户很可能只共享播放器窗口 → `VirtualDisplay` 尺寸 ≠ 屏幕尺寸 → 必须在 `MediaProjection.Callback.onCapturedContentResize(w,h)` 接收几何并 `VirtualDisplay.resize()`。ScreenStream 正是如此，且**按 API 版本区分该回调的权威性**（`SessionTopology.kt:872`）【源码实证】：

```kotlin
private fun supportsAuthoritativeCapturedContentResize(platformSdkInt: Int): Boolean =
    platformSdkInt >= VERSION_CODES.UPSIDE_DOWN_CAKE
```

→ **API 33 及以下不要相信 `onCapturedContentResize`，要用 `DisplayManager` metrics**。另 `onCapturedContentVisibilityChanged(isVisible)`（`ProjectionOwner.kt:137-142`）可感知被共享窗口是否可见，用于暂停推流。

### 2.5 Android 15 变化

【官方文档】：**锁屏会自动停止正在进行的屏幕投影** → 必须处理 `MediaProjection.Callback.onStop()` 并引导重授权；应用窗口共享（Android 14 QPR2 起，15 全面可用）；兼容性开关 `OVERRIDE_DISABLE_MEDIA_PROJECTION_SINGLE_APP_OPTION` 可强制只给全屏（不建议开）。ScreenStream 的 `onStop` 处理**回调驱动 + 幂等**：`ProjectionOwner.kt:118-127` 发 `onProjectionStopped(token)`，用 `callbacksAllowed: AtomicBoolean` 丢弃陈旧回调，再由 `SessionCoordinator` 统一收口。

### 2.6 可直接落地的序列（LoCoView 版）

```kotlin
// 1) 授权（Activity）
val mpm = getSystemService(MediaProjectionManager::class.java)
val intent = if (Build.VERSION.SDK_INT >= 34)
        mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForUserChoice())
    else mpm.createScreenCaptureIntent()
launcher.launch(intent)

// 2) onActivityResult：先起前台服务，再拿 projection
if (resultCode == Activity.RESULT_OK) {
    startForegroundService(Intent(this, CaptureService::class.java))  // type=mediaProjection
    // 服务内先 startForeground(id, n, FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    val projection = mpm.getMediaProjection(Activity.RESULT_OK, data)!!
    projection.registerCallback(cb, handler)
    startCapture(projection)   // §3
}
```

---

## 3. VirtualDisplay + MediaCodec(Surface) 采集编码链路

### 3.1 ScreenStream 两条链路（必须分清）

**(A) JPEG 链路**（`screen-capture-engine`）：`createVirtualDisplay(Surface(SurfaceTexture))` → `OnFrameAvailableListener` → GL(OES 外纹理) → `glReadPixels` → RGBA ByteBuffer → JPEG（`TargetOwner.kt:126-140`、`:64`、`TargetPlatform.kt:39-68`、`internal/encoding/*JpegProduction.kt`）【源码实证】。**有 CPU 读回**，LoCoView 做 H.264 时不要沿用。

**(B) RTSP 硬编链路**（LoCoView 的靶子）【源码实证】：

```kotlin
// 1) 编码器：Surface 输入
codec = MediaCodec.createByCodecName(codecInfo.name)
codec.configure(format /* COLOR_FormatSurface */, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
val encoderInputSurface = codec.createInputSurface()          // VideoEncoder.kt:105
codec.setCallback(cb, handler)                                // VideoEncoder.kt:111
codec.start()                                                 // VideoEncoder.kt:167

// 2) GL 把编码器 Surface 包成 EGLSurface（EglRenderer.eglSetup() 内 eglCreateWindowSurface）
// 3) VirtualDisplay 输出到 SurfaceTexture（不是直连 codec surface）
val captureSurface = Surface(eglRenderer.inputSurfaceTexture)  // RtspStreamingService.kt:280-281,1344-1345
val vd = mediaProjection.createVirtualDisplay(
    "ScreenStreamVirtualDisplay", encodedWidth, encodedHeight,
    resources.displayMetrics.densityDpi,
    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
    captureSurface, null, null)                                // RtspStreamingService.kt:1345-1353

// 4) 每帧：updateTexImage → 画到编码器 EGLSurface → eglSwapBuffers
```

**为何中间夹 GL 而不直连？**【源码实证+推断】直连省一次 GPU 拷贝，但丢失三样：分辨率/旋转/裁剪变换、帧率节流、**自己注入 `eglPresentationTimeANDROID` 的机会**。`EglRenderer.renderFrame()` 用 `MasterClock.relativeTimeMs()` 做定速节流（字段 `fps`/`frameIntervalMs`/`nextRenderTimeMs`），即"采集侧主动限帧"，不依赖画面是否变化。LoCoView 追极低延迟且无旋转需求时可先试直连，代价是失去 PTS 注入（§4.4）。

### 3.2 VirtualDisplay.create 参数表

| 参数 | ScreenStream | RootEncoder | 建议（LoCoView） |
|---|---|---|---|
| name | `"ScreenStreamVirtualDisplay"`（`RtspStreamingService.kt:1346`） | `"ScreenSource"`（`ScreenSource.kt:74`） | 常量 |
| width/height | **编码输出尺寸**（非屏幕物理尺寸） | 同；rotation 90/270 时交换（`ScreenSource.kt:65-68`） | 对齐后的偶数编码尺寸 |
| dpi | `resources.displayMetrics.densityDpi` | 同（`ScreenSource.kt:50`） | 同（对像素采集几乎无影响，WebRTC 写死 `400`，`ScreenCapturerAndroid.java:39-40`） |
| flags | `VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR` | 同（`ScreenSource.kt:63`） | 同 |
| surface | `Surface(surfaceTexture)` | 同（`ScreenSource.kt:72`） | 见 §3.1 |
| callback/handler | `null,null`（引擎）/ 传 callback（RTSP） | 传入 | 传 callback 便于调试 |

**分辨率/旋转变化处理**（必做）：`VirtualDisplay.resize(w,h,dpi)`（`ProjectionPlatform.kt:49-51`），脏检查见 `ProjectionOwner.kt:186-220`。换 Surface 必须"**先 detach 再 release 旧 Surface**"，ScreenStream 的重配序列是教科书式做法（`RtspStreamingService.kt:279-288`）【源码实证】：

```kotlin
virtualDisplay.surface = null      // 1. 先解绑
videoEncoder.stop()                // 2. 停编码器
videoEncoder.prepare(w, h, ...)    // 3. 重建（新 inputSurface）
val newSurface = Surface(videoEncoder.inputSurfaceTexture!!)
virtualDisplay.resize(w, h, dpi)   // 4. resize
virtualDisplay.surface = newSurface// 5. 重新绑定
oldSurface.release()               // 6. 释放旧的
videoEncoder.start()
```

### 3.3 MediaCodec 参数全集（哪些真生效）

**ScreenStream** `VideoEncoder.createFormat()`（`VideoEncoder.kt:122-146`）【源码实证】：

```kotlin
MediaFormat.createVideoFormat(mime, width, height).apply {
    setInteger(KEY_COLOR_FORMAT, COLOR_FormatSurface)   // :129 必须
    setInteger(KEY_FRAME_RATE, fps)                     // :130
    setInteger(KEY_BIT_RATE, bitRate)                   // :131
    setInteger(KEY_I_FRAME_INTERVAL, 1)                 // :132 写死 1 秒
    setInteger(KEY_MAX_INPUT_SIZE, 0)                   // :133 Surface 模式无意义
    setInteger(KEY_PRIORITY, 1)                         // :134 非 0 = realtime
    profileLevel?.let { setInteger(KEY_PROFILE, it.profile); setInteger(KEY_LEVEL, it.level) } // :135-138
    if (SDK_INT >= Q) setInteger(KEY_MAX_B_FRAMES, 0)   // :139-141 禁 B 帧
    setInteger(KEY_BITRATE_MODE, if (isCBRModeSupported) CBR else VBR)  // :142-145
}
```

**RootEncoder** 额外三项（`VideoEncoder.java:177-179`）【源码实证】：`KEY_COLOR_STANDARD=BT709`、`KEY_COLOR_TRANSFER=SDR_VIDEO`、`KEY_COLOR_RANGE=LIMITED`（不设会变 smpte170m/bt470bg 导致 ffprobe/播放器判错）；并显式注释掉 `KEY_ROTATION`（`:171-172` "ignored by most encoders, producing different results on different devices"）。

| 参数 | 生效情况 | 证据 |
|---|---|---|
| `KEY_COLOR_FORMAT = COLOR_FormatSurface` | **必须**，否则 `createInputSurface()` 失败 | 两仓都用【源码实证】 |
| `KEY_BIT_RATE` | 生效，但被 codec 能力区间夹取（显式 `coerceIn(bitrateRange)`） | `VideoEncoder.kt:245-249` |
| `KEY_FRAME_RATE` | 弱约束，实际帧率取决于送帧速度 | `EglRenderer` 自定速【源码实证+推断】 |
| `KEY_I_FRAME_INTERVAL` | 生效（秒） | `VideoEncoder.kt:132` |
| `KEY_BITRATE_MODE` | **必须先探测 `isBitrateModeSupported(CBR)`**，否则退回默认 | `EncoderUtils.isCbrCapable()`、`VideoEncoder.kt:142-145` |
| `KEY_MAX_B_FRAMES=0` | API 29+ 有效，防 B 帧乱序破坏低延迟 | `VideoEncoder.kt:139-141` |
| `KEY_PROFILE`/`KEY_LEVEL` | **经常被拒**；ScreenStream 设失败会**重试 AUTO**，RootEncoder 直接不设 | `VideoEncoder.kt:91-102` |
| `KEY_ROTATION` | **被多数编码器忽略**，不要依赖 | `VideoEncoder.java:171-172` 注释 |
| `KEY_MAX_INPUT_SIZE` | Surface 模式无意义（两仓都设 0） | 【源码实证】 |
| 色彩三件套 / H.265 差异 | 建议设 BT.709；H.265 同套 key 但需额外 VPS/SPS/PPS | `VideoEncoder.java:177-179`、`VideoEncoder.kt:396-399` |

**编码器选择策略**（可直接照抄）【源码实证】：`EncoderUtils.availableVideoEncoders` 取 `MediaCodecList(ALL_CODECS).filter { isEncoder }`（`:22`），**只保留 `colorFormats` 含 `COLOR_FormatSurface` 者**（`:73-90`），排序 = (H264→H265→AV1) × (硬编+CBR→硬编→软编+CBR→其它)（`:26-50`）。RootEncoder `CodecUtil` 提供 `getAllHardwareEncoders/getAllSoftwareEncoders/getAllEncodersCbrPriority` 三档（`AudioEncoder.java:134-141` 调用处）。

### 3.4 动态码率与关键帧控制

【源码实证】两仓 API 一致：动态码率 `setParameters(Bundle{ PARAMETER_KEY_VIDEO_BITRATE })`（ScreenStream `VideoEncoder.kt:252`｜RootEncoder `VideoEncoder.java:254-258`）；强制关键帧 `setParameters(Bundle{ PARAMETER_KEY_REQUEST_SYNC_FRAME })`（`VideoEncoder.kt:265-267`｜`VideoEncoder.java:272`）。
ScreenStream 两个保护值得照做：仅 `RUNNING` 态才下发（`:237-240`）；码率先 `coerceIn(bitrateRange)` 再下发并记日志（`:245-249`）。

---

## 4. 【重点核实】Surface 输入的 presentationTimeUs 是真实采集时刻吗？

### 4.1 结论

> **不是，不可信。** 该值真实性取决于「谁在 `eglSwapBuffers` 前调了 `eglPresentationTimeANDROID`」以及「GPU/编码器是否改写」。两个参考项目**都主动不信任它**。语义正确的做法是**采集侧打点后显式注入**（§4.4）。

### 4.2 ScreenStream：直接丢弃 codec PTS，用 MasterClock 覆盖

**核心证据**（`streaming/rtsp/.../video/VideoEncoder.kt:300-303`）【源码实证】：

```kotlin
val adjustedInfo = adjustedBufferInfo.apply {
    val forcedPtsUs = MasterClock.relativeTimeUs()          // ← 输出回调到达时刻
    set(info.offset, info.size, forcedPtsUs, info.flags)    // ← 原 info.presentationTimeUs 被丢弃
}
```

音频同样处理（`AudioEncoder.kt:325-326`）。`MasterClock`（`streaming/rtsp/.../MasterClock.kt`）【源码实证】：

```kotlin
@Synchronized fun ensureStarted() { if (!started) { startTimeNs = System.nanoTime(); started = true } }
fun relativeTimeUs(): Long { ensureStarted(); return (System.nanoTime() - startTimeNs) / 1000L }
```

含义与后果（**关键**）：时基 = `System.nanoTime()`（与 `SystemClock.elapsedRealtimeNanos()` 同一时基）【官方文档】→ **可跨设备比较**，这是外部时钟同步的基础；但**打点位置在 `onOutputBufferAvailable`**（"编码完成、buffer 可读"），**不是"屏幕被捕获"**，中间隔着 GPU 渲染 + 编码 pipeline 延迟（通常 1–3 帧）；编码器缓冲区深度会让 PTS 抖动（可达数十 ms），但**单调性**由软件时钟保证。

**ScreenStream 也没用 `eglPresentationTimeANDROID`**：`streaming/rtsp/src/main` 与 `screen-capture-engine/src/main` 内 grep `eglPresentationTimeANDROID|EGLExt` 均 **0 命中**【源码实证】；`EglRenderer.drawFrame()` 只 `eglSwapBuffers`，从不设 EGL 提交时间 → codec 拿到的 PTS 由驱动自填，这正是必须覆盖的原因。

### 4.3 RootEncoder：CLOCK/BUFFER 两模式 + 运行时同源探测

`TimestampMode`（`encoder/.../TimestampMode.kt:3-5`）= `{ CLOCK, BUFFER }`，**默认 CLOCK**（`DisplayBase.java:104-111` 注释 "By default CLOCK"）【源码实证】。`VideoEncoder.java:525-536` 三分支：

```java
if (timestampMode == TimestampMode.CLOCK) {
    if (formatVideoEncoder != FormatVideoEncoder.SURFACE) {
        bufferInfo.presentationTimeUs = TimeUtils.getCurrentTimeMicro() - presentTimeUs;  // :526 挂钟自造
    } else {
        bufferInfo.presentationTimeUs = rebaseSurfacePts(bufferInfo.presentationTimeUs);   // :528 Surface 仍用 codec PTS 但重定基
    }
} else if (formatVideoEncoder == FormatVideoEncoder.SURFACE) {
    bufferInfo.presentationTimeUs = rebaseSurfacePts(bufferInfo.presentationTimeUs);       // :531
} else { ... bufferInfo.presentationTimeUs -= firstTimestamp; }                            // :534-535
```

`rebaseSurfacePts`（`:454-460`）**透露了关键工程判断**：

```java
private long rebaseSurfacePts(long pts) {
    if (firstTimestamp == 0) {
        boolean sharedClock = presentTimeUs > 0 &&
            Math.abs(pts - TimeUtils.getCurrentTimeMicro()) < 1_000_000;  // 1 秒容差
        firstTimestamp = sharedClock ? presentTimeUs : pts;                // 探测 PTS 是否与系统时钟同源
    }
    return Math.max(0, pts - firstTimestamp);
}
```

→ 作者在**运行时探测** codec PTS 是否与 `elapsedRealtimeNanos` 同源，说明**该值是否可信是设备相关的，不能静态假设**【源码实证+推断】。`TimeUtils.getCurrentTimeNano()`（`common/.../TimeUtils.kt:36-41`）用 `SystemClock.elapsedRealtimeNanos()`，与 ScreenStream 同源，**不是 `currentTimeMillis()`**。

**RootEncoder 真正正确的路径在 GL 层**（`OpenGlView.kt:238,263-264`；`GlStreamInterface.kt:279,302`）【源码实证】：

```kotlin
val timestamp = glTimestamp.getTimestamp(surfaceTexture.timestamp, clockTimestamp)
surfaceManagerEncoder.setPresentationTime(timestamp)   // → eglPresentationTimeANDROID(display, surface, nsecs)
surfaceManagerEncoder.swapBuffer()
```

`SurfaceManager.setPresentationTime`（`SurfaceManager.java:70-75`）就是 `EGLExt.eglPresentationTimeANDROID`。即**确实把采集时刻注入给了编码器**，源为 `SurfaceTexture.getTimestamp()`（该帧被生产者入队的时刻），再用 `GlTimestamp` 做**双向漂移钳制**（`GlTimestamp.kt:19-36`）【源码实证】：`currentTimestamp += delta`，并夹在 `clockTimestamp ± drift` 内（`drift` 默认 100ms，`setFps` 时收紧到 `min(100ms, 1s/fps)`，`:8-17`）。这是"**以源时间戳为主、软件时钟为辅、双向钳制**"的经典写法，值得直接采用。

### 4.4 拿真实采集时刻的途径对比

| 途径 | 语义 | 可用性 | 证据 |
|---|---|---|---|
| **① `eglPresentationTimeANDROID` 注入（推荐）** | 你告诉编码器"这帧的采集时刻" | GL 送帧路径；API 18+ | `SurfaceManager.java:70-75`、`OpenGlView.kt:263`【源码实证】 |
| **② `SurfaceTexture.getTimestamp()`** | 生产者把该帧入队的时刻（最接近采集点） | 有 SurfaceTexture 即可 | `GlTimestamp.kt:19`、`SurfaceTextureHelper.java:358`【源码实证】 |
| **③ 软件打点 `elapsedRealtimeNanos()`** | 回调/送帧时刻 | 永远可用 | `MasterClock.relativeTimeUs()`、`TimeUtils.getCurrentTimeNano()`【源码实证】 |
| ④ `MediaCodec.Callback` 的 `presentationTimeUs` | **编码输出时刻，不是采集时刻** | 有但不可信 | §4.2/§4.3【源码实证】 |
| ⑤ `Image.getTimestamp()` | 采集时刻 | 需 ImageReader → **违反约束，禁用** | `FrameCapturedCallback.kt:29` 注释提及【源码实证】 |

**推荐组合（【推断】，依据为上表）**：采集侧 `t_capture = surfaceTexture.getTimestamp()`（或 GL 送帧前 `elapsedRealtimeNanos`）→ 送帧前 `eglPresentationTimeANDROID(display, eglSurface, t_capture)` → `eglSwapBuffers()` → 输出侧信任 `info.presentationTimeUs`（已注入），但仍做单调校验 + 漂移钳制（照 `GlTimestamp` 的 drift 思路，兜底用 `elapsedRealtimeNanos`）。
**两个项目都不建议把 codec PTS 直接当采集时刻用于音视频同步。**

### 4.5 PTS 的最终消费

ScreenStream RTP：`H264Packet.kt:77` `ts = mediaFrame.info.timestamp * 1000L` → `updateTimeStamp` → `scaleToRtpTimestamp` 按 90000Hz（`BaseRtpPacket.kt:17,56,71-75`）；音频 RTP 时钟=采样率（`AacPacket.kt:16-19`）【源码实证】。→ 只要采集侧 PTS 与系统单调时钟同源，**RTP 时间戳就能跨设备对齐**，这正是外部时钟同步的基础。

---

## 5. 【重点核实】AudioPlaybackCapture 与单调时钟对齐

### 5.1 结论

> **能，且 `AudioRecord.getTimestamp(AudioTimestamp, TIMEBASE_MONOTONIC)` 是唯一正路**；其 `nanoTime` 与 `System.nanoTime()` **同单位同时基**，可与视频 PTS 直接比较。精度为"实现尽力而为"，单次读数有抖动，必须按 scrcpy 做法做去重、单调修正与按包长递推。**但 ScreenStream 与 RootEncoder 都没用它**。

### 5.2 两个参考项目都没用 getTimestamp（负面证据）

`grep AudioTimestamp|TIMEBASE_MONOTONIC`【源码实证】：**ScreenStream** 仅出现在 vendored `streaming/webrtc-runtime/.../audio/WebRtcAudioRecord.java:20,135-152`，**自研**的 `streaming/rtsp/.../audio/AudioCapture.kt` **0 命中**；**RootEncoder** 全仓 **0 命中**。

ScreenStream 自研音频实际做法（`AudioCapture.kt`）【源码实证】：

```kotlin
val size = currentRecord.read(pcmByteBuffer, currentBufferSize, AudioRecord.READ_BLOCKING)  // :208
onAudioFrame(AudioSource.Frame(frameBuffer, size, MasterClock.relativeTimeUs()))            // :232
```

即"每次 `read()` 返回取一次 `nanoTime()`"，粒度约一个 buffer（40ms）：同 buffer 内所有样本共用 PTS（帧级封装够用、采样级同步不够），且阻塞 `read()` 抖动直接污染 PTS（无 timestamp 修正）。

RootEncoder 走另一条路（`AudioEncoder.java:152-166`）【源码实证】：`clockPts = max(0, frame.getTimeStamp() - presentTimeUs)`；BUFFER 模式下按 `frame.getSize()/(sampleRate*channels*2)*1e6` **逐包累加**生成连续 PTS（`:161`），误差 >500ms 时重置（`:162`）——**比 ScreenStream 直接打点平滑**，值得借鉴。

### 5.3 正确做法（scrcpy 参考实现，逻辑可直接照抄）

`scrcpy/server/src/main/java/com/genymobile/scrcpy/audio/AudioRecordReader.java:29-66`【源码实证】：

```java
int r = recorder.read(outDirectBuffer, AudioConfig.MAX_READ_SIZE);
int ret = recorder.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_MONOTONIC);   // :38
if (ret == AudioRecord.SUCCESS && timestamp.nanoTime != previousRecorderTimestamp) {
    pts = timestamp.nanoTime / 1000;                                             // :40 纳秒→微秒
    previousRecorderTimestamp = timestamp.nanoTime;
} else {
    if (nextPts == 0) nextPts = System.nanoTime() / 1000;                        // :45 兜底
    pts = nextPts;
}
long durationUs = r * 1_000_000L / (CHANNELS * BYTES_PER_SAMPLE * SAMPLE_RATE);  // :51
nextPts = pts + durationUs;
if (previousPts != 0 && pts < previousPts + ONE_SAMPLE_US) pts = previousPts + ONE_SAMPLE_US; // :54-61 强制单调
outBufferInfo.set(0, r, pts, 0);                                                 // :64
```

必须抄的四个细节：
1. **`TIMEBASE_MONOTONIC` 而非 `TIMEBASE_BOOTTIME`**【官方文档】：前者与 `System.nanoTime()` 同基可直接和视频 `elapsedRealtimeNanos` 比；后者在 suspend 期间停走。
2. **去重**（`timestamp.nanoTime != previousRecorderTimestamp`）：可能重复返回同一 timestamp，不判断会导致时间轴停滞。
3. **失败兜底**：非 `SUCCESS` 时用 `nextPts` 递推，绝不崩。
4. **强制单调**：至少 +1 样本时长，防插值倒流。

WebRTC 佐证（`WebRtcAudioRecord.java:133-155`）【源码实证】：`SDK_INT >= 24` 才建 `AudioTimestamp`；`getTimestamp(..., TIMEBASE_MONOTONIC) == SUCCESS` 才用 `audioTimestamp.nanoTime` 作 `captureTimeNs`，否则传 0 交 native 估。

### 5.4 精度与版本差异

| 项 | 说明 | 依据 |
|---|---|---|
| 返回单位 | `nanoTime` 纳秒 + `framePosition` 帧位置 | `AudioTimestamp` javadoc【官方文档】 |
| 时基 | `TIMEBASE_MONOTONIC` **与 `System.nanoTime()` 同单位同时基** | javadoc 原文 "same units and timebase as System.nanoTime" |
| 精度 | "implementation's best effort"，**无法补偿未知延迟**；`nanoTime` 对应 `framePosition` 那一帧进入/离开管线的**估计**时刻，**不是 read() 返回时刻** | javadoc |
| API 门槛 | `getTimestamp` 与 `TIMEBASE_MONOTONIC` 均 API 24+ | `SDK_INT >= 24` 判断【源码实证】 |
| 设备差异 | 非所有设备/AudioSource 返回 SUCCESS，**必须无条件兜底** | scrcpy `:43-49`、WebRTC `:147-155` |
| 与 read() 偏移 | 一次 `read()` 可能跨多个 timestamp 周期，实际 PTS 应结合 `durationUs` 推算 | scrcpy `:51-52`【源码实证+推断】 |
| PlaybackCapture 场景 | 该配置下是否 SUCCESS **两参考项目均未验证 → 待验证** | 【推断】 |

> **待验证（诚实标注）**：AudioPlaybackCapture 路径下 `getTimestamp(TIMEBASE_MONOTONIC)` 的成功率与抖动，两参考仓库无实测数据。建议在 `media:capture` 内做 30 秒采样探针，统计 SUCCESS 率与 PTS 残差，再决定是否以它为音频主时基。

### 5.5 AudioPlaybackCapture 完整实现细节

**（1）配置对象**——三处实现完全一致【源码实证】：

```kotlin
val config = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)    // 音乐/视频
    .addMatchingUsage(AudioAttributes.USAGE_GAME)     // 游戏
    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)  // 未标注播放器
    .build()
```
ScreenStream `InternalAudioSource.kt:40-44`(check)/`:50-54`(start)；`WebRtcProjection.kt:457-461`；RootEncoder `InternalAudioSource.kt:70-73`。

**注意**：该 `USAGE` 白名单由平台固定，**只有 `USAGE_UNKNOWN / USAGE_GAME / USAGE_MEDIA` 三种可被捕获**，其余（`USAGE_VOICE_COMMUNICATION`、`USAGE_ALARM`、`USAGE_NOTIFICATION` 等）**永远抓不到**【官方文档】。→ 播放器必须用这三类 usage；ExoPlayer 默认 `USAGE_MEDIA`。

**（2）AudioRecord 构建**（`AudioCapture.kt:312-333`；`MicrophoneManager.java:160-167`）【源码实证】：

```kotlin
val record = AudioRecord.Builder()
    .setAudioPlaybackCaptureConfig(config)
    .setAudioFormat(AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .setSampleRate(sampleRate)                        // 默认 44100；Opus 需 48000
        .setChannelMask(CHANNEL_IN_STEREO 或 CHANNEL_IN_MONO)
        .build())
    .setBufferSizeInBytes(bufferSizeInBytes)
    .build()
```

buffer 计算（`AudioSource.kt:31-41`）【源码实证】：`bytesPerFrame = 2*channels`；`rawSize = sampleRate*(desiredMs/1000)*bytesPerFrame`（默认 40ms）；对齐到 `bytesPerFrame` 整数倍。RootEncoder 用 `AudioEncoder.inputSize*5`（5 倍缓冲，更抗抖动）。

**（3）参数默认值对比**【源码实证】：

ScreenStream `AudioSource.Params`：采样率 `44100`（`:21`）/ Opus `48000`（`:27`）/ G711 `8000`（`:24`）；立体声默认（WebRTC 路径固定 **mono**，`WebRtcProjection.kt:449-455`）；码率 AAC/Opus `128k`；buffer 40ms（`:31`）；编码 AAC LC（`AudioEncoder.kt:116-118`）。RootEncoder：采样率/声道/码率均可配，buffer `inputSize*5`（`MicrophoneManager.java:166`），编码 AAC LC / HE-AAC（`AudioEncoder.java:95-101`）【源码实证】。

**WebRTC 路径差异**：`createAudioRecord` 不设 bufferSizeInBytes，且显式要求 "direct PCM16 mono"（`WebRtcProjection.kt:449-455` 的 `isDeviceAudioMixFormatSupported`：`PCM_16BIT && channelCount==1 && audioBuffer.isDirect`）—— `AudioRecordDataCallback` 要求 direct ByteBuffer，常见坑。

**（4）错误处理与降级梯度**（应照抄）【源码实证】：

- **预检**：用**同一 config** 建临时 AudioRecord 验 `STATE_INITIALIZED`，随后 release（`AudioCapture.kt:92-113`）；
- **启动失败**：catch → `onCaptureError(cause)`，`_isRunning=false`，不抛上层（`:149-176`）；
- **运行中 `ERROR_BAD_VALUE`**：**重建 AudioRecord 重试一次**（`retryAttempted` 标志，`:250-266`）；
- **`ERROR_DEAD_OBJECT`/`ERROR_INVALID_OPERATION`**：上报 `onCaptureError` 并退出循环，不死循环（`:267-277`）；
- **teardown 期间读错误**：直接 break 不报错（`_stopping` 标志，`:246-249`）；
- **WebRTC 专用**：重试一次后**禁用设备音频**并 Toast，视频继续（`recoverOrDisableDeviceAudio()`）。

**（5）如何避免采到自己播放（回声）**：**内部音频路径本身不自激**：PlaybackCapture 捕获的是"其他 App（及自己）的播放混音"，**不是麦克风**。仅"共享观影"+本机不外放时无需 AEC。
但两个项目在内部音频路径上仍无条件启用 `AcousticEchoCanceler`（`AudioCapture.kt:328-336` → `initializeAudioEffects`；`MicrophoneManager.java:168-170`）【源码实证】。**AEC/NS/AGC 是为麦克风设计的 effect，挂在 PlaybackCapture 的 AudioRecord 上通常无效，甚至初始化异常** —— ScreenStream 把异常包装成 `IllegalArgumentException("Failed to initialize audio effects.")`（`:337-343`），设备不支持 AEC 时**会让整个内部音频启动失败**。
  > **LoCoView 建议：内部音频路径默认不启用 AEC/NS/AGC**，做成可选开关。与两参考项目默认行为不同，是我们的改进【推断】。
真正回声风险在**麦克风模式**（同时外放+录麦）；`AudioSource.Params` 默认 `echoCanceler = true`（`AudioSource.kt:15`）即为此设计。**防自激**：房主若边采集边本机播放远端音视频，需对自身播放器用 `ALLOW_CAPTURE_BY_NONE`（或 `AudioManager.setAllowedCapturePolicy(ALLOW_CAPTURE_BY_NONE)`）【官方文档+推断】。

**（6）哪些 App 抓不到（平台策略）**【官方文档】——同时满足三条才可捕获：① 播放器 `AudioAttributes.usage` ∈ {`USAGE_UNKNOWN`,`USAGE_GAME`,`USAGE_MEDIA`}；② 其 App（`AudioManager.setAllowedCapturePolicy`）或单播放器（`AudioAttributes.Builder.setAllowedCapturePolicy`）策略为 `ALLOW_CAPTURE_BY_ALL`，**取最严格者**；③ manifest `android:allowAudioPlaybackCapture="true"`，或未设置且 `targetSdkVersion >= Q`。另外**必须同一用户配置文件**（工作资料 ↔ 个人资料互相抓不到）。

**已知抓不到**：Netflix/Spotify 等 DRM 内容、多数视频通话、`USAGE_VOICE_COMMUNICATION` 类音频。这类失败是**静默的**（AudioRecord 能起，`read()` 返回全 0 或极小音量）→ **LoCoView 必须做能量检测**并提示"该应用禁止被捕获"【推断】。

---

## 6. 传输层实现对比

### 6.1 RTSP/RTP 打包（ScreenStream）

常量（`rtsp/packets/BaseRtpPacket.kt:14-19`）【源码实证】：`MTU = 1028`（**保守值，非常见 1400/1472**，防部分 AP/隧道，代价是包数变多；LoCoView 可先用 1200–1400 按丢包再调【推断】）、`RTP_HEADER_LENGTH = 12`、`VIDEO_CLOCK_FREQUENCY = 90000L`、`MAX_PACKET_SIZE = MTU - 28`。

**H.264 打包**（`H264Packet.kt`）【源码实证】：PT=96（`:11`）、IDR 判定 `naluType==5`（`:12`）；`extractSpsPps` 按 Annex-B 起始码（3/4 字节）提 NAL 7/8（`:14-49`）；
- **STAP-A**：`stapA` 缓存 SPS/PPS，**每个 IDR 前重发**（`:93-104`、`:133-144`），注释 "improve compatibility with strict players (e.g., IINA/mpv)"（`:132`）；
- **AUD 注入**：每 AU 前插 `0x09 0xF0`（`:107`）；
- **单 NAL**：`naluLen <= MAX_PACKET_SIZE-12` 整包（`:174-184`）；
- **FU-A 分片**（`:185-196`）：`indicator = ((nalHeader and 0x60) or 28)`（type=28）、`fuHeaderBase = nalHeader and 0x1F`、`maxFrag = MAX_PACKET_SIZE-12-2`，S/E 位分片，末片 `markPacket`（`:183`）；
- **AVCC→Annex-B** 兜底（`VideoEncoder.kt:470-500`）；**H.265** `extractSpsPpsVps` 提 NAL 32/33/34 并支持 HVCC→Annex-B（`:416-424`）。

**音频 RTP**：AAC 走 RFC 3640 AU-header 风格、时钟=采样率（`AacPacket.kt:8,16-19,36-50`）；Opus 见 `OpusPacket.kt`；G.711 PCMA 时钟 8kHz。

### 6.2 多客户端分发（最值得学的部分）

```
VideoEncoder/AudioEncoder ──1 份编码──> RtspServer.setVideoData/setAudioData
                                            │  RtspServer（Ktor aSocket，绑多网卡）
              ┌─────────────────┬───────────┴──────────┐
    RtspServerConnection(A)  Connection(B)        Connection(C)
       ├─ videoQueue / audioQueue（均有界，背压各异）
       └─ video/audioPacketizer（**每客户端独立 seq / RTP 时间戳基准**）
```

**零拷贝 fan-out**（`rtsp/server/Blobs.kt:27-48`）【源码实证】：`SharedBuffer(bytes)` 持 `AtomicInteger refs`，`retain(count)`/`releaseOne()`（CAS 递减，归零回收到 `ByteArrayPool`）；`VideoBlob(buf, length, timestampUs, isKeyFrame)` / `AudioBlob(buf, length, timestampUs)`。`ByteArrayPool`（`:6-25`）按 `4K/8K/…/2M` 分桶、每桶上限 32，**避免高频 GC**。一份编码数据喂 N 个观看者，发送完成后才释放。

**背压策略**（`RtspServerConnection.kt:180-228`）【源码实证】：
```kotlin
if (!videoQueue.trySend(blob).isSuccess) {
    if (blob.isKeyFrame) { /* 清空队列 */ videoQueue.trySend(blob) }   // 关键帧硬插
    else { statsReporter.onVideoDrop(); return false }                  // 非关键帧直接丢
}
```
音频相反：**总是驱逐最老音频**（`enqueueAudio` 强制 `tryReceive` 一次），保证音频不断流。

**新客户端同步**（`:466-470,487-512,565-606`）【源码实证】：`PLAY` 时置 `waitingForKeyframe = true`（H264/H265 都置）→ `videoWriterLoop` **丢弃非关键帧直到首个 IDR**（`:597-600`）→ `onRequestKeyFrame()` 触发 `PARAMETER_KEY_REQUEST_SYNC_FRAME`（`:508`）。`PLAY` 响应带 RTP-Info（每 track 的 `seq` 与 `rtptime`，基准 `MasterClock.relativeTimeUs()` → `rtpTimestampFromUs(nowUs)`，`:487-500`）——**这是多客户端 RTP 时间戳同源的关键**。参数变化时 `handleVideoParamsChanged()`（`:552-563`）清 packetizer、清队列、置 `waitingForKeyframe=true`，避免切换分辨率发脏数据。

### 6.3 WebRTC 路径（ScreenStream）

vendored libwebrtc：`ScreenCapturerAndroid` 自己 `getMediaProjection` + `createVirtualDisplay`（`ScreenCapturerAndroid.java:112-118`），`SurfaceTextureHelper` 转 `VideoFrame`，时间戳取 `surfaceTexture.getTimestamp()`（`SurfaceTextureHelper.java:358`）【源码实证】。**硬约束**：需要信令服务器（`AGENTS.md` 记 WebRTC 为 "Global" 模式）→ **与 LoCoView "无中心服务器" 冲突，直接排除**；音频通道还要求 direct PCM16 mono。

### 6.4 RootEncoder 传输层

`GenericStream` 是**统一门面**，持 `RtmpClient/RtspClient/SrtClient/UdpClient`，按 endpoint scheme 分发；`GenericStreamClient` 聚合四个 `StreamClient`，`onRequestKeyframe()` 统一回调 `requestKeyframe()`（`GenericStream.kt:62-77`）【源码实证】。`RtspClient` 是**纯客户端**：只连一个服务端（单一 `socket: TcpStreamSocket?`），带 `Mutex` + 重试协程（`reTries`/`numRetry`/`checkServerAlive`，`RtspClient.kt:56-72`）；`RtspSender` 负责 `MediaFrame → RtpFrame` 并写 socket（`RtspSender.kt:102-160`）。

> **直接结论：要做"房主手机当服务端 + 多观看者"，RootEncoder 传输层不能直接用（它是推流客户端）；参考 ScreenStream 的 `RtspServer` + `RtspServerConnection` 架构。**

---

## 7. 可借鉴 / 不适合 LoCoView

### 7.1 强烈建议借鉴（设计层面，重写实现）

| # | 结论 | 证据 | 理由 |
|---|---|---|---|
| 1 | **RTSP 服务端 + 每客户端独立队列/序列号** | `RtspServer.kt`、`RtspServerConnection.kt:180-228` | 唯一满足"无中心服务器+局域网多客户端"的现成范式 |
| 2 | **`SharedBuffer` 引用计数 + `ByteArrayPool` 分桶** | `Blobs.kt:6-48` | 一份编码数据喂 N 客户端、避免 N 倍拷贝；分桶降 GC |
| 3 | **关键帧优先驱逐、音频永远驱逐最老** | `RtspServerConnection.kt:180-228` | 弱网下保证可解码性与音频连续 |
| 4 | **新客户端 `waitingForKeyframe` + 主动 `requestKeyFrame()`** | `:466-470,508,597-600` | 客户端 join 不花屏 |
| 5 | **`eglPresentationTimeANDROID` 注入采集时刻 + 漂移钳制** | `SurfaceManager.java:70-75`、`GlTimestamp.kt:19-36` | §4 的时间戳正解 |
| 6 | **`AudioRecord.getTimestamp(TIMEBASE_MONOTONIC)` + 单调修正 + 兜底** | `AudioRecordReader.java:29-66` | §5 的音频时基正解 |
| 7 | **编码器能力探测后再设参数**（CBR、profile/level 协商、失败重试 AUTO） | `EncoderUtils.kt:73-90,309-331`；`VideoEncoder.kt:86-102` | 避免设备差异导致 configure 失败 |
| 8 | **surface 重配序列**（detach→stop→prepare→resize→attach→release old） | `RtspStreamingService.kt:279-288` | 旋转/分辨率变化不黑屏 |
| 9 | **音频预检**（同 config 建临时 AudioRecord 验 `STATE_INITIALIZED`） | `AudioCapture.kt:92-113` | 提前失败优于运行中崩 |
| 10 | **AudioRecord 读错误分级重试** | `AudioCapture.kt:246-277` | 现网稳健性 |
| 11 | **`onCapturedContentResize` 权威性按 API 版本区分**（34+ 才信） | `SessionTopology.kt:872` | 部分屏幕共享必备 |
| 12 | **保守 MTU + STAP-A 每 IDR 重发 + AUD 注入** | `BaseRtpPacket.kt:15`、`H264Packet.kt:93-144` | 兼容性 > 极致效率 |
| 13 | **H.264 profile/level 双重校验 + 色彩元数据显式设 BT.709/SDR/Limited** | `EncoderUtils.kt:318-330`、`VideoEncoder.java:177-179` | 减少"配置成功不生效"与色彩判错 |
| 14 | **音频 PTS 按包长累加推算**（而非每包直接打点） | `AudioEncoder.java:161-162` | 比直接打点平滑 |

### 7.2 明确不适用（不要照搬）

| # | 不适用项 | 证据 | 原因 |
|---|---|---|---|
| 1 | `screen-capture-engine` 的 **JPEG + glReadPixels** 主路径 | `FrameworkJpegProduction.kt`、`NativeJpegProduction.kt` | **有 CPU 像素读回**，违反"禁 CPU 像素拷贝"；JPEG 不适合观影 |
| 2 | **ImageReader 逐帧** | 两仓 0 命中 | 本就是 LoCoView 明令禁止的路径 |
| 3 | **WebRTC 路径** | `WebRtcProjection.kt`、`ScreenCapturerAndroid.java` | 需信令服务器，与"无中心服务器"冲突 |
| 4 | RootEncoder 的 `GenericStream` 传输层 | `GenericStream.kt`、`RtspClient.kt` | 纯推流客户端，**无服务端/多客户端**能力 |
| 5 | PlaybackCapture 的 AudioRecord 上启用 **AEC/NS/AGC** | `AudioCapture.kt:328-336`、`MicrophoneManager.java:168-170` | 为麦克风设计，常无效且初始化异常会让内部音频整体启动失败 |
| 6 | **整体模块化结构**（Koin + 多 Service + 巨型状态机）与**"证明式"所有权模型**（`VirtualDisplayDetachProof`/`ReleaseProof`） | `SessionCoordinator.kt`（`onCapturedContentResize` 在 `:2276`）、`RtspStreamingService.kt`、`ProjectionOwner.kt` | 过度工程，为可测试性付出巨大复杂度；应按 LoCoView 自有骨架重设计，早期用简单状态机 + 幂等 stop |
| 8 | `MTU = 1028` | `BaseRtpPacket.kt:15` | 过保守，局域网可放宽到 1200–1400【推断】 |
| 9 | **复用 consent Intent** | `ScreenCaptureAccessImpl.kt:112,198` | API 34+ 平台不允许 |
| 10 | ScreenStream 音频"每 buffer 打一次软件时间戳" | `AudioCapture.kt:232` | 抖动大；应用 scrcpy timestamp + 累加推算 |

---

## 8. 许可证结论

| 项目 | 文件 | 许可证 | 证据 |
|---|---|---|---|
| ScreenStream | `LICENSE`（21 行） | **MIT** | 首行 `The MIT License (MIT)`，`Copyright (c) 2016 Dmytro Kryvoruchko`【源码实证】 |
| RootEncoder | `LICENSE.txt`（201 行） | **Apache-2.0** | 首行 `Apache License Version 2.0, January 2004`【源码实证】 |

**ScreenStream 不是 GPL-3.0**；仓库内无其他 GPL 声明文件（`find -iname '*licen*'` 只得 `LICENSE` 与图标资源）。两者都**允许商用与闭源分发**，无需开源 LoCoView 自身代码。

**可以怎么做**：两者都可以把代码复制进 LoCoView，但有义务——
- **MIT（ScreenStream）**：保留版权声明与许可全文。做法：`THIRD_PARTY_NOTICES.md` + 文件头注明 `Portions derived from ScreenStream (c) 2016 Dmytro Kryvoruchko, MIT License`。
- **Apache-2.0（RootEncoder）**：保留版权/许可声明与 `NOTICE`（若有），并**在修改过的文件里标注改动**（§4(b)）。
**仍建议"只借鉴设计不复制代码"（工程理由，非许可证理由）**【推断】：① **结构不匹配** —— `screen-capture-engine` 是"屏幕转 JPEG SDK"，带一整套为 JPEG/可测试性服务的所有权模型（数千行），直接抄会拖入大量无用抽象；② **传输方向相反** —— RootEncoder 是推流客户端，LoCoView 只需 server 侧 + 自有协议；③ **可维护性** —— 参考仓库活跃演进（4.5.3 刚重构出独立模块），复制代码等于绑在别人的重构节奏上；④ **审计成本** —— 混合上百个外部文件后，加密、鉴权、时钟同步都要逐处改。

**推荐落地**：
```
docs/THIRD_PARTY_NOTICES.md   ← 记录参考来源与许可证（即使不复制代码也建议写）
media/capture/                ← 自研，API 序列参考 §2/§3
media/encoder/                ← 自研，参数表参考 §3.3
media/transport/              ← 自研协议（或极简 RTP），架构参考 §6.2
```
若确实摘用**具体算法片段**（FU-A 分片、STAP-A 组装、`GlTimestamp` 钳制、scrcpy 音频 PTS 修正），**单文件级别**注明来源与许可证，收敛在少数工具类内便于审计。scrcpy 为 Apache-2.0，按上述 Apache 义务处理（其 LICENSE 原文待核实，见 §9）。

---

## 9. 待验证清单（不要当结论用）

| # | 待验证项 | 为什么重要 | 建议方式 |
|---|---|---|---|
| 1 | PlaybackCapture 下 `getTimestamp(TIMEBASE_MONOTONIC)` 的 SUCCESS 率与抖动 | 决定音频主时基能否用硬件时间戳 | 真机 30s 探针，统计 SUCCESS 率 + PTS 残差 |
| 2 | 目标机型上**未注入**时 `BufferInfo.presentationTimeUs` 是否与 `elapsedRealtimeNanos` 同源 | 决定是否需要 `rebaseSurfacePts` 式探测 | 打点对比，容差 1s（照 `VideoEncoder.java:456`） |
| 3 | `eglPresentationTimeANDROID` 注入后各机型 codec 是否原样透传 | 决定 PTS 可信度 | 编码后回读 PTS 与注入值逐帧比对 |
| 4 | `VirtualDisplay` 直连 `codec.createInputSurface()`（不经 GL）的可行性与延迟 | 少一次 GPU 拷贝，但丢失 PTS 注入 | A/B 延迟与稳定性测试 |
| 5 | Android 16 `ACCESS_LOCAL_NETWORK` 的实际拒绝行为（bind vs connect） | 影响局域网功能可用性 | 模拟未授权状态测收发 |
| 6 | scrcpy 的 LICENSE 原文（本报告只核实了 ScreenStream/RootEncoder）+ 各厂商 codec 对 `KEY_MAX_B_FRAMES=0`/`KEY_PRIORITY=1` 的支持度 | 若摘用 `AudioRecordReader` 逻辑需确认；后者影响低延迟参数是否被忽略 | 读 `../locoview-work/scrcpy/LICENSE`；逐机型 logcat 观察 |

---

## 10. 官方文档引用

- MediaProjectionConfig / `createConfigForUserChoice()`：<https://developer.android.com/reference/android/media/projection/MediaProjectionConfig>
- Android 14 前台服务类型必填（`mediaProjection` + `FOREGROUND_SERVICE_MEDIA_PROJECTION`；须先 `createScreenCaptureIntent()` → 起服务 → `getMediaProjection()`）：<https://developer.android.com/about/versions/14/changes/fgs-types-required>
- `ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION`：<https://developer.android.com/reference/android/content/pm/ServiceInfo>
- Android 15 特性（锁屏自动停止投影、应用窗口共享）：<https://developer.android.com/about/versions/15/features>
- 设备兼容性覆盖（`OVERRIDE_DISABLE_MEDIA_PROJECTION_SINGLE_APP_OPTION`）：<https://developer.android.com/guide/practices/device-compatibility-mode>
- `AudioPlaybackCaptureConfiguration`（USAGE 白名单 / ALLOW_CAPTURE_BY_ALL / `allowAudioPlaybackCapture` / 同用户配置）：<https://developer.android.com/reference/android/media/AudioPlaybackCaptureConfiguration>
- 音视频播放捕获指南：<https://developer.android.com/media/platform/av-capture>
- `AudioTimestamp`（`TIMEBASE_MONOTONIC` 与 `System.nanoTime` 同基、"best effort" 精度）：<https://android.googlesource.com/platform/frameworks/base/+/refs/heads/master/media/java/android/media/AudioTimestamp.java>
- 受限屏幕读取（Android 10 起需用户同意）：<https://source.android.com/docs/core/permissions/restricted-screen-reading>
