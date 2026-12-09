# 黄果短剧 · AI 短剧创作工作台 — 项目交接文档 (Handoff)

> 更新时间：2026-12-09 · 仓库：`https://github.com/lmx001lmx/project` (`main`)

## 1. 项目概览

* **应用名称**：黄果短剧 · AI 工作台
* **Package / Application ID**：`com.huangguo.drama`
* **系统支持**：Android 8.0 (`minSdk = 26`) ~ Android 15 (`targetSdk = 35` / `compileSdk = 35`)
* **代码规模**：48 个主源码 `.kt` 文件、41 个单元测试/UI 冒烟测试套件（共 **297 项自动化测试**）
* **核心技术栈**：
  * **UI**：Kotlin 2.0.21 + Jetpack Compose (BOM `2024.12.01`) + Material 3 + Navigation Compose + Coil
  * **音视频与渲染引擎**：AndroidX Media3 (`1.5.1`) — `ExoPlayer`、`PlayerView`、`Transformer`（多轨混剪、动态字幕烧录、胶片调色、转场与尾卡）+ 原生 `MediaCodec`/`MediaMuxer` + `TextToSpeech` + 自定义 PCM 响度归一化/软限幅/BGM/SFX 合成器
  * **数据与安全**：Room (`2.6.1`, Schema `version = 4`, KSP 编译时校验) + DataStore Preferences + `AndroidKeyStore` AES-256-GCM 密钥加密
  * **后台任务与网络**：WorkManager (`BatchGenerationWorker`) + OkHttp (`4.12.0`) + `kotlinx-serialization-json` (`1.7.3`) + Kotlin Coroutines (`1.9.0`)
  * **自动化测试与 CI**：JUnit 4 + OkHttp `MockWebServer` + Robolectric (`4.14.1`) + Compose UI Test + GitHub Actions 云端自动测试与 APK 构建

---

## 2. 完整目录与模块架构

