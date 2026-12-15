<img src="assets/icon.svg" width="64" height="64" alt="">

# 小说 AI 影视工作台 (Android)

面向**长篇小说 → 忠实原著真人 AI 长视频**全生命周期的原生 Android 对话式 AI 影视制片工作台（Kotlin + Jetpack Compose + Material 3 + Media3 ExoPlayer / Transformer + Room v5 + WorkManager + DataStore + OkHttp）。

采用 **「对话式 Agent 总脑 + 方案 C『暖纸书卷』」** 前端架构（`#FBF8F3` 暖纸底色、`#FFFFFF` + `#E8E1D5` 细暖边框卡片、`#C05A3B` 陶土主色、`#F6E4D4` 暖杏用户气泡、`#231F1B` 暖墨正文）：用户以自然语言下发制片任务，由 **Agent 总脑**自主编排技能、工具、生产前预检、成片质检与生图/视频/配音/视觉模型完成全链路交付；同时保留完整工作台（项目书架 / 生成队列 / 模型与配置）作为辅助细调界面，默认输出 `16:9` 宽屏影视画幅（支持 `21:9` 电影宽银幕与 `9:16` 竖屏）。

## 核心能力

### 1. 对话式 Agent 总脑（工具、技能、检查与多模型编排）
- **多协议总脑引擎 (`NovelAgentCore` + `NovelAgentClient`)**：原生支持 **OpenAI Chat Completions**、**Anthropic `/v1/messages`**、**Gemini `:generateContent`** 三套 Function Calling 协议，并统一调度 **总脑 (`DIRECTOR`) / 编剧 (`SCRIPT`) / 生图 (`IMAGE`) / 视频 (`VIDEO`) / 配音 (`VOICE`) / 视觉质检 (`VISION`)** 六大槽位模型。支持 Vision 图片安全缩放、连续 4 次失败自动熔断、`tool_call_id` 去重、协程取消透传与按人审策略自动暂停（默认仅在「角色定妆照确认」与「预算触达上限」暂停，其余环节全自动推进）。
- **五档思考模式** 新建配置和厂商预设默认关闭思考，已有设置保持不变。任何模型 ID 均可在模型编辑页或总控导演卡片手动开启 Thinking，并选择 **Low / Medium / High / XHigh / Max**。OpenAI 兼容接口发送 `reasoning_effort`，Gemini 和 Anthropic 发送对应的思考预算。服务商决定实际支持的参数和档位。
- **Max Tokens 可留空** 在「编辑当前模型 → 高级参数」中清空并保存，重新打开时仍显示空白。导演对话、编剧和视觉质检均按所选模型配置请求。留空时 OpenAI 兼容接口和 Gemini 省略输出上限，Anthropic 要求 `max_tokens`，默认使用 `4096`，开启思考时取 `4096` 与思考预算加一中的较大值。填写正整数时原样发送，取消原有的 `131072` 上限。Anthropic 要求显式上限大于思考预算，否则可能拒绝请求。
- **持久化技能库 (`AgentSkillStore`)**：支持 Markdown + YAML frontmatter 格式的 `SKILL.md` 原子持久化与路径穿越防护，内置 4 套影视导演技能（`novel-to-cinema-pipeline`、`character-consistency-audit`、`cinematic-storyboard-polish`、`episode-quality-gate`），自动将启用技能目录注入总脑系统提示词；可在「技能管理」页实时启停、编辑、新建或重置内置技能。
- **生产前预检与章节质检 (`AgentQualityInspector` + `NovelAgentSkillAndCheckTools`)**：向总脑暴露 6 个一等工具——`list_skills`、`load_skill`、`save_skill`、`preflight_check_production`（检查各槽位模型、密钥与预算上限）、`inspect_episode_quality`（逐镜校验首帧/视频本地文件完整性、失败镜与 `readyToAssemble` 门禁）、`regenerate_shot_media`（按需单镜重生成首帧/视频/配音）。
- **上下文自动压缩与会话持久化 (`AgentContextCompactor` + `AgentSessionStore`)**：基于 token / 字符预算自动折叠历史轮次，保留最近消息与完整 `tool_call / tool_result` 配对，支持顶部快捷手动压缩；会话文件采用 `.tmp` 原子替换与损坏 JSON 自动隔离，抽屉支持全文检索、按时间分组（今天 / 昨天 / 7 天内 / 更早）与多选批量删除。
- **暖纸书卷对话工作台 (`ui/agent/`)**：包含对话主界面（顶部 `☰` 抽屉 / 标题 / 设定·工作台·设置、可点击模型状态条、快捷工具条 `技能 / 监控 / 压缩`、实时执行卡、成片快捷播放导出条、28dp 胶囊输入框）、**7 阶段流水线监控面板 (`AgentPipelineStatusSheet`)**、**工具调用详情弹窗 (`AgentToolDetailDialog`)**、**技能管理页 (`AgentSkillsScreen`)**、**统一设置中枢 (`AgentSettingsHubScreen`)** 与双 Tab「场景分配 | 模型库」模型配置中心。

