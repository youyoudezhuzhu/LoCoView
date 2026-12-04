# 更新日志

本项目遵循 [语义化版本](https://semver.org/lang/zh-CN/)。

## [0.1.0-alpha.16] - 2026-12-04

### 新增
- **应用内在线更新**：手机/平板端与 Android TV 端启动时静默检查 GitHub Releases，
  设置页可手动检查；发现新版本时弹窗展示更新说明与安装包大小，下载完成后交给
  系统安装器覆盖安装。两端按渠道分别匹配 `LoCoView-*-release.apk` 与
  `LoCoView-TV-*-release.apk`，不会下错包。
- 新增 `core:update` 模块：GitHub Releases 查询、SemVer 预发布版本比较、
  APK 缓存下载与 FileProvider 安装，附 11 个单元测试。

### 改进
- **TV 端图标与安卓端统一**：复用安卓端的「爆米花放映机」自适应图标；
  非 Google TV 场景移除 Leanback 横幅与 `LEANBACK_LAUNCHER` 入口，
  仅保留普通桌面图标，避免出现丑横幅。

### 注意
- 在线更新需要设备能访问 `api.github.com` 与 GitHub 下载域名；无法访问时，
  启动检查保持静默，手动检查会提示失败原因。详见
  [docs/UPDATE.md](docs/UPDATE.md)。
- 应用内安装需要用户允许「安装未知应用」；调试签名包不能覆盖正式签名包。
- alpha.16 是首个内置更新器的版本：alpha.15 及更早版本需手动安装一次，
  之后才能应用内更新到更新版本。

## [0.1.0-alpha.15] - 2026-12-04

### 新增
- **TV 端画幅裁切**：播放菜单新增「左右贴边 / 上下贴边 / 自由缩放」三种保持
  宽高比的画幅模式，配合 100%–200% 七档缩放，用于消除不同来源的黑边；
  缩放计算抽到 `TvScale.kt` 并配套 7 个单元测试。
- **TV 端观影身份**：设置页支持同时修改头像（24 个内置表情，方向键浏览）
  与昵称，保存后同步到房间聊天与弹幕。
- **TV 端播放诊断**：播放菜单实时显示渲染/丢帧/解码错误/丢包/音频缓冲/
  欠载/内存等指标，并每 10 秒输出 `TvPerf` logcat 日志，便于实机排查
  长时间播放后的卡顿。

### 修复
- 修复 TV 端画幅缩放/裁切点击无效：画面曾使用 `Modifier.size` 被父约束夹回
  屏幕尺寸，改为 `requiredSize` + 根布局裁切后生效。
- 修复 TV 端播放菜单需要多次返回才能退出：现在一次返回关闭全部菜单/子面板/
  聊天弹窗，第二次返回才退出房间；底部操作区可横向滚动，「退出房间」不再被
  长画幅标签挤成两行。
- 减轻长时间播放的累积开销：覆盖层按消息 ID 裁剪、弹幕为空时停止帧循环、
  关键帧请求节流合并。

### 验证
- Android 模拟器（2400×1080 横屏）验证房间发现/加入、画幅菜单与缩放档位、
  单次返回关闭菜单、头像与昵称持久化、诊断行与 `TvPerf` 日志；
  **TP3 真机与 30–60 分钟长时段播放尚未验证**，排查步骤见
  [docs/TV_MODE.md](docs/TV_MODE.md)。

## [0.1.0-alpha.12] - 2026-12-03

### 新增
- **离线内置 Artplayer v5.4.0 网页播放器**：将网页门户前端拆出至 `app/src/main/assets/web/`
  （`index.html`、`portal.css`、`portal.js`、`artplayer.js`，MIT 协议，100% 离线零 CDN 依赖），
  彻底移除播放器下方割裂的外置缩放/裁剪栏。采用直播模式（`isLive: true`），
  在播放器内部悬浮控制栏与设置齿轮面板集中提供「● 实时」追帧徽标、弹幕开关、
  画幅裁剪（适应 / 填充 / 拉伸）、数字缩放（100%–200% 与 5% 步进滑块）、
  画中画、网页全屏与系统全屏；全屏时弹幕与所有控件完整保留。
- **去中心化主节点接入 LLMNR（Windows 简短地址）**：新增 `LlmnrAnswer`（RFC 4795）
  与 `LlmnrPortalResponder`（UDP 5355，非特权端口），由去中心化选主当选的唯一主节点
  同时响应 mDNS（`http://locoview.local:45763/`）与 LLMNR（`http://locoview:45763/`）；
  设置页同步展示双域名入口及未 Root 保留 `:45763` 端口的原因说明。
- **全链路低延迟优化与阶段耗时埋点**：
  - `InternalAudioCapture` 音频内核缓冲由 `minBuf * 4` 压缩至 `maxOf(minBuf * 2, 2×readBytes)`；
  - `WebRoomSession` fMP4 分片窗口由 `100ms` 压至 `40ms`（静止帧滞留 `250ms → 100ms`，定时刷段 `100ms → 35ms`）；
  - 浏览器 MSE 目标缓冲压至 `140ms`，引入 `1.06x / 1.15x` 两档平滑追帧与 `1.2s` 硬跳兜底；
  - `/api/session` 输出分阶段耗时（`videoIngestMs` / `audioIngestMs` / `fmp4PackMs` / `avSkewMs`），
    播放器左下角实时徽标直接展示当前综合延迟。

### 改进
- **双端「墨色影厅 + 琥珀放映机」视觉升级**：网页端统一双色衬线字标、增加琥珀+薄荷影厅景深光晕、
  微光卡片与渐变按钮、深邃播放器投影；安卓端升级首页双色氛围层、卡片顶部微光高光与主操作暖琥珀渐变质感。

### 验证
- 一加 7 Pro（`GM1911`，Android 16）+ Windows 11 真实 Wi-Fi 端到端实测：
  - Windows 11 直接解析 `http://locoview:45763/`（LLMNR）HTTP 200 进入大厅并发现房间；
  - 真机 1080P 整屏共享音视频合流就绪（`avc1 + mp4a.40.2`，`audio=true`），Artplayer 实时播放 0 报错；
  - 分阶段实测：`videoIngestMs` 1–4ms、`audioIngestMs` 22–25ms、`avSkewMs` 7–34ms（均值 24.6ms）、
    `fmp4PackMs` 1–15ms、浏览器实时延迟徽标 `213–230ms`（综合端到端约 `260–310ms`）。

## [0.1.0-alpha.11] - 2026-12-03

### 新增
- **去中心化局域网浏览器门户**：每台 Android 端默认启动轻量 HTTP 门户并广播
  `PortalPeer`；所有节点按「默认端口优先 + `nodeId` 字典序」确定性选主，
  由主节点响应 `locoview.local`，主节点下线后其余节点自动接管。浏览器可打开
  任意节点 IP 或统一域名，加入时优先直连共享者 / 房主门户，当前入口失联时
  页面自动切换备用节点。
- **浏览器观众按需 H.264**：房间内出现浏览器观众而当前共享为 H.265 时，
  共享者尝试热切换编码器到 H.264；浏览器成员的共享申请在协议层被拒绝。
- **新自适应应用图标**：重新绘制前景 / 背景，新增 Android 13 单色层；
  网页 favicon 同步更新。

### 改进
- 首页品牌、身份胶囊与设置按钮收进同一行；长昵称在胶囊内省略，
  品牌字标不再换行。
- 门户默认开启（设置页可关闭）；关闭时停止监听、mDNS 与门户广播。
- `/api/rooms` 增加在线门户节点与自身选主状态；门户 API 支持 CORS 预检，
  便于浏览器跨门户直连。

### 移除
- 移除「Windows 地址」入口与 LLMNR 响应器（`LlmnrPortalResponder` /
  `LlmnrAnswer`）及其 8 项报文单测。统一域名只由主节点通过 mDNS 发布，
  Windows 与 Android 浏览器使用 `IP:45763`。

### 验证
- 165 项 JVM 单测 / 23 个测试类 / 0 失败。
- Android 14 模拟器验证：门户默认启动、单节点选主、统一域名与
  `/api/rooms`；多真机接管与浏览器加入出画面未测。
- `./gradlew :app:lintDebug :app:assembleRelease`：Lint 0 error / 39 warning；
  release 包 7,360,295 字节，模拟器卸载 debug 后安装并完成门户 HTTP 冒烟。

## [0.1.0-alpha.10] - 2026-12-03

### 新增
- **浏览器房间页改为「上方播放器 + 下方聊天」单列布局**：参考视频网站的
  观看页结构，加入房间即开始播放，聊天面板常驻播放器下方；房间信息压在
  播放器底部信息条里，窄屏自动收紧间距。
- **播放器画面控制**：适应 / 填充 / 拉伸三种画面模式、100%–200% 数字缩放；
  全屏只放大播放器卡片，聊天与房间信息不进入全屏。
- **首页房间列表每 3 秒自动刷新**：内容未变化时不重绘；手动刷新按钮保留。
- **共享时聊天悬浮窗（可选）**：共享者开启后，浏览器观众发来的聊天/弹幕
  以 `TYPE_APPLICATION_OVERLAY` 浮在屏幕上方；需要用户在系统设置中手动授予
  「显示在其他应用上层」权限，不使用无障碍服务。
- **横竖屏切换自适应编码**：共享期间旋转屏幕会通知编码器与 VirtualDisplay
  按新方向重配，观众与浏览器同步收到新的宽高；固定档位保持短边不变
  （1080P 竖屏为 1080×1920），不再出现横屏画面被塞进竖屏画布变小。
  Android 14 上改为原地 `resize` + 换 Surface，不释放唯一的 VirtualDisplay，
  避免 MediaProjection 授权被系统连带撤销。

### 改进
- **返回层级改为返回栈**：房间、观看、设置、诊断、扫码按进入顺序压栈，
  返回只退一层；离开/关闭房间才回到首页，不再从房间页直接退回桌面。
- 首页身份区改为居中显示，长昵称在限宽内省略而不是固定截断。
- 画质标签按短边判定，竖屏 1080×1920 显示为 1080P。
- 浏览器播放器在共享状态短暂跳变后会自动收起等待遮罩，不再出现「画面已经在播、
  遮罩还盖着」；顶栏重复的全屏/画中画按钮合并到底部控制条。

### 移除
- 移除房间页「用测试图样共享（诊断）」入口；采集管线内的测试图样实现保留给
  仪器测试（`TestPatternPipelineTest`），release UI 不再可达。
- 移除「录制接收音频（调试）」、WAV 落盘与「分享最近的接收录音」，
  以及 `PcmWavRecorder` 及其单测；诊断指标同步删除 `wav.*`。

## [0.1.0-alpha.9] - 2026-12-02

### 修复（浏览器网页端卡顿，issue #1）
- **推流不再阻塞 UDP 收包**：浏览器 HTTP 推流改为每流独立有界队列（24 段）+
  写线程，溢出按完整 fMP4 段丢最旧；AAC 编码移到独立线程
  `locoview-web-aac`；区分 `onNeedKeyFrame` 与 `onVideoStreamBroken`，
  普通丢帧不再拆掉完好的参考链。
- **多观看者分片串号**：`MediaSender` 为每个观看者独立持有 video/audio
  Fragmenter，修复并发发送时 frameId/seq 串号与 FrameOrderer 空洞；
  音频队列溢出不再误触发视频 IDR。
- **fMP4 时间轴**：音频 `mdhd` 改用采样率作 timescale、每帧严格 1024 ticks；
  视频用 1 帧前瞻拼接 VFR 时间轴；音视频各自独立切段窗口，消除段间
  空洞/重叠与跨轨时差击穿 100ms 窗口。
- **MSE 播放器**：按 `moof`+`mdat` 重组完整段后再 append、按完整段丢弃；
  裁剪至少保留播放头前 5 秒；`QuotaExceededError` 先裁剪再重试；中度落后
  用 `playbackRate=1.08` 平滑追帧；新增 `window.__lvStats` 诊断。
- 修复 `StreamClient.close` 死锁、origin 前迟到音频漂移、High Profile
  avcC、MSE flush 卡死，以及门户开启时 H.264 配置未传入管线的死代码。

### 修复（房间、同步与媒体）
- 主线程网络 IO；鉴权绕过、冒充房主、重连自踢；`leave` 非局部 return；
  前台服务与 UI 绑定缺陷。
- 丢 P 帧不补 IDR、迟到 IDR 缺口、ABR 单位错配、乱序误判丢包、
  编码器尺寸协商。
- 音频时钟时基错配、A/V 锚点语义偏差、`VideoDecoder` 崩溃/泄漏、
  诊断刷新线程安全。
- 幽灵观众、NSD 并发解析/BYE 复活、门户多标签会话、重开共享冻帧、
  扫码 Y 平面与相机泄漏。

### 测试
- 新增 27 项单测：**169 项 / 23 个测试类 / 0 失败**；新增 `MediaSender`、
  `WebStreamClient`、`InternalAudioCapture` 时间戳、Room 协议、`JsonExt`
  等 5 个测试类，并扩充 fMP4 合流、`AudioClock`、`ClockSync`、
  `FrameOrderer`、`AdaptiveQuality` 用例；Lint **0 error / 35 warning**。
- **未在真机上验证**：浏览器网页端卡顿是否消除，需要按 issue #1 的复测方法
  用两台真机确认。

### 说明
- 本版包含针对 issue #1 的网页端修复与一批房间/同步/媒体修复；
  alpha.8 的接收端 WAV 录音开关保持不变。

## [0.1.0-alpha.8] - 2026-12-02

### 新增（接收端 PCM 录音，音质调试）
- 设置 → 播放与同步新增**「录制接收音频（调试）」**开关：观看时把 UDP 收到的
  16-bit PCM **原样**写成 WAV（`locoview-recv-时间戳-48k2ch.wav`）。取样点在
  `MediaSession.handleAudioFrame` 里、送入 AudioTrack **之前**，因此可以把
  爆音来源分开：WAV 本身有断点/跳变 → 网络丢包或重组问题；WAV 干净但播放有
  爆音 → AudioTrack 欠载或设备问题。
- 录音写入与网络/播放线程完全解耦（`PcmWavRecorder` 自带队列与写线程
  `locoview-wav-rec`），队列上限约 2 秒、超出丢最旧块；WAV 长度每秒回填，
  进程被杀时文件仍可播放；最长 5 分钟（48kHz 立体声约 57.6MB）自动停止，
  防止调试开关忘关写满存储。
- 文件保存在应用专属目录 `Android/data/com.jzh.locoview/files/recordings/`
  （无需存储权限，卸载即清除）；设置页新增「分享最近的接收录音」，也可
  `adb pull` 取走。
- 新增诊断指标 `wav.bytes`（已写入字节数）与 `count.wavDroppedBytes`
  （录音丢块），用来确认录音本身是否忠实。
- 新增 4 项 JVM 单测（`PcmWavRecorderTest`）：WAV 头逐字段校验、样本原样
  落盘、达到时长上限后拒收、停止后拒收。

### 说明
- 默认关闭。**尚未在真机上验证**它能否定位实际爆音的来源。

## [0.1.0-alpha.7] - 2026-12-01

### 修复（屏幕采集时画面掉帧、偶尔爆音）
- **音频写入不再阻塞 UDP 接收线程**：`AudioPlayer.write()` 以前在接收线程上直接
  写 AudioTrack（阻塞调用）。内部音频一次最多读 4096 帧（48kHz 约 85ms），
  一次写入就会把接收线程占住同样长的时间；期间到达的视频包只能排在 socket 里，
  等到处理时已经晚于音频，被调度器当作过期帧丢弃——表现正是"声音流畅、画面掉帧"。
  现在 `write()` 只入队（上限 0.5 秒，超出丢最旧的整块），真正的写入在独立线程
  `locoview-audio-out` 上完成（`THREAD_PRIORITY_AUDIO`）；测试图样模式本来就是
  20ms 小块，所以之前不明显。
- **内部音频单次读取从固定 4096 帧改为 `Config.bufferFrames`（默认 1024 帧，
  约 21ms）**：减小音频包与接收端单次写入时长。
- 新增诊断：`count.underruns`（AudioTrack 欠载，爆音的直接证据）、
  `count.audioDropped`（音频队列溢出丢帧）、`count.streamBroken`（参考链断裂，
  与关键帧请求分开计数，用来区分"丢包打断参考链"与"关键帧迟迟不到"）。
- 新增 2 项 instrumented 测试（`AudioPlayerTest`）：突发写入不阻塞调用方且不丢块；
  超过队列上限时丢最旧块。

### 说明
- 这是对 K-MEDIA-15 的修复；**尚未在真机上验证**是否消除卡顿与爆音。

## [0.1.0-alpha.6] - 2026-12-01

### 修复（诊断报告无法定位卡顿）
- **`render.fps` 是假数据**：旧实现每解码一帧就记一次常量 `1.0`，报告里
  min/p50/max 全是 1，等于没有采样。现在由每秒一次的采样循环计算：
  `render.fps`（每秒解码输出帧数）、`recv.fps`（每秒收齐的完整视频帧）、
  `recv.bitrateBps`（实际收到的字节折算）、`sched.dropFps`（调度器每秒丢弃）、
  `audio.bufferMs`（音频积压）。
- 新增进报告的指标：`sync.e2eLatencyMs`（共享者采集时刻 → 本机收到的估算延迟，
  误差约时钟 RTT/2）、`sync.avSkewMs`（每帧带符号的音画偏差）、
  `sched.waitMs`（视频提前时调度器要求等待的毫秒）。这三项以前只存在内存里，
  导出报告里看不到。
- 新增计数器：`count.videoFramesDecoded`（解码输出总帧数）、
  `count.recvIncomplete`（重组器因分片缺失丢弃的整帧）、
  `count.resyncs`（调度器重锚次数）。
- **共享端新增每秒采样**：`encode.fps`、`send.queue`（各观看者发送队列的最大
  深度）、`send.bitrateBps`（实际发出字节折算）、`count.sendDropped`
  （发送队列满时丢弃的帧）。把共享端与观看端同时导出的报告并排看，就能判断
  卡顿在编码/发送队列，还是在接收/解码/渲染调度。
- **计数器按会话计**：开始观看、开始共享时重置诊断计数器。旧版从不重置，
  同一进程内先共享后观看时，观众的报告里会出现 `count.videoFramesSent`
  （用户提供的 alpha.5 报告就是这样），容易把发送端的问题误判到接收端。

### 说明
- 本版本**不含播放行为改动**，只改诊断采集；目的是让下一轮真机报告能回答
  「帧到底在哪一段丢的」，而不是靠猜。

## [0.1.0-alpha.5] - 2026-12-01

### 新增（测试图样共享，诊断）
- **房间页新增「用测试图样共享（诊断）」**：不申请投屏授权、不采集屏幕，
  画面由 `TestPatternRenderer` 直接画进编码器 InputSurface（大号帧号、
  2 秒一屏的横扫竖线、1Hz 弹跳圆点、每秒闪一次的方块、彩条与网格），
  声音由 `TestPattern` 合成（440Hz 底噪 + 每秒 80ms 的 1760Hz「滴」声）。
- 画面、编码、UDP、解码、渲染与浏览器门户走的都是真实链路的同一段代码，
  只有「采集」被换掉：测试图样流畅 → 卡顿来自屏幕采集；仍然卡 → 来自
  编码 / 传输 / 解码 / 渲染。用来在测试机上做对照，不涉及任何采集绕过。
- 合成音源有 JVM 单测（6 项：相位连续、滴声位置、幅度不削顶、440Hz 周期数）；
  另有 1 项 instrumented 测试在模拟器上验证「图样 → 编码器」持续出帧。
- 测试图样模式不支持中途切换分辨率（码率仍可调），共享提示条会明确标注
  「当前共享的是测试图样」。

## [0.1.0-alpha.4] - 2026-12-01

### 改动（局域网域名）
- 门户域名**去掉随机后缀**：mDNS 主机名从 `locoview-<短ID>.local` 改为
  `locoview.local`；启动时探测到重名才退化为带短 ID 的名字。
- **新增 LLMNR 响应器**（`LlmnrPortalResponder`，UDP 5355）：Windows 的
  Edge / Chrome 不查 mDNS，但会为单段名字发 LLMNR，因此
  `http://locoview:45763/` 在 Windows 上可直接打开，不再需要 hosts 或路由器配置。
  本机以 Node 响应器验证了 Windows 11 确实会发该查询并接受应答。
- 报文解析/构造抽到 `core:network` 的 `LlmnrAnswer`，新增 8 项单测。
- 文档纠正：**Android 浏览器既不做 mDNS 也不做 LLMNR**，手机上只能用 IP；
  之前文档写的"Android 通常可解析 `.local`"不成立。
- 关于 `locoview.com`：该域名 2007 年已被第三方注册（现挂 Afternic 出售），
  且 `.com` 只能由 DNS 解析、mDNS/LLMNR 都无法接管，App 不会声称支持它。

### 修复（视频延迟过大 / 解码拖影）
- **关键帧被重组器提前丢弃**：`Reassembler` 只要看到更大的 `frameId`，就把前一帧
  的后续分片当成"迟到包"丢掉。关键帧分片最多、常常最后收齐，于是 IDR 永远
  不完整，画面只能等下一个关键帧。现在不再按 `frameId` 提前丢弃，内存靠 TTL
  与在飞帧上限约束，顺序交给 `FrameOrderer`。
- **乱序帧导致花屏与拖影**：UDP 分片使「帧收齐」的顺序不等于发送顺序，关键帧
  分片多、常常最后收齐，P 帧先于参考帧进解码器，错误沿参考链一直传到下一个
  IDR。新增 `FrameOrderer`：顺序到达不增加延迟，出现空洞最多等 30ms，超时跳过
  并上报「参考链已断」；关键帧/配置帧无条件交付并作为新的顺序基准。
- **参考链断裂后继续解码**：`MediaReceiver` 新增 `onVideoStreamBroken()`，
  `MediaSession` 收到后置 `waitingForKeyFrame`、`flush + start` 解码器并请求 IDR，
  不再让残缺 P 帧继续污染画面。
- **`VideoDecoder.reset()` 只 flush 不 start**：`MediaCodec` 执行 `flush()` 后处于
  Flushed 子状态，必须 `start()` 才能继续送帧，否则抛 `IllegalStateException`。
- **重锚后画面永久卡住**：`VideoScheduler` 判定 `RESYNC` 后每一帧都继续丢弃，
  解码器积压却不会消失。现在 `MediaSession` 在下一帧到来时重置解码器、等新的
  IDR；`VideoScheduler` 增加 3 秒重锚冷却期，冷却期内落后帧直接呈现，
  避免「一直重置、永远黑屏」。
- **时间戳回退**：时钟偏移每 2 秒重估会让映射轻微回退，送入解码器的 PTS 现在
  强制单调递增，旧帧不会再压住新帧。
- **发送队列延迟累积**：`MediaSender` 队列满时原本丢**新**帧，队列一直保持满，
  延迟固定在半个队列深度；改为丢最旧的帧（丢到关键帧则补一个 IDR 请求），
  容量从 30 帧降到 12 帧。`stats()` 不再通过 `tryReceive()` 读队列长度（那会真的
  取走一帧）。
- **音频输出缓冲过大**：`AudioTrack` 缓冲原本固定为 `minBuf * 2`（约 200ms），
  而音频是主时钟，这份缓冲原样加到端到端延迟上。现在按同步模式取
  60 / 80 / 120ms（新增 `SyncProfile.audioBufferMs`）。
- **浏览器直播边缘过远**：播放器原本要落后 2 秒才回贴、保留 6 秒缓冲；改为
  落后 0.7 秒回贴、保留约 2 秒。
- **浏览器断流后继续发 P 帧**：`Fmp4VideoEncoder.markDiscontinuity()` +
  `FragmentedMp4AvSegmenter.dropPendingVideo()`，门户收到「参考链断裂」时先停发
  并丢掉残帧，再向共享者请求 IDR。

### 测试
- 新增 `FrameOrdererTest`（9 项）与 `Reassembler` 关键帧交错用例；新增
  `LlmnrAnswerTest`（8 项）。单测总数 **128 项 / 15 个测试类**，全部通过。

## [0.1.0-alpha.3] - 2026-12-01

### 新增（应用级浏览器门户）
- **浏览器观看从「房间内功能」改为「应用级功能」**：设置页新增
  「允许浏览器观看」开关，打开后同一局域网浏览器访问
  `http://<手机IP>:45763/` 即可使用；不再要求在邀请页按房间开启，
  也不要求本机正在共享或已在房间内。
- 门户可列出**局域网内所有 App 节点**的房间（复用 UDP `LCVD` 发现），
  浏览器选择任意房间加入；密码房在网页内输入密码。
- 浏览器可聊天、改昵称 / Emoji 头像、切换弹幕显示方式（直播 / 弹幕 / 纯净、
  透明度、字号）；页面结构尽量与 App 端一致。
- 浏览器播放器改用标准 `<video controls>` + MSE：原生控制条、
  `requestFullscreen` + 横屏方向锁定、`requestPictureInPicture` 小窗。
- **浏览器声音与画面合流**：新增 `FragmentedMp4AvMuxer` /
  `FragmentedMp4AvSegmenter`，把 H.264 与门户转码的 AAC 合成同一个 fMP4，
  浏览器只挂一条 SourceBuffer，声音直接从 `<video>` 输出；两条轨共用
  `MediaTimeline` 原点，不再需要独立 `<audio>` 元素。
- **局域网域名**：门户开启后发布 mDNS `A` 记录，
  地址形如 `http://locoview-964b5f.local:45763/`；设置页同时显示 IP 与域名，
  并注明 Windows 浏览器默认不解析 `.local`。
- 浏览器为**只读观众**：无共享入口，服务端也不提供共享接口。
- 每个浏览器标签页分配独立 `UserId`，昵称/头像来自浏览器本地存储，
  同一浏览器多标签页不会互相踢下线。
- 会话 Cookie `lv_sid`（HttpOnly）、闲置 30 秒回收、最多 8 个会话。
- 关闭页面时 `navigator.sendBeacon('/api/leave')`，及时释放房间名额与媒体订阅。

### 修复
- **开热点时识别不到热点网段、显示 127.0.0.1**：补全热点/AP 接口判定，
  地址缺失时回退为空串而不是回环地址。
- 浏览器订阅媒体失败「无法订阅媒体流」：ACK 实际为 10 字节，
  订阅端误按 11 字节校验，改为 ≥6 且校验 magic/type。
- 媒体订阅失败会在共享者侧留下「幽灵观众」：失败路径先发 UNSUBSCRIBE 再关 socket。
- `MediaReceiver` 与 `MediaSubscriber` 共用 socket 时，停止阶段重复关闭 fd
  可能触发原生崩溃：接收端只关闭自己创建的 socket。
- 浏览器会话切换房间 / 重连时媒体反复中断：`startMedia` 在停止后重新计算
  `sharingKey`，避免因 key 为空每秒重建。
- 重复 SPS/PPS 导致每秒重发 fMP4 init 段：配置未变化时复用 muxer。
- 浏览器改头像时昵称输入框被重置：身份渲染与选择同步拆开。
- 浏览器长时间挂起后门户不可达：移除按 IP 的连接数上限（流式长连接会误伤），
  改为会话闲置回收。
- **浏览器音频与画面相差约 27 小时**：视频时间戳用
  `elapsedRealtimeNanos()`（含深度休眠），`AudioRecord` 的
  `TIMEBASE_MONOTONIC` 不含休眠；`InternalAudioCapture` 现换算到同一
  BOOTTIME，音频帧不再被判定为「早于时间轴原点」而丢弃。
- 门户播放器初始化时 `S.started` 提前置位，导致拿到 init 段后直接返回、
  从不请求 `/stream/live.mp4`；改为独立的 `starting` 状态。

### 工程与发布
- release 开启 R8 裁剪与资源压缩，并新增 `app/proguard-rules.pro`
  （保留 kotlinx.serialization 序列化器）。
- 安装包体积从约 **52.6MB** 降至 **7,240,475 字节**（约 6.9MB）；
  不关闭优化的版本为 4,565,638 字节，但存在下述原生崩溃，暂不发布。
- **已知规避**：R8 优化版在浏览器关闭页面（`/api/leave`）时会在
  `locoview-portal` 线程原生崩溃（SIGSEGV）；加入 socket 互斥后仍可复现。
  `-dontoptimize` 后连续 3 次关闭页面稳定，debug 构建连续 5 次稳定。
  根因尚未定位，当前以关闭优化换取稳定性，仍保留裁剪/压缩。
- 新增 `app/src/main/java/com/jzh/locoview/web/`：
  `WebPortalServer`（HTTP/JSON + chunked fMP4）与 `WebRoomSession`
  （每个浏览器会话一个 `RoomClient` + 订阅 + 转封装）。
- 删除旧的房间级 `BrowserStreamServer` / `BrowserModeBridge` 及其测试。
- 单测 13 个测试类、**110 项**，本地复跑全绿。

### 真机验证（OnePlus GM1911，Android 16 / API 36，Wi-Fi）
- 设置页地址为 `192.168.31.60:45763`，不再是 127 回环。
- PC Edge 打开门户：房间列表、加入观看、1920×1080 `readyState=4`、
  播放时间前进、聊天、改资料均通过。
- PC 伪造第二个 `LCVD` 房间后，门户同时列出两个节点的房间。
- 关闭页面连续 3 次无非优化版崩溃。

### 仍未验证
- 浏览器延迟、长时间稳定性、Safari / Firefox / 移动浏览器兼容矩阵。
- 两台真实 Android 手机同时开房间、一个门户跨节点加入。
- 真机开热点（AP）后的实际地址与跨设备访问。
- 真机上的音视频合流播放（本轮真机离线，合流在模拟器 + PC Edge 验证）；
  H.265 不支持，门户开启时共享强制 H.264。

## [0.1.0-alpha.2] - 2026-12-01

### 重做（界面与端到端链路）
- **界面整体重写**：新的「墨色影厅 + 琥珀暖光」主题、纸张质感浅色主题，
  首页 / 房间 / 观看 / 设置 / 诊断 / 扫码六个页面全部替换旧 UI。
- 新增通用组件：品牌字标、头像、状态点、LIVE 徽标、卡片、主次操作、分组行、标签。
- 房间页区分「本人共享 / 他人共享 / 已指定未开始 / 房主 / 普通成员」五种幕布状态。
- 观看页：SurfaceView 承载解码画面，控制层自动隐藏，直播 / 弹幕 / 纯净三种模式，
  Canvas 弹幕渲染，成员与发言弹窗，真实同步指标行。
- 设置页接入资料编辑、同步模式、画质、编码、共享声音、留言模式、弹幕样式、主题与诊断。
- 诊断页显示真实指标并标注「实测 / 估算 / 目标」，支持生成报告、复制与系统分享导出。
- 新增二维码邀请生成与 CameraX + ZXing 扫描（只接受 `locoview://`，密码不入码）。
- 添加 `docs/images/` 界面截图。
- **UI 二次打磨**：深色底更接近 OLED 黑、卡片顶部高光、按钮/卡片按压微缩放、
  眉题与数字胶囊、首页暖光、启动画面改为暗色（Android 12+）。

### 新增
- **mDNS 发现**：发布 `_locoview._tcp`，TXT 按 220 字符分片携带 Base64 房间摘要；
  扫描端解析后覆盖 host/port，广播被屏蔽时仍可发现。
- **IPv6 链路本地发现**：向 `ff02::1` 多播（端口 47811）并加入该组，与 IPv4 广播并行。
- **动态画质**：按观看端 `sent/dropped` 自适应降码率与分辨率，重建编码器与
  VirtualDisplay 但保留投屏授权与音频；失败自动回退。
- **DRM 黑屏提示**：依据编码帧大小的启发式检测，只提示、不绕过内容保护。
- **浏览器观看（实验性）**：邀请页开关 + 带令牌地址；fMP4 + MSE，
  从 init 段读取真实 `avcC` 生成 codec 字符串；模拟器 Chrome 与
  真机 + PC Edge（真实 Wi-Fi）均已验证出画面。

### 修复
- 房主无法批准或发起共享；共享者地址与媒体端口改为由共享者上报。
- 非房主共享者的媒体票据被拒绝：媒体令牌改为随 `RoomState` 下发、按房间校验。
- 音画同步此前是"假调度"：解码器现在接受本地呈现时间戳，按音频主时钟等待/丢帧/重锚。
- 解码器缺少 CSD（SPS/PPS）：现在保存编码配置帧并在需要时重建解码器。
- 编码器在模拟器上因完整 `MediaFormat` 崩溃：移除 `KEY_MAX_INPUT_SIZE=0`，
  仅在支持时设置 CBR，并在失败时回退最小参数。
- 诊断报告导出报 `Permission Denial`：分享 Intent 增加 `ClipData` URI 授权，已在模拟器验证。
- 房间广播与发现列表的过期状态、房主关闭房间后的页面残留。
- 各页面状态栏内容重叠；房间页共享参数遮挡幕布插画。
- IPv4 发现绑定端口被 `DatagramSocket` 自身的 `port` 遮蔽成 -1，导致扫描器实际不可用。
- DRM 检测曾尝试第二个 VirtualDisplay，Android 14 会直接停止投屏；改为编码帧启发式。
- 浏览器流被 `acceptLoop` 的 `finally` 立即关闭，始终 0 字节；只关闭未登记连接。
- 浏览器播放黑屏：codec 字符串硬编码为 `avc1.42E01F`，实际为 `avc1.42C02A`。
- 共享已是 H.265 时打开浏览器模式，`init.mp4` 返回 503：共享前请求浏览器模式会自动
  改用 H.264；共享中打开则明确提示需停止后重新开始，不再静默失败。
- 加入房间后成员列表只剩自己、日志报「帧过大: 1635017074」：加入阶段与读循环
  各自 `buffered()` 导致读前缓冲丢失，改为共用同一个 `BufferedInputStream`。
- 点「观看」必定失败：`MediaSubscriber.subscribe()` 在主线程做 UDP 收发，
  抛 `NetworkOnMainThreadException`；`MediaSession.start()` 改到 `Dispatchers.IO`，
  并在 Surface 已就绪时补一次解码器初始化。

### 测试
- 新增 `LanAddressTest`（5 项）、`QrPayloadTest`（6 项）、`AdaptiveQualityTest`（8 项）、
  `BlackScreenHeuristicTest`（5 项）、`BrowserStreamServerTest`（2 项），共 **90 项 JVM 单测**。
- 删除随旧 `feature/*` 模块移除的 UI 测试；新增测试不依赖 Android runtime。

### 工程
- 移除 `feature:*` 与 `core:design` 模块，UI 统一收进 `app`；模块数 27 → 21。
- 增加 CameraX、ZXing、FileProvider 与相机权限。
- debug 构建包含 `PlayerPreviewActivity`，用于无第二台设备时检查观看页布局。
- 固定 release 签名：`app/build.gradle.kts` 从仓库外的
  `~/.locoview/keystore.properties`（或 `-Plocoview.keystore.properties=` /
  `LOCOVIEW_KEYSTORE_PROPERTIES`）读取密钥；密钥与口令不入库，缺文件时产出未签名 APK。

### 真机验证（2026-12-01）
- 在 OnePlus GM1911（Android 16 / API 36）上完成：安装启动、浅色主题各页面、
  权限与 MediaProjection 授权、前台 `ScreenShareService`、真实屏幕采集、
  H.265 1920×1080@60 与 H.264 1920×1080@44 编码。
- 浏览器观看在真机 + 真实 Wi-Fi + PC Edge 上跑通：init 649B 含 `avcC`，
  live 6 秒约 2.53MB，`<video>` `readyState=4`、1920×1080、播放时间前进；错误令牌 403。
- 模拟器与真机互相加入房间，成员列表一致（2/8），聊天与共享状态可同步。
- 首台接入的 Samsung SM-G9500（Android 9 / API 28）低于 minSdk 29，
  `INSTALL_FAILED_OLDER_SDK`；未下调 minSdk，换机后完成上述验证。

### 仍未验证
- 第二台 **Android** 设备上的端到端播放：接收端解码、音频输出、音画同步、
  观众间同步仍未跑通。真机 ↔ 模拟器受 Windows 模拟器 NAT 限制，媒体订阅超时
  （见 `docs/KNOWN_ISSUES.md` K-MEDIA-13），不据此声称通过。
- 扫码加入（模拟器无相机，真机未走到扫码）；mDNS / IPv6 发现只在
  模拟器 ↔ 真机之间成功发现过一次，稳定性未测。
- 动态画质只验证了决策单测，未触发真实升降档。
- 浏览器观看无音频；延迟、长时间稳定性与兼容矩阵未测。
- 端到端性能指标（真机只测到编码侧）；本轮没有云端 CI 结果。

## [0.1.0-alpha.1] - 2026-11-29

### 新增
- 项目初始化：Kotlin + Jetpack Compose + Material 3，minSdk 29 / targetSdk 36
- 多模块骨架（core / room / media / sync）
- 领域模型：本地身份（UUID + 昵称 + Emoji 头像）、房间、成员、共享状态、聊天消息
- 时钟同步引擎 `sync:clock`：四时间戳 offset/RTT 估计、min-RTT 滤波、漂移 ppm 回归
- 音频主时钟 `sync:audio` 与视频渲染调度 `sync:video`（WAIT/RENDER/DROP/RESYNC）
- 媒体传输基础 `media:transport`：24 字节信封、分片器、重组器
- 房间发现 `room:discovery`：UDP 广播协议（ANNOUNCE/QUERY/BYE）
- 房间服务 `room:server`：加入/密码校验/成员表/聊天/共享申请/踢人/关房/媒体票据
- 线协议 `core:network`：长度前缀帧、事件表、错误码、脱敏日志
- 安全基础：PBKDF2-HMAC-SHA256 房间密码、32 字节十六进制媒体票据
- 技术调研与 11 份设计文档；Apache-2.0 + 第三方声明

### 已知限制（alpha 阶段）
- 未在真机验证；所有性能数字为设计目标
- 屏幕采集与编解码管线尚未接入 UI
- 多端同步尚未端到端联调
