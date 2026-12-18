# 小说 AI 漫画工作台 — 项目交接文档 (Handoff)

> 2026-12-18 · 分支 `main` · 「小说 AI 漫画工作台」全量审计修复已通过远端 GitHub Actions：778 项测试全部通过，Debug 构建、Lint 与 Release 构建通过。真实生成的 Room v8 Schema 已纳入仓库；最终归档提交的验收结果以该提交对应的 Actions 为准。GitHub API 发布与持久凭据认证已恢复。

## 1. 项目概览

* **应用定位**：**对话式 Agent 总脑驱动的长篇小说 → 忠实原著 AI 漫画工作台**（`小说 AI 漫画工作台`）。用户以自然语言向总脑（`DIRECTOR`）下发任务，总脑自主编排工具、技能（`SKILL.md`）、预检与 `SCRIPT / IMAGE / VISION` 槽位模型，完成小说导入、角色/场景设定、忠实分镜改编、漫画分格绘制、视觉质检与 PDF / CBZ / 图片发行。
* **视觉体系**：**方案 C「暖纸书卷」(Warm Paper)**（`#FBF8F3` 暖纸底色、`#FFFFFF` + `#E8E1D5` 细暖边框卡片、`#C05A3B` 陶土主色、`#F6E4D4` 暖杏用户气泡、`#231F1B` 暖墨正文）。
* **Package / Application ID**：`com.huangguo.drama`（保留原包名以确保 WorkManager、序列化与数据库实体反射兼容；应用显示名已更新为 `小说 AI 漫画工作台`）。
* **数据库**：Room `version = 8`，数据库文件名 `huangguo_comic.db`（`MIGRATION_1_2`..`MIGRATION_7_8`，9 个非破坏性索引，`.fallbackToDestructiveMigrationOnDowngrade()`），仅保留 6 张漫画/小说/工作台核心表：`drama_projects`、`character_assets`、`scene_assets`、`episodes`、`storyboard_shots`、`task_logs`（已移除 `shot_takes`、`theater_dramas`、`theater_episodes`、`watch_history`）。
* **模型槽位**：4 个漫画核心槽位：`DIRECTOR`、`SCRIPT`、`IMAGE`、`VISION`（已移除 `VIDEO`、`VOICE`）。
* **系统支持**：Android 8.0 (`minSdk = 26`) ~ Android 15 (`targetSdk = 35` / `compileSdk = 35`)。
* **代码规模**：共 **410** 个 Kotlin 文件（**300** 个主源码文件 + **110** 个测试文件）；连同 15 个 Kotlin DSL 文件，已完成忽略字符串及注释的括号平衡、冲突标记和重复 import 扫描，未发现问题；版本目录中的依赖别名核对通过。这些静态检查不等于 Kotlin 编译或测试通过。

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

按用户要求，未运行任何本地 Gradle 命令。源码提交 `b30757aa187df5fceac4ebc864dd18914c663816` 已通过 [GitHub Actions 50240526470](https://github.com/lmx001lmx/project/actions/runs/50240526470)：JUnit 报告共 778 项测试，0 失败、0 错误、0 跳过；Debug APK 构建、Lint 与 Release 构建均成功。新增导演回归测试位于 `feature/director/src/test`，以验证该模块的 internal 接口；已补齐 Android 资源和 Compose/Robolectric 测试配置。APK 尚未在真机或模拟器安装运行。

已复用此前交付的 GitHub 授权，验证账号与仓库写权限，并将当前仓库的凭据助手改为持久存储，凭据位于仓库 Git 元数据的受限目录，不进入版本控制，不再使用有时限的内存缓存。发布使用 Git Data API 保留历史并以 `force: false` 快进更新 `main`，通过 `.github/workflows/android-build.yml` 在远端执行以下门禁：

```bash
./gradlew testDebugUnitTest assembleDebug --continue --stacktrace --console=plain
./gradlew lintDebug assembleRelease --stacktrace --console=plain
```

Room Schema 已归档至 `core/database/schemas/com.huangguo.drama.data.local.DramaDatabase/8.json`，版本 8，6 张表、9 个索引，identityHash 为 `d0c880cd3a4f24395ac9390a340cb0dd`。全绿运行的 KSP 任务命中缓存，未重新导出 Schema；归档采用 [Actions 50238861698](https://github.com/lmx001lmx/project/actions/runs/50238861698) 的真实 `room-schemas` artifact（ID `17201732211`），已确认数据库源码与验收提交完全相同，且 JSON 与首次远端生成的版本逐字节一致。该产物只经原样提取，没有手写或修改。归档提交仍须由自身 Actions 完整验证，不能沿用此前运行结果；最终 Debug APK 从该次成功运行下载并核验。