### 2. 长篇小说整本导入、有声书切镜与忠实原著拆镜
- **多格式整本解析与系统直达**：支持 `.txt` / `.epub` / `.docx` / `.md` / `.html` 导入及微信/文件管理器 `ACTION_VIEW`、`ACTION_SEND` 分享直达，内置 ZIP 魔数路由与防 Zip Slip / Zip Bomb 校验、网文杂质清洗、短章自动合并、在线原著校对、对半拆章、与下章合并及批量删章。
- **Audio-First 有声书自动切镜 (`AudioFirstChapterSplitter`)**：纯端侧支持**模式 A（SRT/LRC 字幕时间码智能合并）**与**模式 B（16-bit PCM WAV 流式静音能量自动切分）**，精确裁切分镜配音 `.wav` 并自动生成带景别/运镜交替的分镜草案入库。
- **超长单章忠实拆镜与连贯性控制**：`> 3,200` 字超长单章自动按段落分段忠实拆镜；内置离线**原著忠实度核对**、**跨章剧情记忆 (`storyMemorySummary`)**、**全书设定圣经 (Story Bible)**、跨集服化道/伤痕/天气连续性追踪，以及项目级**多音字读音词典、全局负向词、片头/片尾视频挂载、风格情绪板与全局 Seed 锚定**。

### 3. 角色、场景资产库与视觉一致性
- **从小说自动提取人物与场景** 在项目的「全书设定圣经」里分批提取。离线时结合说话人、自我介绍、称呼和反复出现的人物动作识别姓名。编剧模型返回摘要时，只有本批原文里出现过的姓名才可从摘要补入角色库。新角色标为「待确认」。旧版本地提取过的章节可再点一次在本机重提，已有角色与场景保留。旧卡片若提示「疑似正文片段」，请核对原文后再删除。
- **角色与场景管理**：支持按画幅一键生成角色定妆照、**角色四视角三视图设定表（含端侧离线绘制兜底）**与场景概念图、重复角色合并（自动迁移分镜引用）、角色登场章节索引、智能角色分音色、**角色独立语速控制 (`0.75x–1.35x`)**、场景时段变体派生，以及孤儿/未引用资产扫描与一键清理。
- **全链路提示词编译 (`PromptCompiler`)**：自动注入角色外貌与服装锚点、**三视图多角度一致性约束**、场景环境、Story Bible、风格情绪板/全局 Seed 与自定义负向词，支持单镜最终提示词预演与云端过审自检。

### 4. 分镜精剪、导演审片闭环与多轨合成
- **精细化分镜工作流**：支持分镜状态筛选、**导演审片批注与「仅看待返修」筛选**、**章节分镜版本快照（每章 5 版）与一键回滚**、**步进式撤销/重做栈**、**跨集/全书分镜提示词批量查找替换**、单镜配音试听、克隆分镜、绑定本地视频、承接上一镜尾帧、**任意时间戳精准抽帧设下镜首帧**、Take 历史对比回滚以及定稿锁定。
- **审片与时间轴**：内嵌 `InlineCinemaPreviewPlayer`（支持单成片与分镜序列连续预演、裁剪、配音偏移、字幕、BGM 闪避、进度拖动、`0.75x–2.0x` 倍速、`±5s` 快进退与底部快捷「记批注」）与四轨 `VisualTimelineEditor`（双向 Trim、播放头同步与缩放）。
- **端侧多轨混剪 (`EpisodeMediaComposer`)**：支持**动态时间包络人声闪避**、BS.1770-4 响度分析与母线 `-1.0 dBTP` 真峰值限幅、**SHA-256 渲染指纹秒级缓存复用**、`720p 快速审片` / `1080p 电影正式版` 画质档位、智能重构图 (`CENTER_CROP` / `BLUR_PILLARBOX` / `OFFSET_CROP`)、角落审片水印、片头片尾视频拼接、底部电影字幕、章节片头卡、胶片调色、2.5D Ken Burns 动效、音画时长自检校准与渲染期屏幕常亮，内置多情绪 BGM 与 **11 种端侧音效**。