```text
app/src/main/java/com/huangguo/drama/
├── HuangguoApp.kt                        # 全局应用与手动依赖注入容器（启动初始化预置剧场与演练片源）
├── MainActivity.kt                       # 顶部导航与 4 大底栏入口（剧场 / 刷剧 / 工作台 / 模型与我）
├── domain/
│   ├── DramaPacingDoctor.kt              # 红果爆款短剧节奏诊断引擎（黄金3秒钩子、卡点密度、反转尾钩评分与一键优化）
│   └── model/
│       ├── DramaModels.kt                # 短剧项目、角色卡（含跨集着装/参考干声）、场景卡、剧集、分镜（含裁剪/偏移/音效/转场/尾帧）、抽卡、剧场、弹幕
│       └── VideoModelModels.kt           # 视频/文生图/图床/TTS/口型/LLM 配置模型、多模型容灾策略、任务轮询结果与调用日志
├── data/
│   ├── DramaRepository.kt                # 统一业务仓库：编排 Room、多模型出片、小说拆集、连载续写、一键全集/全剧制片、质检门禁、成片合成、剪映导出、上架剧场与删剧/删集级联清理
│   ├── local/
│   │   ├── DramaDatabase.kt              # Room v4 数据库（10 张表）+ MIGRATION_1_2 / 2_3 / 3_4 + 级联删除事务 DAO
│   │   ├── KeystoreCrypto.kt             # AndroidKeyStore AES-256-GCM 加解密（含截断/非法密文安全降级）
│   │   ├── SecureConfigStore.kt          # DataStore 加密配置存储（支持视频/图生/图床/TTS/口型/LLM 与损坏 JSON 自愈）
│   │   └── SeedDataFactory.kt            # 首次启动预置 6 部多集热播短剧 + 1 个可编辑示范项目
│   └── remote/
│       ├── VideoModelAdapter.kt          # 统一视频模型接口、HTTP 支撑类、连通性探测与适配器注册表
│       ├── JsonPathExtractor.kt          # 嵌套点号/多维数组下标路径提取与安全模板插值
│       ├── PromptCompiler.kt             # 角色多图锚点、真人影视 180° 轴线正反打/景别/运镜与防 AI 感 Prompt 编译器
│       ├── VolcengineSeedanceAdapter.kt  # 字节火山方舟 / 即梦 Seedance（文本/首尾帧）
│       ├── KlingVideoAdapter.kt          # 快手可灵 AI（Bearer Token 或 AK|SK 自动签发 HS256 JWT）
│       ├── MiniMaxHailuoAdapter.kt       # MiniMax 海螺 AI（含 file_id 自动换链）
│       ├── DashScopeWanxAdapter.kt       # 阿里百炼通义万相异步视频适配器
│       ├── RunwayVideoAdapter.kt         # Runway Gen-3 / Gen-4 适配器
│       ├── CustomRestVideoAdapter.kt     # 通用自定义 REST / 中转网关适配器（模板 + 自定义 JSONPath）
│       ├── LocalDemoVideoAdapter.kt      # 免 Key 本地 MediaCodec 9:16 演练视频适配器
│       ├── LlmScriptGenerator.kt         # OpenAI 兼容编剧引擎 + 长篇小说多集拆解 + 连载续写 + 离线爽剧节拍兜底
│       ├── ImageGenerationService.kt     # 文生图（OpenAI 兼容 / 万相 / 本地兜底）+ 图床上传（免费 Litterbox / OSS·COS 预签名 PUT / 自定义 Multipart）
│       ├── CloudTtsService.kt            # 云端配音与声纹克隆（OpenAI TTS / MiniMax / DashScope CosyVoice / 端侧 TTS 兜底）
│       ├── LipSyncService.kt             # 口型同步引擎（fal.ai LatentSync / 可灵口型 / MuseTalk 兼容）
│       ├── VideoGenerationCoordinator.kt # 分镜生成全流程编排（多角色身份锁定、图床自动转公网链、多模型容灾回退、轮询下载）
│       ├── AutoEpisodeDirector.kt        # 全自动导演编排器（配音 -> 关键帧/末帧衔接 -> 出片与质检重试 -> 口型同步 -> 混剪成片，支持多集连制）
│       └── ProductionPreflightChecker.kt # 制片前全链路体检引擎（API Key、URL、连通性、图床/TTS/口型就绪度检查）
├── media/
│   ├── EpisodeMediaComposer.kt           # Media3 多轨混剪引擎：配音响度归一化 + BGM 闪避 + 爆点 SFX + 转场（硬切/闪白/黑场）+ 竖屏安全区动态字幕 + 冷开场剧名卡 + 4 档胶片调色 + 悬念追更尾卡 + 2.5D Ken Burns 动效
│   ├── EpisodeVideoAssembler.kt          # Media3 Transformer 分镜拼接与 MediaStore 相册导出
│   ├── LocalDramaVideoSynthesizer.kt     # MediaCodec H.264 + Canvas 端侧 9:16 竖屏演练片源合成器
│   ├── GainAndFadeAudioProcessor.kt      # PCM 增益/淡入淡出处理器、tanh 软限幅与 WAV RMS 响度归一化
│   ├── BuiltInBgmSynthesizer.kt          # 端侧多情绪循环 BGM WAV 合成器
│   ├── BuiltInSfxSynthesizer.kt          # 端侧爆点音效（耳光/碎裂/心跳/反转重低音/呼啸）合成与混音器
│   ├── SrtSubtitleExporter.kt            # 分段爆款 SRT 字幕导出器（支持说话人标签与安全空白清洗）
│   ├── DramaCoverPosterGenerator.kt      # 9:16 竖屏爆款海报 PNG 生成器（含 Emoji 代理对与防 OOM 采样保护）
│   ├── JianyingDraftExporter.kt          # 剪映（CapCut）草稿多轨工程目录与 ZIP 打包导出器
│   ├── FrameExtractorHelper.kt           # 上一镜尾帧提取器（用于首尾帧连贯运镜）
│   ├── VideoQualityInspector.kt          # 分镜黑屏/静帧质检 + 发布前成片自动验收门禁（EpisodeQaReport）
│   └── DramaTtsHelper.kt                 # 端侧 TextToSpeech 试听助手
├── work/
│   └── BatchGenerationWorker.kt          # WorkManager 后台队列（支持分镜批量出片与 `auto_produce_episode` 后台全自动制片）
└── ui/
    ├── theme/Theme.kt                    # 黄果暗夜影院 + 芒果金/活力橙视觉主题
    ├── components/
    │   ├── CommonComponents.kt           # 渐变按钮、海报组件（含封面降级与排行徽章）、分镜状态徽章、滚动弹幕层
    │   └── HuangguoIcons.kt              # 轻量内置矢量图标集
    ├── theater/
    │   ├── TheaterScreen.kt              # 黄果剧场发现页（轮播、热播榜、题材筛选、搜索、自制作品标识）
    │   └── VerticalPlayerScreen.kt       # 9:16 竖屏沉浸刷剧播放器（VerticalPager + 单共享 ExoPlayer + 倍速/选集/弹幕/二创 + 缺失本地片源降级卡片）
    ├── workbench/
    │   ├── WorkbenchProjectsScreen.kt    # 工作台项目看板与爆款短剧模板一键立项
    │   └── ProjectStudioScreen.kt        # 四合一导演工作室（剧本拆解与小说导入 / 角色场景资产与试音换装 / 分镜出片与尾帧音效转场 / 合成调色尾卡质检发布与剪映导出）
    └── models/
        └── ModelHubAndProfileScreen.kt   # 全链路模型配置中心（视频/文生图/图床/TTS/口型/LLM + 容灾策略 + 全链路一键体检 + 调用日志 + 追剧与历史）
```

