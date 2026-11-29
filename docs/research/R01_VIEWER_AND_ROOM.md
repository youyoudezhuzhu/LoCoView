# R01 · 房间 / 身份 / 聊天弹幕 / 屏幕共享 / 同步 / 断线重连

> 调研对象：ZViewer（浏览器 + Go 服务端）与 SyncWatch（Node 单体 + Android 壳）
> 方法：**只读源码**（未修改参考仓库、未跑构建），逐条对照 `file:line` 或函数名。
> 参考仓库位置与版本（与任务书一致，读 `git log -1` 核对过）：

| 代号 | 路径 | commit | 提交日期 |
|---|---|---|---|
| `Z:` | `../locoview-work/ZViewer/` | `35f312cc102fa4e4812523129ec943c85f96943d` | 2026-11-29 |
| `S:` | `../locoview-work/SyncWatch/` | `fc6409ab47994581b9051a79d13101de2b9edd20` | 2026-09-22 |

可信度标注：

- **【源码实证】** —— 直接读到的代码事实（含注释中作者自述的设计动因，凡引用必标 `file:line`）。
- **【文档】** —— 来自仓库内 README / MIGRATION / NOTICE 等文档。
- **【推断】** —— 我基于代码推出来的结论，未在运行中验证。
- **待验证** —— 代码没读到 / 读了不足以判断，不编。

---

## 1. 仓库结构、语言框架、许可证

### 1.1 ZViewer

| 维度 | 事实 | 证据 |
|---|---|---|
| 架构 | 浏览器前端 + Go 单体服务端 + SQLite，**中心服务器**模型 | 【源码实证】`Z:backend-go/cmd/zviewer-server`、`Z:backend-go/internal/store` |
| 前端 | React + TypeScript + Vite，`socket.io-client` 4.8.x | 【源码实证】`Z:frontend/src/hooks/useSocket.ts:1-36` |
| 后端 | Go，自研 Socket.IO v4 协议层（不引第三方） | 【源码实证】`Z:backend-go/internal/sio/packet.go:1-60` |
| 演进 | 原先 Node/Express 实现，已 100% 迁到 Go，**65 个上行实时事件、16 张表** | 【文档】`Z:backend-go/MIGRATION.md` 一、总体进度表 |
| 关键模块 | `modules/{room,sync-playback,playback-memory,screen-sharing,piik-signal,danmaku,subtitles}` | 【源码实证】目录清单 |
| 后端关键包 | `internal/{room,sio,realtime,share,store}`；`room` 包 60 个 .go、约 1.6 万行 | 【源码实证】`Z:backend-go/internal/room/` |
| 许可证 | **MIT**，`Copyright (c) 2025 Zero-wyc` | 【源码实证】`Z:LICENSE:1-3` |

第三方义务（**不 copyleft，但有例外**）：`Z:THIRD-PARTY-NOTICES.md` 声明主许可 MIT，唯一带 copyleft 义务的是字幕链路的 **FriBiDi LGPL-2.1-or-later**，以独立 wasm 资源分发（同文件「LGPL 义务如何履行」一节）。**只要不搬字幕渲染那套 wasm，就没有 LGPL 牵连**。

### 1.2 SyncWatch

| 维度 | 事实 | 证据 |
|---|---|---|
| 架构 | Node/Express + Socket.IO 单体，`server/index.js` **15731 行**一个文件 | 【源码实证】`S:server/index.js` |
| Android | 不是原生播放器：`WebView` 壳 + `nodejs-mobile` 原生运行时，**在手机上跑同一套 Node 服务** | 【源码实证】`S:mobile/app/src/main/java/com/xuan/syncwatch/MobileServerService.java:106`（`nativeStartNode`）、`S:mobile/app/src/main/cpp/native-node.cpp`、`S:mobile/app/src/main/java/com/xuan/syncwatch/MainActivity.java:267-303` |
| Kotlin/Java 量 | 仅 3 个 .java 文件（MainActivity 2367 / MobileServerService 1056 / ScreenCaptureService 743 行） | 【源码实证】`find mobile -name "*.java"` |
| 前端 | 原生 JS，`public/js/app.js` 17479 行 | 【源码实证】 |
| 许可证 | **Apache-2.0**，`Copyright 2026 xuan`，带 NOTICE | 【源码实证】`S:LICENSE:1-3`、`S:NOTICE:1-5` |

**结论（对我们的意义）**【推断】：SyncWatch 的"Android 方案"是把桌面 Node 服务塞进 WebView 壳，与 LoCoView「Kotlin + Compose + MediaCodec 原生」路线完全相反 —— **它的 Android 部分不可照抄，可抄的只有协议字段与恢复策略**。相反 ZViewer 的**服务端事件表与状态机几乎可以整表翻译成 Kotlin**。

---

## 2. ZViewer 房间协议清单

### 2.1 规模与注册方式

- 上行事件 **78 个**（`grep 'sc.On("' backend-go/internal/room/*.go` 去重计数），全部在 `AttachSocket` 里一次性挂载。
- **注册顺序有语义**：`Z:backend-go/internal/room/handlers.go:160-189` 显式声明「同一事件被多模块认领时以先注册者为准，所以这里不能随意调换」。这是【源码实证】的坑，我们的 `room/server` 也应集中注册、禁止各模块自行注册。

### 2.2 房间生命周期与身份（本调研重点，全部列出）

| 事件 | 方向 | 载荷字段 | 触发时机 / 语义 | 证据 |
|---|---|---|---|---|
| `create-room` | C→S（ack） | `{name?,password?,maxViewers?,requireApproval?,mode?}` | 建房；先退出旧房间再建（否则同 socket 双房间收两路 movie-list） | `handlers.go:194-206,208-340` |
| `host-leave` | C→S（ack） | 无 | 房主主动离开但**不关房**，进 10 分钟宽限 | `handlers.go:342-381`、`state.go:21` |
| `close-room` | C→S（ack） | 无 | 房主关房（软关闭 status=closed） | `handlers.go:383-407` |
| `admin-close-room` | C→S（ack） | `{roomId}` | 管理员关房，`role` 必须 admin/root | `handlers.go:413-445` |
| `register-host` | C→S（ack） | `{roomId}` | 房主刷新/重连恢复 sharer 会话 | `handlers.go:449-523` |
| `request-join` | C→S（ack） | `{roomId,password,name}` | 观众进房；**owner 会被自动升格为房主** | `handlers.go:527-682` |
| `join-approved` | S→C | `{roomId,mode,shareMethod,name}` | 准入成功（免审批/白名单/审批通过共用） | `handlers.go:704-712` |
| `join-request` | S→C（仅房主） | `{viewerSocketId}` | 需审批房间里房主收到申请 | `handlers.go:674-677` |
| `join-rejected` | S→C | `{roomId}` | 房主拒绝 | `viewer_handlers.go:178` |
| `viewer-joined` | S→房间 | `{viewerSocketId,userId?,guestId?,username,role}` | 有人进房；给新人补发已在线的其他人 | `handlers.go:733-750,762-784` |
| `viewer-left` | S→房间 | `{viewerSocketId}` | 断线/被踢；**字段名统一成 viewerSocketId** | `handlers.go:907-911` |
| `room-members` | S→C | `{roomId,viewers[],moderators[],mutedViewerIds[]}` | 全量成员快照，修复漏事件 | `members.go:19-73` |
| `room-closed` | S→房间 | `{roomId}` | 关房；客户端收到立刻停媒体再退房 | `state.go:580-582` |
| `room-mode-changed` | S→房间 | `{mode}` | `screen-share`/`watch-together`/`listen-together` 切换 | `Z:backend-go/internal/room/settings_handlers.go:142` |
| `host-disconnected` | S→房间 | `{roomId}` | 房主 socket 断开（房间还在，进宽限） | `state.go:491-502` |
| `sharer-ready` | S→房间（`to()`，不含自己） | `{roomId}` | 房主回来了；**发给别人不发自己**，否则监听器重复触发 | `handlers.go:507-509`、`webrtc_handlers.go:51` |
| `host-transferred` | S→房间 | `{newHostSocketId,oldHostSocketId,newOwnerUserId}` | 房主转让（事务内换 role + 换 owner） | `viewer_handlers.go:411-419,436-506` |

