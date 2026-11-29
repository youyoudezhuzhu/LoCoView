# 贡献指南

## 环境

- JDK 17+
- Android SDK：compileSdk 36、minSdk 29
- Gradle 8.14.3（用仓库自带 wrapper）

## 提交前

```bash
./gradlew test lint
./gradlew :app:assembleDebug
```

CI（`.github/workflows/pr-check.yml`）会检查：单元测试、Lint、文档完整性、
以及**禁止提交签名密钥**。

## 代码约定

- Kotlin，`kotlin.code.style=official`
- 每个模块单一职责；跨模块只依赖 `api(project(...))` 声明的边界
- 公共 API 必须有 KDoc；解释**为什么**而不是**是什么**
- 不使用 `GlobalScope`；后台任务必须绑定生命周期
- 任何"未验证"的能力，注释里必须写明"待真机验证"

## 文档约定

- 新增功能 → 同步更新 `docs/` 对应文档与 `docs/ACCEPTANCE_REPORT.md`
- 性能数字只能写实测值；未实测的写"目标"或"待验证"
- 不虚构测试结果

## 许可证

提交即表示同意以 Apache-2.0 授权。引入第三方代码前先确认其许可证
（AGPL/GPL/专有许可**不得**引入，见 `THIRD_PARTY_NOTICES.md`）。

## 分支与版本

- `main` 保持可构建
- 版本号：`0.1.0-alpha.N` → `0.1.0-beta.N` → `0.1.0`
- 功能未经真机验证前不发布稳定版
