# 黄果短剧 · AI 短剧创作工作台 — 项目交接文档 (Handoff)

## 1. 项目概览

* **应用名称**：黄果短剧·AI工作台
* **Package / Application ID**：`com.huangguo.drama`
* **最低/目标系统版本**：Android 8.0 (`minSdk = 26`) ~ Android 15 (`targetSdk = 35` / `compileSdk = 35`)
* **技术栈**：
  * UI：Kotlin 2.0.21 + Jetpack Compose (BOM `2024.12.01`) + Material 3 + Navigation Compose
  * 音视频引擎：AndroidX Media3 (`1.5.1`) — `ExoPlayer`、`PlayerView`、`Transformer`（分镜拼接导出）+ 原生 `MediaCodec`/`MediaMuxer` + `TextToSpeech`
  * 数据与安全：Room (`2.6.1`, KSP 编译时生成 Schema) + DataStore Preferences + `AndroidKeyStore` AES-256-GCM 密钥加密
  * 网络与序列化：OkHttp (`4.12.0`) + `kotlinx-serialization-json` (`1.7.3`) + Kotlin Coroutines (`1.9.0`)
  * 自动化测试：JUnit 4 + OkHttp `MockWebServer` + Robolectric (`4.14.1`) + Compose UI Test

---

## 2. 目录与模块结构

```text
app/src/main/java/com/huangguo/drama/
├── HuangguoApp.kt                        # 全局应用实例与手动依赖注入容器；启动时初始化预置剧场与端侧演示片源
├── MainActivity.kt                       # 顶部导航与 4 大底栏入口（剧场 / 刷剧 / 工作台 / 模型与我）
├── domain/model/
│   ├── DramaModels.kt                    # 短剧项目、角色卡、剧集、分镜、剧场片单、弹幕等核心领域模型
│   └── VideoModelModels.kt               # 第三方视频模型枚举、配置模型、请求/轮询结果及调用日志模型
├── data/
│   ├── DramaRepository.kt                # 统一业务仓库：串联 Room、模型调度、脚本生成、成片合成、上架剧场与二创导入
│   ├── local/
│   │   ├── DramaDatabase.kt              # Room 数据库定义（8 张表）与 Entity/Domain 映射
│   │   ├── KeystoreCrypto.kt             # AndroidKeyStore AES-256-GCM 加解密封装（无 KeyStore 环境自动降级适配测试）
│   │   ├── SecureConfigStore.kt          # DataStore 加密配置存储（视频模型配置、LLM 配置、默认引擎选择）
│   │   └── SeedDataFactory.kt            # 首次启动预置数据（6 部黄果风格多集短剧 + 1 个可编辑工作台示范项目）
│   └── remote/
│       ├── VideoModelAdapter.kt          # 统一视频模型接口、HTTP 支撑类、连通性探测与适配器注册表
│       ├── JsonPathExtractor.kt          # 点号/数组下标路径解析（如 data.task_result.videos[0].url）与安全模板插值
│       ├── VolcengineSeedanceAdapter.kt  # 字节火山方舟 / 即梦 Seedance 适配器
│       ├── KlingVideoAdapter.kt          # 快手可灵 AI 适配器（支持 Direct Token 或 AK|SK 自动签发 HS256 JWT）
│       ├── MiniMaxHailuoAdapter.kt       # MiniMax 海螺 AI 适配器（含 file_id 自动换取下载链接）
│       ├── DashScopeWanxAdapter.kt       # 阿里百炼通义万相异步适配器
│       ├── RunwayVideoAdapter.kt         # Runway Gen-3 / Gen-4 官方 API 适配器
│       ├── CustomRestVideoAdapter.kt     # 通用自定义 REST / 中转网关适配器（可配置 JSON 模板与路径提取）
│       ├── LocalDemoVideoAdapter.kt      # 本地免 Key 演练适配器（调用端侧 MediaCodec 合成真实 MP4）
│       ├── LlmScriptGenerator.kt         # OpenAI 兼容编剧大模型客户端 + 本地爽剧节拍引擎兜底
│       └── VideoGenerationCoordinator.kt # 分镜生成全流程编排（角色一致性注入 -> 提交 -> 轮询 -> 下载 -> 落库日志）
├── media/
│   ├── LocalDramaVideoSynthesizer.kt     # MediaCodec H.264 + Canvas 端侧 9:16 竖屏演练片源合成器
│   ├── EpisodeVideoAssembler.kt          # Media3 Transformer 多分镜 MP4 无缝混剪与 MediaStore 相册导出
│   └── DramaTtsHelper.kt                 # Android TextToSpeech 台词试听助手
└── ui/
    ├── theme/Theme.kt                    # 黄果风格暗夜影院 + 芒果金/活力橙视觉色板与排版系统
    ├── components/
    │   ├── CommonComponents.kt           # 渐变按钮、海报封面绘制组件、分镜状态徽章、滚动弹幕层
    │   └── HuangguoIcons.kt              # 轻量内置矢量图标集（替代体积庞大的 material-icons-extended）
    ├── theater/
    │   ├── TheaterScreen.kt              # 黄果剧场发现页（轮播、热播榜、题材分类、搜索、片单瀑布流）
    │   └── VerticalPlayerScreen.kt       # 9:16 竖屏沉浸播放器（VerticalPager、单 ExoPlayer 复用、倍速、选集、弹幕、二创）
    ├── workbench/
    │   ├── WorkbenchProjectsScreen.kt    # 工作台项目看板与爆款模板立项弹窗
    │   └── ProjectStudioScreen.kt        # 四合一导演工作室（剧本拆解 / 角色资产 / 分镜出片 / 合成发布）
    └── models/
        └── ModelHubAndProfileScreen.kt   # 第三方视频模型配置中心、连通测试、接口调用日志监控、追剧与观看历史
```