### 2.3 播放同步事件（第 6 节详解参数）

| 事件 | 方向 | 载荷 | 证据 |
|---|---|---|---|
| `watch-together-state` | C(房主)→S→房间（`to()`） | `{roomId,state,diff,seq,clientTs}` | `playback_handlers.go:42-54,74-112` |
| `watch-together-control` | C(房主)→S→房间（`to()`） | `{roomId,action,value?,clientTs}`，action ∈ play/pause/seek/rate | `playback_handlers.go:162-201` |
| `watch-together-request-state` | C(观众)→S（ack 直返） | 请求 `{roomId}`；ack `{state,serverTs,hostOnline}` 或 `{success:true,data:null}` | `playback_handlers.go:120-158`、`handlers.go:119-130` |
| `watch-together-check-status` | C(观众)→S（ack） | `{roomId,currentTime,isPlaying,playbackRate,clientTs}` → `{needsSync,state?,serverTs}` | `playback_handlers.go:280-327` |
| `host-heartbeat` | C(房主)→S→房间（`to()`） | `{roomId,currentTime,isPlaying,playbackRate,suppressed?,clientTs}` | `playback_handlers.go:331-390` |
| `sync-heartbeat` | S→房间 | `{source:'host'\|'server',...}` | 统一协议，见 §6 |
| `server-heartbeat` | S→房间 | `{roomId,state,hostOnline}` | `broadcaster.go:30-34,147-151` |
| `host-disconnected` | S→房间 | `{roomId}` | `state.go:498` |

### 2.4 观众申请 / 房主审批（三类同构）

| 事件 | 方向 | 载荷 | 证据 |
|---|---|---|---|
| `seek-request` / `pause-request` / `play-request` | C(观众)→S→房主 | `{roomId,clientTs}`（seek 多 `time`）→ 转发时**补上** `{viewerSocketId,viewerUsername,time?}` | `sync_handlers.go:39-58,183-235` |
| `seek-response` / `pause-response` / `play-response` | C(房主)→S→指定观众 | `{roomId,viewerSocketId,accept,time?}` | `sync_handlers.go:237-286` |

设计要点【源码实证】：房主同意时**房主端自己已经 seek/pause/play 并广播了 control**，服务端「只转发结果，不再动播放状态」（`sync_handlers.go:255-256` 注释）——避免服务端与房主双写。

### 2.5 广播语义三态（**这条必须抄**）

| 服务端方法 | 等价 Node 语义 | 发送者自己收吗 | 典型用途 |
|---|---|---|---|
| `EmitRoom` | `io.to(room).emit()` | **收** | 评论/弹幕/成员变化（自己也要上屏） |
| `EmitRoomExcept` | `socket.to(room).emit()` | **不收** | 播放状态/控制指令（自己已本地应用，回环会抖） |
| `EmitTo` | `io.to(socketId).emit()` | 定向 | join-approved、审批回应、踢人通知 |

证据：`Z:backend-go/internal/realtime/siohub.go:29-52`（含注释「用 EmitRoom 会让发起端收到自己刚发的状态，前端做乐观更新时来回抖」）。还有两个无参变体 `EmitRoomNoArgs` / `EmitRoomExceptNoArgs`（`siohub.go:90-105`），因为 `payload=nil` 会编成 `[null]` 而不是「无参数」——**JS 里 null 与 undefined 不同语义，Kotlin 侧用可空参数即可，但协议上要留"无 body"这种形态**。

### 2.6 下行事件全景（`grep -o 'Emit...("event"'`，去重 46 个）

`cli-agents, cli-error, cli-registered, clear-annotations, current-movie, host-disconnected, host-transferred, join-approved, join-rejected, join-request, live2d-*, moderators-changed, movie-list, music:*, p2p-mode-change, preview-source, room-closed, room-members, room-mode-changed, room-name-updated, room-settings-updated, server-heartbeat, share-method-changed, sharer-ready, stream-status, subtitle-settings, subtitle-tracks, subtitle-update, sync-heartbeat, viewer-joined, viewer-kicked, viewer-left, viewer-muted, viewer-renamed, watch-together-request-state`

对 LoCoView 需要的**只有 12 个**：`join-approved / join-rejected / viewer-joined / viewer-left / room-members / room-closed / sharer-ready / watch-together-state / watch-together-control / sync-heartbeat / seek|pause|play-response / new-comment|danmaku`。

### 2.7 统一应答信封（**必须抄**）

```go
type AckResponse struct {           // Z:backend-go/internal/room/handlers.go:87-92
    Success bool   `json:"success"`
    Message string `json:"message,omitempty"`
    Code    string `json:"code,omitempty"`
    Data    any    `json:"data,omitempty"`
}
```

三个细节值得抄：

1. **`Data` 用 omitempty，`data:null` 与「键缺失」是两件事**，`watch-together-request-state` 必须带显式 `data:null` 表示「房间暂无播放状态」，为此专门开了旁路函数 `ackRaw`（`handlers.go:119-130`）。
2. **`Code` 承载需要客户端分支的错误**，目前只用于 `ALREADY_IN_ROOM`（`handlers.go:115-117`）。Kotlin 侧用 enum 比字符串更安全，但**值要和文案解耦**——文案是给人看的，`code` 是给逻辑看的。
3. **所有 handler 带 10s 超时上下文** `handlerCtx()`（`handlers.go:25-31`），注释理由：「handler 在传输读协程里同步执行，一个卡住的数据库查询会连带卡掉同一连接的心跳」。

---

## 3. 身份与权限模型

### 3.1 身份生成与持久化

