# 应用级浏览器门户（实验性）

> **当前状态：已在 OnePlus GM1911 真机 + 真实 Wi-Fi + PC Edge 上验证
> 「浏览器找房间 → 加入 → 出画面 → 聊天 / 改资料」全链路，
> `readyState=4`、1920×1080、播放时间持续前进。**
>
> 浏览器声音与画面在**同一个 fMP4、同一条 SourceBuffer、同一个 `<video>`** 里：
> 门户把共享者的 PCM 转成 AAC，与 H.264 一起封装，浏览器原生控制条直接调音量。
> 合流播放已在模拟器 + PC Edge（headless）验证：`webkitAudioDecodedByteCount > 0`、
> `readyState=4`、单条 SourceBuffer；测试时真机离线，真机合流路径待复测。
>
> 门户属于**应用**，不再属于某个房间：默认开启，可在设置页关闭。同一局域网内
> 任何浏览器打开任意节点的 `http://<手机IP>:45763/` 或统一域名
> `http://locoview.local:45763/` 即可使用。浏览器**只能观看，不能发起共享**；
> 延迟与浏览器兼容矩阵仍未测。
>
> 去中心化协同（多节点发现、选主、直连与故障切换）已有 JVM loopback 单测，
> 并在 Android 14 模拟器上验证了单节点自动启动、选主与 API；**两台真机
> 同时开门户的协同与接管仍未测**。

## 1. 它是什么

浏览器门户是 App 内默认启动的轻量 HTTP 服务（默认端口 **45763**）。开启后：

- 浏览器能看到**局域网内所有 App 节点**广播的房间，而不只是本机房间；
  首页停留时每 3 秒自动拉取一次，不需要手动刷新（仍保留手动刷新按钮）；
- **多节点协同**：局域网内每台 Android 端都会广播门户节点公告并自动选主，
  由主节点响应 `locoview.local`；主节点离线后其余节点自动接管，不存在必须
  常驻的中心机；
- **直连去中转**：加入房间时优先直连共享者或房主的门户，避免
  `浏览器 → 当前入口 → 共享者` 的三角路由；目标未开门户时回退到当前节点代理；
- **入口故障切换**：`/api/rooms` 下发所有在线节点，当前入口失联时页面自动
  切换到备用节点；
- 选中任意房间即可加入观看，流程与 App 内一致（密码房需输入密码）；
- 房间页采用「上方播放器 + 下方聊天」的单列布局（宽屏时播放器居中，
  聊天在下方完整展开），加入即开始播放；
- 播放器在原生 `<video>` 之上提供**适应 / 填充 / 拉伸**三种画面模式和
  100%–200% 数字缩放；全屏只放大播放器本身，聊天与房间信息不进入全屏；
- 加入后可聊天、改昵称 / 头像、切换弹幕显示方式；
- 浏览器没有「共享屏幕」入口，也不会上报媒体能力参与共享协商；即使绕过
  页面直接调协议，服务端也会拒绝浏览器成员的共享申请。

关闭开关即停止服务（监听端口、mDNS 与门户广播一起停止）；服务不依赖本机
是否在房间内、是否正在共享。

## 2. 去中心化模型：没有中心服务器

局域网里可能同时有多台装有 LoCoView 的手机。设计上它们**彼此等价**，并默认互相协同：

```
        ┌──────────────── 同一局域网 ────────────────┐
        │                                            │
  手机 A（App + 门户 :45763）                 手机 B（App + 门户 :45763）
   房间 / 共享者                                 房间 / 观众
        ▲  ◄──────── 门户公告（UDP）／选主 ────────►  ▲
        │ HTTP 直连                              │ HTTP
   浏览器 ────────────── 自动故障切换 ───────────────┘
```

- **每个 App 默认启动门户**并广播 `PortalPeer`（节点 ID、地址、端口）；
- **自动选主**：所有节点使用同一套规则——优先绑定默认端口 45763，再按
  `nodeId` 字典序最小者当选；只有主节点响应 mDNS `locoview.local`，
  避免多台设备抢同一个名字；
- 主节点发送 BYE 或超时后，其余节点在数秒内重新选主并接管统一域名；
- **入口故障切换**：`/api/rooms` 下发所有在线节点，当前入口不可达时页面
  自动切换到备用节点；
