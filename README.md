<img src="assets/icon.svg" width="64" height="64" alt="">

# 小说 AI 影视工作台 (Android)

面向**长篇小说 → 忠实原著真人 AI 长视频**全生命周期的原生 Android 影视制片工作台（Kotlin + Jetpack Compose + Material 3 + Media3 ExoPlayer / Transformer + Room v5 + WorkManager + DataStore + OkHttp）。

采用**清爽浅色 / 冷灰极简工作室风格**与纯工作台 3-Tab 架构（**项目书架** / **生成队列** / **模型与配置**），默认输出 `16:9` 宽屏影视画幅（支持 `21:9` 电影宽银幕与 `9:16` 竖屏）。

## 核心能力

### 1. 长篇小说整本导入、有声书切镜与忠实原著拆镜
- **多格式整本解析与系统直达**：支持 `.txt` / `.epub` / `.docx` / `.md` 导入及微信/文件管理器 `ACTION_VIEW`、`ACTION_SEND` 分享直达，内置网文杂质清洗、短章自动合并、在线原著校对、对半拆章、与下章合并及批量删章。
- **Audio-First 有声书自动切镜 (`AudioFirstChapterSplitter`)**：纯端侧支持**模式 A（SRT/LRC 字幕时间码智能合并）**与**模式 B（16-bit PCM WAV 静音能量自动切分）**，精确裁切分镜配音 `.wav` 并自动生成带景别/运镜交替的分镜草案入库。
- **超长单章忠实拆镜与连贯性控制**：`> 3,200` 字超长单章自动按段落分段忠实拆镜；内置离线**原著忠实度核对**、**跨章剧情记忆 (`storyMemorySummary`)** 手工编辑、**全书设定圣经 (Story Bible)**，以及项目级**多音字读音词典、全局负向词、片头/片尾视频挂载、风格情绪板与全局 Seed 锚定**。

### 2. 角色、场景资产库与视觉一致性
- **角色与场景管理**：支持按画幅一键生成角色定妆照、**角色四视角三视图设定表（含端侧离线绘制兜底）**与场景概念图、重复角色合并（自动迁移分镜引用）、角色登场章节索引、智能角色分音色、**角色独立语速控制 (`0.75x–1.35x`)**、场景时段变体派生，以及孤儿/未引用资产扫描与一键清理。
- **全链路提示词编译 (`PromptCompiler`)**：自动注入角色外貌与服装锚点、**三视图多角度一致性约束**、场景环境、Story Bible、风格情绪板/全局 Seed 与自定义负向词，支持单镜最终提示词预演。

### 3. 分镜精剪、导演审片闭环与多轨合成
- **精细化分镜工作流**：支持分镜状态筛选、**导演审片批注与「仅看待返修」筛选**、**章节分镜版本快照（每章 5 版）与一键回滚**、**跨集/全书分镜提示词批量查找替换（自动跳过锁镜并先建快照）**、单镜配音试听、克隆分镜、绑定本地视频、承接上一镜尾帧、**任意时间戳精准抽帧设下镜首帧**、Take 历史回滚以及定稿锁定。
- **审片与时间轴**：内嵌 `InlineCinemaPreviewPlayer`（支持单成片与分镜序列连续预演、裁剪、配音偏移、字幕、BGM 闪避、进度拖动、`0.75x–2.0x` 倍速、`±5s` 快进退与**底部快捷「记批注」**）与四轨 `VisualTimelineEditor`（`0.5x / 1.0x / 2.0x` 缩放、总时长与锁镜标尺）。
- **端侧多轨混剪 (`EpisodeMediaComposer`)**：支持**动态时间包络人声闪避（250ms Attack / 350ms Release）**、**SHA-256 渲染指纹秒级缓存复用**、`720p 快速审片` / `1080p 电影正式版` 画质档位、角落审片水印、片头片尾视频拼接、底部电影字幕、章节片头卡、胶片调色、2.5D Ken Burns 动效、音画时长自检校准、渲染期屏幕常亮（`FLAG_KEEP_SCREEN_ON`），内置多情绪 BGM（支持章节持久化）与 **11 种端侧音效**（含 6 种电影环境拟音）。