| 环节 | ZViewer 做法 | 证据 |
|---|---|---|
| 登录 | 账号 + bcrypt 密码；或游客 `/api/auth/guest` | 【源码实证】`Z:backend-go/internal/auth/tokens.go:100-110` |
| 令牌 | JWT access（1h）/ refresh（7d）；游客 `userId=0`、`role=guest`、带 `guestId`（UUIDv4） | 【源码实证】`tokens.go:44,90-110` |
| 落位 | 握手时写进 `socket.data`：`{userId,role,username,guestId,isCliAgent}` | 【源码实证】`Z:backend-go/internal/api/sio.go:34-35`、`handlers.go:35-79` |
| 防伪造核心 | **业务事件从不读 payload 里的身份**，一律从 `socket.data` / session 表反查 | 【源码实证】`permission.go:40-52`（`IsRoomHost` 查 session 表）、`handlers.go:57-79` |
| 房间内昵称 | 只挂 `socket.data.displayName`，**不落库**，1~20 字符，换行剥掉 | 【源码实证】`Z:backend-go/internal/room/name_handlers.go:16-37` |

**权限缓存**【源码实证】：`isRoomHost/isInRoom/isRoomModerator` 走 5s TTL 缓存（`state.go:627-681`，`permCacheTTL = 5 * time.Second`），**且 session 一变必须立刻失效**（`session.go:82,172`；`permission.go:301-307` 注释「必须同步失效：任命/撤销房管后如果还留着 5s 旧结果，新晋房管点不动管理按钮」）。缓存在 `AppendSocket`/`EndSession`/`transferHost` 各处主动 `invalidate`。

### 3.2 房主 / 共享者 / 观众如何区分

| 角色 | 判定式 | 证据 |
|---|---|---|
| 房主（sharer） | session 表里 `roomId+socketId+role=sharer+endedAt IS NULL` | `permission.go:40-52` |
| 观众（viewer） | 房间内任意活跃 session | `permission.go:60-75` |
| 房管（moderator） | `room.moderators` 是 userId 数组；**房主不在名单里**（混进去会让前端多画一个徽标） | `permission.go:162-188`、`viewer_handlers.go:21` |
| 游客房管 | `userId` 恒为 0，只能按 `socketId` 记在内存，**断线即失效、重启即清空** | 【源码实证】`Z:backend-go/internal/room/moderator_guest.go:1-10` |
| 房间创建权限 | `CanCreateRoom(role, settings)`：guest 永禁；root/admin 永允；user 看 `roomCreationMode`；**读不到设置时 fail-closed 按 admin-only** | 【源码实证】`permission.go:19-37` |

**最关键的一个设计**（`handlers.go:586-613`）：`request-join` 里先判 `isOwner := room.OwnerUserID == userID`（owner 为 null 时按 `isOrphan` 兜底），命中就**直接 `RegisterHost` 并回 `isHost:true`**，前端据此 `sessionStorage` 标记 + 刷新页面重进房主页。注释写得很直白：「房主刷新页面后 sessionStorage 标记丢失，会走观众流程；这里按 owner 直接恢复成房主，**否则房主刷新一次就变观众、房间里没人能控播**」。

### 3.3 权限矩阵（可整表翻译）

`CanViewerPerform` 的短路顺序被显式声明「不要重排」（`permission.go:202-241`）：

1. 房主 → 全允许（房主是房间唯一内容源）
2. root → 全允许
3. 房管 / admin / user → 查 `roomPermissionMatrix[action][field]`
4. guest → 拒绝

矩阵缺省值不对称（`permission.go:244-266`）：**房管/admin 缺省允许，user 缺省拒绝**（必须显式为 true）。防篡权另走 `CanModeratorActOn`（`permission.go:274-295`）：不能对 root / owner / 其他房管操作，游客之间一律放行。

### 3.4 房间密码与准入

| 机制 | 实现 | 证据 |
|---|---|---|
| 存密码 | `bcrypt.GenerateFromPassword(rawPassword, 10)`，cost 与 Node 版一致 | `handlers.go:280-289` |
| 校验 | `bcrypt.CompareHashAndPassword`；root 免密救场 | `handlers.go:615-621` |
| 下发 | `room-settings-updated` 下发的是**密文本身**，前端只用它判断「有没有密码」 | `Z:backend-go/internal/room/settings_handlers.go:237-249` |
| 人数上限 | 载荷校验 1~100；`AdmitViewer` 用**互斥锁串行**准入（并发下两个请求会双双通过） | `handlers.go:243-246`、`session.go:108-146` |
| 审批白名单 | `room.ApprovedViewers` 持久化 userId 数组，批准过的人刷新/切模式回来不必再被点一次 | `handlers.go:643,669-672`、`viewer_handlers.go:139-147` |
| 房主离线仍可进 | `RecentSharer(roomID, hostJoinGrace)`，`hostJoinGrace = 5 * time.Minute`（重连宽限 10 分钟的一半） | `handlers.go:20,651` |

---

## 4. 聊天 / 弹幕数据模型与可靠性

| 项 | ZViewer | SyncWatch | 证据 |
|---|---|---|---|
| 评论模型 | `{id,roomId,username,content,isDanmaku,createdAt}`，`createdAt` 复刻 JS `toISOString` | `{id,roomId,type,from,fromName,to,text,channel,color,timestamp}` | `Z:comment_handlers.go:29-36,439-448`；`S:server/index.js:5840-5856` |
| 消息 ID | 评论用 DB 自增主键；弹幕用 `<毫秒>-<6位base36>` | `crypto.randomUUID()` | `Z:comment_handlers.go:465-479`；`S:index.js:5848` |
| 去重 | 前端按 `id` 去重（`prev.some(c => c.id === comment.id)`） | 服务端 `id` 唯一，客户端补发时按 id 集合 | `Z:frontend/src/components/CommentPanel.tsx:184-192`；`S:public/js/app.js:10809-10826` |
| 自己回显 | 服务端 `io.to(roomId)` **含发送者**；前端用「同文 + 10s TTL」吞掉自己那条 | 服务端 `emitMessage` 单播/广播分离 | `Z:comment_handlers.go:24-27`、`useDanmakuBridge.ts:18,152-163` |
| 落库失败 | **不影响上屏**：弹幕价值是「此刻看到」，存储是附带能力 | 先写文件再广播（200ms 合批 append） | `Z:comment_handlers.go:316-331`；`S:index.js:5808-5827` |
| 限流 | **房间 socket 事件没有通用限流**（只有 REST 密码接口 3/min） | 固定窗口 `socketRateLimited`：chat 30/10s、danmaku 20/10s、信令 240/60s | `Z:backend-go/internal/api/server.go:152`；`S:index.js:3807-3812` |
| 重连补发 | `comment-history` 失败重试 5 次 × 800ms（没有游标） | `synchronizeMissedChat` 分页 300 条直到命中已知 id，最多 10 页 | `CommentPanel.tsx:196-215`；`S:public/js/app.js:10807-10828` |

**评价**【推断】：

