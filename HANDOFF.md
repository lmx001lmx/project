# 小说 AI 影视工作台 — 项目交接文档 (Handoff)

> 2026-12-16 · [项目主分支](https://github.com/lmx001lmx/project/tree/main) · **最近通过验收的代码**为 [`dfb4f4a`](https://github.com/lmx001lmx/project/commit/dfb4f4a7e08e8187891db2ddf76490fd3a6f1025)。[GitHub Actions #207](https://github.com/lmx001lmx/project/actions/runs/49625820711) 的 1,695 项测试全部通过，Lint 无错误，Debug 与关闭 R8 的 Release 均打包成功。工程保留 15 个模块和 Room `version = 5`。双语字幕 LLM 自动翻译仍排除在范围外。

## 1. 项目概览

* **应用定位**：**对话式 Agent 总脑驱动的长篇小说 → 忠实原著真人 AI 长视频工作台**（`小说 AI 影视工作台`）。用户直接以自然语言向总脑下发任务，总脑（`Slot.DIRECTOR`）自主调用工具、加载/保存技能（`SKILL.md`）、执行生产前预检与章节质量门禁，并调度 `SCRIPT / IMAGE / VIDEO / VOICE / VISION` 槽位模型完成从小说解析、定妆照/三视图生成、分镜视频生成到多轨混剪交付的全流程；同时保留完整工作台（书架 / 队列 / 模型与配置）用于细粒度精剪与运维。
* **视觉体系**：**方案 C「暖纸书卷」(Warm Paper)**（对齐 `Lg-android-shelz` 原生对话架构：`#FBF8F3` 暖纸底色、`#FFFFFF` + `#E8E1D5` 细暖边框卡片、`#C05A3B` 陶土主色、`#F6E4D4` 暖杏用户气泡、`#EFE7DA` 沙色快捷芯片、`#231F1B` 暖墨正文、`#2E7D6B` 青瓷成功态、`#B83B2E` 绯红中止/告警态）。
* **默认审批策略 (`AgentApprovalPolicy`)**：默认仅在两处暂停等待人工确认——（1）角色定妆照生成完成后（`pauseAfterCharacterPortraits = true`）；（2）成本触发预算上限时（`pauseOnBudgetLimit = true`）；其余环节全自动推进（`pauseAfterChapterStoryboard = false`）。
* **Package / Application ID**：`com.huangguo.drama`
* **系统支持**：Android 8.0 (`minSdk = 26`) ~ Android 15 (`targetSdk = 35` / `compileSdk = 35`)
* **代码规模** 共 609 个 Kotlin 文件，其中 388 个位于主源码目录，221 个位于单元测试与 Compose UI 测试目录。

## 2. 核心目录与模块架构

工程包含 15 个 Gradle 模块。查找文件时先按下表确定模块目录，再进入 `src/main/java/com/huangguo/drama/`。例如，`AgentSessionStore.kt` 位于 `core/agent`，调用它的 `NovelAgentCore.kt` 位于 `engine`。两者保留原有 `com.huangguo.drama.agent` 包名。

| 模块 | 职责 | 直接依赖的项目模块 |
| --- | --- | --- |
| `:core:model` | 领域模型、共享配置、归档上限、局域网策略和协程取消处理 | 无 |
| `:core:domain` | 小说解析、忠实度、成本账本分析、搜索和分镜分析 | model |
| `:core:database` | Room、迁移、种子数据与 Keystore | model |
| `:core:agent` | 模型档位、会话、技能、上下文压缩、分镜审批与可注入后端接口 | model、domain |
| `:core:media` | 音视频混剪、字幕、水印、时间线与导出 | model、database |
| `:core:comic` | 漫画改编、书库、画页、质检、批次断点、发行与分享 | model、agent、media |
| `:core:design` | 暖纸主题、图标和共用 Compose 组件 | model |
| `:engine` | 应用依赖装配、仓库、模型服务、Agent 执行、漫画生成、导入与后台任务 | 除 design 外的 6 个 core 模块 |
| `:feature:comic` | 漫画创作、书库、阅读、编辑与发行界面 | engine、model、core:comic、design |
| `:feature:director` | 导演会话、审批、技能、模型路由与漫画入口 | feature:comic、engine 和 7 个 core 模块 |
| `:feature:playback` | 预览播放、音轨、时间线编辑与交互控件 | engine、model、media、design |
| `:feature:studio` | 书架、项目工作台、剧本、素材、分镜、成片与导出 | feature:playback、engine、model、domain、database、media、design |
| `:feature:queue` | 后台生成队列、任务状态条与断点展示 | engine、model、design |
| `:feature:settings` | 模型配置、成本治理、诊断和存储管理 | engine、model、domain、database、media、design |
| `:app` | `MainActivity`、`StudioRouteHost`、应用资源、签名、打包与跨模块回归测试 | 全部库模块 |

### 改动规则

- `HuangguoRootApp` 在 `:app` 中管理导航和跨页面状态。导演任务、文件选择器、书架进行中的操作与队列观察保留在根界面作用域内。各页面通过回调请求导航。
- 功能模块间只有两条单向依赖，分别是导演调用漫画界面、工作台调用播放和时间线控件。共享组件放入 `:core:design`。队列和书架共用的 `DestructiveActionDialog` 在设计库中，断点读写桥接 `QueueCheckpoints.kt` 在队列模块中，两者均保留 `ui.workbench` 包名。
- `ProjectStudioSessionState` 管理工作台本地交互，`AssembleFinishingUiState` 保存成片配置。应用层 `StudioEpisodeState` 按项目持有剧集选择和分析版本，切集时清空旧分析结果。
- `:core:agent` 提供 `AgentLlmBackend`，`:engine` 实现网络调用。所有模型 ID 均可手动开启思考，档位 `Low / Medium / High / XHigh / Max` 随模型配置持久化。新建配置和厂商预设默认关闭思考。OpenAI 兼容协议使用 `reasoning_effort`，Gemini 和 Anthropic 使用对应的思考预算。模型名只影响 OpenAI 输出字段与温度兼容处理。
- 模型编辑页将留空的 Max Tokens 保存为 `0`，重开时显示空白。对话、编剧和视觉质检使用相同的输出规则。OpenAI 兼容接口和 Gemini 在留空时省略输出上限，Anthropic 必填 `max_tokens`，取 `max(4096, thinkingBudget + 1)`，未启用思考时使用 `4096`。显式填写的正整数按现有 `Int` 类型保存并原样发送。上游可能拒绝不支持的档位或过小的输出预算。
- 漫画生成需要仓库、预算和请求记录，因此 `ComicGenerationPipeline` 留在 `:engine`。漫画候选图的评分断点包含已启用的思考档位，切换档位可复用已绘制的候选图并重新评分。
- Room 编译器和 KSP 参数集中在 `core/database/build.gradle.kts`，历史结构在 `core/database/schemas/`。迁移模块时保留实体、序列化类型、Worker 和反射目标的原包名。
- 各模块只在跨模块调用或集成测试需要时公开声明。对来自其他模块的可空属性，先赋给局部 `val` 再做判空。库的 Android SDK 和 JVM 版本由根构建脚本统一配置。
- 现有集成测试保留在 `app/src/test`。GitHub Actions 仍从根工程执行单测、Debug 打包、Lint 和未混淆 Release 打包；Release 默认关闭 R8 与资源压缩，因此不再执行 mapping 校验。测试及 Lint 报告路径沿用 `app/build/reports/`。

### 按 Kotlin 包查找关键实现

以下是跨模块的逻辑包索引，仅列代表性文件。

```text
com/huangguo/drama/
├── HuangguoApp.kt                        # 全局应用、手动依赖注入容器（含 AgentSkillStore / QualityBackend / ShotMediaRegenerator / NovelAgentCore 接线）、Coil 内存上限与滚动脱敏崩溃日志
├── MainActivity.kt                       # Activity 生命周期、通知权限、外部文件 Intent 与渲染期屏幕常亮
├── HuangguoRootApp.kt                    # 根界面、导演任务作用域与 NavHost
├── AppNavigation.kt                      # 标签、路由、底部导航与通知条
├── ExternalImportRoute.kt                # 文件选择、导入确认与导演会话目标校验
├── ProjectLibraryRoute.kt                # 项目创建、回收站、恢复与标签管理
├── ModelHubRoute.kt                      # 模型配置、预检、备份与诊断接线
├── StudioRouteHost.kt                    # 工作台路由与仓库接线，编辑与制作回调分别位于 StudioEditingActions 和 StudioProductionActions
├── StudioEpisodeState.kt                 # 当前剧集、撤销刷新与异步分析结果的有效期
├── StudioProjectStatus.kt                # 项目成本、预检、镜头锁与资源状态
├── ProducerDashboardState.kt             # 制片人总览的加载与跳转
├── agent/                                # 【核心】对话式 Agent 总脑引擎
│   ├── AgentModels.kt                    # 对话消息、工具调用记录、6 大模型槽位 (DIRECTOR/SCRIPT/IMAGE/VIDEO/VOICE/VISION)、模型档位、审批策略与会话状态模型
│   ├── NovelAgentCore.kt                 # 总脑 ReAct 状态机（含运行代际与互斥锁防竞态、短文本防覆写附件、审批态清理、连续 4 次失败熔断、tool_call_id 去重、技能目录注入、上下文压缩与队列消息计数）
│   ├── NovelAgentClient.kt               # 多协议 Function Calling 客户端（原生 OpenAI / Anthropic /v1/messages / Gemini :generateContent）、Vision 图片安全缩放与协程取消透传
│   ├── NovelAgentTools.kt                # 总脑核心制片工具集与 RepositoryNovelToolExecutor（小说导入、角色/场景生成、拆镜、生图、生视频、配音、合片与技能/质检工具路由）
│   ├── NovelAgentSkillAndCheckTools.kt   # 6 个一等技能与质检工具（list_skills / load_skill / save_skill / preflight_check_production / inspect_episode_quality / regenerate_shot_media）与单镜重生成适配器
│   ├── AgentSkillStore.kt                # 持久化 SKILL.md 技能库（YAML frontmatter、原子写盘、路径穿越防护、4 套内置导演技能、启用目录提示词生成）
│   ├── AgentQualityInspector.kt          # 生产前预检 (inspectProductionPreflight) 与章节质量门禁 (inspectEpisodeQuality：逐镜文件校验、缺失首帧/视频/失败镜与 readyToAssemble)
│   ├── AgentContextCompactor.kt          # Token/字符预算上下文压缩器（保留最近消息与完整工具调用对、结构化摘要、超大载荷头尾截断）
│   ├── AgentModelSlotStore.kt            # 6 槽位模型路由与 API Key 隔离存储（跨供应商 Key 防串扰、clearApiKey、Vision Key 自举、原子落盘与预算硬上限同步）
│   └── AgentSessionStore.kt              # 多会话持久化存储（.tmp 原子替换、损坏 JSON 自动隔离为 .corrupt、批量删除与私有附件级联清理、会话摘要列表）
├── ui/
│   ├── theme/Theme.kt                    # 方案 C「暖纸书卷」完整色彩与排版系统
│   ├── agent/                            # 【核心】暖纸书卷对话式前端
│   │   ├── AgentDirectorRouteHost.kt     # 总脑对话路由宿主（会话/技能/模型/工作台/队列/设置状态桥接与回调接线）
│   │   ├── AgentDirectorScreen.kt        # 8 段式暖纸对话主界面（顶栏、模型状态条、技能/监控/压缩工具条、实时执行卡、成片快捷条、暖杏气泡、工具卡、悬浮回底、28dp 胶囊输入与叠加子页保留列表滚动状态）
│   │   ├── AgentBookshelfDrawer.kt       # 侧边会话抽屉、全文检索、时间分组与批量管理
│   │   ├── AgentNovelBibleSheet.kt       # 全书设定圣经面板
│   │   ├── AgentSkillsScreen.kt          # 技能管理页（内置/自定义分区、启停开关、编辑/新建含 imePadding()、重置内置与删除自定义）
│   │   ├── AgentPipelineStatusSheet.kt   # 7 阶段流水线监控弹窗（工具并发状态条、预算进度、一键质检与暂停控制）
│   │   ├── AgentToolDetailDialog.kt      # 工具调用详情弹窗（完整入参/结果/耗时/成本/产物列表、复制与视频直播）
│   │   ├── AgentSettingsHubScreen.kt     # 统一设置中枢（模型路由、技能管理含启用计数、审批与预算策略、工作台与运维入口）
│   │   └── AgentModelSettingsScreen.kt   # 双 Tab「场景分配 | 模型库」6 槽位模型配置页
│   ├── comic/                            # 漫画书库、创作、画页阅读与编辑
│   ├── components/                       # 通用组件、海报、弹幕与矢量图标
│   ├── queue/                            # QueueObservation 观察 WorkManager，QueueRoute 连接队列操作与断点，GenerationQueueScreen 渲染列表
│   ├── models/ModelHubAndProfileScreen.kt# 6 引擎连通性实测、熔断健康面板、生产档位、并发限流、加密 .hgcfg 换机、诊断包与存储管理
│   └── workbench/                        # 专业导演工作台（项目书架、分镜工作室、内嵌审片播放器、四轨时间轴、Wave-3/Wave-8 扩展面板）
├── domain/                               # 小说多格式解析 (TXT/EPUB/DOCX/MD/HTML)、忠实度核对、预算估算与领域模型
├── data/                                 # DramaRepository、Room v5 (DramaDatabase.kt)、加密配置、跨设备 ZIP v2 备份、实际成本账本、审片批注/快照/连续性/生命周期侧车与 7 大视频适配器
├── media/                                # Media3 多轨混剪、动态闪避、LUFS/真峰值限幅、SHA-256 渲染缓存、Audio-First 切镜、智能重构图、FCPXML/剪映/PDF/发行包导出
└── work/                                 # WorkManager Android 14/15 前台保活后台连制、存储空间与预算保护（无网络/充电/电量门槛）
```

## 3. 数据库版本与硬性约束 (`DramaDatabase`, `version = 5`)

* **Room 严守 `version = 5`**：`DramaDatabase.kt` 保持 `MIGRATION_1_2` → `MIGRATION_4_5` 及轻量聚合投影，**零 Schema 变更**。
* **侧车与文件隔离**：Agent 技能库（`filesDir/agent_skills/`）、会话与附件（`agent_sessions/`）、审片批注、角色三视图、章节快照、连续性台账、风格情绪板、角色独立语速、模型路由覆盖与实际成本账本均采用原子文件 / 侧车存储（`.tmp` + 原子重命名）。
* **显式排除项**：**双语字幕 LLM 自动翻译（Bilingual Subtitle LLM Translation）** 按用户明确决定继续显式排除，严禁擅自提出或实现。
* **密钥与安全规范**：严禁将任何 GitHub PAT 写入 `.git/config`、文档、记忆或受追踪源码；推送仅通过环境变量 `GH_TOKEN` 传递。所有模型 API Key 均经 `AndroidKeyStore` AES-256-GCM 加密存储，并按槽位/供应商严格隔离。

## 4. 关键工程规范与避坑点

1. **协程取消安全与并发竞态防护**：所有 `catch` 必须优先重抛 `CancellationException`；`NovelAgentCore` 通过 `runGeneration` 与 `runMutex` 消除暂停/启动竞态，HTTP 层在协程取消时同步中止 `Call`；文件写入统一使用 `.tmp` 原子落盘，损坏 JSON 自动隔离为 `.corrupt`。
2. **多协议 Function Calling 差异**：`NovelAgentClient` 同时维护 OpenAI (`tools`/`tool_calls`)、Anthropic (`/v1/messages` `tool_use`/`tool_result`) 与 Gemini (`:generateContent` `functionCall`/`functionResponse`) 三套协议；修改工具 Schema 或消息格式时须同步覆盖 `NovelAgentClientProtocolTest`。
3. **Android 14/15 后台保活与安全解析**：`AndroidManifest.xml` 已声明 `FOREGROUND_SERVICE_DATA_SYNC` / `FOREGROUND_SERVICE_MEDIA_PROCESSING` / `POST_NOTIFICATIONS` 与 `adjustResize`；渲染期自动持有 `FLAG_KEEP_SCREEN_ON`；`.epub`/`.docx`/`.zip` 严格防范 Zip Slip、Zip Bomb 与 XXE。
4. **Compose & Robolectric 测试规范**：
   * 涉及 `Dispatchers.Main` 的 `runTest` 须配对 `Dispatchers.setMain(UnconfinedTestDispatcher())` / `Dispatchers.resetMain()`。
   * 严禁在 Material 3 `AlertDialog` 中嵌套 `verticalScroll` + `OutlinedTextField`。
   * 对话主界面通过叠加子页保留 `LazyListState` 滚动位置，切回对话时不丢失浏览进度。
5. **Release 构建与签名门禁**：`app/build.gradle.kts` 在 `release` 关闭 `isMinifyEnabled` 与 `isShrinkResources`，不再执行 R8 混淆、代码裁剪或资源压缩，以缩短构建时间；仍通过 `assembleRelease` 验证打包，并支持环境变量正式签名（缺省回退 `app/debug.keystore`）。历史 `app/proguard-rules.pro` 保留，重新启用 R8 前必须恢复其 mapping 校验。

## 5. 最新 CI 验收记录

* **全模型思考、可选输出预算及关闭 Release R8（当前代码基线）**
  * [Android CI & APK Build #207](https://github.com/lmx001lmx/project/actions/runs/49625820711) 在 `dfb4f4a7e08e8187891db2ddf76490fd3a6f1025` 上通过，任务耗时 10 分 34 秒。包含 Release 配置 `02418d7`、模型设置 `9d5026a`、回归测试修正及厂商预设与视觉质检修复 `dfb4f4a`。
  * [测试报告](https://github.com/lmx001lmx/project/actions/runs/49625820711/artifacts/16919878800) 记录 1,695 项通过、0 失败、0 忽略。覆盖自定义模型 `antigravity-bridge/gemini-4-hydrogen` 的编辑器与导演卡片、编剧执行快照、留空回显、显式大值、厂商预设及三种视觉协议。请求测试使用本地模拟响应或仅构造请求体。
  * [Lint 报告](https://github.com/lmx001lmx/project/actions/runs/49625820711/artifacts/16922140558) 记录 0 Error、0 Fatal、43 Warning、4 Information。`lintDebug`、`lintVitalRelease`、`validateSigningDebug`、`validateSigningRelease`、`assembleDebug` 和 `assembleRelease` 均通过。日志包含 `dexBuilderRelease` 和 `mergeDexRelease`，未执行 `minifyReleaseWithR8`、资源裁剪或 mapping 校验。
  * [Debug APK](https://github.com/lmx001lmx/project/actions/runs/49625820711/artifacts/16919978874) 版本 `1.1.207 (307)`，文件大小 24,913,880 字节，含 16 个 DEX。解压后的 `app-debug.apk` SHA-256 为 `21d858b804582b385348c5256f38e90e296856e8451c27e0963c675ecebbe486`。当前工作流使用默认调试签名验证 Release 打包，仅上传 Debug APK 和两份报告。

* **漫画完整生产路径、后台无设备限制与小说角色识别修复（历史基线，曾启用 R8）**：
  * **提交哈希**：`37f2bdded57a4ee2b5d50530fada7e4716840d39`（2026-12-16），包含漫画 UX `37a575a`、漫画测试兼容修正 `0632aca`、角色识别修复 `6a6c4e0` 及长动作描述说话人回归修正。
  * **CI Run**：[Android CI & APK Build #201 / #49604919251](https://github.com/lmx001lmx/project/actions/runs/49604919251) — `success`，最终 head SHA 与上述提交一致。
  * **全量测试**：`1,688 / 1,688` 通过，0 失败、0 忽略；包含漫画分镜草稿/选格出图/作品发布、后台无网络充电电量限制、截图中动作场景伪角色拦截、真实说话人识别与待确认音色回归。与旧基线不同的 9 个后台测试名均为旧设备约束行为的新行为替换，并新增 2 个排队迁移测试，没有删除既有覆盖来规避失败。
  * **编译与门禁**：15 模块 `testDebugUnitTest`、`assembleDebug`、`lintDebug`、`lintVitalRelease`、`minifyReleaseWithR8`、`assembleRelease` 与 release mapping 校验全部成功；Lint 为 0 Error / 0 Fatal（43 Warning / 4 Information，无阻断项）。608 个 Kotlin 文件独立语法检查无错误，Room 保持 `version = 5`。
  * **APK 证据**：[Debug APK #16911982760](https://github.com/lmx001lmx/project/actions/runs/49604919251/artifacts/16911982760) · [单测报告 #16912562089](https://github.com/lmx001lmx/project/actions/runs/49604919251/artifacts/16912562089) · [Lint 报告 #16912906625](https://github.com/lmx001lmx/project/actions/runs/49604919251/artifacts/16912906625)。APK `1.1.201 (301)`、24,913,880 bytes、16 DEX、SHA-256 `dda13afe516692c21df8553ca03d7cba445c5fea38d0969261e94aa97bc3f287`；v2 签名验证通过，证书、权限、features 和 launchable activity 与既有基线一致。
  * **行为说明**：后台旧策略字段只为解码兼容保留，旧约束仅迁移 `ENQUEUED` 请求，不重启 `RUNNING` 或已结束任务；长片本地合成仍保留存储空间保护。离线人物候选只凭明确对白归属收录，不再把动作/场景短语标成主角或默认分配男声；已有误识别卡片不会未经确认自动删除，可由用户删除后重新提取。
* **最近已验证全绿的前端重构基线**：
  * **提交哈希**：`e86dbb5367c962470537ec0849bde11ce5a6389f`
  * **CI Run**：[Test, Lint & Build APKs #191](https://github.com/lmx001lmx/project/actions/runs/49580056390) — 第 2 次尝试 `success`，`1,674` 条测试全量通过。
  * **提交哈希**：`7089a4fb632a41e6edd2671fb8cabb787fa1a036`（2026-12-12）
  * **CI Run**：[Test, Lint & Build APKs #48965106765](https://github.com/lmx001lmx/project/actions/runs/48965106765) — `success`
  * **测试规模**：`174` 个测试文件 / `1,131` 条 `@Test`（含本轮新增 8 组 Agent 核心测试共 61 条用例），全部通过
  * **门禁与产物**：`testDebugUnitTest`、`assembleDebug`、`lintDebug`、`assembleRelease`（R8）全绿，Debug APK / 测试报告 / Lint 报告均已上传，Room 严格保持 `version = 5`
* **暖纸书卷前端架构重构（对齐 `Lg-android-shelz` 方案 C）**：
  * **提交哈希**：`8c90071d72774d97cce9b2c8761d3cbb9ff83a33`（2026-12-12）
  * **CI Run**：[Test, Lint & Build APKs #48961558743](https://github.com/lmx001lmx/project/actions/runs/48961558743) — `success`
* **Wave-16 全链路加固基线**：
  * **提交哈希**：`9807820e799dd34db124b9d6bd54e3c7fc170af5`（2026-12-12）
  * **CI Run**：[Test, Lint & Build APKs #48951801338](https://github.com/lmx001lmx/project/actions/runs/48951801338) — `success`（`1,070 / 1,070` tests passed，0 Kotlin warnings，0 Lint errors）
* **历史基线参考**：Wave-7 `adc7d1e` ([#48641787359](https://github.com/lmx001lmx/project/actions/runs/48641787359), `707/707`) · Wave-4 `9713ad4` ([#48605022380](https://github.com/lmx001lmx/project/actions/runs/48605022380), `551/551`) · Wave-3 `7610d42` ([#48587542275](https://github.com/lmx001lmx/project/actions/runs/48587542275), `526/526`) · Wave-1+2 `bcc2d4f` ([#48571511709](https://github.com/lmx001lmx/project/actions/runs/48571511709), `480/480`)。

## 6. 近期阶段交付明细

### 里程碑 A — 方案 C「暖纸书卷」前端架构重构（CI `#48961558743` 绿灯）
* **视觉体系升级 (`ui/theme/Theme.kt`)**：切换为暖纸书卷体系（`#FBF8F3` 画布、`#FFFFFF`/`#E8E1D5` 卡片、`#C05A3B` 陶土主色、`#F6E4D4` 暖杏气泡、`#EFE7DA` 沙色芯片、`#231F1B` 暖墨正文、`#2E7D6B` 青瓷成功、`#B83B2E` 绯红错误）。
* **对话主界面重构 (`AgentDirectorScreen.kt` + `AgentDirectorRouteHost.kt` + `MainActivity.kt`)**：落地 8 段式原生对话布局（顶栏、可点模型状态条、横向沙色工具条、实时执行卡、成片快捷播放/导出行、暖杏气泡、悬浮回底按钮、快捷提示芯片 + 28dp 白色胶囊输入栏），叠加子页导航保留 `LazyListState`，修复 `isSubmittingApproval` 状态卡死并接通队列/模型库快捷跳转。
* **会话抽屉与设置中枢 (`AgentBookshelfDrawer.kt` + `AgentSettingsHubScreen.kt`)**：抽屉补齐实时搜索、按时间分组（今天 / 昨天 / 7 天内 / 更早）、多选批量删除、一键清理与 `file://` URL 解码修复；新增统一设置中枢 `AgentSettingsHubScreen`。

### 里程碑 B — 对话式 Agent 总脑 10 轨并行交付与全量集成（CI `#48965106765` 绿灯）
1. **持久化技能库 (`AgentSkillStore.kt` + `AgentSkillStoreTest.kt`, 8 tests)**：支持 YAML frontmatter `SKILL.md` 读写、原子替换、路径穿越拦截、4 套内置影视导演技能与启用技能目录提示词生成。
2. **上下文压缩器 (`AgentContextCompactor.kt` + `AgentContextCompactorTest.kt`, 6 tests)**：按预算自动折叠历史轮次、保活最近消息与完整工具调用对、生成结构化摘要并头尾截断超大载荷。
3. **多协议总脑客户端 (`NovelAgentClient.kt` + `NovelAgentClientProtocolTest.kt`, 9 tests)**：原生支持 OpenAI / Anthropic `/v1/messages` / Gemini `:generateContent` Function Calling、Vision 图片安全缩放与协程取消透传。
4. **模型槽位与密钥加固 (`AgentModelSlotStore.kt` + `AgentModelSlotStoreHardeningTest.kt`, 6 tests)**：修复跨供应商 Key 泄漏与 `clearApiKey`、修复 `ALIAS_VISION_KEY` 自举、保留自定义档案、原子写盘先于 `StateFlow` 更新并同步预算硬上限。
5. **生产前预检与章节质检 (`AgentQualityInspector.kt` + `AgentQualityInspectorTest.kt`, 9 tests)**：实现 `inspectProductionPreflight` 与 `inspectEpisodeQuality`，输出结构化 `InspectionIssue`、缺失首帧/视频/失败镜头清单与 `readyToAssemble` 门禁结论。
6. **技能与检查一等工具 (`NovelAgentSkillAndCheckTools.kt` + `NovelAgentSkillAndCheckToolsTest.kt`, 7 tests)**：向总脑暴露 `list_skills`、`load_skill`、`save_skill`、`preflight_check_production`、`inspect_episode_quality`、`regenerate_shot_media` 与 `RepositoryShotMediaRegenerator`，并合入 `NovelAgentTools.kt`。
7. **技能管理与工具详情 UI (`AgentSkillsScreen.kt` + `AgentToolDetailDialog.kt`)**：暖纸风格技能启停/新建/编辑（含 `imePadding()`）/重置内置/删除，以及完整工具入参/结果/耗时/成本/产物详情弹窗与视频直播。
8. **7 阶段流水线监控面板 (`AgentPipelineStatusSheet.kt`)**：展示 7 阶段制片进度、工具并发状态条、预算进度表与一键质检/暂停操作。
9. **会话存储加固 (`AgentSessionStore.kt` + `AgentSessionStoreHardeningTest.kt`, 6 tests)**：实现原子临时文件替换、损坏 JSON `.corrupt` 隔离、批量删除联动清理私有附件与 `listSessionSummaries`。
10. **总脑状态机加固与全量接线 (`NovelAgentCore.kt` + `NovelAgentCoreStateMachineTest.kt`, 10 tests + `HuangguoApp.kt` / `MainActivity.kt` / `AgentDirectorRouteHost.kt` / `AgentDirectorScreen.kt` / `AgentSettingsHubScreen.kt`)**：修复短文本覆写附件、审批态残留与暂停/启动竞态，新增连续 4 次失败熔断、`tool_call_id` 去重、手动上下文压缩、`queuedMessageCount` 与全部后端/UI 闭环接线。

### 历史阶段摘要（Wave-1 ~ Wave-16）
* **Wave-1 ~ Wave-8**：夯实长篇小说多格式解析与忠实拆镜、Audio-First 切镜、角色三视图/独立语速/审片批注/快照回滚/跨集批量查找替换、Media3 动态闪避/LUFS/真峰值限幅/SHA-256 渲染缓存/智能重构图、7 大视频适配器与熔断路由、FCPXML/剪映/PDF/多平台发行包、跨设备工程包 `.zip` v2、加密 `.hgcfg` 换机与 Release R8 混淆构建管线。
* **Wave-9 ~ Wave-16**：落地 Agent-Core 初版架构与双 Tab「场景分配 | 模型库」、流式长小说解析器与 Room 事务优化、全链路稳定性与预算硬熔断加固，达成 `1,070/1,070` 绿灯基线（CI `#48951801338`），随后迭代至当前「暖纸书卷 + 对话式 Agent 总脑」完整形态。
