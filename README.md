<img src="assets/icon.svg" width="64" height="64" alt="">

# 小说 AI 影视工作台 (Android)

面向**长篇小说 → 忠实原著真人 AI 长视频**全生命周期的原生 Android 影视制片工作台（Kotlin + Jetpack Compose + Material 3 + Media3 ExoPlayer / Transformer + Room v5 + WorkManager + DataStore + OkHttp）。

采用**清爽浅色 / 冷灰极简工作室风格**与纯工作台 3-Tab 架构（**项目书架** / **生成队列** / **模型与配置**），默认输出 `16:9` 宽屏影视画幅（支持 `21:9` 电影宽银幕与 `9:16` 竖屏）。

## 核心能力

### 1. 长篇小说整本导入与忠实原著拆镜
- **多格式整本解析与系统直达**：支持 `.txt` / `.epub` / `.docx` / `.md` 导入及微信/文件管理器 `ACTION_VIEW`、`ACTION_SEND` 分享直达，内置网文杂质清洗、短章自动合并、在线原著校对、对半拆章、与下章合并及批量删章。
- **超长单章忠实拆镜与连贯性控制**：`> 3,200` 字超长单章自动按段落分段忠实拆镜；内置离线**原著忠实度核对**（对白覆盖率、漏绑角色与镜头密度诊断）、**跨章剧情记忆 (`storyMemorySummary`)** 手工编辑、**全书设定圣经 (Story Bible)**，以及项目级**多音字读音词典、全局负向词、片头/片尾视频挂载**。

### 2. 角色、场景资产库与视觉一致性
- **角色与场景管理**：支持按画幅一键生成角色定妆照与场景概念图、重复角色合并（自动迁移分镜引用）、角色登场章节索引、智能角色分音色、场景时段变体派生，以及孤儿/未引用资产扫描与一键清理。
- **全链路提示词编译 (`PromptCompiler`)**：自动注入角色外貌与服装锚点、场景环境、Story Bible 与自定义负向词，支持单镜最终提示词预演。

### 3. 分镜精剪、可视化时间轴与多轨合成
- **精细化单镜控制**：支持分镜状态筛选、单镜配音试听、克隆分镜、绑定本地视频、承接上一镜尾帧作为首帧、**Take 历史（最多保留 5 版）一键回滚**以及**定稿锁定**（批量重生成自动跳过）。
- **审片与时间轴**：内嵌 `InlineCinemaPreviewPlayer`（进度拖动、`0.75x–2.0x` 倍速、`±5s` 快进退）与四轨 `VisualTimelineEditor`（`0.5x / 1.0x / 2.0x` 缩放、总时长与锁镜标尺）。
- **端侧多轨混剪 (`EpisodeMediaComposer`)**：支持 `720p 快速审片` / `1080p 电影正式版` 画质档位、角落审片水印、片头片尾视频拼接、底部电影字幕、章节片头卡、胶片调色、2.5D Ken Burns 动效、音画时长自检校准、渲染期屏幕常亮（`FLAG_KEEP_SCREEN_ON`），内置多情绪 BGM 与 **11 种端侧音效**（含雨夜/闷雷/拔剑/脚步/推门/夜风 6 种电影环境拟音）。

### 4. 多格式成片交付与跨设备迁移
- 支持单集/多集 MP4 导出至系统相册、**单章与多章合集剪映草稿 `.zip`**（含章节分段标记）、**有声剧 `.wav + .lrc`**、双轨 `.srt` / `.ass` / `.vtt` 字幕及修改后 SRT 回导、自包含**图文分镜导演表 `.html`**、自定义标题/副标题/角标的横屏合集封面、**发布运营物料包**，以及 Room v5 JSON 备份与含媒体资产的**跨设备工程包 `.zip`**。

### 5. 6 大 AI 引擎对接、后台连制与运维监控
所有 API Key 均经 `AndroidKeyStore` AES-256-GCM 加密存储于 `SecureConfigStore`：
- **7 大视频引擎适配器**：即梦 / 火山方舟 Seedance、可灵 AI (Kling，支持 AK+SK 自动签发 HS256 JWT)、海螺 AI (MiniMax Hailuo)、通义万相 (DashScope Wanx)、Runway Gen-3 / Gen-4、自定义 REST / 中转网关，以及免 Key **本地演练合成引擎**。
- **全链路配套引擎**：OpenAI 兼容编剧 LLM（含离线兜底）、文生图 & 3 模式图床直传、云端 TTS & 干声克隆、口型同步（fal.ai LatentSync / 可灵 / MuseTalk）。
- **生产管控与后台队列**：6 引擎全量连通性实测、一键切换「低成本草稿 / 电影精制」档位、视频并发限流 (`1..3`) 与 `429/503` 指数退避、脱敏配置 JSON 导入导出、API 调用统计看板、WorkManager Android 14/15 `dataSync` 前台保活多章连制与**预算熔断**、低磁盘空间预警、本地存储清理与真机崩溃日志诊断。

## 环境要求与构建

- **Android 支持**：Android 8.0 (`minSdk = 26`) ~ Android 15 (`targetSdk = 35` / `compileSdk = 35`)
- **构建环境**：JDK 17、Gradle 8.9
- **常用命令**：
  ```bash
  ./gradlew testDebugUnitTest   # 运行全部 402 个单元测试与 Compose UI 测试
  ./gradlew assembleDebug       # 构建 Debug APK
  ```

## 云端 CI 编译与 APK 获取

仓库已配置 GitHub Actions 工作流 [`.github/workflows/android-build.yml`](.github/workflows/android-build.yml)。每次推送到 `main` 分支后，云端自动执行全部单元测试 (`testDebugUnitTest`) 并打包 `app-debug.apk` 上传至 Actions Artifact (`huangguo-drama-debug-apk`)。

> 详细目录架构、Room v5 迁移、工程避坑规范与最新 CI 验收记录请参阅 [项目交接文档 (`HANDOFF.md`)](HANDOFF.md)。