- ZViewer 的「评论用 DB id、弹幕用时间戳-base36」**双 ID 体系**在局域网场景没必要 —— LoCoView 无 DB，建议统一 `(senderId, seq)` 复合主键，`seq` 由发送端单调递增，重连后按 `(seq)` 补齐即可，不需要 UUID。
- ZViewer 的**「落库失败不影响上屏」是正确的解耦方向**：我们的 `room/chat` 也应该是「先广播 → 再尽力持久化（可选 DataStore）」，而不是先落盘再广播。
- SyncWatch 的 `synchronizeMissedChat`（按 id 重叠分页）比 ZViewer 的「固定重试 5 次」可靠得多，**这是断线补发的正确形态**，但需要「服务端保留最近 N 条」这一前提。
- **限流必须自己加**：ZViewer 的房间事件层空白，是因为它靠"中心服务器 + 账号体系"兜底；LoCoView 无账号，一个恶意客户端就能打满房主手机的 socket 线程。

---

## 5. 屏幕共享与媒体传输架构

### 5.1 ZViewer：WebRTC + Piik 信令，socket.io 已完全退出信令

| 事实 | 证据 |
|---|---|
| 「屏幕共享的信令已经全部走 Piik 的 `/signal`，socket.io 这边不再承担任何共享信令」 | 【源码实证】`Z:backend-go/internal/room/webrtc_handlers.go:9-16` |
| socket 只留 `sharer-ready` 这条「房间级通知」（房主重连后广播一句） | `webrtc_handlers.go:19-52` |
| 信令协议 `piik-v24`，消息族 `signal`/`route-update`/`authenticated`，字段含 `iceConfig`、`peerOnly`、`topologyOptimization` | 【源码实证】`Z:frontend/src/modules/piik-signal/protocol.ts:11-120` |
| 拓扑：`direct`（观众↔观众直连）与 `sfu`（服务端中转）两种 transport，服务端 `internal/share/{forwarding,sfu}` 转发 RTP | 【源码实证】`protocol.ts:80-120`、`Z:backend-go/internal/share/forwarding/*.go` |
| 采集档位：只控**分辨率与帧率**，**刻意不设视频码率上限**（交给浏览器拥塞控制） | 【源码实证】`Z:frontend/src/modules/screen-sharing/core/quality.ts:1-40` |
| 编码器**每边一条**（每个观众一条 PC），不共享编码结果；服务端 SFU 只转发不编码 | 【推断】基于 `share/forwarding` 只出现 `forwarding/rtp` 而无转码代码 |

### 5.2 SyncWatch：WebRTC 优先 + **JPEG 帧中继兜底**

| 事实 | 证据 |
|---|---|
| 共享开始即广播 `screen-share-webrtc-request` 让观众建 P2P | 【源码实证】`S:server/index.js:12926-12928` |
| 兜底通道：`screen-share-frame`，载荷是 **base64 JPEG**，单帧上限 `1500 * 1024` 字节 | 【源码实证】`index.js:230,4803-4822` |
| 背压：每观众单帧 in-flight，新帧覆盖待发帧（`delivery.pending = packet`），带 ack 超时 | 【源码实证】`index.js:4700-4745` |
| 帧率闸：共享端最小帧间隔 **70ms**（≈14fps 上限），超出直接丢帧 | 【源码实证】`index.js:12940` |
| 采集实现：`MediaProjection` + `VirtualDisplay` + `ImageReader(RGBA_8888)` + `Bitmap.compress(JPEG)`，**纯软件编码，无 MediaCodec** | 【源码实证】`S:mobile/.../ScreenCaptureService.java:350-460` |
| 自适应：按上一帧「编码耗时 + 字节数」动态调 `adaptiveFrameIntervalMs` | 【源码实证】`ScreenCaptureService.java:439-445` |
| 音频：裸 PCM 帧 `screen-share-audio`（`f32`/`s16`、8k~96kHz、1~2 声道、单帧 ≤256KB），服务端透传 | 【源码实证】`index.js:13048-13065,231` |
| 观众可切换 transport（`screen-share-transport-state`，`webrtc`/`fallback`） | 【源码实证】`index.js:12960-12971` |

**对 LoCoView 的结论**【推断】：两条路都不能照搬。ZViewer 是「浏览器 WebRTC + 服务器转发」，SyncWatch 是「JPEG 帧中继 / 无硬编」。LoCoView 是 **MediaCodec 硬编 + 自建 Socket 直连 + 屏幕共享唯一媒体源**，媒体层应由 R02/R03 决定；**能抄的是两件事**：①「主通道 + 兜底通道 + 可按端切换」的三态（`transport-state` 事件形态）；②「单帧 in-flight + 新帧覆盖」的背压模型（`queueScreenFrameForSocket`），这在 TCP 上比 FIFO 队列稳得多。

---

## 6. 同步播放实现要点（**任务书前提已核实，并发现一处需修正**）

### 6.1 参数总表

| 参数 | 值 | 出处 | 作用 |
|---|---|---|---|
| 房主 `state` 广播节流 | **500ms** | `Z:frontend/src/modules/sync-playback/constants.ts:79` | 仅离散事件后的兜底 |
| 房主广播的 `currentTime` 死区 | **2s** | `constants.ts:136`、`services/state-merge.ts:200-202` | `isStateEqual` 里 `|a-b| > 2` 才算不等价 |
| 房主心跳 `host-heartbeat` | **5s** ⚠️ | `constants.ts:110`、`hooks/useHostHeartbeat.ts:79` | v3 从 2s **提升**到 5s |
| 服务器心跳 `sync-heartbeat(source=server)` | **2s** | `Z:backend-go/internal/room/broadcaster.go:16` | 观众进度的**唯一权威来源** |
| 观众跟随死区（自适应） | **3s** | `constants.ts:90`、`seek-strategy.ts:62-64`：`max(3, rate*0.5)` | `diff ≤ 3s` 什么都不做 |
| 软同步带 | **3s < diff ≤ 6s** | `seek-strategy.ts:15-49` | 倍速 `+0.1`，封顶 2.0，渐进追赶 |
| 硬 seek | **diff > 6s** | `seek-strategy.ts:15`、`useServerHeartbeat.ts:283-320` | 直接跳转 |
| 观众自检 `check-status` | **10s / 容差 10s** | `constants.ts:126`、`Z:transport_delay.go:61-102` | 心跳丢失时的自愈通道 |
| 传输延迟补偿 | **clamp 0 ~ 1.5s × rate，仅播放中** | `transport_delay.go:17-59` | 把「客户端发出时刻」锚到服务器时间轴 |
| 落盘节流 | `state` **2s** / `heartbeat` **10s** | `Z:playback_write.go:17-23` | 内存永远最新，DB 只做持久化 |
| seek 防抖 / play-pause 防抖 | **300ms / 100ms** | `constants.ts:96,99` | 拖进度条只发最后一次 |
| 卡死看门狗 | 15s 零推进 → 重载视频，30s 冷却 | `useServerHeartbeat.ts:232-256` | 防 2s 心跳反复硬 seek 无限转圈 |
| 心跳超时（前端常量） | 15s | `constants.ts:118` | 实际已改由 `hostOnline` 字段驱动 |
| 陈旧播放状态清理 | 10min + 30s 巡检 | `Z:playback.go:255`、`broadcaster.go:18` | 房主长期不回来 |
| SyncWatch 同步死区 | 播放中 **1.25s**，暂停 **0.12s** | `S:public/js/app.js:8925-8938` | 越小越频繁，靠 1800ms seek 冷却压 |
| SyncWatch 平滑追赶 | 倍速乘 `[0.94, 1.06]`，系数 `1 + drift*0.07` | `S:public/js/app.js:8936` | 连续可调，非固定 +0.1 |