### 5. 多格式成片交付与跨设备迁移 v2
- 支持单集/多集 MP4 导出至系统相册、**单章与多章合集剪映草稿 `.zip`**、**FCPXML 1.10 自包含工程 `.zip`**（达芬奇 / Final Cut Pro）、**有声剧 `.wav + .lrc`**、`.srt` / `.ass` / `.vtt` 字幕及修改后 SRT 回导、图文分镜导演表 `.html` / `.pdf`、横屏合集封面与**多平台发布运营物料包**。
- **跨设备工程包 `.zip` v2**：向下兼容 v1，除 Room v5 全字段与媒体资产外，完整无损迁移读音词典/负向词/片头片尾、分镜锁定、章节 BGM、Take 历史、审片批注、角色三视图、连续性台账、实际成本账本与上次活跃章节，并附带流式 SHA-256 校验、全量 ID 重映射与防 Zip Slip 校验。

### 6. 多 AI 引擎对接、熔断路由与后台连制
所有 API Key 均经 `AndroidKeyStore` AES-256-GCM 加密存储于 `SecureConfigStore`：
- **7 大视频引擎适配器**：即梦 / 火山方舟 Seedance、可灵 AI (Kling，支持 AK+SK 自动签发 HS256 JWT)、海螺 AI (MiniMax Hailuo)、通义万相 (DashScope Wanx)、Runway Gen-3 / Gen-4、自定义 REST / 中转网关，以及免 Key **本地演练合成引擎**。
- **生产管控与后台队列**：全量连通性实测、**视频 API 熔断器与 `HALF_OPEN` 单飞探测路由**、一键切换「低成本草稿 / 电影精制」档位、并发限流 (`1..3`) 与 `429/503` 指数退避、下载质检与备用引擎容灾、逐次提交 JSONL **实际成本账本**、加密 `.hgcfg` 换机配置导入导出、一键脱敏诊断包、WorkManager Android 14/15 前台保活连制与**预算硬熔断**。

## 环境要求与构建

- **Android 支持**：Android 8.0 (`minSdk = 26`) ~ Android 15 (`targetSdk = 35` / `compileSdk = 35`)
- **构建环境**：JDK 17、Gradle 8.9
- **Release 正式签名环境变量（可选）**：`RELEASE_STORE_FILE`、`RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`（未提供时自动回退至 `app/debug.keystore`）。Release 默认关闭 R8 混淆、代码裁剪与资源压缩，以缩短构建时间。
- **常用命令**：
  ```bash
  ./gradlew testDebugUnitTest   # 运行全部单元测试与 Compose UI 测试
  ./gradlew assembleDebug       # 构建 Debug APK
  ./gradlew lintDebug assembleRelease # 运行 Lint 与未混淆 Release 构建
  ```

## 模块结构

工程由 `:app`、六个 `:feature` 界面模块、`:engine` 和七个 `:core` 库组成。`:app` 负责应用入口、导航和打包，`:core:design` 提供暖纸主题与公共组件。导演对话、漫画、工作台、播放与时间线、队列和模型设置分别位于 `feature/director`、`feature/comic`、`feature/studio`、`feature/playback`、`feature/queue` 和 `feature/settings`。数据库迁移与历史 schema 位于 `core/database`。完整依赖表和文件位置见 [模块架构](HANDOFF.md#2-核心目录与模块架构)。

## 云端 CI 编译与 APK 获取

仓库已配置 GitHub Actions 工作流 [`.github/workflows/android-build.yml`](.github/workflows/android-build.yml)。每次推送到 `main` 分支后，云端自动执行全部单元测试 (`testDebugUnitTest`)、`lintDebug`、`assembleRelease` 并打包 `app-debug.apk` 上传至 Actions Artifact (`huangguo-drama-debug-apk`)。

> 详细目录架构、对话式 Agent 总脑设计、Room v5 约束、工程避坑规范与最新 CI 验收记录请参阅 [项目交接文档 (`HANDOFF.md`)](HANDOFF.md)。
