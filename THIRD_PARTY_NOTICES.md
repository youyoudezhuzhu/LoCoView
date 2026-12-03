# 第三方许可证说明

LoCoView 以 **Apache-2.0** 发布。本项目**没有复制**下列项目的源代码，
但在架构设计与协议设计上参考了它们的公开实现（详见 `docs/TECHNICAL_RESEARCH.md`）。

## 参考但未复制代码的项目

| 项目 | 许可证 | 与本项目的关系 | 复制代码 |
|---|---|---|---|
| [ZViewer](https://github.com/Zero-wyc/ZViewer) | MIT | 房间/聊天/同步设计的参考 | 否（重新实现） |
| [SyncWatch](https://github.com/xuange6610/SyncWatch) | Apache-2.0 | 产品逻辑参考 | 否 |
| [ScreenStream](https://github.com/dkrivoruchko/ScreenStream) | MIT | MediaProjection/AudioPlaybackCapture 流程参考 | 否 |
| [RootEncoder](https://github.com/pedroSG94/RootEncoder) | Apache-2.0 | MediaCodec 参数与时间戳处理参考 | 否 |
| [scrcpy](https://github.com/Genymobile/scrcpy) | Apache-2.0 | 低延迟编码器配方参考 | 否 |
| [webscreen](https://github.com/youyoudezhuzhu/webscreen) | AGPL-3.0 | **仅阅读设计，未复制**（AGPL 不兼容） | 否 |
| FusionPlay | AGPL-3.0 | **仅阅读设计，未复制** | 否 |
| PushMi | 专有（All rights reserved） | 通过作者本人身份参考其自有项目经验 | 否 |
| Air2Mi | MIT | 无相关算法可参考 | 否 |

## 打包包含的第三方开源库

| 组件 | 版本 | 许可证 | 存放位置 | 出处 |
|---|---|---|---|---|
| [Artplayer](https://github.com/zhw2590582/ArtPlayer) | v5.4.0 | MIT | `app/src/main/assets/web/artplayer.js` | https://github.com/zhw2590582/ArtPlayer （保留完整 MIT 版权头，用于局域网离线浏览器门户播放器） |

## Android / 平台组件

| 组件 | 许可证 |
|---|---|
| AndroidX（Core / Lifecycle / Compose / Navigation / DataStore） | Apache-2.0 |
| Jetpack Compose（含 Material 3 与 Material Icons Extended） | Apache-2.0 |
| CameraX（扫码预览与图像分析） | Apache-2.0 |
| ZXing Core（二维码生成与识别） | Apache-2.0 |
| Kotlin / kotlinx.coroutines / kotlinx.serialization | Apache-2.0 |
| Android SDK / NDK 运行时 | 见 Android SDK 许可 |

## 如果将来复制 MIT / Apache-2.0 代码的规则

- **MIT**：保留版权声明与许可证全文，在本文档列出文件与出处。
- **Apache-2.0**：保留 NOTICE、许可证全文，并在被修改的文件中标注改动。
- **AGPL-3.0 / GPL**：**不得复制**（会传染 LoCoView 的许可证）。
- **专有许可**：**不得复制**。