### 6.2 核实结论

- ✅ **「3s 死区」成立**：`SEEK_FOLLOW_THRESHOLD = 3`，并在 `getAdaptiveSeekThreshold` 里按倍速放大（`max(3, rate*0.5)`，注释说 6x 以上才超过基准）。
- ✅ **「2s 服务端心跳」成立**：`serverHeartbeatInterval = 2 * time.Second`，且注释明确「**不按房主在线跳过** —— 服务器心跳是观众进度的唯一权威来源，房主在线时也要发，否则房主端与服务器端会有两条不同的进度在观众那里打架」（`broadcaster.go:130-137`）。
- ⚠️ **需修正**：任务书说的「2s 房主心跳」是**旧版本**。`constants.ts:101-110` 写明 v3 已从 2s 提升到 **5s**（理由是降网络压力与观众端卡顿），观众端改用「离散事件给亚秒响应 + 5s 心跳做周期校正 + 2s 服务器心跳做进度权威」三段式。**引用时要写 5s，别写 2s。**
- 【源码实证】服务器侧外推公式：`current = currentTime + (now-updatedAt)/1000 * rate * (isPlaying?1:0)`，超时长钉在 `duration` 且置 `isPlaying=false`（`Z:playback.go:148-175`）。

### 6.3 四档退化策略（可直接翻译成 Kotlin sealed class）

| 档 | 触发条件 | 动作 | 证据 |
|---|---|---|---|
| 0 忽略 | `diff ≤ 自适应阈值(3s)` | 什么都不做，让视频自然播 | `useServerHeartbeat.ts:275-282` |
| 1 软同步 | `3s < diff ≤ 6s` 且播放中 | `playbackRate = base + 0.1`（≤2.0），收敛后恢复基准 | `seek-strategy.ts:32-49`、`useServerHeartbeat.ts:283-294` |
| 2 硬 seek | `diff > 6s` | `executeSeek`（含缓冲检测、并发锁、失败重载） | `useServerHeartbeat.ts:295-320`、`services/seek-service.ts:85-217` |
| 3 重建 | 15s 零推进 / MSE 不可恢复错误 | `reloadVideo` 重建引擎，30s 冷却 | `useServerHeartbeat.ts:239-252`、`seek-service.ts:137-146` |

### 6.4 两个必须知道的坑

1. **`suppressEventsRef` 从 bool 改成计数式**（`Z:frontend/src/modules/sync-playback/suppression.ts:1-78`）：两条异步流程重叠时，先完成者会把抑制提前释放，导致中间态泄漏。修法是「写入 true = +1，false = -1」+ **5 分钟租约安全阀**（超时自动过期）。注释记的症状是「心跳校正/事件处理被永久拦截，观众不再跟随房主」。
2. **`restoreStateSnapshot` 要"先清空再覆盖"**（`state-merge.ts:18-41`）：因为 `diff` 无法表达"被清空的字段"（JS 的 `undefined` 在 JSON 里整键消失），换源时旧 `audioUrl` 会残留导致走错引擎。Kotlin 侧用 `null` 显式表示"清空"即可，但**快照必须整体替换而非 merge** 这条不变。

---

## 7. 断线重连与状态恢复

### 7.1 服务端（ZViewer）

| 动作 | 实现 | 证据 |
|---|---|---|
| 断线回调 | **另起协程**处理（DB 往返会拖住收尾，连 close 帧都要等） | `handlers.go:860-866` |
| 房主断开 | 清 `hostSocketId` 但**保留播放状态**，服务器继续外推广播 | `handlers.go:896-905` |
| 广播离线 | `hostControlDisconnected` → `host-disconnected` + 起 10min 重连定时器 | `state.go:491-502`、`state.go:21` |
| 定时器到点 | `CloseAfterHostGrace`：房主回来了就跳过；`AutoDeleteInactiveRooms` 关闭时**保留房间不关** | `state.go:513-563` |
| 关房顺序 | 落库 `status=closed` → 广播 `room-closed` → 踢人（**顺序不能反**） | `state.go:565-616` |
| 重连成功 | `RegisterHost` 复用已有 sharer 会话（`UpdateReuse`），清重连定时器 | `session.go:36-106` |

### 7.2 客户端（ZViewer）

| 动作 | 实现 | 证据 |
|---|---|---|
| 传输重连 | socket.io 自带退避；ZViewer **没自定义** `reconnection*` 参数 | `Z:frontend/src/hooks/useSocket.ts:27-36` |
| 重进房间 | 监听 `connect` → 房主 `register-host`、观众 `request-join` 全流程重放 | `RoomPage.tsx:459-467`、`useJoinRoom.ts:265-278` |
| 跳号自愈 | `seq > lastSeq + 1` 即认定丢了中间广播 → `emit request-state` 拉全量 | `useViewerStateSync.ts:283-292`、`useHostBroadcast.ts:46-49` |
| 房主重连过渡 | `diff > 10s`：提示「即将同步」+ **延迟 2s 再 seek**（避免突兀）；`≤10s` 走软同步 | `useServerHeartbeat.ts:159-193` |
| 断线时 | `dispatchRoomMediaTeardown(false)` 只暂停媒体，**不丢房间状态** | `RoomPage.tsx:300-302` |
| 成员列表自愈 | `get-room-members` 快照 + 30s 轮询 + `visibilitychange` + `connect`/`join-approved` 触发 | `useViewerList.ts:53-149` |
| 阻断误判 | 服务器心跳里的 `hostOnline` **必须在校验早退之前**处理，否则「房主离线后才加入/刷新的观众」会错过 `host-disconnected`，表现为**无法暂停**（每 2s 被 `isPlaying=true` 拉回播放） | `useServerHeartbeat.ts:334-352` |

### 7.3 SyncWatch 的做法（对照）