- **直连去中转**：加入房间时优先直连共享者或房主的门户，失败再回退到
  当前入口代理；
- 门户不是「房间服务器」：它只是替某个浏览器标签页建立一条
  `RoomClient`（加入房间）和一条 `MediaSubscriber`（订阅媒体），
  然后把媒体转封装成 fMP4 推给浏览器。浏览器在房间里就是一个普通观众；
- 房间列表来自每个 App 本来就有的发现层（UDP 广播 `LCVD` + mDNS），
  所以任意一个门户都能列出全网的房间；
- 浏览器不能共享，是产品约束（网页拿不到系统屏幕采集授权），
  不是因为它比 App 低一等；除共享外，它和 App 内观众使用同一套房间协议。

**入口**：浏览器打开局域网内任意一台手机的 `http://<IP>:45763/`，或支持
mDNS 的客户端使用 `http://locoview.local:45763/`。页面会自行获取节点列表并
选择可达入口，不需要手动指定主节点。

### 关于「局域网域名」

门户开启后由**入口主节点**同时发布两个本地名字，均不依赖 root、额外 App 或修改系统：

| 名字 | 协议 / 实现 | 谁能用 |
|---|---|---|
| `http://locoview.local:45763/` | mDNS `A` 记录（UDP 5353），`MdnsPortalResponder` | macOS / iOS / 多数 Linux（系统自带 mDNS） |
| `http://locoview:45763/` | LLMNR `A` 记录（UDP 5355），`LlmnrPortalResponder` | **Windows**（Edge / Chrome 走系统解析器，会对单段主机名发 LLMNR；若企业网组策略禁用 LLMNR 则回退 IP） |

- 只有去中心化选主当选的唯一 **Leader 主节点** 才响应 mDNS 与 LLMNR，避免局域网内多台手机同时应答冲突；Leader 离线后由次小节点在数秒内自动接管；
- `locoview.local` 启动时若探测到局域网里已有别的设备占用，主节点会自动退化为 `locoview-<短ID>.local` 并在设置页显示；
- **Android 浏览器不行**：Android 的系统解析器既不查 mDNS 也不查 LLMNR，手机浏览器只能用设置页上的 `IP:端口`。这不是应用能绕过的客户端限制；
- 换网络 / 换设备后名字不变，但指向的 IP 会变，浏览器需要重新解析。

IP 地址始终显示并作为兜底；本地多播名字只是更方便记忆的入口，不是唯一入口。
如果路由器本身提供本地 DNS，也可以把手机固定 IP 解析成任意域名
（例如把 `locoview.com` 指向手机——注意它不是本项目持有的域名）。

`locoview.locoview` 这类双段名字不属于 mDNS / LLMNR 的本地名字空间：
浏览器会把它当成普通 DNS 域名去查询，在只开热点或普通家用路由器、又没有
自定义 DNS 的环境里必然解析失败。应用无法在不改系统 DNS / 路由器配置的前提下
让局域网客户端解析它，因此没有采用。若确实想要这个写法，需要由路由器或本地
DNS 把它指向手机 IP，这超出「安装即用、不改网络设备」的产品约束。

端口同样不能省略：`80` / `443` 属于 1024 以下的特权端口，普通未 Root Android 应用
没有绑定权限（Android 14 模拟器以非特权身份实测 `nc: bind: Permission denied`），
而本项目明确不要求 root。所以设置页始终显示带 `:45763` 的地址。

## 3. 技术链路

```
共享者手机                     门户节点（共享者或任一在线手机）                浏览器
MediaCodec(H.264) ──UDP──► MediaReceiver ──► Fmp4VideoEncoder(原始样本) ─┐
PCM(AudioPlaybackCapture) ─► MediaReceiver ──► Fmp4AudioEncoder(原始样本) ─┤
                                                                          ▼
                                              FragmentedMp4AvMuxer + Segmenter
                                                                          │ HTTP chunked
                                                                          ▼
                                              MediaSource ─► 单条 SourceBuffer ─► <video>
```

- 共享者仍按原有 `MediaHub` 协议发送 H.264/H.265 与 PCM 音频；
- 门户所在 App 用与普通观众完全相同的订阅方式收流；
- 视频 Annex-B 转 AVCC；音频 PCM 用 Android `MediaCodec` 编成 AAC LC；
- 收到「参考链已断」（整帧丢失/乱序无法恢复）时，门户先
  `Fmp4VideoEncoder.markDiscontinuity()` + 丢弃 `FragmentedMp4AvSegmenter`
  里还没发出的视频样本，再向共享者请求 IDR；下一个 IDR 之前的 P 帧不会进浏览器；
