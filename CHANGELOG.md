# 更新日志

本项目遵循 [语义化版本](https://semver.org/lang/zh-CN/)。

## [未发布]

### 计划中
- 第一阶段 1B：媒体技术验证（采集/编码/传输 Demo）
- 第一阶段 1C：同步引擎
- 第一阶段 1D：房间与用户系统
- 第一阶段 1E：正式 UI
- 第一阶段 1F：全面验证

## [0.1.0-alpha.1] - 2026-11-29

### 新增
- 项目初始化：Kotlin + Jetpack Compose + Material 3，minSdk 29 / targetSdk 36
- 26 个 Gradle 模块骨架（core / room / media / sync / feature）
- 领域模型：本地身份（UUID + 昵称 + Emoji 头像）、房间、成员、共享状态、聊天消息
- 时钟同步引擎 `sync:clock`：四时间戳 offset/RTT 估计、min-RTT 滤波、漂移 ppm 回归、样本过期
- 音频主时钟 `sync:audio` 与视频渲染调度 `sync:video`（WAIT/RENDER/DROP/RESYNC 四决策）
- 媒体传输基础 `media:transport`：24 字节信封、分片器、重组器（TTL + 乱序 + 重复 + 回绕）
- 房间发现 `room:discovery`：UDP 广播协议（ANNOUNCE/QUERY/BYE）、广播器、扫描器
- 房间服务 `room:server`：加入/密码校验/成员表/聊天/共享申请/踢人/关房/媒体票据/时钟 ping
- 线协议 `core:network`：长度前缀帧、事件表、错误码、脱敏日志
- 安全基础：PBKDF2-HMAC-SHA256 房间密码、32 字节十六进制媒体票据
- 单元测试：时钟同步 7 项、传输分片 9 项、音频时钟 7 项、视频调度 8 项
- 技术调研：`docs/TECHNICAL_RESEARCH.md`（9 个参考项目源码级分析 + 三份分册）
- 文档骨架：11 份设计/验收文档
- 许可证：Apache-2.0 + 第三方声明

### 已知限制（alpha 阶段）
- 尚未在真机验证；所有性能数字为设计目标，不是实测值
- 屏幕采集与编解码管线尚未接入 UI
- 多端同步尚未做端到端联调