| 动作 | 实现 | 证据 |
|---|---|---|
| 会话恢复 | `session-resume`（token 重放）+ `SESSION_ALREADY_ATTACHED` 单实例约束 | `S:server/index.js:10506-10534` |
| 客户端 | `connect` → `queueSessionResume`，失败 500ms 后重试，重连态 `location.reload()` 兜底 | `S:public/js/app.js:3417-3426,5384-5431` |
| 断线宽限 | `MEMBER_DISCONNECT_GRACE_MS = 10 * 1000`，期间标 `reconnecting` 而非移除 | `index.js:255,4855-4870` |
| 媒体恢复 | 5 档退避 `[500,1500,3500,7000,12000]`ms，判据「readyState<3 且 currentTime 不动 且 bufferedAhead 不涨」 | `S:public/js/media-network-recovery.js:7,44-52` |
| 网络质量 | 500ms 阈值，连续 3 次异常降级 / 连续 2 次正常恢复 | `S:public/js/network-quality-policy.js:8-46` |

### 7.4 坑清单（**这几条最容易在 Kotlin 重写时复现**）

1. **ALREADY_IN_ROOM 是"假冲突"**：刷新页面时旧 socket 在服务端的断开判定有延迟（polling 最长约 25s ping 超时），新连接会被拒。ZViewer 客户端用 **1.5s × 3 次重试**兜住（`RoomPage.tsx:398-410`、`useJoinRoom.ts:202-224`）；服务端也会「旧 socket 已断但 session 没清 → 收尾后放行」（`handlers.go:478-483`）。
2. **`sharer-ready` 必须用 `to()`**：房主自己也收会让 `viewer-events` 监听器重复触发（`handlers.go:507-509` 注释）。
3. **`hostOnline` 只能靠心跳携带**，不能只在 `host-disconnected` 事件里给 —— 后来的观众看不到历史事件。
4. **清理顺序不能反**：播放记忆先清，房间运行时状态才能据「还有没有播放记忆」判断该不该留（`broadcaster.go:187-197`）。
5. **陈旧 `hostSocketId` 与 session 是两件事**：`IsSharerOnline`（查 session 表）与 `IsHostOnline`（查连接存活）语义不同，清理必须用后者，否则后端重启后从 DB 恢复的 socketId 永远"在线"（`playback.go:233-251`）。

---

## 8. 可借鉴 / 不适合 LoCoView

> LoCoView 约束（来自任务书）：Android 原生（Kotlin + Compose + MD3，minSdk 29）、无 root/ADB/Shizuku/无障碍、**无中心服务器（房主手机即服务端）**、无公网、Socket 直连、**屏幕共享是唯一媒体源**、架构预留本地/网络/NAS 视频源。

### 8.1 可借鉴（具体到"哪个函数 → 我们哪个模块怎么写"）

| # | 参考实现（file:line / 函数） | LoCoView 落地模块 | 具体怎么写 |
|---|---|---|---|
| B1 | `AckResponse` 四字段信封（`Z:handlers.go:87-117`）+ `ackRaw` 旁路（`:119-130`） | `core/network` + `room/server` | 定义 `sealed class Reply<T>`：`Ok(data: T?)` / `Err(code: ErrCode, msg: String)`。**三种形态都要**：有 data、`data=null`（房间无播放态）、无 data。`ErrCode` 用 enum（`ALREADY_IN_ROOM`、`PASSWORD_WRONG`、`ROOM_FULL`、`HOST_OFFLINE`），UI 文案从 enum 映射，**不要**用字符串比较（`useJoinRoom.ts:197` 就是在比中文字符串 `'密码错误'`） |
| B2 | 广播三态 `EmitRoom/EmitRoomExcept/EmitTo`（`Z:internal/realtime/siohub.go:29-52`） | `room/server` 的 `RoomBroadcaster` | 定义 `enum class Scope { ALL, EXCEPT_SENDER, DIRECT(socketId) }`，**强制每个 send 调用点显式选 Scope**。聊天/弹幕用 `ALL`（自己也要上屏），`playState`/`control` 用 `EXCEPT_SENDER`（否则房主自己收到回环会抖），`joinApproved`/审批回应用 `DIRECT` |
| B3 | 房主 owner 自动升格（`Z:handlers.go:586-613`） | `room/membership` | LoCoView 房主=服务端，但仍需处理「App 被切后台/被系统杀 → 回来后重连」。做法：`joinRoom(roomCode)` 时若本机 `isHostDevice`（本地持久化的 hostToken 匹配），直接走 `becomeHost()` 而不是 `joinAsViewer()`；**并且必须支持"房主回来后夺回主控"**，否则房间会卡在"没人能控播" |
| B4 | 双闸判定 `requireHost` / `requireInRoom`（`Z:playback_handlers.go:394-422`）+ `IsRoomHost` 查表（`permission.go:40-52`） | `room/membership` | `PermissionGate.canHost(socketId)` / `canInRoom(socketId)`，**一律从会话表反查，不读消息体里的 role**。LoCoView 无登录，会话 = `socketId → RoomRole{Host,CoHost,Viewer}` 内存表 |
| B5 | 权限缓存 5s + **变更即失效**（`Z:state.go:627-681`、`permission.go:301-307`） | `room/membership` | 用 `MutableStateFlow<Set<Capability>>` 每个会话一份，`appointCoHost/transferHost/kick` 时**同步**更新 flow；不要用 TTL 缓存（Kotlin 里 Flow 已经天然 O(1) 读取，TTL 只带来"撤了还能用 5s"的风险） |
| B6 | 单调 `seq` + 跳号即拉全量（`Z:useHostBroadcast.ts:46-49,69-74`、`useViewerStateSync.ts:283-292`） | `core/network` 会话层 | `SyncEnvelope(seq: Long, payload)`。接收端维护 `lastSeq`，`seq > lastSeq + 1` 时发 `RequestFullState` 并**丢弃中间猜测**。TCP 不会丢包但**会丢连接**（重连窗口内的广播就丢了），所以这条是必需品 |
| B7 | 全量 state + `diff` 双写、`diff` 缺失 = 强制全量（`Z:useViewerStateSync.ts:299`、`state-merge.ts:131-149`） | `core/network` 协议演进 | 字段只增不改；`diff==null` 语义固定为"全量权威快照"。Kotlin 用 `@Serializable` + 显式 `Optional` 包装（`null`=清空 / 缺键=不变），**不能靠 `null` 兼表两义** |
| B8 | 四档退化 0/1/2/3（`Z:useServerHeartbeat.ts:275-320`、`seek-strategy.ts`） | `sync/video` | `sealed class SyncAction { Ignore; SoftCatchUp(rate); HardSeek(target); Reload }`，判定是纯函数（`decideAction(localMs, targetMs, rate): SyncAction`），便于单测。参数：3s 死区 / 6s 硬 seek / 软同步 +0.1 封顶 2.0 |
| B9 | 传输延迟补偿 clamp 0~1.5s（`Z:transport_delay.go:17-59`） | `sync/clock` | **要改语义**：LoCoView 无"客户端→服务器"的 RTT，改补「采集→编码→发送」的本机管线延迟，仍要 clamp（防时钟跳变时进度回拨）。公式保留：`compensated = t + clamp(0, 1.5s, now - srcTs) * rate`（仅播放中） |
| B10 | 心跳双源 + `source` 字段（`Z:playback_handlers.go:340-388`、`broadcaster.go:40-44`） | `sync/multi-device` | `SyncHeartbeat(source: HOST \| SERVER, state, hostOnline)`。**房主手机即服务端时 `source` 仍要留**：多设备同步场景里由 host 进程代发，source 标记值来自"采集端"还是"推算端" |
| B11 | 成员快照 + 30s 轮询 + `visibilitychange`（`Z:useViewerList.ts:53-149`） | `room/membership` | `MemberSnapshot(viewers, coHosts, mutedIds)`，事件走增量、快照兜底；Android 对应 `Lifecycle.Event.ON_RESUME` 触发重拉（比定时轮询省电） |
| B12 | 审批白名单持久化（`Z:viewer_handlers.go:139-147`、`handlers.go:669-672`） | `room/membership` | `Set<DeviceFingerprint>` 存在房主本地 DataStore，被批准过的设备重连免审 |
| B13 | 游客房管按 `socketId` 记账、断线即失效（`Z:moderator_guest.go:1-10`） | `room/membership` | LoCoView **全员都是"游客"**，所以这条是主路径：所有非房主身份都按 `socketId`（或设备指纹）记账，连接断即回收 |
| B14 | 单帧 in-flight 背压（`S:index.js:4700-4745` `queueScreenFrameForSocket`） | `media/transport` | TCP 上**不要**用无界 Channel（慢客户端会顶爆内存）。用 `Channel(capacity = 1, onBufferOverflow = DROP_OLDEST)`，只保留最新一帧；`send()` 挂起即视为 in-flight |
| B15 | 媒体恢复 5 档退避（`S:public/js/media-network-recovery.js:7`） | `media/transport` | `[500,1500,3500,7000,12000]ms`，判据「readyState 不涨 且 currentTime 不动 且 buffered 不涨」才算"仍卡死"，避免把"正在缓冲"误判成"死连接" |
| B16 | 聊天断线补发按 id 重叠分页（`S:public/js/app.js:10807-10828`） | `room/chat` | 服务端房主进程保留最近 N 条（环形缓冲，N=200 足够局域网），重连后 `pullSince(lastSeq)` 分页直到重叠 |
| B17 | 网络质量状态机 3 次降级 / 2 次恢复（`S:public/js/network-quality-policy.js:8-46`） | `core/diagnostics` | `QualityTracker`，500ms 延迟阈值；滞回（hysteresis）防抖是重点，别用单次采样 |

