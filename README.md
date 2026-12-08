<img src="assets/icon.svg" width="64" height="64" alt="">

# 黄果短剧 · AI 短剧创作工作台 (Android)

集**黄果短剧式竖屏沉浸追剧体验**与**多第三方视频大模型导演工作台**于一体的原生 Android 客户端（Kotlin + Jetpack Compose + Material 3 + Media3 ExoPlayer / Transformer + Room + OkHttp）。

## 核心功能

### 1. 黄果短剧剧场 & 竖屏沉浸刷剧 (`剧场` / `刷剧`)
- **暗黑流光芒果金视觉风格**：深邃暗夜影院底色搭配高饱和芒果金/活力橙高亮渐变。
- **剧场发现页**：今日强推轮播、热播飙升榜（TOP 1-3 徽章）、题材分类筛选（AI漫剧、霸总甜宠、战神逆袭、古装悬疑、末世脑洞、我的作品）、搜索与一键「工作台二创」。
- **9:16 竖屏沉浸播放器 (`VerticalPager` + Media3 `ExoPlayer`)**：
  - 上下滑动无缝切集、单击暂停/播放、双击红心点赞动效
  - 实时滚动弹幕（支持发送弹幕与开关）
  - `0.75x - 2.0x` 倍速切换、进度条拖拽、选集抽屉 BottomSheet、追剧收藏与观看记录

### 2. AI 短剧导演工作台 (`工作台`)
- **剧本与智能分镜拆解**：支持接入 OpenAI 兼容编剧大模型（DeepSeek / Qwen / GPT 等）按「黄金3秒钩子 + 强反转卡点」拆解剧集与分镜；未配置 Key 时自动启用内置爽剧节拍引擎。
- **角色一致性锁定库**：管理主角/反派外貌特征锚点、固定服饰与参考图 URL，生成镜头时自动注入防止「串脸」。
- **分镜批量出片流水线**：支持单镜或整集一键批量调度，逐镜切换不同第三方视频模型、设置首尾帧图生视频、景别与运镜指令，内置 Android `TextToSpeech` 台词试听。
- **时间轴预演与成片合成发布**：通过 `Media3 Transformer` 将多段分镜 MP4（支持跨模型混剪）合成完整单集 MP4 导出到系统 `Movies/HuangguoDrama`，并可一键发布到「黄果剧场」直接刷剧观看。

### 3. 第三方视频模型对接中心 (`模型与我`)
内置统一异步任务适配器 (`VideoModelAdapter`) 与调用日志监控台，所有 API Key 经 `AndroidKeyStore` AES-256-GCM 加密后持久化：
- **即梦 / 火山方舟 Seedance** (`VolcengineSeedanceAdapter` - `/api/v3/contents/generations/tasks`)
- **可灵 AI (Kling)** (`KlingVideoAdapter` - 支持直接 Token 或 AccessKey+SecretKey 自动签发 HS256 JWT)
- **海螺 AI (MiniMax Hailuo)** (`MiniMaxHailuoAdapter` - 含 `file_id` 下载地址自动解析)
- **通义万相 (DashScope Wanx)** (`DashScopeWanxAdapter` - `X-DashScope-Async` 异步合成)
- **Runway Gen-3 / Gen-4** (`RunwayVideoAdapter` - `/v1/image_to_video` & `text_to_video`)
- **自定义 REST / 中转网关** (`CustomRestVideoAdapter` - 可视化编辑 JSON 请求模板 `{{prompt}}` 与结果 JSON 路径提取)
- **本地演练合成引擎 (免 Key)** (`LocalDramaVideoSynthesizer` - 基于 `MediaCodec` + `MediaMuxer` 本地实时生成 9:16 H.264 竖屏演练片源)

## 云端 CI 编译与 APK 获取

仓库已配置 GitHub Actions 工作流 [`.github/workflows/android-build.yml`](.github/workflows/android-build.yml)。每次推送到 `main` 分支后，云端自动执行单元测试 (`testDebugUnitTest`) 并打包 `app-debug.apk` 上传至 Actions Artifact (`huangguo-drama-debug-apk`)。

> 详细架构设计、第三方接口字段规范、测试说明与接手指南请参阅 [项目交接文档 (`HANDOFF.md`)](HANDOFF.md)。