- 两条轨交给 `FragmentedMp4AvSegmenter`，按约 100 ms 窗口合成**一个**
  `moof + mdat`；两条 `tfdt` 都减去同一个 `MediaTimeline` 原点；
- 浏览器只调用一次 `addSourceBuffer('video/mp4; codecs="avc1...,mp4a.40.2"')`，
  声音与画面由同一个 `<video>` 输出；
- 浏览器保留约 2 秒缓冲；落后直播边缘 0.7 秒就把播放头贴回去（距末尾约
  0.25 秒），seek 最多 1.5 秒做一次，避免频繁抖动；
- 门户开启且编码为「自动」时，本机发起共享优先用 **H.264**；房间出现浏览器
  观众而当前为 H.265 时，共享者尝试热切换编码器（MSE 基本不支持 H.265）。

> 音频时间轴注意：视频 `captureNanos` 来自 `elapsedRealtimeNanos()`
> （CLOCK_BOOTTIME，包含深度休眠），而 `AudioRecord` 的
> `TIMEBASE_MONOTONIC` 不含休眠。`InternalAudioCapture` 会把音频时间戳
> 换算到 BOOTTIME，否则长时间待机后两条轨会相差数小时。

## 4. HTTP / JSON 接口

接口不需要令牌 URL；加入成功后服务端下发 `lv_sid` Cookie
（`HttpOnly; SameSite=Lax`），同时把会话 ID 返回给页面，跨门户直连时页面
用 `X-LV-SID` 请求头携带它。门户对 API 应答带
`Access-Control-Allow-Origin: *`，并处理 `OPTIONS` 预检（204），
允许浏览器页面直接调用其它门户节点。

| 路径 | 方法 | 说明 |
|---|---|---|
| `/` | GET | 门户入口页面（托管自 `assets/web/index.html`，无外网 CDN 依赖） |
| `/assets/portal.css` | GET | 门户与播放器主题样式（`assets/web/portal.css`） |
| `/assets/portal.js` | GET | 门户逻辑、Artplayer 封装与 MSE 引擎（`assets/web/portal.js`） |
| `/assets/artplayer.js` | GET | 离线打包的 Artplayer v5.4.0（MIT，`assets/web/artplayer.js`） |
| `/api/rooms` | GET | 房间列表 + 在线门户节点（`peers`）与自身选主状态（`self`） |
| `/api/join` | POST | `{host, port, password?, nickname?, avatar?}`，加入房间 |
| `/api/session` | GET | 当前会话：房间、成员、聊天、共享状态、资料 |
| `/api/chat` | POST | `{text}`，发送留言 |
| `/api/profile` | POST | `{nickname, avatar}`，修改昵称 / 头像 |
| `/api/leave` | POST | 主动离开（关页面时用 `sendBeacon` 兜底） |
| `/stream/init.mp4` | GET | fMP4 初始化段（`avcC` + 可选 `mp4a/esds`，音视频同一 moov） |
| `/stream/live.mp4` | GET | fMP4 媒体段（单条时间轴），chunked 持续推送 |

浏览器每 1.5 秒轮询 `/api/session` 刷新房间、成员和聊天；轮询同时充当心跳。
超过 **30 秒**没有请求的会话会被服务端回收，避免关标签页后一直占着房间名额
和媒体订阅。同时最多 **8 个**浏览器会话。

每个浏览器标签页分配独立的随机 `UserId`，昵称 / 头像取自浏览器
`localStorage`。这样同一浏览器的两个标签页是两个观众，不会互相把对方踢下线；
但房间里的身份仍然是稳定的展示资料。

## 5. 浏览器端页面

前端资源拆分为 `app/src/main/assets/web/` 下的静态文件（`index.html`、`portal.css`、
`portal.js` 与离线打包的 **Artplayer v5.4.0** `artplayer.js`，MIT 协议），由 `WebPortalServer`
按严格白名单静态托管，依然 **100% 离线、零外部 CDN 依赖**。