---

## 3. 第三方视频模型接入明细

所有模型配置入口位于 App 底栏 **「模型与我」**，密钥均经 `AndroidKeystoreCipher` 加密后保存在本地 DataStore，**不经过任何第三方中转服务器**。

| 平台/适配器 | 默认 Base URL | 默认模型 ID | 核心接口协议与特点 |
| :--- | :--- | :--- | :--- |
| **即梦 / Seedance** (`VolcengineSeedanceAdapter`) | `https://ark.cn-beijing.volces.com/api/v3` | `doubao-seedance-1-0-pro-250528` | `POST /contents/generations/tasks` 提交文本/首尾帧，`GET .../{id}` 轮询 `content.video_url` |
| **可灵 AI** (`KlingVideoAdapter`) | `https://api.klingai.com` | `kling-v2-master` | 支持直接 Bearer Token，或填写 `AccessKey` + `SecretKey`（或 `ak\|sk`）自动签发 HS256 JWT；自动区分 `text2video` / `image2video` |
| **海螺 AI** (`MiniMaxHailuoAdapter`) | `https://api.minimaxi.com` | `MiniMax-Hailuo-2.3` | `POST /v1/video_generation`，轮询 `/v1/query/video_generation`，若仅返回 `file_id` 自动请求 `/v1/files/retrieve` 获取下载 URL |
| **通义万相** (`DashScopeWanxAdapter`) | `https://dashscope.aliyuncs.com` | `wan2.1-t2v-turbo` | 强制附带 `X-DashScope-Async: enable`，自动将 `9:16` 映射为 `720*1280` |
| **Runway** (`RunwayVideoAdapter`) | `https://api.dev.runwayml.com` | `gen4_turbo` | 附带 `X-Runway-Version: 2024-11-06`，`9:16` 映射为 `720:1280` |
| **自定义网关** (`CustomRestVideoAdapter`) | 用户自定义 | `sora-2` | 支持任意中转站（Sora/Veo/fal/Replicate/ComfyUI）：支持 `{{prompt}}` / `{{image_url}}` 等模板占位符与自定义 JSON Path 提取 |
| **本地演练引擎** (`LocalDemoVideoAdapter`) | `local://mediacodec` | `huangguo-canvas-avc-v1` | 免 Key、离线可用；端侧实时编码 9:16 H.264 `.mp4` 供全流程演示与时间轴拼接 |

