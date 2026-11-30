<div align="center">

# LoCoView

**不同屏幕，同一幕。**

局域网多人同步观影 · 无需服务器 · 无需账号 · 无需公网

[![Build](https://github.com/youyoudezhuzhu/LoCoView/actions/workflows/build.yml/badge.svg)](https://github.com/youyoudezhuzhu/LoCoView/actions)
[![Release](https://img.shields.io/badge/version-0.1.0--alpha.1-orange)](CHANGELOG.md)
[![minSdk](https://img.shields.io/badge/minSdk-29%20(Android%2010)-3DDC84)](https://developer.android.com/)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)

</div>

---

## 这是什么

LoCoView（**Lo**cal + **Co**llaborative + **View**）是一个 Android 局域网同步观影应用。

连接同一个 Wi-Fi，一个人开房间共享屏幕和系统内部音频，其他人连进来一起看、一起聊。
**没有云服务器、没有注册登录、没有互联网依赖**——房主的手机就是服务器。

它不是一个普通录屏投屏工具：核心是**多人同步**与**共同观影体验**。

## 当前状态

> **v0.1.0-alpha.1 — 第一阶段开发中**

第一阶段的目标是**能装、能连、能一起看同一部片**。
媒体来源只支持**屏幕共享 + 系统内部音频**，但架构已按可扩展设计（本地视频 / 网络视频 / NAS 预留接口）。

功能完成度请以 [`docs/ACCEPTANCE_REPORT.md`](docs/ACCEPTANCE_REPORT.md) 为准——那里逐项列出「已实现 / 待真机验证 / 未实现」，不含任何虚构结论。

## 特性

| 方向 | 内容 |
|---|---|
| 使用门槛 | 安装即用；只需系统屏幕录制授权与（可选）音频录制授权 |
| 免依赖 | 不需要 root / ADB / Shizuku / 无障碍 / 电脑激活 / 云服务器 / 注册登录 |
| 画质 | 720P / 1080P / 1440P，H.264 / H.265 硬件编码，码率与帧率可调 |
| 音频 | 系统内部音频采集（AudioPlaybackCapture），48kHz，PCM 直传优先 |
| 低延迟 | 目标：实时模式 100–200ms，同步模式 200–350ms |
| 同步 | 单端音画 ≤20ms（目标）、观看者之间 ≤30ms（目标），以音频为主时钟 |
| 房间 | 局域网自动发现、密码房间、二维码加入、成员管理、共享申请 |
| 聊天 | 直播浮层 / 弹幕 / 纯净三种模式，每人独立偏好 |
| 浏览器加入 | **局域网内浏览器打开网址即可观看**，无需装 APK（第一版仅视频，见 [docs/BROWSER_MODE.md](docs/BROWSER_MODE.md)） |
| 诊断 | 采集/编码/网络/同步全链路指标，可导出诊断日志 |

## 快速开始

### 作为用户

1. 在 [Releases](https://github.com/youyoudezhuzhu/LoCoView/releases) 下载最新 APK 并安装。
2. 两台以上手机连接**同一个 Wi-Fi**（或同一热点）。
3. 一台手机点「创建房间」，其他人从首页列表加入（或扫二维码）。
4. 共享者点「开始共享」，授予屏幕录制权限 → 其他人即可观看。

> **路由器提示**：如果开了「AP 隔离 / 客户端隔离」，设备之间无法互相发现。
> 此时请用房间二维码或手动输入 IP 加入。

### 作为开发者

```bash
git clone https://github.com/youyoudezhuzhu/LoCoView.git
cd LoCoView
# 需要 JDK 17+ 与 Android SDK（compileSdk 36）
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

签名发布请见 [`docs/TECHNICAL_RESEARCH.md`](docs/TECHNICAL_RESEARCH.md)（不提交密钥到仓库）。

## 项目结构

```
LoCoView
├── app                  # 入口 Activity、依赖装配、导航
├── core
│   ├── model            # 领域模型（用户/房间/聊天/共享状态）
│   ├── common           # 单调时钟、日志、调度器
│   ├── network          # 局域网地址、线协议、帧编解码
│   ├── storage          # 本地身份与偏好持久化
│   └── diagnostics      # 性能指标采集与导出
├── room
│   ├── discovery        # UDP 广播 + mDNS 发现
│   ├── server           # 房主侧房间服务
│   ├── client           # 成员侧客户端
│   ├── membership       # 密码、票据、成员策略
│   └── chat             # 聊天存储与限流
├── media
│   ├── source           # MediaSource 抽象（Screen/Local/Network/NAS/External）
│   ├── capture          # MediaProjection + AudioPlaybackCapture
│   ├── encoder          # MediaCodec 硬件编码
│   ├── transport        # 分片、重组、发送队列、关键帧请求
│   ├── decoder          # MediaCodec 硬件解码
│   └── renderer         # Surface 渲染与画面比例
├── sync
│   ├── clock            # 四时间戳时钟同步与漂移估计
│   ├── audio            # 音频主时钟
│   ├── video            # 视频渲染调度
│   └── multi-device     # 房间媒体时钟、多端同步、三种模式
└── feature              # Compose UI（首页/资料/房间/播放器/设置）
```

## 文档

| 文档 | 内容 |
|---|---|
| [产品需求](docs/PRODUCT_REQUIREMENTS.md) | 完整需求与验收目标 |
| [技术调研](docs/TECHNICAL_RESEARCH.md) | 9 个参考项目的源码级调研（含 commit、许可证、26 项待验证） |
| [架构设计](docs/ARCHITECTURE.md) | 模块边界、数据流、关键接口 |
| [媒体引擎对比](docs/MEDIA_ENGINE_COMPARISON.md) | WebRTC vs 原生 RTP vs 自定义 UDP 的取舍依据 |
| [同步引擎](docs/SYNC_ENGINE.md) | 时间基准、音画同步、多端同步算法 |
| [房间协议](docs/ROOM_PROTOCOL.md) | 线格式、事件表、状态机 |
| [安全设计](docs/SECURITY.md) | 密码、票据、限流、威胁模型 |
| [UI 设计](docs/UI_DESIGN.md) | 设计语言与主要页面 |
| [测试计划](docs/TEST_PLAN.md) | 单元/集成/真机/压力测试 |
| [验收报告](docs/ACCEPTANCE_REPORT.md) | 逐项对照需求，标明验证状态 |
| [已知问题](docs/KNOWN_ISSUES.md) | 未解决问题与后续计划 |

## 明确不做（第一阶段）

公网异地观影、云账号、会员、广告、本地视频播放、网络视频解析、NAS/Jellyfin/Emby 接入、
语音通话、多人同时共享、远程控制、录像、房主迁移、DRM 绕过、iOS/Windows/Web 客户端。

架构预留了扩展位，但**不把未实现的功能描述成已实现**。

## 贡献

见 [CONTRIBUTING.md](CONTRIBUTING.md)。提交前请确保 `./gradlew test lint` 通过。

## 许可证

[Apache License 2.0](LICENSE) · 第三方说明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)

---

<div align="center">


</div>

---

## 当前进度（诚实版）

| 阶段 | 状态 |
|---|---|
| 1A 项目初始化 / 调研 / CI | ✅ 仓库、26 模块骨架、762 行源码级调研、11 份文档、Apache-2.0 + 第三方声明、**云端 CI 全绿** |
| 1B 媒体技术验证 | 🟡 采集→编码→订阅式分发→解码→渲染**全链路已接线并编译通过**，**未真机验证** |
| 1C 同步引擎 | ✅ 时钟同步 / 音频主时钟 / 视频调度 / 房间时钟，28 项单测 |
| 1D 房间与用户系统 | ✅ 身份 / 发现 / 房间 / 聊天 / 共享审批 / 票据 / 重连 |
| 1E 正式 UI | 🟡 全部页面已实现（4000+ 行 Compose），未真机验证；设置跳转与二维码入口未接 |
| 1F 全面验证 | ⬜ 无真机环境 |

**111 项单元测试全绿** · **Lint 0 error（硬门禁）** · **云端 CI 全绿**

| 云端构建验证 | 结果 |
|---|---|
| 运行环境 | GitHub Actions · ubuntu-26.04 · JDK 17 |
| Unit tests | ✅ 通过 |
| Android Lint | ✅ 通过（0 error） |
| assembleDebug | ✅ 通过 |
| assembleRelease（配置校验） | ✅ 通过 |
| APK | 65,090,418 字节，SHA-256 `07714b75…63a3d`（见 Release 的 `SHA256SUMS.txt`） |

**已知限制**：没有做过任何真机测试——所有延迟/同步数字是设计目标，不是实测值。
逐项状态见 [`docs/ACCEPTANCE_REPORT.md`](docs/ACCEPTANCE_REPORT.md)，问题清单见 [`docs/KNOWN_ISSUES.md`](docs/KNOWN_ISSUES.md)。
