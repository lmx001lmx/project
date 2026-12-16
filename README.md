<img src="assets/icon.svg" width="64" height="64" alt="">

# 小说 AI 漫画工作台 (Android)

面向**长篇小说 → 忠实原著 AI 漫画创作与多格式发行**全生命周期的原生 Android 对话式 AI 漫画工作台（Kotlin + Jetpack Compose + Material 3 + Room v6 + WorkManager + DataStore + OkHttp + Coil）。

采用 **「对话式 Agent 总脑 + 方案 C『暖纸书卷』」** 前端架构（`#FBF8F3` 暖纸底色、`#FFFFFF` + `#E8E1D5` 细暖边框卡片、`#C05A3B` 陶土主色、`#F6E4D4` 暖杏用户气泡、`#231F1B` 暖墨正文）：用户以自然语言下发漫画改编任务，由 **Agent 总脑**自主编排技能、工具、生产前预检、视觉质检与生图模型完成从原著导入、角色/场景设定、分镜改编、分格绘制到漫画排版与 PDF/CBZ/长条图导出的全链路交付；同时保留完整工作台（AI漫改 / 漫画书架 / 队列 / 模型）作为辅助细调界面，支持条漫 (`9:16`)、页漫 (`3:4`)、横版 (`16:9`) 与方图 (`1:1`) 画幅。

## 核心能力

### 1. 对话式 Agent 总脑（四槽位模型编排与持久化技能库）
- **多协议总脑引擎 (`NovelAgentCore` + `NovelAgentClient`)**：原生支持 **OpenAI Chat Completions**、**Anthropic `/v1/messages`**、**Gemini `:generateContent`** 三套 Function Calling 协议，统一调度 **总脑 (`DIRECTOR`) / 编剧 (`SCRIPT`) / 生图 (`IMAGE`) / 视觉质检 (`VISION`)** 四大漫画槽位模型。
- **五档思考模式与灵活 Max Tokens**：支持按模型独立开关 Thinking（`Low / Medium / High / XHigh / Max`）与可留空的 `max_tokens` 输出预算控制。
- **持久化技能库 (`AgentSkillStore`)**：支持 Markdown + YAML frontmatter 格式的 `SKILL.md` 原子持久化与路径穿越防护，内置漫画创作技能并自动注入总脑上下文。
- **上下文自动压缩与会话持久化 (`AgentContextCompactor` + `AgentSessionStore`)**：自动折叠历史轮次并保留完整 `tool_call / tool_result` 配对，支持全文检索、按时间分组与批量管理。

### 2. 长篇小说整本导入与忠实原著分镜改编
- **多格式整本解析与系统直达**：支持 `.txt` / `.epub` / `.docx` / `.md` / `.html` 导入及系统分享直达，内置网文杂质清洗、短章自动合并、在线原著校对、拆章/合章与批量管理。
- **超长单章忠实拆镜与连贯性控制**：超长单章自动按段落分段忠实拆镜；内置离线**原著忠实度核对 (`NovelFidelityChecker`)**、**跨章剧情记忆 (`storyMemorySummary`)**、**全书设定圣经 (Story Bible)**、跨章服化道/状态连续性追踪与项目级负向词/风格锚定。

### 3. 角色、场景资产库与视觉一致性
- **从小说自动提取人物与场景**：支持在「全书设定圣经」中分批提取人物与场景，自动标记待确认角色，支持重复角色合并、登场章节索引与孤儿资产扫描清理。
- **角色设定图与三视图**：支持生成角色定妆照、**角色四视角三视图设定表**与场景概念图，结合 `PromptCompiler` 将外貌锚点、服装状态、场景环境与 Story Bible 自动注入生图提示词。

### 4. AI 漫画分格绘制、视觉质检与多格式发行
- **条漫 / 页漫双模式排版 (`:core:comic` + `:feature:comic`)**：支持条漫连续长图与多格页漫布局、对白气泡与旁白框编辑、单格重绘与缺失分格批量补绘。
- **多候选视觉质检与后台批量队列**：支持 `VISION` 视觉模型候选图评分与 WorkManager 后台批量改编 (`MODE_BATCH_ADAPT_CHAPTERS`) / 批量漫画生成 (`MODE_BATCH_COMIC`)，具备断点续传与预算硬熔断保护。
- **多格式导出与备份**：支持导出漫画 **PDF**、**CBZ**、高清长图/单页图片分享，以及加密 `.hgcfg` 配置导入导出与跨设备工程备份包。

## 环境要求与构建

- **Android 支持**：Android 8.0 (`minSdk = 26`) ~ Android 15 (`targetSdk = 35` / `compileSdk = 35`)
- **构建环境**：JDK 17、Gradle 8.9
- **常用命令**：
  ```bash
  ./gradlew testDebugUnitTest          # 运行单元测试与 Compose UI 测试
  ./gradlew assembleDebug              # 构建 Debug APK
  ./gradlew lintDebug assembleRelease  # 运行 Lint 与未混淆 Release 构建
  ```

## 模块结构（13 个 Gradle 模块）

工程由 `:app`、五个 `:feature` 界面模块、`:engine` 和六个 `:core` 库组成（已完整移除原音视频合成 `:core:media` 与播放时间轴 `:feature:playback` 模块，并将存储空间守卫、原子写入与导出辅助收敛至 `:core:model`）。

- **`:core:*`**：`:core:model`、`:core:domain`、`:core:database`（Room v6 `huangguo_comic.db`）、`:core:agent`、`:core:comic`、`:core:design`
- **`:engine`**：应用依赖装配、仓库、LLM/生图/视觉模型服务、Agent 执行、漫画管线与后台队列 Worker
- **`:feature:*`**：`:feature:director`、`:feature:comic`、`:feature:studio`、`:feature:queue`、`:feature:settings`
- **`:app`**：应用入口、4 Tab 导航（`AI漫改 / 漫画书架 / 队列 / 模型`）、打包与单元测试

完整模块职责见 [HANDOFF.md](HANDOFF.md)。