### 8.2 必须改掉（不能迁移，逐条给原因）

| # | 参考设计（证据） | 为什么不能用 | LoCoView 应该怎样 |
|---|---|---|---|
| X1 | **中心服务器 + 多房间 + 管理端**：`create-room` 落 DB、`admin-close-room`、`internal/instance`、`internal/nms`（OBS 推流）、`internal/store` 16 张表（`Z:MIGRATION.md` 一） | 无中心服务器；房主手机即服务端，**物理上只有 1 个房间**。DB 依赖会让 APK 变重、且手机闪存写入寿命与清理策略都成负担 | 房间对象是**进程内单例**（`RoomSession`），无 `roomId` 主键概念（仍需 4~6 位房间码给客户端发现用）；**无 admin/root 角色**、无 OBS/NMS、无多实例；状态用内存 + 可选 DataStore 快照（仅用于崩溃恢复） |
| X2 | **JWT / httpOnly cookie / bcrypt / 注册登录 / 游客 token**：`auth/tokens.go`、`handlers.go:280-289`、`permission.go:19-37` | 无注册登录、无公网、无中心鉴权。JWT 的整套密钥/刷新/吊销机制在"同一个 WiFi 下两个人当面扫码"场景是纯负担 | 房间码（6 位，去易混字符）+ **一次性握手 nonce**（房主屏幕上显示/二维码），客户端连上后用 nonce 换 sessionToken；密码只做「房间进入口令」，用 `MessageDigest`+salt 或直接明文对比局域网口令即可（价值是防隔壁误连，不是防破解） |
| X3 | **WebRTC / Piik / LiveKit / SDP·ICE·STUN 信令**：`Z:internal/share/{forwarding,sfu}`、`piik-signal/protocol.ts`、`S:index.js:12972-12991` | 无公网、无 STUN/TURN、无 SFU；且 WebRTC 在 Android 上要么带 libwebrtc（几十 MB），要么走 ExoPlayer 无法接。任务书已定 Socket 直连 | 自建二进制帧协议（长度前缀 + 类型 + 序号 + 时间戳）跑在 TCP 上；P2P 不需要 —— 房主手机是唯一上行源，**星型拓扑**天然成立 |
| X4 | **浏览器语义**：`<video>`/MSE/`IndexedDB`/`blob:` URL/SQLite WASM | Android 无这些东西，且 MSE 对应到 Android 是 MediaCodec + MediaExtractor 完全另一套 | 见 X4 的子项 |
| X4a | `window.location.reload()` 恢复房主身份（`Z:frontend/src/modules/screen-sharing/hooks/useJoinRoom.ts:154-164`，后端回 `isHost:true` 后写标记并整页重载） | Android 单 Activity + Compose，reload = 进程重启，会丢采集会话 | `ViewModel` 持有 `RoomUiState`；身份恢复走 `RoomSession.restore()`，**不重建 Activity** |
| X4b | `sessionStorage.getItem('zcontrol-host-room')`（`Z:RoomPage.tsx:54-75`） | Web 专有 | 房主身份用 `DataStore` + 本机 `hostToken`（参考 `S:MobileServerService.java:313` 的 `ensureHostToken`），或干脆「只有服务端实例存在 WhoIsHost 就唯一」 |
| X4c | `restoreStateSnapshot` 依赖 JS `undefined` 语义（`Z:state-merge.ts:1-41`） | Kotlin 的 `null` 同时承担"缺失"和"清空" | 用显式三态：`sealed interface Field<out T> { data object Absent; data object Cleared; data class Value<T>(v: T) }`，或简单点：**全量快照 + 版本号**，永不做 diff 合并 |
| X4d | `suppressEventsRef` 计数 + 5min 租约（`Z:suppression.ts`） | 这是为了绕开 JS 单线程 ref 与 hooks 生命周期 | Kotlin 用**结构化并发**：抑制 = 持有一个 `Mutex`，流程结束 `withLock` 自动释放；超时由 `withTimeout` 兜底。**不要移植手工计数** |
| X5 | **DB 持久化播放状态**（`Z:playback_write.go`，2s/10s 双节流） | 房主手机不需要跨重启记住"看到第几秒"（房间是临时的），写 DB 只增加故障面 | 播放状态纯内存；仅在 `onStop`/崩溃前把「房间码 + 最后进度」写一次 DataStore 供 UX 恢复提示，**不参与同步逻辑** |
| X6 | **每 2s 向全房间序列化全量 state**（`Z:broadcaster.go:123-158`，注释自承"房间里没人就不用序列化"） | 浏览器+N 观众的场景下这是热点；但 LoCoView 观众数 ≤ 10 且带宽是局域网，**问题不在带宽而在 CPU 与 GC** | 心跳**只发轻量三元组** `(isPlaying, positionMs, rate)`（参考 `Z:useHostHeartbeat.ts:55-78` 的轻量心跳），全量 state 只在"源变化/强制同步"时发。这条其实是**ZViewer 自己的 v3 演进方向**，我们直接跳到终点 |
| X7 | **观众互助转发 / 拓扑优化 / SFU 中转**（`Z:share/forwarding`、`piik-signal/protocol.ts:100-120` `peerOnly/topologyOptimization`） | 树形转发在局域网里能省房主上行，但代价是**每个中继观众都要解码再编码**（手机 CPU/电量），且故障传播难排查 | 房主单上行直发所有观众；如带宽不够，**先降码率/帧率**（分级参数），不做拓扑。若未来要多设备同步（`sync/multi-device`），那也不是转发而是**多路采集** |
| X8 | **libass / JASSUB wasm 字幕渲染**（`Z:THIRD-PARTY-NOTICES.md`，FriBiDi **LGPL-2.1-or-later**） | ① 引入 LGPL 义务；② wasm 在 Android 上既慢又无意义（Compose 里直接画文本） | 屏幕共享场景**没有独立字幕轨**（字幕已经烧在画面里了）。预留本地视频源时，用 Compose `Canvas`/`Text` 或 ExoPlayer 字幕 API |
| X9 | **15Hz Live2D 指针广播 / 一起听音乐 / 弹幕轨道 / CLI 代理 / 语音 RTC**（`Z:internal/room/live2d_state.go:49-54`、`music_handlers.go`、`voice_handlers.go`、`misc_handlers.go:100-181`） | 与本产品定位无关；Live2D 的 100ms 合并下行是"高频小包 + 服务端合并"的范式，可作技术参考但功能不要 | 直接删除。若将来做"表情弹幕/贴纸"，可回看 `live2d_state.go` 的合并下行思路 |
| X10 | **`roomPermissionMatrix` 四级角色矩阵**（`Z:permission.go:210-266`） | 无账号体系 → 没有 admin/user/guest 之分；矩阵复杂度换不来收益 | 只要三级能力：`Host`（全权）/ `CoHost`（可踢人禁言、可申请跳转自动通过）/ `Viewer`（只能申请）。权限用 `Set<Capability>` 而非二维矩阵 |

