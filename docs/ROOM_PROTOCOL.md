# 房间通信协议

> 实现：`core/network/WireProtocol.kt`、`FrameCodec.kt`；服务端 `room/server/RoomServer.kt`。

## 1. 传输

**控制通道**：TCP，房主监听 `controlPort`（默认动态分配）。
**媒体通道**：独立 TCP/UDP 端口 `mediaPort`，连接后必须先出示票据。

### 1.1 分帧

```
+--------+--------+------------------+
| len:4  | type:1 | payload: len-1   |
+--------+--------+------------------+
```

| type | 值 | payload |
|---|---|---|
| TEXT | 0x01 | UTF-8 JSON（信封） |
| PING | 0x02 | JSON `{t1}`（时钟同步） |
| PONG | 0x03 | JSON `{t1,t2,t3}` |
| BYE | 0x04 | 空（主动断开） |

**限制**：`len ≤ 256 KiB`，超出直接断开（需求 12：防异常报文耗尽内存）。

### 1.2 信封

```json
{ "type": "join_request", "payload": { ... } }
```

## 2. 事件表

### 2.1 客户端 → 房主

| type | payload | 权限 | 说明 |
|---|---|---|---|
| `join_request` | `{user:{id,nickname,avatar}, password?}` | 任意 | 加入房间 |
| `leave` | `{}` | 已加入 | 主动离开 |
| `heartbeat` | `{}` | 已加入 | 保活（10s） |
| `chat_send` | `{text}` | 已加入 | 发消息（限流 8 条/5s） |
| `share_request` | `{}` | 已加入 | 申请共享 |
| `share_response` | `{userId, accept}` | **仅房主** | 审批共享申请 |
| `share_start` | `{width,height,fps,codec,bitrate,hasAudio,sampleRate,channels}` | **仅共享者** | 开始共享（上报真实参数） |
| `share_stop` | `{}` | 共享者或房主 | 停止共享 |
| `profile_update` | `{nickname, avatar}` | 已加入 | 改昵称/头像 |
| `kick_member` | `{userId}` | **仅房主** | 移除成员 |
| `close_room` | `{}` | **仅房主** | 关闭房间 |
| `media_ticket_request` | `{}` | 已加入 | 申请媒体票据 |

### 2.2 房主 → 客户端

| type | payload | 目标 | 说明 |
|---|---|---|---|
| `join_result` | `{ok:true, room, self}` 或 `{ok:false, code, message}` | 申请者 | 加入结果 |
| `room_state` | 完整房间状态 | 广播 | 任何状态变化 |
| `chat_receive` | `{id,senderId,senderNickname,senderAvatar,text,sentAtMs,isReaction}` | 广播（含发送者） | 聊天 |
| `member_joined` | member | 除新人外 | 成员加入 |
| `member_left` | `{userId}` | 广播 | 成员离开 |
| `media_ticket` | `{ticket, expiresAtMs, mediaPort}` | 申请者 | 媒体票据 |
| `room_closed` | `{reason}` | 广播 | 房间关闭 |
| `kicked` | `{reason}` | 目标 | 被踢 |
| `error` | `{code, message}` | 目标 | 错误 |

### 2.3 room_state 字段

| 字段 | 类型 | 说明 |
|---|---|---|
| `roomId` | string(6) | 短码，`23456789ABCDEF…`（无 0/O/1/I 易混字符） |
| `name` | string | 房间名 |
| `hostId` / `hostNickname` / `hostAvatar` | | 房主信息 |
| `memberCount` / `maxMembers` | int | |
| `hasPassword` | bool | **只暴露是否有密码，不暴露密码或哈希** |
| `hostAddress` / `controlPort` / `mediaPort` | | 直连兜底与媒体端口 |
| `sharing` | object | `{active, sharerId, sourceType, width, height, fps, codec, bitrate, hasAudio, sampleRate, channels, startedAtMs}` |
| `members` | array | `[{userId, nickname, avatar, role, joinedAtMs, watchingMedia}]` |
| `sharerId` | string? | 当前共享者 |
| `pendingShareRequest` | string? | 待审批的申请人 |
| `revision` | int64 | 单调递增，客户端丢弃旧版本 |

## 3. 状态机

### 3.1 房间生命周期

```
Creating ──► Open ──(房主关房)──► Closed
               │
               └──(全员离开)──► Empty（服务端自动退出）
```

### 3.2 成员状态

```
Connecting ─► Joining ─► Joined ─► (Leaving | Kicked | Timeout) ─► Gone
                 │
                 └─(密码错/满员/关闭)─► Rejected
```

### 3.3 共享状态

```
Idle ──(申请)──► Pending ──(房主批准)──► Sharing ──(停止/掉线)──► Idle
                    │
                    └──(房主拒绝)──► Idle
```

约束：**同一时刻只有一个 Sharing**（服务端强校验，非 UI 约束）。

## 4. 时钟同步

```
C → H  PING {t1}
H → C  PONG {t1, t2, t3}
```

- 客户端 `t1 = elapsedRealtimeNanos()`，收包后 `t4`；
- 房主用同一单调钟填 `t2/t3`；
- 客户端保留 8 个样本，取 min-RTT；
- 节奏：加入后 1s × 3 次（贪心），之后 60s 一次；网络切换时强制重来。

## 5. 错误码

| code | 含义 | 客户端行为 |
|---|---|---|
| `bad_frame` | 无法解析 | 断开 |
| `too_large` | 包过大 | 断开 |
| `not_joined` | 尚未加入 | 先加入 |
| `wrong_password` | 密码错 | 提示重输 |
| `room_full` | 满员 | 提示 |
| `room_closed` | 已关闭 | 回首页 |
| `not_host` | 非房主 | 提示无权限 |
| `not_sharer` | 非共享者 | 提示 |
| `rate_limited` | 过于频繁 | 提示等待 |
| `bad_ticket` | 票据失效 | 重新申请票据 |
| `unsupported` | 版本不支持 | 提示升级 |

## 6. 断线重连

| 阶段 | 客户端 | 房主 |
|---|---|---|
| 检测 | 心跳 10s 无响应 / socket 关闭 | 会话读超时 |
| 重连 | 指数退避（0.5s, 1s, 2s, 4s，上限 8s） | 保留成员记录 30s |
| 恢复 | 重新 `join_request`（同一 UUID） | 复用旧成员记录（保留 joinedAt） |
| 时钟 | 强制 `ClockSync.reset()` + 重新 3 次同步 | — |
| 媒体 | 申请新票据 | 旧票据按 userId 吊销 |
| 幂等 | 已订阅的消息用 `id` 去重 | — |

**30 秒宽限期**：短暂断网（Wi-Fi 抖动、切后台）不应立刻把人踢出房间。

## 7. 安全约束（实现层强制）

| 约束 | 实现位置 |
|---|---|
| 身份只在握手期写入，业务事件不读消息体里的身份 | `RoomServer.Session.userId` |
| 权限判断一律服务端反查，不信客户端声明 | `handleKick`/`handleShareResponse`/`handleClose` |
| 房间密码不下发、不入日志 | `PasswordGate.verify` + `L.redact` |
| 媒体端口只认票据 | `TicketRegistry.validate` |
| 消息长度/频率限制 | `ChatMessage.MAX_TEXT_LENGTH` + `ChatRateLimiter` |
| 帧长上限 | `WireProtocol.MAX_FRAME_BYTES` |
| 连接数上限 | `RoomServer.MAX_SESSIONS = 16` |
| 关房/踢人时吊销票据 | `TicketRegistry.revokeAll(userId)` |
