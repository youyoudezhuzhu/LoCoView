# 源码调研分册

本目录是中后期汇总文档 `docs/TECHNICAL_RESEARCH.md` 的原始分册，按主题拆开撰写，便于追踪每条结论的来源（commit + file:line）。

| 文件 | 主题 | 覆盖的参考项目 |
|---|---|---|
| R01_VIEWER_AND_ROOM.md | 房间/身份/聊天/弹幕/屏幕共享/同步/断线重连 | ZViewer、SyncWatch |
| R02_CAPTURE_AND_TRANSPORT.md | MediaProjection / 内部音频 / MediaCodec / 推流传输 | ScreenStream、RootEncoder |
| R03_LOWLATENCY_AND_SYNC.md | 低延迟管线 / 编码器参数 / 时间戳 / 缓冲调度 / 时钟同步 | scrcpy、webscreen、PushMi、Air2Mi、FusionPlay |
| R04_PLATFORM_AND_LICENSE.md | Android 平台限制、权限矩阵、许可证与复用边界 | 全部 |

约定：
- 每条技术结论必须带 **仓库 + commit + 文件 + 行号/函数名**；
- 区分【源码实证】【官方文档】【推断】三种可信度；
- 明确区分"可借鉴设计"与"不可复用代码"（许可证原因或平台原因）。