---

## 9. 许可证与代码复用结论

| 项目 | 许可 | 可否借鉴代码 | copyleft？ | 我们的义务 |
|---|---|---|---|---|
| ZViewer | **MIT**（`Z:LICENSE:1-3`，`Copyright (c) 2025 Zero-wyc`） | ✅ 可以，含商用、闭源 | **否** | 保留版权声明 + 许可全文（`LICENSE` 随分发）；不得用作者名义背书。**唯一例外**：若搬运字幕 wasm 链路，FriBiDi 是 LGPL-2.1-or-later，须保持"独立文件 + 可替换 + 源码可得"（`Z:THIRD-PARTY-NOTICES.md`「LGPL 义务如何履行」）。**建议不搬**，见 X8 |
| SyncWatch | **Apache-2.0**（`S:LICENSE:1-3`，`S:NOTICE:1-5`） | ✅ 可以，含商用、闭源 | **否** | ① 保留 `NOTICE` 原文（「SyncWatch同步观影 Copyright 2026 xuan」）；② **修改过的文件需显著标注**（Apache-2.0 §4(b)）；③ 保留许可副本；④ 不得暗示商标授权（§6） |

**结论**【推断】：

1. **协议与交互设计（事件表、字段名、状态机、阈值）本身不受版权保护**（思想/接口/事实），借鉴无需署名 —— 但仍建议在 `docs/TECHNICAL_RESEARCH.md` 里列出处（我们已在 `docs/research/README.md` 约定）。
2. **一旦复制代码（哪怕 20 行 Kotlin 翻译自 Go）**，就落进 MIT/Apache 的署名义务。本项目若整体采用 Apache-2.0 或 MIT，则两边都兼容（Apache-2.0 与 MIT 单向兼容：MIT 代码可并入 Apache-2.0 项目，反之不行）。**建议 LoCoView 采用 Apache-2.0**，因为要引 Apache-2.0 的 SyncWatch 片段 + 我方未来可能用 Apache 系依赖（Media3 等）。
3. **绝对不要引入的**：ZViewer 的 `jassub-worker*.wasm`（LGPL 链）、任何 GPL 组件。
4. 交付物里需要落地三件事：`LICENSE`（选定的主许可）、`NOTICE`（含 SyncWatch 原文 + ZViewer 版权行）、`THIRD-PARTY-NOTICES.md`（列 Media3 / Compose / 若引入其他库）。

---

## 10. 待验证 / 未覆盖

| 项 | 状态 | 说明 |
|---|---|---|
| 「3s 死区」 | ✅ 已核实 | `SEEK_FOLLOW_THRESHOLD = 3`，且按倍速自适应 |
| 「2s 服务端心跳」 | ✅ 已核实 | `serverHeartbeatInterval = 2s`，房主在线也发 |
| 「房主心跳 2s」 | ⚠️ **已过时** | 现为 **5s**（v3 调整，`constants.ts:101-110`） |
| ZViewer Piik 信令默认是否启用 | 待验证 | `webrtc_handlers.go` 注释称信令全走 Piik，但未读 `piikbridge` 的开关逻辑与部署默认值 |
| ZViewer 观众端是否仍存在 socket.io 兜底信令 | 待验证 | 前端 `screen-sharing` 下只有 `useJoinRoom` 与 `streamPushApi`，未见 SDP 处理；【推断】已完全移除 |
| SyncWatch WebRTC 屏共享是否真跑通 | 待验证 | 服务端信令完整（`index.js:12972-12991`），但客户端 `public/js/app.js` 的 `screen-share-signal` 处理未逐行读；代码存在不等于可用 |
| SyncWatch `screen-share-frame` 实测帧率 | 【推断】 | 由 `70ms` 闸 + JPEG 编码耗时推导 ≈10~14fps，未实测 |
| ZViewer `internal/store` 的 16 张表结构 | 未读 | 与 LoCoView 无关（无 DB），仅影响 X1 的判断 |
| ZViewer 音乐/语音/Live2D 三个子模块 | 未读 | 与产品定位无关，只读了入口用于列举事件 |
| `backend-go/MIGRATION.md` 全量 | 部分阅读 | 只用了总体进度表与鉴权阶段，其余用于可行性判断 |
| LoCoView 现有模块是否已有代码 | 【源码实证】无 | `core/room/sync/media/feature` 下目前只有 `build.gradle.kts` 与 `consumer-rules.pro`，**全部模块是空壳**，本文的模块归属是"约定"而非"现状" |