房间页采用「上方成熟播放器 + 下方极简房间信息与聊天面板」的单列布局：
首页房间列表每 3 秒自动刷新，列表内容未变化时不会重绘 DOM。共享端横竖屏切换时，
服务端按新方向重建编码器与 fMP4 初始化分片，浏览器结束旧 SourceBuffer、
按新的宽高重新接入。

播放器使用离线内置的 **Artplayer（`isLive: true`）**，所有画面控制全部收口到播放器内部悬浮控制栏，
普通窗口、网页全屏与系统全屏三种模式下控件与弹幕完全一致：

- **直播模式控制栏**：去掉无意义的点播进度条，左侧提供播放/暂停、音量/静音与 `● 实时` 延迟徽标（点击一键追帧对齐最新画面）；
- **画面裁剪与数字缩放**：底部控制栏提供「适应 / 填充 / 拉伸」和「100%–200%」快捷下拉选择，设置齿轮面板另提供 5% 步进精细缩放滑块，全屏时可直接调节；
- **全屏与网页全屏**：全屏作用于 Artplayer 完整播放器容器，弹幕图层、顶栏与控制条全部保留，聊天区不进入全屏；
- **小窗**：内置画中画（PiP）按钮；
- **弹幕**：底部控制栏支持一键开关弹幕，设置齿轮与设置页支持调整显示模式、不透明度与字号；
- **资料与留言**：昵称与 Emoji 头像保存后同步到房间成员列表；留言使用 UTF-8 JSON；
- **自动播放兜底**：初始静音起播成功后自动取消静音；若被浏览器拦截，播放器内置遮罩层提示「点击开始播放」。

不使用任何统计、广告或跟踪脚本。

## 6. 安全边界

| 项 | 实现 |
|---|---|
| 密码 | 只在 `/api/join` 的 POST 体里传给目标门户；**不进入发现广播，不写入日志** |
| 会话 | 32 位十六进制随机 ID，`HttpOnly` Cookie；闲置 30 秒回收 |
| 并发 | 最多 8 个浏览器会话；不按 IP 限流（长时间流式连接会误伤） |
| 路径 | 严格白名单 `when (path)`，无目录遍历 |
| 请求体 | 上限 64KB |
| 信息暴露 | 房间列表含房间名 / 房主昵称 / 人数 / 画质 / 局域网地址与端口，不含设备型号等其他信息 |
| 共享 | 浏览器没有共享入口；服务端对浏览器成员的共享申请返回 `UNSUPPORTED` |
| CORS | API 应答 `Access-Control-Allow-Origin: *`，用于门户之间的直连；任何网页都能读取同一浏览器可达的门户 API |

**已知限制**：门户是明文 HTTP，同一局域网可被嗅探；这与 App 内控制通道、
媒体流明文是同一个问题（`docs/KNOWN_ISSUES.md` K-SEC-1 / K-SEC-2）。
门户**默认开启**，且 CORS 对任意来源开放：同一台电脑上的任意网页都能读取
局域网门户的房间列表，或尝试加入没有密码的房间。门户节点公告也没有密码学
身份，浏览器无法区分真实节点与局域网内的伪造节点；加入密码房时密码会发给
页面选中的门户。**不要在不可信公共 Wi-Fi 上保持门户开启**，可在设置页关闭
「允许浏览器观看」。

## 7. 当前限制（诚实清单）

