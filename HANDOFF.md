# 小说 AI 漫画工作台 — 项目交接文档 (Handoff)

> 2026-12-18 · 分支 `main` · 「小说 AI 漫画工作台」使用远端 GitHub Actions 验证单元测试、Debug 构建、Debug/Release Lint 与 Release 构建。源码提交 `f017bb7` 的 801 项单元测试、Debug 构建、Debug/Release Lint 与 Release 构建已通过远端验收；具体结果见下文。真实生成的 Room v8 Schema 已纳入仓库，v1–v7 历史 Schema 尚未取得，未手写补造。

## Seedream 5.5 尺寸适配（已验收）

修复 3:4 漫画分格 `768x1024` 低于 Seedream 5.5 像素下限导致的 HTTP 400。普通生图、漫画分格及局绘统一按模型解析尺寸，3:4 调整为 `960x1280`，保持构图比例。其他模型尺寸策略不变。本地 10 项相关 JVM 回归与 425 个 Kotlin 文件 PSI 检查通过。源码 `01268af` 对应 [Actions #277](https://github.com/lmx001lmx/project/actions/runs/50424467118) 最终 success：861 项测试全部通过，Debug、Debug/Release Lint、Release 及工件上传成功。未执行 ShareLLM 付费生图或真机验证。

## 取消模型请求限制（已验收）

已取消本地熔断冷却和未核销请求指纹冲突拦截，旧熔断快照只保留诊断信息。账本与未核销记录保留，每次请求独立记账；设置页、预检及回归测试同步更新。本地 18 项相关 JVM 测试与 422 个 Kotlin 文件 PSI 检查通过。源码 `290bb6e` 对应 [Actions #275](https://github.com/lmx001lmx/project/actions/runs/50416879280) 最终 success：850 项测试全部通过，Debug、Debug/Release Lint、Release 与全部工件上传成功。真机实际生图仍未验证。

## 最新验收与附件修复

去重与合集顺序修复已推送至 `05e4a24`，对应 [Actions #263](https://github.com/lmx001lmx/project/actions/runs/50372943299) 最终 success：单测/Debug、Lint/Release 和上传步骤均完成。去重细节见 [DEDUPLICATION.md](DEDUPLICATION.md)。

附件后续可靠性与交互修复见 [FOLLOWUP_FIXES.md](FOLLOWUP_FIXES.md)。新增网络/序列化回归与技能工具回归合计 16 项独立 JVM 测试通过；完整 Android 构建与真机交互仍须按本轮新提交验收，不能沿用 #263 的结果。文档列出了报告不成立的结论与仍未完成的结构性改造。

最新：`cf3a5ad` 的 [Actions #267](https://github.com/lmx001lmx/project/actions/runs/50389352869) 已全部 success。重复实现、旧短剧残留与健康度清单修复见 [CLEANUP_FIXES.md](CLEANUP_FIXES.md)，生产源码 `c63f90d` 已通过 [Actions #273](https://github.com/lmx001lmx/project/actions/runs/50406837766)：846 项测试零失败，Debug、Lint/Release 与全部上传成功。

## 1. 项目概览

* **应用定位**：**对话式 Agent 总脑驱动的长篇小说 → 忠实原著 AI 漫画工作台**（`小说 AI 漫画工作台`）。用户以自然语言向总脑（`DIRECTOR`）下发任务，总脑自主编排工具、技能（`SKILL.md`）、预检与 `SCRIPT / IMAGE / VISION` 槽位模型，完成小说导入、角色/场景设定、忠实分镜改编、漫画分格绘制、视觉质检与 PDF / CBZ / 图片发行。
* **视觉体系**：**方案 C「暖纸书卷」(Warm Paper)**（`#FBF8F3` 暖纸底色、`#FFFFFF` + `#E8E1D5` 细暖边框卡片、`#C05A3B` 陶土主色、`#F6E4D4` 暖杏用户气泡、`#231F1B` 暖墨正文）。
* **Package / Application ID**：`com.huangguo.drama`（保留原包名以确保 WorkManager、序列化与数据库实体反射兼容；应用显示名已更新为 `小说 AI 漫画工作台`）。
* **数据库**：Room `version = 8`，数据库文件名 `huangguo_comic.db`（`MIGRATION_1_2`..`MIGRATION_7_8`，9 个非破坏性索引，`.fallbackToDestructiveMigrationOnDowngrade()`），仅保留 6 张漫画/小说/工作台核心表：`drama_projects`、`character_assets`、`scene_assets`、`episodes`、`storyboard_shots`、`task_logs`（已移除 `shot_takes`、`theater_dramas`、`theater_episodes`、`watch_history`）。
* **模型槽位**：4 个漫画核心槽位：`DIRECTOR`、`SCRIPT`、`IMAGE`、`VISION`（已移除 `VIDEO`、`VOICE`）。
* **系统支持**：Android 8.0 (`minSdk = 26`) ~ Android 15 (`targetSdk = 35` / `compileSdk = 35`)。
* **代码规模**：按 Git 跟踪文件统计，共 **411** 个 Kotlin 文件（**301** 个主源码文件 + **110** 个测试文件），另有 **15** 个 Kotlin DSL 文件。文件数量不代表测试项数量；编译、测试和构建结果见下文对应提交的 Actions 记录。

## 2. 模块架构（13 个 Gradle 模块）

已彻底删除 `:core:media`（原 29 文件）与 `:feature:playback`（原 18 文件）及全部 `androidx.media3` 依赖；通用工具 `StorageSpaceGuard`、`FileAtomics`、`ExportDeliveryHelper` 已迁移至 `:core:model`。

| 模块 | 职责 | 直接依赖的项目模块 |
| --- | --- | --- |
| `:core:model` | 领域模型、漫画模型配置 (`ComicModelModels`)、共享存储/原子写/导出工具、归档上限与取消处理 | 无 |
| `:core:domain` | 小说解析、忠实度核对、成本账本分析、搜索与分镜 Markdown 编解码 | model |
| `:core:database` | Room v8 (`huangguo_comic.db`, `MIGRATION_1_2`..`MIGRATION_7_8`)、DAO 与种子数据 | model |
| `:core:agent` | 4 槽位模型路由、会话、技能 (`SKILL.md`)、上下文压缩与可注入后端接口 | model、domain |
| `:core:comic` | 漫画改编、书库、画页排版、质检、批次断点、PDF/CBZ 发行与分享 | model、agent |
| `:core:design` | 暖纸主题、图标与共用 Compose 组件 | model |
| `:engine` | 应用依赖装配、仓库、HTTP 与费用记录、LLM/生图/视觉服务、Agent 执行、漫画生成管线与后台队列 Worker | 除 design 外的 5 个 core 模块 |
| `:feature:comic` | 漫画创作、书库、阅读、分格编辑与发行界面 | engine、model、core:comic、design |
| `:feature:director` | 导演会话、角色定妆与漫画操作确认、技能管理、模型路由与漫画入口 | feature:comic、engine 和 6 个 core 模块 |
| `:feature:studio` | 漫画书架、项目工作台、剧本/章节、角色与场景资产、分镜精编 | engine、model、domain、database、design |
| `:feature:queue` | 后台批量改编与批量漫画生成队列、断点恢复与取消 | engine、model、design |
| `:feature:settings` | 模型配置、费用统计与供应商熔断、预检、诊断与存储管理 | engine、model、domain、database、design |
| `:app` | `MainActivity`、`HuangguoRootApp`、4 Tab 导航（`AI漫改 / 漫画书架 / 队列 / 模型`）、打包与单元测试 | 全部库模块 |

## 3. 验收状态与远端 CI

按用户要求，未运行本地 Gradle 命令，验收使用远端 Actions。历史源码提交 `b30757aa187df5fceac4ebc864dd18914c663816` 曾通过 [GitHub Actions 50240526470](https://github.com/lmx001lmx/project/actions/runs/50240526470)：JUnit 报告共 778 项测试，0 失败、0 错误、0 跳过；Debug APK 构建、Lint 与 Release 构建均成功。该结果仅适用于该提交，后续 SSE、离线 HTML 导出与生图适配修改的验收结果见下文。导演回归测试位于 `feature/director/src/test`，用于验证该模块的 internal 接口；已配置 Android 资源和 Compose/Robolectric 测试支持。APK 尚未在真机或模拟器安装运行。

此前源码 `51b0b462673e62d49dc015f880896e3c34f2f24a` 对应 [Actions 50286270833](https://github.com/lmx001lmx/project/actions/runs/50286270833)。engine 模块编译已通过，后续 `:feature:director:compileDebugKotlin` 因 `AgentDirectorScreen.kt` 缺少 `AgentChatMessage` 导入而失败。本次 JUnit 产物仅包含 6 项已执行测试（0 失败、0 错误、0 跳过），不代表完整测试通过；Debug 构建未完成，Lint 与 Release 步骤被跳过。

缺失导入已在源码提交 `23122b87e125d14062cc52b0d1fc7e64f80e23ed` 中补齐，对应 [Actions 50297142268](https://github.com/lmx001lmx/project/actions/runs/50297142268) 已通过编译并执行全模块 801 项测试，其中 2 项失败：漫画生命周期测试引用了不存在的参考图，模型路由测试仍断言旧的“视频模型”文案。Lint 与 Release 步骤被跳过。

当前源码提交 `f017bb71f52785fcabe3760d21a7c77d574d2318` 已在临时目录创建真实 PNG 参考图，并将断言更新为“扩展模型”，保留原有生成、断点续跑与单格重绘断言。对应 [Actions 50298494302](https://github.com/lmx001lmx/project/actions/runs/50298494302) 的 112 份 JUnit XML 共 801 项测试，0 失败、0 错误、0 跳过，上述两项回归均通过。单测/Debug 构建与 Lint/Release 构建步骤均成功，Debug APK、测试报告、Room Schema 和 Lint 报告已上传。Debug Lint 有 34 项 Warning、3 项 Information，Release Lint 有 32 项 Warning、3 项 Information，均无 Error 或 Fatal。

当前使用 Git 快进推送至 `origin/main`，不强制覆盖远端历史，并按提交 SHA 核对 `.github/workflows/android-build.yml` 的运行结果。工作流执行以下门禁：

```bash
./gradlew testDebugUnitTest assembleDebug --continue --stacktrace --console=plain
./gradlew lintDebug lintRelease assembleRelease --stacktrace --console=plain
```

Room Schema 已归档至 `core/database/schemas/com.huangguo.drama.data.local.DramaDatabase/8.json`，版本 8，6 张表、9 个索引，identityHash 为 `d0c880cd3a4f24395ac9390a340cb0dd`。全绿运行的 KSP 任务命中缓存，未重新导出 Schema；归档采用 [Actions 50238861698](https://github.com/lmx001lmx/project/actions/runs/50238861698) 的真实 `room-schemas` artifact（ID `17201732211`），已确认数据库源码与验收提交完全相同，且 JSON 与首次远端生成的版本逐字节一致。该产物只经原样提取，没有手写或修改。v1–v7 历史 Schema 尚未取得，未用 v8 结构倒推补造；历史版本升级路径仍需原始 Schema 和设备迁移测试验证。
