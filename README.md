<img src="assets/icon.svg" width="64" height="64" alt="">

# 小说 AI 漫画工作台 (Android)

[![Android CI & APK Build](https://github.com/lmx001lmx/project/actions/workflows/android-build.yml/badge.svg?branch=feat/comic-studio-only)](https://github.com/lmx001lmx/project/actions/workflows/android-build.yml)

面向**长篇小说 → 忠实原著 AI 漫画创作与多格式发行**全生命周期的原生 Android 对话式 AI 漫画工作台（Kotlin + Jetpack Compose + Material 3 + Room v6 + WorkManager + DataStore + OkHttp + Coil）。

工程已全面聚焦**纯 AI 漫画工作台**，彻底移除原视频生成、视频剪辑、TTS 配音、口型同步、Media3 播放与剧场模块，采用 **「对话式 Agent 总脑 + 方案 C『暖纸书卷』」** 前端架构（`#FBF8F3` 暖纸底色、`#FFFFFF` + `#E8E1D5` 细暖边框卡片、`#C05A3B` 陶土主色、`#F6E4D4` 暖杏用户气泡、`#231F1B` 暖墨正文）：用户以自然语言下发漫画改编任务，由 **Agent 总脑**自主编排技能、工具、生产前预检、视觉质检与生图模型完成从原著导入、角色/场景设定、分镜改编、分格绘制、局绘精修到漫画排版与 PDF/CBZ/长条图导出的全链路交付；同时保留完整工作台（`AI漫改 / 漫画书架 / 队列 / 模型`）作为辅助细调界面，支持条漫 (`9:16`)、页漫 (`3:4`)、横版 (`16:9`) 与方图 (`1:1`) 画幅。

## 核心能力

### 1. 对话式 Agent 总脑（四槽位模型编排与持久化技能库）
- **多协议总脑引擎 (`NovelAgentCore` + `NovelAgentClient`)**：原生支持 **OpenAI Chat Completions**、**Anthropic `/v1/messages`**、**Gemini `:generateContent`** 三套 Function Calling 协议，统一调度 **总脑 (`DIRECTOR`) / 编剧 (`SCRIPT`) / 生图 (`IMAGE`) / 视觉质检 (`VISION`)** 四大漫画槽位模型，支持瞬时网络/限流重试与熔断保护。
- **五档思考模式与预算治理**：支持按模型独立开关 Thinking（`Low / Medium / High / XHigh / Max`）、Anthropic `max_tokens > budget_tokens` 自动保护与会话级临时预算审批（批准单次加额不覆写用户「每次付费前审批」策略）。
- **持久化技能库 (`AgentSkillStore`)**：支持 Markdown + YAML frontmatter 格式的 `SKILL.md` 原子持久化与路径穿越防护，采用懒加载与后台 IO 预热实现应用冷启动零主线程磁盘 I/O。
- **上下文自动压缩与会话持久化 (`AgentContextCompactor` + `AgentSessionStore`)**：自动折叠历史轮次并保留近窗完整 `tool_call / tool_result` 输出及章节/分格/URI 锚点，具备损坏会话文件自动隔离能力。

### 2. 长篇小说整本导入与忠实原著分镜改编
- **多格式整本解析与智能编码识别**：支持 `.txt` / `.epub` / `.docx` / `.md` / `.html` 导入及系统分享直达，自动识别 UTF-8 / GB18030 / GBK / UTF-16 / UTF-32 编码，支持无后缀文件按 MIME 识别、多 spine EPUB 长节自动切分与 URI 持久化读权限。
- **超长单章忠实拆镜与安全审查**：超长单章自动按段落分段忠实拆镜；内置离线**原著忠实度核对 (`NovelFidelityChecker`)**、**跨章剧情记忆 (`storyMemorySummary`)**、**全书设定圣经 (Story Bible)**、上下文消歧中文安全审查 (`PromptSafetyLintChecker`) 与分镜景别节奏分析 (`ShotPacingAndVarietyAnalyzer`)。

### 3. 角色、场景资产库与视觉一致性
- **从小说自动提取人物与场景**：支持在「全书设定圣经」中分批提取人物与场景，自动标记待确认角色，支持重复角色合并、登场章节索引与孤儿资产安全扫描清理。
- **角色三视图与场景锚点锁定**：支持生成角色定妆照、**角色四视角三视图设定表**与场景概念图；`PromptCompiler` 与 `ComicGenerationPipeline` 自动按分格实际出场角色注入外貌/服装/场景一致性锚点（空景镜头不误注角色）。

### 4. AI 漫画分格绘制、局绘精修与多格式发行
- **条漫 / 页漫双模式排版 (`:core:comic` + `:feature:comic`)**：支持条漫连续长图与多格页漫布局、日漫 RTL 竖排气泡（含普通/喊叫/低语/拟声词）与旁白框可视化拖拽编辑、单格重绘、行级流式低内存区域局绘（`ComicRegionEditSupport`）与缺失分格批量补绘。
- **多候选视觉质检与后台批量队列**：支持 `VISION` 视觉模型候选图评分与自动修复（修复失败自动保留首轮已付费成图），结合 WorkManager 后台批量改编 (`MODE_BATCH_ADAPT_CHAPTERS`) / 批量漫画生成 (`MODE_BATCH_COMIC`) 实现断点续传。
- **多格式导出与跨设备备份**：支持同时导出漫画 **PDF** 与 **CBZ**（超千页自动动态补零排序）、高清长图/单页图片 IO 线程安全中转分享，以及加密 `.hgcfg` 配置导入导出与工程备份包。

## 安全、数据完整性与工程治理

- **无损数据库升级**：Room v6（`huangguo_comic.db`）内置 `MIGRATION_1_2` 至 `MIGRATION_5_6` 显式幂等迁移路径与 `task_logs` 级联清理，避免版本升级误清用户数据。
- **网络安全与凭据脱敏**：默认全局禁明文（`network_security_config.xml`），`ImageGenerationService` 与 `LanOnlyCleartextInterceptor` 全面封堵回环/私网/云元数据（`169.254.0.0/16` 等）SSRF；脱敏配置导出、诊断包与崩溃日志自动过滤 API Key、Bearer/Basic Token 及 S3/OSS/COS 预签名查询参数；Android Keystore 别名失效自动重置重试恢复；Auto Backup 与设备迁移均排除 `sharedpref`。
- **生产前预检**：全空云端 API Key 自动判定不可云端生产，防止未配置凭据误报就绪。

## 环境要求与构建

- **Android 支持**：Android 8.0 (`minSdk = 26`) ~ Android 15 (`targetSdk = 35` / `compileSdk = 35`)
- **构建环境**：JDK 17、Gradle 8.9
- **常用命令**：
  ```bash
  ./gradlew testDebugUnitTest          # 运行单元测试与 Compose UI 测试
  ./gradlew assembleDebug              # 构建 Debug APK
  ./gradlew lintDebug assembleRelease  # 运行 Lint 与未混淆 Release 构建
  ```
- **GitHub Actions CI**：推送至 `main`、`master` 或 `feat/comic-studio-only` 分支（或手动触发 `workflow_dispatch`）将自动执行单元测试、Debug/Release 构建与 Lint 检查，并产出 `huangguo-comic-debug-apk` 构建产物。
- **最新构建验证（`feat/comic-studio-only`）**：
  - 状态：**通过**（[Run #50026391285](https://github.com/lmx001lmx/project/actions/runs/50026391285)，基于 `b0301b8`）
  - 单元测试：`710 / 710` 全部通过（`testDebugUnitTest`）
  - 构建与 Lint：`assembleDebug`、`lintDebug`、`assembleRelease` 均通过（0 错误）
  - 可下载产物：`huangguo-comic-debug-apk`（约 17.6 MB）、`unit-test-reports`、`android-lint-reports`

## 模块结构（13 个 Gradle 模块）

工程由 `:app`、五个 `:feature` 界面模块、`:engine` 和六个 `:core` 库组成（已完整移除原音视频合成 `:core:media` 与播放时间轴 `:feature:playback` 模块，并将存储空间守卫、原子写入与导出辅助收敛至 `:core:model`）。

- **`:core:*`**：`:core:model`、`:core:domain`、`:core:database`（Room v6 `huangguo_comic.db`）、`:core:agent`、`:core:comic`、`:core:design`
- **`:engine`**：应用依赖装配、仓库、LLM/生图/视觉模型服务、Agent 执行、漫画管线与后台队列 Worker
- **`:feature:*`**：`:feature:director`、`:feature:comic`、`:feature:studio`、`:feature:queue`、`:feature:settings`
- **`:app`**：应用入口、4 Tab 导航（`AI漫改 / 漫画书架 / 队列 / 模型`）、打包与单元测试

完整模块职责见 [HANDOFF.md](HANDOFF.md)。
