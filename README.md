<img src="assets/icon.svg" width="64" height="64" alt="">

# 小说 AI 漫画工作台 (Android)

[![Android CI & APK Build](https://github.com/lmx001lmx/project/actions/workflows/android-build.yml/badge.svg?branch=main)](https://github.com/lmx001lmx/project/actions/workflows/android-build.yml)

面向**长篇小说 → 忠实原著 AI 漫画创作与多格式发行**全生命周期的原生 Android 对话式 AI 漫画工作台（Kotlin + Jetpack Compose + Material 3 + Room v8 + WorkManager + DataStore + OkHttp + Coil）。

工程主流程聚焦**AI 漫画工作台**，旧短剧数据字段保留兼容，采用 **「对话式 Agent 总脑 + 方案 C『暖纸书卷』」** 前端架构（`#FBF8F3` 暖纸底色、`#FFFFFF` + `#E8E1D5` 细暖边框卡片、`#C05A3B` 陶土主色、`#F6E4D4` 暖杏用户气泡、`#231F1B` 暖墨正文）：用户以自然语言下发漫画改编任务，由 **Agent 总脑**自主编排技能、工具、生产前预检、视觉质检与生图模型完成从原著导入、角色/场景设定、分镜改编、分格绘制、局绘精修到漫画排版与 PDF/CBZ/长条图导出的全链路交付；同时保留完整工作台（`AI漫改 / 漫画书架 / 队列 / 模型`）作为辅助细调界面，支持条漫 (`9:16`)、页漫 (`3:4`)、横版 (`16:9`) 与方图 (`1:1`) 画幅。

## 核心能力

### 1. 对话式 Agent 总脑（四槽位模型编排与持久化技能库）
- **多协议总脑引擎 (`NovelAgentCore` + `NovelAgentClient`)**：原生支持 **OpenAI Chat Completions**、**Anthropic `/v1/messages`**、**Gemini `:generateContent`** 三套 Function Calling 协议，统一调度 **总脑 (`DIRECTOR`) / 编剧 (`SCRIPT`) / 生图 (`IMAGE`) / 视觉质检 (`VISION`)** 四大漫画槽位模型，支持瞬时网络/限流重试与熔断保护。
- **五档思考模式** 支持按模型独立开关 Thinking（`Low / Medium / High / XHigh / Max`），并自动保证 Anthropic 的 `max_tokens > budget_tokens`。
- **费用统计** 显示实际花费、剩余预估和预计总费用，支持导出实际花费账本。生成无需预算审批，覆盖和删除操作仍需确认。
- **持久化技能库 (`AgentSkillStore`)**：支持 Markdown + YAML frontmatter 格式的 `SKILL.md` 原子持久化与路径穿越防护，采用懒加载与后台 IO 预热实现应用冷启动零主线程磁盘 I/O。
- **上下文压缩与会话持久化 (`AgentContextCompactor` + `AgentSessionStore`)**：发送时保留完整上下文，不自动压缩或按固定容量删历史；可在总控模型配置的高级设置中自由设置手动压缩目标（字符数），点击对话中的压缩按钮后仅缩减模型请求视图。完整会话历史、原生协议回放与工具参数仍保存在磁盘；手动压缩超限时先剥离请求视图中的原生回放，保留对应正文、工具结果与产物路径，具备损坏会话文件自动隔离能力。

### 2. 长篇小说整本导入与忠实原著分镜改编
- **多格式整本解析与智能编码识别**：支持 `.txt` / `.epub` / `.docx` / `.md` / `.html` 导入及系统分享直达，自动识别 UTF-8 / GB18030 / GBK / UTF-16 / UTF-32 编码，支持无后缀文件按 MIME 识别、多 spine EPUB 长节自动切分与 URI 持久化读权限。
- **超长单章忠实拆镜与质量检查**：超长单章自动按段落分段忠实拆镜；内置离线**原著忠实度核对 (`NovelFidelityChecker`)**、**跨章剧情记忆 (`storyMemorySummary`)**、**全书设定圣经 (Story Bible)**、提示词长度提醒与手动缩短 (`PromptSafetyLintChecker`) 及分镜景别节奏分析 (`ShotPacingAndVarietyAnalyzer`)。

### 3. 角色、场景资产库与视觉一致性
- **从小说自动提取人物与场景**：支持在「全书设定圣经」中分批提取人物与场景，自动标记待确认角色，支持重复角色合并、登场章节索引与孤儿资产安全扫描清理。
- **角色三视图与场景锚点锁定**：支持生成角色定妆照、**角色四视角三视图设定表**与场景概念图；`PromptCompiler` 与 `ComicGenerationPipeline` 自动按分格实际出场角色注入外貌/服装/场景一致性锚点（空景镜头不误注角色）。

在「视觉圣经」中可以设置以下参考，保存后用于下一次绘制，不会自动重画已有成图：

- **状态 / 服装变体**：为锁定的角色添加造型描述和参考图，例如战损、少年时期。范围 `1-3,5:2-4` 表示第 1 至 3 章，以及第 5 章的第 2 至 4 格。分话沿用原章号，格号从 1 开始，调整分镜顺序后按新格号匹配。分格规则优先于章节规则，同级取列表中靠前的变体，未命中时使用无范围的默认造型。
- **道具**：为武器、信物等保存描述和参考图。留空范围时按画面提示词中的名称或锁定场景的道具清单匹配；指定范围时只在该范围注入。
- **画风锁**：填写提示词和/或绑定 1–3 张图。范围留空应用全书；用卷名创建另一个包并填写章节范围（如 `21-40`），即可覆盖该卷。可关闭画风包而不删除。
- **携带上一格成图作为参考**：默认关闭。开启后，同话分格按顺序绘制，上一格可用时会将无字底图作为额外参考发送给生图服务；不跨话、不跳过缺图去找更早的格子。使用本地图需要配置图床，模型需支持多图参考。

### 4. AI 漫画分格绘制、局绘精修与多格式发行
- **边读边修**。条漫、页漫或大图中点「标记待修」，可选填批注。顶部「待修」汇总本话分格，可带着批注进入局部重绘或单格重绘。标记和浏览清单免费，确认执行重绘才会调用模型。复核后点「已解决」移出清单。
- **条漫续读**。自动记录首个可见分格和格内像素偏移。重新打开时恢复原位置，调整顺序时跟随原分格。删除该格或切换阅读格式会重置偏移。指定分格跳转时从格顶开始。
- **双栏精编**。可用宽度达到 760 dp 时，左侧显示分镜、台词气泡数和待修批注，右侧显示画面。点分镜可拖动气泡、调整尾针并实时预览合成效果。切换分格前可保存草稿或继续编辑。窗口变窄或进入沉浸阅读时隐藏分镜栏。
- **整话气泡智能避让**：出图后在章节菜单执行。设备本地检测人脸与高细节区域，按导出画幅重排气泡，保留尾针与拟声词，可整话撤销。漫画脸可能漏检，建议在整页校样中复核。
- **分格特效**：编辑分格时可独立开关速度线、集中线、网点，选择拟声词可调字体、倾角和描边。用「真图样张」预览，保存后重新导出即可，不改底图。
- **条漫 / 页漫双模式排版 (`:core:comic` + `:feature:comic`)**：支持条漫连续长图与多格页漫布局、日漫 RTL 竖排气泡（含普通/喊叫/低语/拟声词）与旁白框可视化拖拽编辑、单格重绘、行级流式低内存区域局绘（`ComicRegionEditSupport`）与缺失分格批量补绘。
- **多候选视觉质检与后台批量队列**：支持 `VISION` 视觉模型候选图评分与自动修复（修复失败自动保留首轮已付费成图），结合 WorkManager 后台批量改编 (`MODE_BATCH_ADAPT_CHAPTERS`) / 批量漫画生成 (`MODE_BATCH_COMIC`) 实现断点续传。
- **多格式导出与跨设备备份**：支持同时导出漫画 **PDF** 与 **CBZ**（超千页自动动态补零排序）、高清长图/单页图片 IO 线程安全中转分享，以及加密 `.hgcfg` 配置导入导出与工程备份包。

## 安全、数据完整性与工程治理

- **无损数据库升级**：Room v8（`huangguo_comic.db`）内置 `MIGRATION_1_2` 至 `MIGRATION_7_8` 显式幂等迁移路径与 `task_logs` 级联清理，避免版本升级误清用户数据。
- **网络访问与凭据脱敏**：支持 HTTP/HTTPS、内网模型与内网媒体下载，保留系统 TLS 证书验证、媒体响应体大小限制及带认证请求的跨站重定向保护；脱敏配置导出、诊断包与崩溃日志自动过滤 API Key、Bearer/Basic Token 及 S3/OSS/COS 预签名查询参数；Auto Backup 与设备迁移均排除 `sharedpref`。
- **生产前预检**：全空云端 API Key 自动判定不可云端生产，防止未配置凭据误报就绪。

## 环境要求与构建

- **Android 支持**：Android 8.0 (`minSdk = 26`) ~ Android 15 (`targetSdk = 35` / `compileSdk = 35`)
- **构建环境**：JDK 17、Gradle 8.9
- **常用命令**：
  ```bash
  ./gradlew testDebugUnitTest          # 运行单元测试与 Compose UI 测试
  ./gradlew assembleDebug              # 构建 Debug APK
  ./gradlew lintDebug lintRelease assembleRelease  # 运行 Debug/Release Lint 与启用 R8 混淆、资源压缩的 Release 构建
  ```
- **GitHub Actions CI**：推送至 `main`、`master` 或 `feat/comic-studio-only` 分支、向这些分支发起 PR，或手动触发 `workflow_dispatch`，将自动执行单元测试、Debug/Release 构建与 Debug/Release Lint 检查，并产出 `huangguo-comic-debug-apk`、`unit-test-reports`、`room-schemas` 与 `android-lint-reports`。
- **构建验证与下载**：以 [GitHub Actions](https://github.com/lmx001lmx/project/actions/workflows/android-build.yml) 中对应提交的运行结果和产物为准，历史通过记录不代表当前工作区改动已经验证。

## 模块结构（13 个 Gradle 模块）

工程由 `:app`、五个 `:feature` 界面模块、`:engine` 和六个 `:core` 库组成（已完整移除原音视频合成 `:core:media` 与播放时间轴 `:feature:playback` 模块，并将存储空间守卫、原子写入与导出辅助收敛至 `:core:model`）。

- **`:core:*`**：`:core:model`、`:core:domain`、`:core:database`（Room v8 `huangguo_comic.db`）、`:core:agent`、`:core:comic`、`:core:design`
- **`:engine`**：应用依赖装配、仓库、LLM/生图/视觉模型服务、Agent 执行、漫画管线与后台队列 Worker
- **`:feature:*`**：`:feature:director`、`:feature:comic`、`:feature:studio`、`:feature:queue`、`:feature:settings`
- **`:app`**：应用入口、4 Tab 导航（`AI漫改 / 漫画书架 / 队列 / 模型`）、打包与单元测试

完整模块职责见 [HANDOFF.md](HANDOFF.md)。