---

## 3. AI 引擎与外部协议接入矩阵

所有密钥经 `AndroidKeystoreCipher` (AES-256-GCM) 加密落盘于本地 DataStore，不经第三方中转。

| 类别 | 支持引擎 / 模式 | 关键协议与能力 |
| :--- | :--- | :--- |
| **视频生成 (7)** | Seedance / 可灵 Kling / 海螺 MiniMax / 通义万相 Wanx / Runway / 自定义 REST / 本地演练 | 支持文生视频、首帧图生视频、首尾帧控制、多角色参考锚点注入、主备模型容灾自动切换 |
| **文生图 (3)** | OpenAI 兼容 (`DALL-E / Flux`) / 通义万相 Wanx / 本地 Canvas 兜底 | 角色定妆图、场景概念图、分镜关键帧批量一键生成 |
| **图床直传 (3)** | 免配置免费临时图床 (`LITTERBOX_FREE`, 24h) / OSS·COS 预签名 `PUT` / 自定义 Multipart | 自动将本地关键帧/定妆图/参考干声转为公网 HTTPS URL 供视频与口型模型读取 |
| **配音与声纹 (4)** | OpenAI 兼容 TTS / MiniMax / 阿里百炼 CosyVoice / Android 端侧 TTS 兜底 | 角色独立音色试音、5–10s 参考干声绑定、WAV RMS 响度归一化与防削波软限幅 |
| **口型同步 (3)** | fal.ai LatentSync / 可灵口型 / MuseTalk 兼容 | 自动校验近景/特写镜头音画文件后触发口型同步并回写分镜 |
| **编剧大模型** | OpenAI 兼容 LLM + 本地爽剧节拍引擎兜底 | 一句话生成剧本、长篇小说多集智能拆解、基于前集末镜与剧情的连载续写 |

---

## 4. 数据库版本与迁移 (`DramaDatabase`, `version = 4`)

* **10 张核心表**：`drama_projects`、`character_assets`、`scene_assets`、`episodes`、`storyboard_shots`、`shot_takes`、`theater_dramas`、`theater_episodes`、`danmaku_messages`、`model_call_logs`。
* **平滑增量迁移**：
  * `MIGRATION_1_2`：新增 `scene_assets`、`shot_takes` 表及关键帧/配音/口型/提示词相关列。
  * `MIGRATION_2_3`：新增角色跨集着装 `outfitState`、参考干声 `voiceReferencePath` / `voiceReferenceUrl`，分镜爆点音效 `sfxCue`、转场 `transitionType` 及多角色参考字段。
  * `MIGRATION_3_4`：新增分镜时间轴裁剪（`trimStartMs` / `trimEndMs`）、音频偏移（`audioOffsetMs`）、末帧参考（`lastFramePath`）与剧集字幕样式预设（`subtitleStylePreset`）。
* 所有 v1→v4 / v2→v4 / v3→v4 迁移路径均已在 `DatabaseMigrationAndIntegrityTest` 中通过真实 SQLite 表结构验证无损迁移。

---

## 5. 全项目深度测试排查与工程避坑规范