### 4. 多格式成片交付与跨设备迁移 v2
- 支持单集/多集 MP4 导出至系统相册、**单章与多章合集剪映草稿 `.zip`**（含章节分段标记）、**有声剧 `.wav + .lrc`**、双轨 `.srt` / `.ass` / `.vtt` 字幕及修改后 SRT 回导、自包含**图文分镜导演表 `.html`（自动附带审片批注）**、自定义标题/副标题/角标的横屏合集封面、**发布运营物料包**。
- **跨设备工程包 `.zip` v2**：向下兼容 v1，除 Room v5 全字段与媒体资产外，完整无损迁移读音词典/负向词/片头片尾视频、分镜锁定、章节 BGM、Take 历史、审片批注、角色三视图、实际成本账本切片与上次活跃章节，并在导入时自动完成全量 ID 重映射与防 Zip Slip 校验。

### 5. 6 大 AI 引擎对接、熔断路由与后台连制
所有 API Key 均经 `AndroidKeyStore` AES-256-GCM 加密存储于 `SecureConfigStore`：
- **7 大视频引擎适配器**：即梦 / 火山方舟 Seedance、可灵 AI (Kling，支持 AK+SK 自动签发 HS256 JWT)、海螺 AI (MiniMax Hailuo)、通义万相 (DashScope Wanx)、Runway Gen-3 / Gen-4、自定义 REST / 中转网关，以及免 Key **本地演练合成引擎**。
- **全链路配套引擎**：OpenAI 兼容编剧 LLM（含离线兜底）、文生图 & 3 模式图床直传、云端 TTS（支持角色独立语速）& 干声克隆、口型同步（fal.ai LatentSync / 可灵 / MuseTalk）。
- **生产管控与后台队列**：6 引擎全量连通性实测、**视频 API 熔断器与实时健康度路由（连续 3 次致命故障 10 分钟冷却自动短路备选引擎 + 手动重置）**、一键切换「低成本草稿 / 电影精制」档位、视频并发限流 (`1..3`) 与 `429/503` 指数退避、下载质检与备用引擎容灾/同引擎一次质量重试、逐次提交 JSONL **实际成本账本**、脱敏配置 JSON 导入导出、API 调用统计看板、WorkManager Android 14/15 `dataSync` 前台保活与非计量网络/充电/20%低电量保护连制、**预算熔断**、大工程 DAO 轻量聚合进度查询、低磁盘空间预警、本地存储清理与真机崩溃日志诊断。

## 环境要求与构建

- **Android 支持**：Android 8.0 (`minSdk = 26`) ~ Android 15 (`targetSdk = 35` / `compileSdk = 35`)
- **构建环境**：JDK 17、Gradle 8.9
- **Release 正式签名环境变量（可选）**：`RELEASE_STORE_FILE`、`RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`（未提供时自动回退至 `app/debug.keystore`，已启用 R8 混淆与资源压缩）。
- **常用命令**：
  ```bash
  ./gradlew testDebugUnitTest   # 运行全部单元测试与 Compose UI 测试
  ./gradlew assembleDebug       # 构建 Debug APK
  ./gradlew assembleRelease     # 构建 R8 混淆瘦身 Release APK
  ```

## 云端 CI 编译与 APK 获取

仓库已配置 GitHub Actions 工作流 [`.github/workflows/android-build.yml`](.github/workflows/android-build.yml)。每次推送到 `main` 分支后，云端自动执行全部单元测试 (`testDebugUnitTest`) 并打包 `app-debug.apk` 上传至 Actions Artifact (`huangguo-drama-debug-apk`)。

> 详细目录架构、Room v5 迁移、工程避坑规范与最新 CI 验收记录请参阅 [项目交接文档 (`HANDOFF.md`)](HANDOFF.md)。