---

## 4. 黄果短剧核心交互与工作流联动

1. **看剧 → 二创闭环**：
   * 在「剧场」或「刷剧」播放器右侧点击 **「二创」**，`DramaRepository.forkDramaIntoWorkbench` 会直接复制题材、角色卡和开篇分镜并进入 `ProjectStudioScreen`。
2. **剧本 → 一致性锁定 → 多模型出片 → 上架剧场**：
   * 在「工作台」进入项目后，支持先用「剧本拆解」生成多集多镜脚本；
   * 在「角色资产」配置主角外貌锚点与参考图 URL；
   * 在「分镜出片」中**每一镜均可单独指定不同的视频模型**（例如第 1 镜用 Seedance，第 2 镜用可灵），协调器会自动把角色外貌锚点、服饰、景别、运镜、画风拼装进最终 Prompt；
   * 生成完成后在「合成发布」调用 `EpisodeVideoAssembler`（Media3 `Transformer`）将异构分辨率/帧率的各段 MP4 合并为单集 MP4 导出至系统相册 `Movies/HuangguoDrama`，并可一键上架「黄果剧场」供竖屏刷剧播放。
3. **播放器性能优化**：
   * `VerticalPlayerScreen` 使用 `VerticalPager` 配合**单一共享 `ExoPlayer` 实例**（仅对当前静止页绑定 `PlayerView` 并按需切换 `MediaItem`），避免滑屏时创建多个硬件解码器导致内存溢出。

---

## 5. 自动化测试与云端 CI/CD

### 单元测试清单 (`app/src/test/java/com/huangguo/drama/`)
* `JsonPathExtractorTest`：嵌套 JSON Path、数组索引提取及模板转义校验。
* `VideoModelAdaptersTest`：基于 `MockWebServer` 验证 Seedance、Kling（含 JWT 签名）、MiniMax（含 `file_id` 二次换链）、DashScope、Runway 与自定义模板的真实 HTTP 请求头/体及异步状态解析。
* `LlmScriptGeneratorTest`：验证 OpenAI 兼容 JSON 分镜拆解（含 Markdown 代码块剥离）与无 Key 本地兜底引擎。
* `KeystoreCryptoAndCoordinatorTest`：验证加密加解密往返、角色一致性 Prompt 注入、任务轮询及 MP4 落盘下载。
* `HuangguoUiSmokeTest`：基于 Robolectric + Compose UI Test 验证剧场筛选、工作台立项弹窗及模型中心渲染。

### GitHub Actions 云端打包 (`.github/workflows/android-build.yml`)
* 推送 `main` 分支后自动执行：
  1. `./gradlew testDebugUnitTest assembleDebug --stacktrace --console=plain`
  2. 上传产物 `huangguo-drama-debug-apk` (`app/build/outputs/apk/debug/app-debug.apk`) 与 `unit-test-reports`。

---

## 6. 接手与后续开发建议

1. **安全提醒**：请及时在 GitHub 开发者设置中撤销或轮换此前在对话中临时提供的测试用 PAT Token，日常本地或 CI 使用最小权限凭证。
2. **正式发版签名**：当前 CI 打包的是 Debug APK；如需上架应用商店，请在 `app/build.gradle.kts` 配置 `signingConfigs.release` 并在 GitHub Secrets 中注入 Keystore。
3. **生产化增强方向**：
   * **多用户密钥托管**：若面向大众公开发布，建议将第三方视频模型调用迁移至自有后端网关，由服务端统一扣费与鉴权，避免客户端直接配置 Key。
   * **本地参考图上传（图生视频）**：当前支持输入图片 URL；后续可接入对象存储（OSS/TOS）直传，将相册选图转成公网 URL 传给可灵/Seedance/海螺。
   * **TTS 配音与 BGM 混流导出**：当前工作台支持分镜台词试听，后续可将云端 TTS 音频轨与 BGM 一并传入 Media3 `Transformer` 进行音画混流导出。