| # | 限制 | 原因 / 现状 | 计划 |
|---|---|---|---|
| B1 | 浏览器音频依赖系统声音采集 | 共享者未开「共享系统声音」、源 App 禁止被采集（如 DRM 播放器）或设备无 AAC 编码器时，`<video>` 只有画面；会话 JSON 的 `audio.status` 会说明原因 | 已按会话降级为纯视频，不阻断画面 |
| B2 | 浏览器需要 H.264 | MSE 基本不支持 H.265 | 门户开启且编码为「自动」时共享优先用 H.264；房间出现浏览器观众而当前为 H.265 时，共享者尝试热切换编码器 |
| B3 | 延迟**未实测** | 只验证了能播、有声音与时间前进，没有测首帧 / 持续延迟 | DevTools 测 `buffered` 与首帧时间 |
| B4 | 浏览器兼容矩阵未测 | 只在 PC Edge（Chromium）验证 | 补 Safari / Firefox / 移动浏览器 |
| B5 | 多个**真实** App 节点未联调 | 已用 PC 伪造第二个 `LCVD` 广播验证「一个门户列出多个节点的房间」；新增门户公告 / 选主的 JVM loopback 测试；仍没有两台真机同时开房间 | 双真机 + 浏览器 |
| B10 | 多节点选主与故障切换未真机验证 | 选主、BYE 摘除与 QUERY 补发有 JVM 单测；单节点模拟器上验证了自动成为主节点，但没有第二台真机验证接管 | 双真机开热门户、杀掉主节点观察接管 |
| B6 | 浏览器域名依赖客户端解析能力 | macOS / iOS / Linux 用 `locoview.local`（mDNS）；Windows 用 `locoview`（LLMNR，企业网组策略禁用时回退 IP）；**Android 浏览器两者都不支持**，只能用 IP；见 §2 | 通讯录/收藏 IP，或路由器本地 DNS |
| B7 | 真机热点下的接口识别未实测 | 已修复代码路径（热点接口不再回退到 127.0.0.1），但测试机当时连的是 Wi-Fi | 开热点复测设置页地址 |
| B8 | release 关闭了 R8 优化 | 优化版在关闭浏览器页面时会在 `locoview-portal` 线程原生崩溃（SIGSEGV）；`-dontoptimize` 后连续 3 次稳定 | 定位具体优化规则后再恢复，当前优先稳定性 |
| B9 | 长时间播放未测 | 未跑 >30 分钟 | 内存与缓冲观察 |

## 8. 已验证的范围（2026-12-01 / 2026-12-03）

**真机画面链路（OnePlus GM1911，Android 16 / API 36，Wi-Fi `192.168.31.60`；合流前的版本）**

1. 设置页显示 `http://192.168.31.60:45763/`，不再显示 `127.0.0.1`；
2. 房间内开始整屏共享（强制 H.264，1920×1080）；
3. PC（`192.168.31.129`）上的 Microsoft Edge（headless + CDP）打开门户：
   - `/api/rooms` 返回手机房间；
   - 点击「加入观看」后，App 成员列表出现浏览器观众；
   - `<video>`：`readyState=4`、`videoWidth/Height=1920×1080`、
     `currentTime` 持续前进、`error=null`；
   - `/stream/init.mp4` 649 字节，含 `avcC`；`/stream/live.mp4` 6 秒约 2.37MB；
   - 页面内改头像 + 昵称「电脑观众」并保存，App 侧同步；
   - 发送中文留言「你好，来自浏览器」，App 侧收到；
   - `requestFullscreen` 与 `requestPictureInPicture` 接口存在；
   - 关闭页面触发 `pagehide → /api/leave`，会话与媒体订阅被回收。
4. **多节点房间列表**：PC 侧运行一个伪造的 `LCVD` 广播（房间 `FAKE01`，
   地址 `192.168.31.129`）。门户 `/api/rooms` 同时列出手机房间和
   「PC 模拟房间」，证明列表来自全网发现而非本机。
5. **稳定性**：关闭页面场景连续 3 次，进程存活、无 `Fatal signal`。
   优化版 release 在同一场景下可复现 SIGSEGV；debug 与非优化 release 均稳定。
   根因尚未定位，当前以 `-dontoptimize` 规避。

**音视频合流（模拟器 + PC Edge，2026-12-01）**

测试时真机 `192.168.31.60` 离线，于是改用 Android 模拟器
（`sdk_gphone64_x86_64`，Android 16）+ `adb forward` + PC Edge headless：

1. 门户 `/api/session` 返回
   `video.mime = video/mp4; codecs="avc1.42c02a,mp4a.40.2"`，`sharing.hasAudio=true`；
2. 页面只调用一次 `addSourceBuffer`，`before=[] after=1`，没有第二个 SourceBuffer；
3. `<video>`：`readyState=4`、1920×1080、`currentTime` 前进、
   `webkitAudioDecodedByteCount=141075`、`muted=false`；
4. 服务端音频：`pcmFrames≈200`、`segments≈200`、`droppedOld=0`、
   `streams=1`，说明 AAC 帧确实进入了合流段；
5. 页面内没有 `<audio>` 元素。

**修复版本复测（模拟器 + PC Edge，2026-12-01，帧排序 / 延迟修复之后）**