已完成两轮覆盖全部 48 个源码文件的深度排查，修复并固化以下工程约束：

1. **端到端参数与级联一致性**：
   * `ProjectStudioScreen` → `MainActivity` → `DramaRepository.assembleEpisodeVideo` → `EpisodeMediaComposer.composeEpisode` 全链路透传 `includeCliffhangerEndCard` 与 `filmColorGrade`（同时保持旧签名 100% 向后兼容）。
   * 删剧（`deleteProject`）与删集（`deleteEpisode`）通过 Room 事务原子级联清理关联剧场剧集（含 `sourceProjectId` 映射）及全部本地音视频/关键帧/声纹文件。
2. **协程取消安全与零临时文件泄漏**：
   * 全仓排查所有 `catch (e: Exception)` / `catch (t: Throwable)` / `runCatching`：网络、编排、媒体合成、Worker 与 UI 协程均优先重抛 `CancellationException`；半成品清理使用 `NonCancellable` 或 `finally` 块原子回收 `.tmp` 文件。
3. **宽松 JSON 严格对象校验**：
   * `HttpAdapterSupport` 开启 `isLenient = true` 时，纯文本（如 `not-json-at-all`）会被解析为 `JsonPrimitive` 而非 `null`；所有远端适配器与服务均显式校验 `resp.parsedJson as? JsonObject`，防止误判为有效响应。
4. **Robolectric 与 Compose 测试关键避坑点**：
   * 任何在 `runTest` 中间接调用 `withContext(Dispatchers.Main)`（如 `EpisodeMediaComposer` / `EpisodeVideoAssembler`）的 Robolectric 测试，**必须在 `@Before` 设置 `Dispatchers.setMain(UnconfinedTestDispatcher())` 并在 `@After` 调用 `Dispatchers.resetMain()`**，否则会在暂停的 `MainLooper` 上永久挂起。
   * **严禁在 Material 3 `AlertDialog` 中嵌套 `verticalScroll` + `OutlinedTextField`**（Robolectric 测量循环会触发 OOM），复杂表单弹窗统一使用自定义 `Box` + `Surface` + `BackHandler` + `imePadding()`。
   * 在嵌套横向 `ScrollRow` 的 `LazyColumn` 中进行 Compose UI 滚动测试时，使用 `onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(...)`。

---

## 6. 自动化测试与 CI/CD 验证

* **测试命令**：`./gradlew testDebugUnitTest assembleDebug --stacktrace --console=plain`
* **当前验证状态**：41 个测试套件共 **297 项自动化测试**（涵盖 Room 真实迁移、加密存储、7 大视频适配器、文生图/图床、TTS/口型、编剧/拆集/续写、自动导演编排、前置体检、Media3 混剪/调色/尾卡/动态字幕/2.5D Ken Burns、BGM/SFX/响度归一化、剪映 ZIP 导出、海报生成、WorkManager 后台队列以及全套 Compose UI 冒烟与边界测试）。
* **GitHub Actions 工作流** (`.github/workflows/android-build.yml`)：每次推送 `main` 自动运行全量单测与 Debug APK 打包，产出 `huangguo-drama-debug-apk` 与 `unit-test-reports`。

---

## 7. 交接与生产发版建议

1. **立即轮换临时凭证**：请在 GitHub Developer Settings 中撤销此前临时提供的 Personal Access Token，后续仅使用最小权限 Token 或 SSH Key。
2. **正式发版签名**：当前 CI 产出 Debug APK；正式上架需在 `app/build.gradle.kts` 配置 `signingConfigs.release` 并将 Keystore 密码注入 GitHub Secrets，同时评估开启 R8 混淆并补充 `kotlinx-serialization` / `Media3` / `Room` 的 `proguard-rules.pro` 规则。
3. **商业化后端托管**：如需面向 C 端公开发布，建议将第三方 AI 模型鉴权与计费收敛至自有后端网关，App 端通过 `CustomRestVideoAdapter` 或统一业务网关接入，避免客户端直连暴露商业 API Key。
4. **真机全链路回归**：建议在 Android 10–15 真机上对 Media3 `Transformer` 硬编码导出、MediaStore 相册写入、剪映草稿 ZIP 导入剪映 App 以及外部云端模型真实出片进行一次端到端验收。
