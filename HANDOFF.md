# 小说 AI 影视工作台 — 项目交接文档 (Handoff)

> 更新时间：2026-12-10 · 仓库：`https://github.com/lmx001lmx/project` (`main`) · 当前状态：长篇小说真人 AI 长视频全生命周期（13 项收口 + 38 项进阶能力）与本次 P0 连通闭环（整集预演、BGM 人声闪避、质检恢复、实际成本账本、后台生产保护）已全部推送至远端 `main`，GitHub Actions CI [#48512021640](https://github.com/lmx001lmx/project/actions/runs/48512021640)（对应提交 `b99f36d`）**405 / 405 全部通过**，Debug APK（`16,981,231` bytes）已打包上传。

## 1. 项目概览

* **应用定位**：**长篇小说 → 忠实原著真人 AI 长视频工作台**（`小说 AI 影视工作台`），完整覆盖 `.txt` / `.epub` / `.docx` / `.md` 整本导入与微信/文件管理器 `ACTION_VIEW`·`ACTION_SEND` 直达、网文杂质清洗、原著在线校对与对半拆章/合章/批量删章、超长单章自动分段忠实拆镜、离线原著忠实度核对、跨章剧情记忆 (`storyMemorySummary`) 手工纠偏、全书设定圣经（Story Bible）、项目级多音字读音词典 & 全局负向词 & 片头片尾视频挂载、重复角色合并/登场章节索引/智能分音色/场景时段变体/孤儿资产清理、单镜配音试听/状态筛选/克隆分镜/导入本地视频/承接上镜尾帧/Take 历史回滚/最终提示词预演/定稿锁定、11 种端侧音效（含 6 种电影环境拟音）、分镜级连续预演/时间轴裁剪/配音偏移/字幕/BGM 闪避、审片播放器进度拖动与倍速、时间轴缩放、WorkManager 非计量网络+充电+电量保护后台连制与预算熔断、API 并发限流与 429 退避、视频下载质检/备用引擎容灾/同引擎一次质量重试/逐次提交成本账本、音画时长自检校准、720p/1080p 画质档位与角落水印、渲染期屏幕常亮、低磁盘空间预警、有声剧 `.wav+.lrc` / `.vtt` / SRT 回导 / 图文导演表 `.html` / 多章剪映草稿 `.zip` / 合集横屏封面 / 发布运营物料包、6 引擎全量连通性实测、API 调用统计看板、草稿/正式一键档位、脱敏配置导入导出、含资产 `.zip` 跨设备工程包、全局存储管理与真机崩溃日志诊断。
* **视觉体系**：**清爽浅色 / 冷灰极简工作室风格**（`#F4F6F9` 画布、`#FFFFFF` 卡片、`#E2E8F0` 细边框、`#2563EB` 工作室钴蓝主色、浅色状态栏），已彻底删除遗留的 C 端 `ui/theater/` 与 `DramaPacingDoctor`。
* **Package / Application ID**：`com.huangguo.drama`
* **系统支持**：Android 8.0 (`minSdk = 26`) ~ Android 15 (`targetSdk = 35` / `compileSdk = 35`)
* **代码规模**：53 个主源码 `.kt` 文件、60 个单元测试 / Compose UI 测试套件（共 113 个 `.kt` 文件，405 个自动化测试用例）。

## 2. 核心目录与模块架构

```text
app/src/main/java/com/huangguo/drama/
├── HuangguoApp.kt                        # 全局应用、手动依赖注入容器与全局未捕获异常崩溃日志记录 (filesDir/last_crash.log)
├── MainActivity.kt                       # 纯工作台 3-Tab 导航、全量回调接线、ACTION_VIEW/ACTION_SEND 外部文件直达与渲染期屏幕常亮
├── domain/
│   ├── NovelChapterParser.kt             # .txt / .epub / .docx (标准库 Zip+XmlPullParser, 防 Zip Slip/XXE) / .md 解析、网文杂质清洗与短章合并
│   ├── NovelFidelityChecker.kt           # 离线原著忠实度核对器（对白覆盖率、漏绑角色、时长与镜头密度建议）
│   ├── ProductionCostEstimator.kt        # 计入旁白+对白双轨 TTS 的单集/全书剩余预算估算器
│   └── model/
│       ├── DramaModels.kt                # VideoAspectRatio (默认 16:9)、narratorVoiceId、storyBibleNotes、sourceNovelText、narration
│       └── VideoModelModels.kt           # 6 大 AI 引擎配置、多模型容灾策略、调用日志与实际成本 JSONL 账本模型
├── data/
│   ├── DramaRepository.kt                # 统一业务仓库（全量导入/拆合删章/忠实度/记忆编辑/词典负向词/Take历史回滚/克隆与本地视频/尾帧承接/场景变体/登场索引/孤儿清理/音画校准/章节BGM sidecar/提示词预演/断点续产/有声剧/WebVTT/SRT回导/HTML导演表/多章剪映/合集封面/发布物料/6引擎探活/日志统计/档位并发/磁盘预警/存储清理/克隆与跨设备ZIP）
│   ├── ProjectBackupManager.kt           # Room v5 全字段无损 JSON 原子备份/导入 + 含资产 .zip 跨设备打包/解压 (防 Zip Slip)
│   ├── local/
│   │   ├── DramaDatabase.kt              # Room v5 数据库 + MIGRATION_1_2 / 2_3 / 3_4 / 4_5
│   │   ├── KeystoreCrypto.kt             # AndroidKeyStore AES-256-GCM 加解密
│   │   ├── SecureConfigStore.kt          # DataStore 加密配置存储 + ProductionProfilePreset + 并发度设置 + 脱敏配置导出/导入
│   │   └── SeedDataFactory.kt            # 16:9 电影级长篇小说示范工程
│   └── remote/
│       ├── LlmScriptGenerator.kt         # OpenAI 兼容编剧引擎 + >3200字超长单章自动分段忠实拆镜 + 离线兜底
│       ├── PromptCompiler.kt             # 16:9/21:9 电影构图、多角色锚点、Story Bible 注入与项目自定义全局负向词编译
│       ├── ImageGenerationService.kt     # 按画幅适配尺寸的文生图 + 3 模式图床直传
│       ├── CloudTtsService.kt            # 云端配音与参考干声克隆
│       ├── LipSyncService.kt             # 口型同步（fal.ai LatentSync / 可灵 / MuseTalk）
│       ├── VideoGenerationCoordinator.kt # 分镜生成编排、Semaphore 并发限流、429/503 指数退避、下载质检、备用引擎容灾、同引擎一次质量重试与逐次提交 JSONL 成本账本
│       ├── AutoEpisodeDirector.kt        # 全自动导演（零分镜自动忠实拆镜、双轨配音、分镜锁定跳过与多章预算熔断）
│       ├── ProductionPreflightChecker.kt # 全链路体检 + 长篇小说四维就绪诊断
│       └── *VideoAdapter.kt              # 7 大视频模型适配器（全链路默认 16:9）
├── media/
│   ├── EpisodeMediaComposer.kt           # Media3 多轨混剪（720p/1080p 画质档位、角落水印、片头片尾视频挂载、底部电影字幕、章节片头卡、胶片调色、2.5D Ken Burns）
│   ├── EpisodeVideoAssembler.kt          # Media3 Transformer 拼接与 MediaStore 系统相册导出
│   ├── GainAndFadeAudioProcessor.kt      # PCM 响度归一化、软限幅、readWavDurationMs、旁白+对白静音拼接
│   ├── SrtSubtitleExporter.kt            # 双轨 SRT / ASS / WebVTT (.vtt) / LRC (.lrc)、SRT 解析回导、多章 SRT 合并与章节时间码目录
│   ├── DramaCoverPosterGenerator.kt      # 16:9/21:9 (1920x1080) 自定义标题/副标题/角标横屏合集封面与 9:16 海报
│   ├── JianyingDraftExporter.kt          # 单章与多章长片合集剪映多轨草稿 ZIP 打包（含章节分段标记）
│   ├── BuiltInBgmSynthesizer.kt          # 端侧多情绪 BGM 合成器（预演与成片均可复用）
│   ├── BuiltInSfxSynthesizer.kt          # 端侧 SFX 合成器（共 11 种音效：5 种基础戏剧音效 + 雨夜/闷雷/拔剑/脚步/推门/夜风 6 种电影环境拟音）
│   ├── VideoQualityInspector.kt          # 黑屏/静帧质检与成片验收门禁
│   └── LocalDramaVideoSynthesizer.kt     # 端侧演练片源合成器
├── work/
│   └── BatchGenerationWorker.kt          # WorkManager 后台队列（Android 14/15 dataSync 前台保活、非计量网络/充电/非低电量约束、20% 低电量重试、预算熔断、全书多章连制、pruneWork 与全部取消）
└── ui/
    ├── theme/Theme.kt                    # 清爽浅色/冷灰极简视觉系统
    ├── components/                       # 通用组件与矢量图标
    ├── queue/GenerationQueueScreen.kt    # 全局生成队列（含「清理已完成」「全部取消」与任务监控）
    ├── models/ModelHubAndProfileScreen.kt# 6 引擎就绪条与全量连通性实测、一键生产档位、并发限流、脱敏配置导入导出、API 调用统计看板、本地存储管理与崩溃日志诊断
    └── workbench/
        ├── WorkbenchProjectsScreen.kt    # 书架搜索、最近更新/书名/完片进度排序、进度条、行内元数据编辑、.txt/.epub/.docx/.md 导入、克隆与 .zip 导入
        ├── ProjectStudioScreen.kt        # 全能导演工作室（断点续产、章节快搜、低空间预警、忠实度核对、跨章记忆编辑、批量删章、读音词典/负向词、孤儿资产清理、角色登场索引、场景变体、分镜筛选/试听/克隆/本地视频/尾帧承接/Take回滚/提示词预演/锁镜、分镜序列连续预演、章节BGM持久化选择、720p·1080p与水印、音画校准、有声剧/VTT/SRT回导/HTML导演表/多章剪映/合集封面/发布物料包）
        ├── InlineCinemaPreviewPlayer.kt  # 工作台内嵌审片播放器（单成片/分镜序列复用；裁剪、配音偏移、静音补齐、字幕、BGM闪避；进度条拖动、0.75x~2.0x 倍速、±5s 快进退）
        ├── PreviewClip.kt                # 分镜预演片段模型（视频/配音/台词/旁白、裁剪与音频偏移、可播文件校验）
        └── VisualTimelineEditor.kt       # 四轨可视化时间轴（0.5x/1.0x/2.0x 缩放、总时长与锁镜标尺）
```

## 3. 数据库版本与迁移 (`DramaDatabase`, `version = 5`)

* `MIGRATION_1_2` → `MIGRATION_4_5` 全部平滑增量迁移；分镜定稿锁定、Take 历史、读音词典/负向词/片头片尾及断点续产记录均采用原子 JSON 文件存储，零额外 Schema 风险。

## 4. 关键工程规范与避坑点

1. **协程取消安全与零泄漏**：所有 `catch` 均优先重抛 `CancellationException`；文件写入均使用 `.tmp` 原子落盘；`deleteProject` 与 `batchDeleteEpisodes` 级联清理全部关联磁盘文件。
2. **Android 14/15 后台保活、防休眠与安全解析**：`AndroidManifest.xml` 已声明 `FOREGROUND_SERVICE_DATA_SYNC` / `POST_NOTIFICATIONS`、`SystemForegroundService(dataSync)` 与外部文件 `ACTION_VIEW`/`ACTION_SEND`；渲染期自动持有 `FLAG_KEEP_SCREEN_ON`；`.epub`/`.docx`/`.zip` 严格防范 Zip Slip 与 XXE。
3. **音色自动分配优先级**：`DramaRepository.autoAssignCharacterVoices` 先按角色身份字段（`name`/`roleTag`/`appearancePrompt`）判定性别，再回退参考 `voiceStyle`，防止 `CharacterAsset` 默认 `voiceStyle = "磁性低沉青年音"` 误覆盖女性角色。
4. **Robolectric & Compose 测试规范**：
   * 涉及 `Dispatchers.Main`（如 `EpisodeMediaComposer.composeEpisode`）的 `runTest` 必须配置 `Dispatchers.setMain(UnconfinedTestDispatcher())` / `Dispatchers.resetMain()`，避免 Robolectric 主线程 Looper 暂停死锁。
   * 严禁在 Material 3 `AlertDialog` 中嵌套 `verticalScroll` + `OutlinedTextField`。
   * Compose `LazyColumn` 测试定位屏幕外元素需使用 `performScrollToNode(...)`；跨测试共用 `DataStore` 配置时需显式重置初始状态。
5. **固定调试签名与 CI/CD 超时保护**：使用固定 `app/debug.keystore` 与基于 `GITHUB_RUN_NUMBER` 的自增 `versionCode`；`app/build.gradle.kts` 已为 `testDebugUnitTest` 配置 `Duration.ofMinutes(8)` 任务超时，`.github/workflows/android-build.yml` 已配置 `timeout-minutes: 15`。
6. **分镜生成验收与成本口径**：云端下载成片必须通过 `VideoQualityInspector.inspect`（云端最小 `16` 字节，`LOCAL_DEMO` 最小 `1` 字节）；质检失败会删除坏片，若没有备用引擎仅做一次同引擎质量重试。实际成本账本固定为 `shotsDir.parentFile/actual_cost_ledger.jsonl`，每次提交尝试都会写入 `ActualCostLedgerEntry`；只有被 provider 接受的提交按费率估算计费，429/被拒尝试记 `0.0 CNY`。
7. **章节 BGM 与后台生产约束**：章节级 BGM 路径持久化在 `filesDir` 同级的 `episode_bgm/<safeEpisodeId>.path` sidecar 中，Room 仍为 v5；读取失败安全降级为空。`BatchGenerationScheduler` 的后台生成请求统一要求 `UNMETERED`、充电与非低电量，执行前再检查电量；低于 20% 且未充电时 `Result.retry()`。
8. **预演播放器降级**：`InlineCinemaPreviewPlayer` 的 Media3 初始化、轮询与播放器错误均受 `runCatching` / fallback 保护，`LOCAL_DEMO` 与已导出 MP4 自动回退为单 MediaItem 播放，不因测试或低端环境阻断工作台。

## 5. 最新 CI 验收记录

* **验收提交**：`b99f36d8f8be8f71ca0a69ebb0f4b22f5707ff81`（2026-12-10）
* **CI Run**：[Android CI & APK Build #48512021640](https://github.com/lmx001lmx/project/actions/runs/48512021640) — `success`
* **测试结果**：`405 tests completed, 0 failed, 0 skipped`（Gradle HTML 汇总 `100% success`，用时 `1m12.52s`）
* **CI 产物**：`huangguo-drama-debug-apk`（`16,981,231` bytes）与 `unit-test-reports`（`97,232` bytes）

## 6. 本次 P0 连通闭环明细

* **整集预演**：新增 `PreviewClip` 模型，`ProjectStudioScreen` 可从分镜时间轴/单镜入口构建连续分镜序列；`InlineCinemaPreviewPlayer` 用 Media3 拼接裁剪视频、正偏移补前置静音、负偏移跳过配音前缀、对白/旁白字幕与独立 BGM 轨；单成片或导出 MP4 仍回退单 `MediaItem`。
* **BGM 闪避与持久化**：预演/成片链路支持章节内置情绪 BGM 与音量；人声出现时 BGM 目标增益降至约 `45%`；选择结果写入 `episode_bgm` sidecar，重进工作台自动恢复。
* **生成质量恢复**：`VideoGenerationCoordinator` 完成下载后统一质检；坏片删除并触发备用引擎容灾，无备用引擎时仅重试一次同引擎；失败路径保留既有 `FAILED` 状态与错误消息。
* **成本可审计**：`SUBMIT` / `SUBMIT_RETRY` / `FAILOVER_SUBMIT` / `QUALITY_RETRY_SUBMIT` 都落 JSONL 账本，能区分 attempt、outcome、HTTP code、provider 费率与错误原因。
* **后台可靠生产**：后台生成受非计量网络、充电与非低电量约束；运行时电量低于 20% 且未充电立即延后，避免半途下载/渲染被系统打断。
* **回归测试**：协调器覆盖 `429 → 被拒 1 字节 → 通过 32 字节` 的账本序列；预演覆盖裁剪/偏移/闪避增益；Worker 覆盖电量阈值策略。