同一套流程重跑：门户列出房间 → 浏览器加入 → `addSourceBuffer` 只调用一次
（`before=[] after=1`）→ `<video>` 1920×1080、`muted=false`、无 `<audio>` 元素；
`/api/session` 的 `audio.streams=1`、`droppedOld=0`；
播放 9 秒内 `currentTime` 2.06 → 10.1、`webkitAudioDecodedByteCount` 8,709 →
59,565，声音与画面同时前进。结束快照 `readyState=2` 是因为共享内容是模拟器上
的静止画面、播放头贴着直播边缘等下一段，不是卡死；`readyState=4` 出现在起播时。
`webkitDecodedFrameCount` 全程只有个位数，与静止画面下编码器只发少量帧一致，
不能据此判断真机上的解码表现。

**去中心化门户单节点（Android 14 模拟器，2026-12-03）**

1. 安装 debug 包后门户按默认偏好自动启动，日志
   `去中心化浏览器门户已启动 http://10.0.2.16:45763/`；
2. 选主稳定窗口结束后成为唯一主节点，日志 `当选局域网门户入口主节点`，
   随后发布 `http://locoview.local:45763/`；
3. 设置页显示「入口主节点 · 局域网共 1 台在线」与「统一局域网域名」，
   不再显示「Windows 地址」；
4. `adb forward` 后 `/api/rooms` 返回 `rooms`、`peers`（1 个节点）与
   `self.isLeader=true`；`OPTIONS /api/join` 返回 204 与 CORS 头；
   页面内嵌 JS 通过 `node --check` 语法检查；
5. 未在本轮用真实浏览器复跑「加入 → 出画面」，多节点接管也未实测。

**去中心化门户单节点 + 离线 Artplayer + Windows LLMNR（OnePlus GM1911 真机 + Windows 11 浏览器，2026-12-03）**

1. 一加真机（`192.168.31.56`，Android 16）启动后自动当选入口主节点，同时发布 mDNS `http://locoview.local:45763/` 与 LLMNR `http://locoview:45763/`；设置页清晰展示 IP、mDNS、LLMNR 与主节点状态；
2. Windows 11（`192.168.31.129`）直接解析 `locoview`（LLMNR）与 `locoview.local`（mDNS）均指向 `192.168.31.56`；浏览器直接访问 `http://locoview:45763/`（未回退 IP）HTTP 200 打开门户并发现一加房间「今晚放映室」；
3. 真机开始 1080P 整屏共享后，浏览器加入房间：真机日志确认 `浏览器音视频合流就绪 video/mp4; codecs="avc1.42800a,mp4a.40.2" audio=true`（真机端首次验证音视频合流），浏览器内 **Artplayer v5.4.0** 无遮罩卡住、直接渲染实时真机画面；
4. 确认播放器下方已无外置缩放/裁剪栏，所有控制（`实时` 追帧、弹幕开关、裁剪 `适应/填充/拉伸`、缩放 `100%–200%`、设置齿轮滑块、画中画、网页全屏、系统全屏）全部位于播放器内部且联动同步；发送中文留言与弹幕正常、退出房间干净回收会话、0 控制台报错、0 崩溃。

**尚未验证（不得当作已完成）**

- 真机合流播放的长时间听感、端到端音画偏差与持续延迟；
- 两台真实 Android 手机同时开房间、一个浏览器门户列出并加入双方；
- 两台真机同时开门户时的选主、主节点下线接管与直连切换；
- 首帧延迟、持续延迟、丢包下的表现；
- 真机开热点（AP）时的地址与跨设备访问；
- Safari / Firefox / 移动浏览器；
- 长时间（>30 分钟）播放。

## 9. 安装包体积

release 开启 R8 裁剪（`isMinifyEnabled` + `isShrinkResources`）：

| 构建 | 体积 |
|---|---|
| 关闭 R8（旧） | 约 52.6MB |
| R8 优化版 | 4,565,638 字节（约 4.4MB） |
| R8 裁剪 + `-dontoptimize`（alpha.10） | 7,240,475 字节（约 6.9MB） |
| R8 裁剪 + `-dontoptimize`（alpha.11，当前发布） | 7,360,295 字节（约 7.0MB） |

当前版本为规避 B8 的原生崩溃关闭了优化，但仍保留裁剪与资源压缩；
体积约为旧包的 1/7。签名证书 SHA-256 指纹不变。
