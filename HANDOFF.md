# 小说 AI 影视工作台 — 项目交接文档 (Handoff)

> 更新时间：2026-12-11 · 仓库：`https://github.com/lmx001lmx/project` (`main`) · 已验证绿灯基线：Wave-7 提交 `adc7d1e5776c588f284bed945b7f20fff988423d` / GitHub Actions CI [#48641787359](https://github.com/lmx001lmx/project/actions/runs/48641787359) （`707 / 707` tests passed，Debug APK `18,341,500` bytes，`lintDebug` & `assembleRelease` 全绿，Room 保持 `version = 5`）。当前正在推进 **Wave-8 模块化架构（10 条并行轨道）**，覆盖 Wave-7 P0 能力 UI 接线与 P1 导演高频能力（全局检索、单镜 AI 改写、多集批量归档、分镜拖拽重排与自定义音频导入）；按用户明确决定，**双语字幕 LLM 自动翻译继续显式排除**。

## 1. 项目概览

* **应用定位**：**长篇小说 → 忠实原著真人 AI 长视频工作台**（`小说 AI 影视工作台`），完整覆盖 `.txt` / `.epub` / `.docx` / `.md` 整本导入与微信/文件管理器 `ACTION_VIEW`·`ACTION_SEND` 直达、**有声书 Audio-First 自动切镜（SRT/LRC 时间码与 16-bit PCM WAV 静音能量切镜）**、网文杂质清洗、原著在线校对与对半拆章/合章/批量删章、超长单章自动分段忠实拆镜、离线原著忠实度核对、跨章剧情记忆 (`storyMemorySummary`) 手工纠偏、全书设定圣经（Story Bible）、项目级多音字读音词典 & 全局负向词 & 片头片尾视频挂载 & **风格情绪板/全局 Seed**、重复角色合并/登场章节索引/智能分音色/**角色独立语速 (0.75x–1.35x)**/**角色三视图设定表与多角度锚定**/场景时段变体/孤儿资产清理、单镜配音试听/状态筛选/**审片批注与待返修清单**/克隆分镜/导入本地视频/承接上镜尾帧/**任意时间戳精准抽帧**/Take 历史回滚/**章节分镜快照一键回滚**/**跨集全书批量查找替换**/最终提示词预演/定稿锁定、11 种端侧音效（含 6 种电影环境拟音）、分镜级连续预演/时间轴裁剪/配音偏移/字幕/**动态时间包络人声闪避（250ms Attack / 350ms Release）**、**Media3 SHA-256 渲染指纹秒级缓存复用**、审片播放器进度拖动与倍速及快捷记批注、时间轴缩放、WorkManager 非计量网络+充电+电量保护后台连制与预算熔断、API 并发限流与 429 退避、**视频引擎熔断器与实时健康路由**、视频下载质检/备用引擎容灾/同引擎一次质量重试/逐次提交成本账本、音画时长自检校准、720p/1080p 画质档位与角落水印、渲染期屏幕常亮、低磁盘空间预警、有声剧 `.wav+.lrc` / `.vtt` / SRT 回导 / 图文导演表 `.html`（含审片批注）/ 多章剪映草稿 `.zip` / 合集横屏封面 / 发布运营物料包、6 引擎全量连通性实测、API 调用统计看板、草稿/正式一键档位、脱敏配置导入导出、**含全量 Sidecar 的跨设备工程包 `.zip` v2**（含审片批注与角色三视图）、大工程 DAO 轻量聚合查询、Release R8 混淆瘦身、全局存储管理与真机崩溃日志诊断。
* **视觉体系**：**清爽浅色 / 冷灰极简工作室风格**（`#F4F6F9` 画布、`#FFFFFF` 卡片、`#E2E8F0` 细边框、`#2563EB` 工作室钴蓝主色、浅色状态栏），已彻底删除遗留的 C 端 `ui/theater/` 与 `DramaPacingDoctor`。
* **Package / Application ID**：`com.huangguo.drama`
* **系统支持**：Android 8.0 (`minSdk = 26`) ~ Android 15 (`targetSdk = 35` / `compileSdk = 35`)
* **代码规模**：61 个主源码 `.kt` 文件、74 个单元测试 / Compose UI 测试套件（共 135 个 `.kt` 文件）。

## 2. 核心目录与模块架构

```text
app/src/main/java/com/huangguo/drama/
├── HuangguoApp.kt                        # 全局应用、手动依赖注入容器与全局未捕获异常崩溃日志记录 (filesDir/last_crash.log)
├── MainActivity.kt                       # 纯工作台 3-Tab 导航、全量回调接线（含 DAO 轻量聚合流、Audio-First 切镜、渲染缓存复用、Wave-2 导演工具与引擎健康状态）、外部文件直达与渲染期屏幕常亮
├── domain/
│   ├── NovelChapterParser.kt             # .txt / .epub / .docx (标准库 Zip+XmlPullParser, 防 Zip Slip/XXE) / .md 解析、网文杂质清洗与短章合并
│   ├── NovelFidelityChecker.kt           # 离线原著忠实度核对器（对白覆盖率、漏绑角色、时长与镜头密度建议）
│   ├── ProductionCostEstimator.kt        # 计入旁白+对白双轨 TTS 的单集/全书剩余预算估算器
│   └── model/
│       ├── DramaModels.kt                # VideoAspectRatio (默认 16:9)、narratorVoiceId、storyBibleNotes、sourceNovelText、narration
│       └── VideoModelModels.kt           # 6 大 AI 引擎配置、多模型容灾策略、调用日志与实际成本 JSONL 账本模型
├── data/
│   ├── DramaRepository.kt                # 统一业务仓库（全量导入/Audio-First有声书切镜/审片批注/角色三视图/分镜快照回滚/跨集批量查找替换/项目风格情绪板与Seed/引擎健康熔断/角色独立语速/精准抽帧/渲染指纹/DAO轻量聚合流/跨设备ZIP v2全量Sidecar等）
│   ├── ShotReviewNoteStore.kt            # 导演审片批注与返修清单原子 JSON 存储（Mutex + .tmp + fsync）
│   ├── EpisodeSnapshotStore.kt           # 章节分镜全字段版本快照与一键回滚原子存储（每章最多 5 版自动淘汰）
│   ├── ProjectBackupManager.kt           # Room v5 全字段无损 JSON 原子备份/导入 + 跨设备工程包 .zip v2（向下兼容 v1，全量 Sidecar 含审片批注与三视图打包/ID 重映射/防 Zip Slip）
│   ├── ActualCostLedger.kt               # 实际 API 提交成本 JSONL 账本读写与多维聚合分析器
│   ├── local/
│   │   ├── DramaDatabase.kt              # Room v5 数据库 + MIGRATION_1_2..4_5 + 大工程轻量聚合投影 (EpisodeShotProgressRow / ProjectShotProgressRow)
│   │   ├── KeystoreCrypto.kt             # AndroidKeyStore AES-256-GCM 加解密
│   │   ├── SecureConfigStore.kt          # DataStore 加密配置存储 + ProductionProfilePreset + 并发度设置 + 脱敏配置导出/导入
│   │   └── SeedDataFactory.kt            # 16:9 电影级长篇小说示范工程
│   └── remote/
│       ├── LlmScriptGenerator.kt         # OpenAI 兼容编剧引擎 + >3200字超长单章自动分段忠实拆镜 + 离线兜底
│       ├── PromptCompiler.kt             # 16:9/21:9 电影构图、多角色锚点、角色三视图一致性锚定、Story Bible 注入与项目自定义全局负向词编译
│       ├── ImageGenerationService.kt     # 按画幅适配尺寸的文生图 + 角色四视角三视图设定表生成（含端侧 1280x720 离线绘制兜底）+ 3 模式图床直传
│       ├── CloudTtsService.kt            # 云端配音（支持角色独立语速 0.75x–1.35x 透传）与参考干声克隆
│       ├── LipSyncService.kt             # 口型同步（fal.ai LatentSync / 可灵 / MuseTalk）
│       ├── ProviderCircuitBreaker.kt     # 视频 API 熔断器（CLOSED/OPEN/HALF_OPEN，连续 3 次致命故障 10 分钟冷却与手动重置）
│       ├── VideoGenerationCoordinator.kt # 分镜生成编排、熔断短路健康路由、Semaphore 并发限流、429/503 指数退避、下载质检、备用引擎容灾、同引擎一次质量重试与逐次提交 JSONL 成本账本
│       ├── AutoEpisodeDirector.kt        # 全自动导演（零分镜自动忠实拆镜、双轨配音、分镜锁定跳过与多章预算熔断）
│       ├── ProductionPreflightChecker.kt # 全链路体检 + 长篇小说四维就绪诊断
│       └── *VideoAdapter.kt              # 7 大视频模型适配器（全链路默认 16:9）
├── media/
│   ├── EpisodeMediaComposer.kt           # Media3 多轨混剪（动态时间包络人声闪避、SHA-256 渲染指纹缓存复用、720p/1080p 画质档位、角落水印、片头片尾拼接、底部字幕、章节片头卡、胶片调色、2.5D Ken Burns）
│   ├── BgmDucking.kt                     # 人声闪避区间合并与 250ms Attack / 350ms Release 线性包络增益计算
│   ├── RenderFingerprintCache.kt         # Media3 全输入 SHA-256 确定性指纹计算与 .render_fingerprint.json 原子复用缓存
│   ├── AudioFirstChapterSplitter.kt      # 先音频后画面（Audio-First）纯端侧有声书自动切镜引擎（SRT/LRC 时间码合并 + 16-bit PCM WAV 静音能量切分与精确裁切）
│   ├── FrameExtractorHelper.kt           # 尾帧提取 + 任意时间戳精准抽帧 (extractFrameAtMs，安全钳位 + .tmp 原子落盘)
│   ├── EpisodeVideoAssembler.kt          # Media3 Transformer 拼接与 MediaStore 系统相册导出
│   ├── GainAndFadeAudioProcessor.kt      # PCM 逐帧动态闪避包络、响度归一化、软限幅、readWavDurationMs、旁白+对白静音拼接
│   ├── SrtSubtitleExporter.kt            # 双轨 SRT / ASS / WebVTT (.vtt) / LRC (.lrc)、SRT 解析回导、多章 SRT 合并与章节时间码目录
│   ├── DramaCoverPosterGenerator.kt      # 16:9/21:9 (1920x1080) 自定义标题/副标题/角标横屏合集封面与 9:16 海报
│   ├── JianyingDraftExporter.kt          # 单章与多章长片合集剪映多轨草稿 ZIP 打包（含章节分段标记）
│   ├── BuiltInBgmSynthesizer.kt          # 端侧多情绪 BGM 合成器（预演与成片均可复用）
│   ├── BuiltInSfxSynthesizer.kt          # 端侧 SFX 合成器（共 11 种音效：5 种基础戏剧音效 + 雨夜/闷雷/拔剑/脚步/推门/夜风 6 种电影环境拟音）
│   ├── VideoQualityInspector.kt          # 黑屏/静帧质检与成片验收门禁
│   └── LocalDramaVideoSynthesizer.kt     # 端侧演练片源合成器
├── work/
│   ├── BackgroundWorkPolicy.kt           # 后台连制电量与约束策略（20% 低电量且未充电延后）
│   └── BatchGenerationWorker.kt          # WorkManager 后台队列（Android 14/15 dataSync 前台保活、非计量网络/充电/非低电量约束、预算熔断、全书多章连制、pruneWork 与全部取消）
└── ui/
    ├── theme/Theme.kt                    # 清爽浅色/冷灰极简视觉系统
    ├── components/                       # 通用组件与矢量图标
    ├── queue/GenerationQueueScreen.kt    # 全局生成队列（含「清理已完成」「全部取消」与任务监控）
    ├── models/ModelHubAndProfileScreen.kt# 6 引擎就绪条与全量连通性实测、视频引擎健康与熔断监控面板（支持单引擎/全部重置）、一键生产档位、并发限流、脱敏配置导入导出、API 调用统计看板、本地存储管理与崩溃日志诊断
    └── workbench/
        ├── WorkbenchProjectsScreen.kt    # 书架搜索、最近更新/书名/完片进度排序（优先使用 DAO 聚合投影）、进度条、行内元数据编辑、.txt/.epub/.docx/.md 导入、克隆与 .zip 导入
        ├── ProjectStudioScreen.kt        # 全能导演工作室（含审片批注与待返修筛选、历史快照回滚面板、跨集/全书批量查找替换面板、角色三视图设定表与独立语速、风格情绪板与全局 Seed、任意时间戳精准抽帧、Audio-First 切镜、渲染缓存开关等）
        ├── InlineCinemaPreviewPlayer.kt  # 工作台内嵌审片播放器（单成片/分镜序列复用；进度拖动、0.75x~2.0x 倍速、±5s 快进退、底部「记批注」行内快捷返修条）
        ├── PreviewClip.kt                # 分镜预演片段模型（视频/配音/台词/旁白、裁剪与音频偏移、可播文件校验）
        └── VisualTimelineEditor.kt       # 四轨可视化时间轴（0.5x/1.0x/2.0x 缩放、总时长与锁镜标尺）
```

## 3. 数据库版本与迁移 (`DramaDatabase`, `version = 5`)

* `MIGRATION_1_2` → `MIGRATION_4_5` 全部平滑增量迁移；本次新增 `EpisodeShotProgressRow`、`ProjectShotProgressRow` 与 3 个 SQLite `GROUP BY` 聚合查询，**严格保持 `version = 5` 零 Schema 变更**。
* 分镜定稿锁定、Take 历史、读音词典/负向词/片头片尾、章节 BGM、成本账本、断点续产、**导演审片批注 (`shot_review_notes.json`)**、**角色三视图 (`character_turnarounds/`)**、**章节分镜快照 (`episode_snapshots/`)**、**项目风格情绪板与全局 Seed (`project_style_controls.json`)** 与 **角色独立语速 (`character_voice_speeds.json`)** 均采用原子 Sidecar 存储，关键创作资产已纳入便携工程包 v2 无损迁移。

## 4. 关键工程规范与避坑点

1. **协程取消安全与零泄漏**：所有 `catch` 均优先重抛 `CancellationException`；文件写入均使用 `.tmp` 原子落盘；`deleteProject`、`deleteEpisode`、`deleteShot` 与 `deleteCharacter` 级联清理全部关联磁盘文件与 Sidecar。
2. **Android 14/15 后台保活、防休眠与安全解析**：`AndroidManifest.xml` 已声明 `FOREGROUND_SERVICE_DATA_SYNC` / `POST_NOTIFICATIONS`、`SystemForegroundService(dataSync)` 与外部文件 `ACTION_VIEW`/`ACTION_SEND`；渲染期自动持有 `FLAG_KEEP_SCREEN_ON`；`.epub`/`.docx`/`.zip`（含 v2 Sidecar 清单）严格防范 Zip Slip 与 XXE。
3. **音色自动分配优先级**：`DramaRepository.autoAssignCharacterVoices` 先按角色身份字段（`name`/`roleTag`/`appearancePrompt`）判定性别，再回退参考 `voiceStyle`，防止默认值误覆盖女性角色。
4. **Robolectric & Compose 测试规范**：
   * 涉及 `Dispatchers.Main`（如 `EpisodeMediaComposer.composeEpisode`）的 `runTest` 必须配置 `Dispatchers.setMain(UnconfinedTestDispatcher())` / `Dispatchers.resetMain()`，避免 Robolectric 主线程 Looper 暂停死锁。
   * 严禁在 Material 3 `AlertDialog` 中嵌套 `verticalScroll` + `OutlinedTextField`。
   * Compose `LazyColumn` 测试定位屏幕外元素需使用 `performScrollToNode(...)`；跨测试共用 `DataStore` 配置时需显式重置初始状态。
5. **Release R8 混淆与签名配置**：`app/build.gradle.kts` 已在 `release` buildType 开启 `isMinifyEnabled = true` 与 `isShrinkResources = true`，并通过环境变量 `RELEASE_STORE_FILE` / `RELEASE_STORE_PASSWORD` / `RELEASE_KEY_ALIAS` / `RELEASE_KEY_PASSWORD` 支持正式签名（未配置或文件不存在时安全回退至 `app/debug.keystore`）；`app/proguard-rules.pro` 已完整保护 `kotlinx.serialization`、Room、Media3、OkHttp/Okio 与 WorkManager Worker。
6. **分镜生成验收与熔断口径**：云端下载成片必须通过 `VideoQualityInspector.inspect`（云端最小 `16` 字节，`LOCAL_DEMO` 最小 `1` 字节）；`ProviderCircuitBreaker` 仅对 HTTP `401/402/403/429/5xx` 或额度/鉴权/超时致命故障计数，连续 3 次进入 10 分钟熔断冷却并自动短路至健康备用引擎；实际成本账本固定为 `shotsDir.parentFile/actual_cost_ledger.jsonl`，429/被拒尝试记 `0.0 CNY`。

## 5. 最新 CI 验收记录

* **最新远端绿灯基线（Wave-7 全链路验收）**：
  * **提交哈希**：`adc7d1e5776c588f284bed945b7f20fff988423d`（2026-12-11）
  * **CI Run**：[Android CI & APK Build #48641787359](https://github.com/lmx001lmx/project/actions/runs/48641787359) — `success`
  * **测试结果**：`707 / 707` tests passed（0 failed, 0 skipped）
  * **构建与门禁**：`lintDebug` & `assembleRelease` 全绿，Room 数据库严格保持 `version = 5`
  * **CI 产物**：`huangguo-drama-debug-apk`（`18,341,500` bytes）
* **最新远端绿灯 CI 验收（Wave-4 方案 H~M 全链路集成验收）**：
  * **提交哈希**：`9713ad43a512a9b7ba1b3d76079ee98be658e847`（2026-12-10）
  * **CI Run**：[Android CI & APK Build #48605022380](https://github.com/lmx001lmx/project/actions/runs/48605022380) — `success`
  * **测试结果**：`551 / 551` tests passed（0 failed, 0 skipped）
  * **CI 产物**：`huangguo-drama-debug-apk`（`17,806,171` bytes）
* **上一轮绿灯 CI 验收（Wave-3 全链路集成验收）**：
  * **提交哈希**：`7610d4219c7d03b20edb9bde384eef0f850756c1`（2026-12-10）
  * **CI Run**：[Android CI & APK Build #48587542275](https://github.com/lmx001lmx/project/actions/runs/48587542275) — `success`
  * **测试结果**：`526 / 526` tests passed（0 failed, 0 skipped）
  * **CI 产物**：`huangguo-drama-debug-apk`（`17,668,081` bytes）
* **上一轮绿灯 CI 验收（Wave-1 + Wave-2 合并验收）**：
  * **提交哈希**：`bcc2d4f030c4ea07ef50ca6537fa3abde2d4bbf3`（2026-12-10）
  * **CI Run**：[Android CI & APK Build #48571511709](https://github.com/lmx001lmx/project/actions/runs/48571511709) — `success`
  * **测试结果**：`480 / 480` tests passed（0 failed, 0 skipped）
  * **CI 产物**：`huangguo-drama-debug-apk`（`17,397,987` bytes）
* **上一轮基线 CI 验收（参考）**：
  * **提交哈希**：`b99f36d8f8be8f71ca0a69ebb0f4b22f5707ff81`（其后 `c9c5d91` 同步文档与 P0 收口）
  * **CI Run**：[Android CI & APK Build #48512021640](https://github.com/lmx001lmx/project/actions/runs/48512021640) — `success`（`405 / 405` tests passed，Debug APK `16,981,231` bytes）

## 6. 近期阶段能力推进明细

### Wave-1 + Wave-2（12 项工程基座与导演核心工具 — 已通过 CI `#48571511709` 绿灯验收）

#### Wave-1（5 项底层工程基座）
* **便携工程包 v2 全量 Sidecar 迁移 (`ProjectBackupManager` + `DramaRepository`)**：升级 `.zip` 工程包至 `archiveVersion = 2`（向下兼容 v1），无损迁移读音词典/负向词/片头片尾、锁镜、章节 BGM、Take 历史、成本账本、活跃章节、审片批注与角色三视图，导入时自动完成全量 ID 重映射与 Zip Slip 防护。
* **成片动态时间包络人声闪避 + 渲染指纹缓存 (`BgmDucking` + `GainAndFadeAudioProcessor` + `RenderFingerprintCache` + `EpisodeMediaComposer`)**：按真实人声区间执行 `250ms Attack / 350ms Release` 动态平滑闪避；新增 SHA-256 渲染指纹缓存与「复用未变更渲染缓存」开关。
* **Audio-First 有声书自动切镜 (`AudioFirstChapterSplitter` + `DramaRepository` + `ProjectStudioScreen`)**：纯端侧支持 SRT/LRC 时间码智能合并与 16-bit PCM WAV 静音能量自动切镜。
* **大工程 DAO 轻量聚合投影 (`DramaDatabase` + `DramaRepository` + `WorkbenchProjectsScreen` + `ProjectStudioScreen`)**：保持 `version = 5`，新增 SQLite `GROUP BY` 聚合流减少大工程全量 `allShots` 扫描。
* **Release R8 混淆与签名构建管线 (`app/proguard-rules.pro` + `app/build.gradle.kts`)**：开启 `isMinifyEnabled` / `isShrinkResources` 与环境变量正式签名回退机制。

#### Wave-2（7 项导演高频工作流能力）
* **方案三：导演审片批注与返修清单 (`ShotReviewNoteStore` + `DramaRepository` + `InlineCinemaPreviewPlayer` + `ProjectStudioScreen`)**：支持审片播放器底部一键「记批注」、分镜 Tab「仅看待返修」筛选、分镜卡片行内批注增改删与标记已解决、导演工作单 HTML 自动附带批注、以及工程包 v2 无损迁移。
* **方案四：角色三视图 / 多角度设定表 (`ImageGenerationService` + `PromptCompiler` + `DramaRepository` + `ProjectStudioScreen`)**：支持在线 16:9 宽幅四视角三视图生成（透传定妆照参考图）与离线 1280×720 四分格摄影棚 PNG 绘制；`PromptCompiler` 自动对已有三视图的出场角色注入多角度一致性锚定提示；纳入工程包 v2 迁移。
* **方案六：章节分镜版本快照与一键回滚 (`EpisodeSnapshotStore` + `DramaRepository` + `ProjectStudioScreen`)**：支持手动保存快照（每章最多 5 版自动淘汰）、重写/批量替换/回滚前自动备份保护，以及工作台分镜 Tab「历史快照」面板一键回滚。
* **方案七：跨集 / 全书分镜提示词批量查找替换 (`DramaRepository` + `ProjectStudioScreen`)**：支持按「画面提示词 / 对白 / 旁白 / 全部字段」与「本集 / 全书」范围预览命中、严格跳过锁定镜头、并在执行前自动保存快照。
* **方案八：全书风格情绪板与全局随机种子 (`DramaRepository` + `ProjectStudioScreen`)**：项目级持久化 `ProjectStyleControls`（情绪板 URL/本地路径 + 全局数字 Seed），自动注入分镜/关键帧/三视图提示词风格锚定。
* **方案九：视频 API 熔断器与实时健康度路由 (`ProviderCircuitBreaker` + `VideoGenerationCoordinator` + `DramaRepository` + `ModelHubAndProfileScreen`)**：连续 3 次致命故障自动进入 10 分钟熔断冷却并短路路由至健康备用引擎；模型中心新增「视频引擎健康与熔断状态」卡片，支持单引擎或全部手动重置。
* **方案十：角色独立语速 & 任意时间戳精准抽帧 (`FrameExtractorHelper` + `DramaRepository` + `ProjectStudioScreen`)**：角色卡片支持 `0.85x / 1.0x / 1.15x / 1.25x`（存储钳位 `0.75f..1.35f`）独立语速并透传 `CloudTtsService`；分镜卡片支持任意毫秒精准抽帧并一键设为下镜首帧。
* **配套测试套件**：11 个新增单元测试/集成测试文件 + `HuangguoUiSmokeTest` 3 组端到端 UI 冒烟测试（总计 `480 / 480` 通过）。

### Wave-3（7 项专业后期、连续性追踪与架构深化 — 已通过 CI `#48587542275` 绿灯验收）
1. **跨集服化道 / 伤痕 / 道具 / 天气连续性追踪**：支持跨集状态持久化、正文自动抽取与连续性冲突预警；可插拔 UI 面板 `ContinuityTrackerPanel` 已独立封装于 `ui/workbench/Wave3StudioPanels.kt`（待主代理挂载接线）。
2. **导演镜头光影预设库**：支持内置与自定义预设标签页、一键套用到当前选中镜头或本集未锁定镜头及自定义预设保存；可插拔 UI 面板 `PromptPresetLibraryPanel` 已独立封装于 `ui/workbench/Wave3StudioPanels.kt`（待主代理挂载接线）。
3. **专业后期 FCPXML 1.10 导出（达芬奇 / Final Cut Pro）**：支持多轨时间码与音频对齐工程导出；UI 交互入口已集成于 `ProExportAndPublishPanel`（待主代理接线至导出服务）。
4. **高级 ASS 样式字幕导出**：按角色色标、描边阴影与安全区输出 ASS 样式字幕；UI 交互入口已集成于 `ProExportAndPublishPanel`（待主代理接线）。
5. **双语 SRT / WebVTT (`.vtt`) 字幕导出**：面向海外分发同步生成双语字幕；UI 交互入口已集成于 `ProExportAndPublishPanel`（待主代理接线）。
6. **多平台发行物料包（B站 / YouTube / 抖音 / 小红书）**：一键生成多平台标题、简介、标签、时间码与宣发包；UI 交互入口与状态回显已集成于 `ProExportAndPublishPanel`（待主代理接线）。
7. **`ProjectStudioScreen.kt` 模块化拆分与 Wave-3 独立 UI 集成测试**：`ProjectStudioScreen.kt` 拆分由并行子代理推进；独立面板测试 `app/src/test/java/com/huangguo/drama/ui/workbench/Wave3UiIntegrationTest.kt` 已完成（覆盖三面板折叠/展开、全回调校验、以及 `LazyColumn` 嵌套无滚动冲突验证），待主代理统一挂载集成后推送触发 CI 验收。

### Wave-4（方案 H~M — 已通过 CI `#48605022380` 绿灯验收，`551 / 551` 通过）
* **全链路推进状态**：Wave-4（方案 H~M）已合入远端 `main`（`9713ad43a512a9b7ba1b3d76079ee98be658e847`），CI Run `#48605022380` 全量绿灯通过（`551 / 551` tests passed，Debug APK `17,806,171` bytes）。
* **UI 集成测试覆盖 (`Wave4StudioWiringTest.kt`)**：新增 Robolectric + `createComposeRule()` 全链路接线集成测试，覆盖 `ProjectStudioScreen` 默认调用与传入自定义 `ProjectStudioWave3Actions` 的 100% 兼容性渲染验证，以及 `ProjectStyleTemplateDialog` 展开、模板选择与回调触发验证。

### Wave-5（方案 N-1/N-2 + O/P/Q/R/S，不含双语 LLM 翻译 — 本地开发与接线已完成，待推送触发 CI 验证）
* **范围说明**：完整落地 Wave-5 七项能力（方案 N-1/N-2 + O/P/Q/R/S）；按用户明确要求**跳过双语字幕 LLM 自动翻译**。
* **方案 N-1 / N-2（剧集风格模板全链路闭环）**：在 `WorkbenchProjectsScreen` 与 `ProjectStudioScreen` 全面接入内置/自定义风格模板列表（`availableTemplates`）、模板一键新建项目（`createProjectFromStyleTemplate`）、当前项目套用模板（`applyProjectStyleTemplate`）及当前项目导出为复用模板（`exportCurrentProjectAsTemplate`）。
* **方案 O（提示词云端过审自检与一键安全改写）**：`PromptSafetyLintChecker` + `DramaRepositoryWave5Extensions`（`lintEpisodePrompts` / `autoSanitizeEpisodePrompts`）已接入 `MainActivity.kt` 与工作室面板，安全改写前自动跳过锁定镜头并创建回滚快照。
* **方案 P（分镜节奏与景别多样性评估与一键去单调优化）**：`ShotPacingAndVarietyAnalyzer` + `DramaRepositoryWave5Extensions`（`analyzeEpisodePacing` / `autoOptimizeEpisodePacing`）已接入 `MainActivity.kt` 与工作室面板，优化前自动跳过锁定镜头并创建回滚快照。
* **方案 Q（多平台发行规格动态切换）**：`MainActivity.kt` 维护 `selectedPublishPlatform` 状态并透传至 `ProjectStudioWave3Actions`，`onGeneratePublishPack` 已替换硬编码 `BILIBILI_1080P` 为当前选中平台规格。
* **方案 R（端侧设备编解码诊断）**：新增 `DeviceCodecDiagnostics` 及配套单元测试，支持端侧硬件编解码能力检测。
* **方案 S（分镜步进式撤销 / 重做栈）**：新增线程安全、按 `episodeId` 隔离的 `StoryboardUndoRedoManager`；`MainActivity.kt` 在 `onSaveShot` 修改单镜时自动记录编辑快照，并全量接线 `canUndo` / `canRedo` / `undoCount` / `redoCount` / `nextUndoLabel` / `onUndoShotEdit` / `onRedoShotEdit`。
* **当前状态**：本地代码与全量接线已完成（**未执行 `git commit` / `git push`，待统一推送触发 CI 验收**）。

## Wave-6 交付记录（P0 全链路止血与体验闭环）

- **方案 T（视频生成一致性上下文 + 预算硬熔断 + 后台保活）**：`VideoGenerationCoordinator.kt` 新增 `ShotPromptContext` 与 `BudgetExceededException`（遇预算超限立即熔断不触发 Failover/重试）；`DramaRepository.kt` 自动装配连续性/三视图/风格控制/自定义负面词上下文；`BatchGenerationWorker.kt` 修复全书连制漏传 `maxBudgetCny`、为单集/批量分镜模式补齐前台保活，并收敛取消范围为专属 Tag `TAG_GENERATION_WORK`。
- **方案 U（PortableArchiveV2 全侧车闭环 + 安全克隆与孤儿清理）**：`ProjectBackupManager.kt` 补齐 `continuityLedgerJson`、`styleControlsJson`、`characterVoiceSpeedsJson`、`episodeSnapshotsJson` 及 Take 元数据保真重映射；`DramaRepository.kt` 接通导出/恢复、修复 `duplicateProject` 独立拷贝本地媒体、补齐 `deleteProject`/`deleteEpisode` 级联清理；`WorkbenchProjectsScreen.kt` 新增删除二次确认与 `.docx` 流式导入。
- **方案 V（云端 TTS MP3 统一解码前置层 + 唇形同步入口校验）**：`GainAndFadeAudioProcessor.kt` 新增 `ensurePcm16MonoWav`，打通云端 MP3 双轨拼接、归一化、口型偏移与 SFX 混音；`LipSyncService.kt` 统一入口前置参数校验；`DramaRepository.kt` 透传 `shot.emotionMood` 并保护原视频不被不可逆覆写。
- **方案 W（小说 ZIP 魔数路由 + Audio-First 流式防 OOM）**：`NovelChapterParser.kt` 新增 ZIP 文件头魔数嗅探自动识别 EPUB/DOCX；`ProjectStudioScriptTab.kt` 通过 `OpenableColumns.DISPLAY_NAME` 保留真实后缀；`AudioFirstChapterSplitter.kt` 重构为 `RandomAccessFile` 流式 RMS 扫描与切片。
- **方案 X/Y/Z（跨波次断链清扫 + 聚合查询 + 时间轴双向 Trim 与 A/B 真缩略图）**：
  - `EpisodeMediaComposer.kt` / `EpisodeVideoAssembler.kt` 接入 `DeviceCodecDiagnostics` 安全降级、片头片尾原声保真、横屏尾卡自适应与 MP3 兼容；
  - `ProductionPreflightChecker.kt` 与 `ModelHubAndProfileScreen.kt` 接通提示词过审自检、跨集连续性预警与熔断器状态；
  - `ShotReviewNoteStore.kt` 支持 `timestampMs` 时间码，`ProjectStudioAssembleTab.kt` 修复审片批注定位真实分镜并新增「取消导出」与全项目多章 FCPXML 1.10 入口；
  - `MainActivity.kt` 补齐 6 类分镜写操作入 Undo 栈 + 原子差集回滚、置顶撤销栏、接通自定义预设删除/锁镜校验/发行包真实封面与字幕、以单次 Room 聚合查询替代书架 N+1 全文扫描；
  - `VisualTimelineEditor.kt` 补齐双向 Trim 与锁镜保护，`ShotTakeComparisonDialog.kt` 新增真实本地首帧异步缩略图预览。
- **新增 7 组 Wave-6 单测与 UI 测试**：`Wave6VideoConsistencyAndBudgetTest`、`Wave6ArchiveV2SidecarCompletenessTest`、`Wave6AudioCompatAndLipSyncTest`、`Wave6NovelAndAudioStreamingTest`、`Wave6CodecFallbackAndComposerTest`、`Wave6PreflightAndReviewNoteTest`、`Wave6RepositoryClosureTest`、`Wave6TimelineAndTakePreviewTest`（共 8 组）。

## Wave-7 交付记录（30 路深度审计 P0-A ~ P0-F 全面推进，保持 Room `version = 5`）

- **Lane 1（小说解析与编剧韧性 P0-A1）**：`NovelChapterParser.kt` 修复 UTF-32LE/BE BOM 判定优先顺序、补齐 `.html/.htm` 路由、拦截 `%PDF-`/OLE2 二进制与 EPUB/DOCX Zip Bomb 25MB 上限；`LlmScriptGenerator.kt` 启用 `lenientJson`（`coerceInputValues`/`allowTrailingComma`/`explicitNulls`）、自动剥离 `<think>` 推理块并新增轻量首中尾抽样 `extractStoryBible(...)`。
- **Lane 2（视频适配器能力矩阵与参数透传 P0-B1）**：`VideoModelModels.kt` 新增 `VideoProviderCapabilities` 能力矩阵、扩展 `VideoGenerationRequest`（`seed`/`fps`/`cfgScale`）与 `ActualCostLedgerEntry`（`stage`/`projectId`/`episodeId`/`quantity`/`unit`）；修复 `KlingVideoAdapter.kt` 多参考图静默覆盖 `lastFrameUrl` 的 P0 Bug；补齐 Seedance/Wanx/Hailuo/Runway/CustomRest 分辨率、负向词、seed 透传及空 URL 键剔除。
- **Lane 3（熔断单飞锁、脱敏与本地首尾帧上传 P0-B2/E2）**：`ProviderCircuitBreaker.kt` 新增 `HALF_OPEN` 单飞探测锁与 JSON 持久化；`VideoModelAdapter.kt` 新增 `SecretRedactor` 全局脱敏与 `Retry-After` 解析；`VideoGenerationCoordinator.kt` 自动上传本地首尾帧/关键帧（禁止透传本地路径）、移除隐式参考图回填首帧并修复并发热更新竞态；`FrameExtractorHelper.kt` 原子落盘与阶梯尾帧回退。
- **Lane 4（配音情绪归一化、LUFS/真峰值限幅与口型规范化 P0-C1）**：`CloudTtsService.kt` 新增 `CanonicalTtsEmotion` 中文情绪→厂商标准枚举映射、Fish Speech `speed` 透传与停顿标签清洗；`GainAndFadeAudioProcessor.kt` 新增 BS.1770-4 `LufsLoudnessAnalyzer` 与母线 `-1.0 dBTP` `TruePeakLimiterAudioProcessor`；`BgmDucking.kt` 升级对数/等功率包络；`LipSyncService.kt` 真实时长校验与不可变时间戳输出命名。
- **Lane 5（真转场、智能重构图、异构合片与缓存/磁盘守卫 P0-D1/E3）**：新建 `StorageSpaceGuard.kt`（`StatFs` 硬预检）；`RenderFingerprintCache.kt` 新增 `findReusableOutputByFingerprint` 解决时间戳文件名导致的 0% 缓存命中率并加 LRU 64 / 30 天 TTL；`EpisodeMediaComposer.kt` 挂载母线 `-1.0 dBTP` 限幅器、升级双向平滑淡化/滑入擦除转场并新增 `reframeVideo`（`CENTER_CROP`/`BLUR_PILLARBOX`/`OFFSET_CROP`）；`EpisodeVideoAssembler.kt` 全量探测异构音画统一规格。
- **Lane 6（专业 NLE/PDF/发行包加固 P0-D2）**：`FcpXmlTimelineExporter.kt` 移除废弃 `<asset src>`、改整数帧累加器并新增自包含 `media/` ZIP 打包；`JianyingDraftExporter.kt` 补齐转场、多章 BGM 与标准字幕富文本 JSON；`StoryboardPdfExporter.kt` 动态流式分页与字段开关；`PublishPackageGenerator.kt` 按平台比例裁切封面并以 `ZipEntry.STORED` 流式零拷贝打视频 ZIP。
- **Lane 7（Android 15 保活合规、加密 `.hgcfg` 换机与诊断包 P0-E1/F2）**：`AndroidManifest.xml` 补齐 `FOREGROUND_SERVICE_MEDIA_PROCESSING` 与 `adjustResize`，备份规则排除数据库与崩溃日志；`BatchGenerationWorker.kt` 适配 API 35 媒体前台类型、5.5h 安全超时续跑、侧车暂停/断点续传及 3 种新后台模式；`KeystoreCrypto.kt`/`SecureConfigStore.kt` 新增 PBKDF2+AES-GCM `.hgcfg` 加密迁移、Keystore 失效防覆盖保护、`AudioHostConfig` 与 `CostGovernanceConfig`；新建 `DiagnosticBundleExporter.kt` 一键脱敏诊断 ZIP。
- **Lane 8（SQL 零迁移投影、回收站、项目路由与分镜批量扩展 P0-F1/E3/D）**：`DramaDatabase.kt`（保持 `version = 5`）新增排除 `sourceNovelText` 的 `EpisodeSummaryRow`、`observeEpisodeTakes` 与 `ShotProjectRefRow`；`ActualCostLedger.kt` 支持按 `stage` 汇总与 CSV 列；新建 `ProjectLifecycleStore.kt`（软删除回收站/冷归档/置顶标签）、`ProjectModelRoutingStore.kt`（项目级模型路由覆盖）与 `DramaRepositoryWave7Extensions.kt`（分镜拆合、多选批量操作、口型回滚与孤儿存储巡检清理）。
- **Lane 9（仓库核心 P0 修复、备份 SHA-256 与连续性缓存/优先级）**：`DramaRepository.kt` 修复 `selectShotTake` 口型假回滚与重配音回退、`splitEpisodeInHalf` 事务迁分镜、`importAudioFirstChapter` 预解码、`generateAllShotsInEpisode` 尾帧衔接与锁镜跳过、`restoreEpisodeSnapshot` 媒体路径校验降级、`assembleEpisodeVideo` 缓存复用与空间守卫；`DramaRepositoryWave4Extensions.kt` 消除跨项目全表扫描；`ProjectBackupManager.kt` 补齐流式 SHA-256 校验与失败孤儿清理；`ContinuityStateStore.kt` 写通内存缓存与降序截断优先；`PromptCompiler.kt` 服装覆盖优先级与 Runway 纯英文连续性标签。
- **Lane 10（时间线双向同步、连续性停用 UI、Coil 内存防爆与 CI/Release 门禁）**：`VisualTimelineEditor.kt` & `InlineCinemaPreviewPlayer.kt` 实现播放头拖拽 Seek ↔ 预览双向同步、时间戳批注透传与口型偏移锁定；`Wave3StudioPanels.kt` 补齐连续性 `endEpisodeIndex` 与 `isActive` 停用切换；`HuangguoApp.kt` 接入 Coil 18% 内存上限 + RGB_565 与 5 份滚动脱敏崩溃日志；`app/proguard-rules.pro` 扩展至全包序列化保护；`app/build.gradle.kts` & `.github/workflows/android-build.yml` 补齐严格 Release 签名门禁、`work-testing` 依赖与 `lintDebug assembleRelease` 验证。
- **新增 10 组 Wave-7 单元测试与 UI 测试**：`Wave7NovelAndLlmResilienceTest`、`Wave7VideoAdapterMatrixTest`、`Wave7ResilienceAndFrameUploadTest`、`Wave7AudioLufsAndTtsTest`、`Wave7ComposerReframeAndCacheTest`、`Wave7ProExportersTest`、`Wave7SecurityAndWorkerTest`、`Wave7LifecycleRoutingAndBatchTest`、`Wave7RepoCoreFixesTest`、`Wave7TimelineAndUiTest`。

## Wave-8 模块化架构与推进记录（10 条并行轨道，保持 Room `version = 5`）

- **架构防膨胀设计 (`ui/workbench/Wave8StudioActions.kt`)**：沿用 `ProjectStudioWave2Actions` / `ProjectStudioWave3Actions` 独立动作聚合包模式，新增 `StudioWave8Actions` 数据类封装全部 17 项 Wave-8 UI 回调（内置全默认 no-op Lambda、`StudioWave8Actions.noop()` 与 `hasAnyCustomHandler()` 诊断辅助，并配齐 `Wave8StudioActionsTest` 单元测试），避免 `MainActivity.kt` / `ProjectStudioScreen.kt` 参数与字节码膨胀触发 `MethodTooLargeException`。
- **10 条并行推进轨道（P0 UI 接线 + P1 核心工作流深化）**：
  1. **P0 分镜拆合与批量编排 UI 接线**：打通分镜拆分 (`onSplitShot`)、相邻分镜合并 (`onMergeWithNextShot`)、多选批量锁镜/换引擎/改时长/删镜 (`onBatchLockShots` / `onBatchChangeProvider` / `onBatchChangeDuration` / `onBatchDeleteShots`) 与口型同步回滚 (`onRollbackLipSync`)。
  2. **P0 项目级模型路由与生命周期管理 UI 接线**：接入 `ProjectModelRoutingStore` 配置面板 (`onOpenProjectModelRouting`) 以及 `ProjectLifecycleStore` 软删除回收站/冷归档/置顶管理。
  3. **P0 智能重构图与自包含 FCPXML ZIP 导出 UI 接线**：接入 `EpisodeMediaComposer.reframeVideo` (`onReframeEpisodeVideo`) 与 `FcpXmlTimelineExporter.exportFcpXmlPackageZip` (`onExportFcpXmlZip`)。
  4. **P0 后台成片合成与长片合集入队 UI 接线**：接入 `BatchGenerationWorker.enqueueAssembleEpisode` (`onEnqueueBackgroundAssemble`) 与 `enqueueMergeLongFilm` (`onEnqueueBackgroundMergeLongFilm`)。
  5. **P0 加密 `.hgcfg` 换机与一键脱敏诊断包 / 孤儿存储清理 UI 接线**：在模型与设置中心贯通 Wave-7 安全与运维工具。
  6. **P1 全工程全局检索（Global Search）**：跨集检索分镜台词、旁白、画面提示词、角色与审片批注并支持直达定位 (`onOpenGlobalSearch`)。
  7. **P1 单镜 AI 改写（Single-Shot AI Rewrite）**：面向单个未锁定分镜的定向台词/画面提示词 AI 精修与改写预览 (`onOpenSingleShotRewrite`)。
  8. **P1 多集批量归档（Multi-Episode Archive）**：支持按选定剧集批量打包导出成片/字幕/工程归档包 (`onBatchArchiveEpisodes`)。
  9. **P1 分镜重排与自定义音频导入（Shot Reorder & Custom Audio）**：支持同集分镜顺序重排 (`onMoveShot`) 与单镜导入本地自定义音频 (`onImportShotAudio`)。
  10. **P0/P1 动作包契约与交接基线（本轨道）**：落地 `Wave8StudioActions.kt`、`Wave8StudioActionsTest.kt` 与 `HANDOFF.md` 基线同步。
- **范围排除声明**：按用户明确决定，**双语字幕 LLM 自动翻译（Bilingual Subtitle LLM Translation）继续显式排除**，不纳入 Wave-8 实现范围。
