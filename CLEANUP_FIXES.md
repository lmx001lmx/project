# 重复实现与旧功能残留修复

基线 `cf3a5ad` 已经 Actions #267（50389352869）验收成功：全模块单测、Debug、Lint/Release 和上传均完成。本文件所述新改动须独立 CI 验收。

## 本轮改动

- 图片路径统一 `resolveComicImageModel`；两处灯箱统一 `ComicZoomState/comicZoomGestures`，保留各自 3x/4x 上限和视口边界。
- LLM 思维块清洗、围栏、平衡扫描与修复迁到 `LlmJsonPayloads`。单镜允许保留完整标量字段；剧本只保留完成的容器。修复截断数组被内部首对象抢先匹配的问题。
- Anthropic 协议常量和输出限额共用；启用思考时为答复另留 4096 token，关闭思考仍尊重显式正数上限。OpenAI 原样发送 low/medium/high/xhigh/max，不再静默折叠。
- 存储容量复用格式化器；ProjectArc 文件名策略共用且文件名不变；带认证重定向校验统一，保留 HttpAdapterSupport 每请求的 opt-out。
- 仅对确认不在跨模块 API 或测试中使用的漫画 UI 收窄 internal；报告的“18个符号”没有给出名称，未盲目按数量收窄。
- 新 Worker Data/Tag 停止写入字幕、合片、对口型参数；队列 fallback 只认现有任务前缀。旧 checkpoint/tag 的反序列化保留，避免遗留任务丢失。
- 提示词编译统一漫画静态构图，不再按“写实”自动插入真人实拍约束；修正本地占位图和 Agent 工具文案。历史会话中的媒体路径仍保留通用提取兼容。
- 去掉 audio 的 512MB 导入特例，工作台统一使用实际支持的文档格式上限。修正章/导出/分格术语。
- 旧预算审批只保留枚举和读取时取消的兼容行为，删除未使用的审批卡详细 UI。旧音视频费用仍可核销，但不再承诺已退役的分镜续接入口；旧路由字段仍校验防密钥泄漏，避免破坏备份兼容。
- Keystore 普通写入不再尝试自动 reset。显式恢复改为新版本 alias，不删除旧 key；enc_v1 与 enc_v2 均可读，新密文记录 generation。恢复失败先保留原文件，DataStore 在删除前统一扫描损坏项；增加模型中心确认重置入口。
- 移除无人调用的注册表原始字节备份/恢复 API，正式版本化 ProjectBackupManager 导入器继续负责身份重映射和类型校验，消除两套恢复契约。
- 全局账本汇总排除 historicalCopy；项目历史总成本保持原口径。medium shot 按真实中景识别，缺省景别用空值区分。LLM 对白不再 60 字截断；空景不兜底注入首场景，短名/拉丁名采用边界匹配。
- 技能保存等待持久化完成后关闭，失败保留正文并可重试；保存中禁止取消与重复提交。单镜上下文使用该格全部绑定角色，去掉前 6 人截断。
- 工作台进入漫画工坊先匹配当前章/主稿；队列体检保留活动工程；日志统计依赖完整列表而非仅条数。

## 清单中已由前轮完成或不能按汇总表直接删除的部分

- IMAGE 预检、singleTop、多文件分享、对话思考入口、四槽位编辑跳转、局绘矩形/取消、气泡 Undo、AI 改写 Undo、条漫文件名补零等见 FOLLOWUP_FIXES.md，#267 已通过。
- Room 外键需要 REPLACE/UPSERT 与迁移共同改造；v1-v7 Schema 不能凭当前表结构补造。保留数据库 v8。
- PromptSafetyLintChecker 当前明确是长度检查；未凭“仅检长度”添加无规则来源的内容过滤。
- StudioSessionViewModel/StudioWindowClass/DramaPosterArtwork 及 ExportDeliveryHelper 的接入或删除、平板多栏、列表中未列名的 35+ 死方法，尚未逐符号改造，不能宣称全部清理。
- 发行中心/作品库补齐导出尺寸/格式/切片高度、批量删除/发布/重试的忙碌守卫；真机取消/缩放/拖拽仍需设备验证。

## 验证

- 共享 JSON/协议与既有网络测试共 11 项独立 JVM 通过。
- 账本汇总回归 7 项独立 JVM 通过，包含导入历史不重复计费。
- 另新增配置恢复、技能保存失败保留草稿、长对白与资产误注的 Android/Compose 回归，等待远端执行。
- Kotlin PSI 全仓语法/命名参数检查及 git diff --check；本机无 SDK，不运行本地 Gradle。

## 提交前补充验收

- core:model、core:comic 全源码和 KeystoreCrypto 使用 Android 35 API 与 AndroidX Core 签名独立类型编译通过；未运行本地 Gradle。
- 长对白和资产误注的 2 项 JVM 回归通过，与网络/解析 11 项、账本 7 项合计 20 项通过。
- 队列失败/取消判断改读 WorkManager 结构化状态，更新对应 UI 回归数据，避免依赖翻译文案。
- 漫画工坊定位校验允许只指定章节而不指定分格；保留分格 ID 存在时的失效保护。

CI #268：core 模块编译已完成，engine 编译发现删除旧备份入口时误删仍被清理流程使用的 isWithinDirectory，以及漫画风格兜底残留 isLiveAction 引用。已恢复目录边界保护并统一漫画兜底，后续新运行重新验收。

CI #270：engine 已通过，comic UI 编译发现灯箱重置/倍率文本仍引用旧状态名、别名 Canvas/Paint 导入被误清理，以及外层发布弹窗缺 busy 定义。已统一剩余状态引用并恢复必要导入，继续新 CI 验收。提示词独立回归 6 项通过，本地合计 26 项。

CI #271：engine、comic、director、studio/settings 编译推进完成；app 队列体检工程来源引用超出作用域，已改为上一个工作台工程/唯一运行工程/当前导演工程。3 个 Compose 回归定位为旧费用审批测试仍期待退役操作，以及技能失败提示未接入可见布局；已隐藏退役卡、更新行为断言并补上失败提示。

CI #272：全模块源码编译完成，共 846 项测试，2 项失败。视觉请求断言更新为思考预算外保留 4096 token；发布弹窗仅禁用会修改配置/发起任务的操作，已有后台导出期间允许关闭窗口，导入和其他忙碌操作仍禁止关闭。

## 最终远端验收

生产源码 `c63f90d` 对应 [Actions #273](https://github.com/lmx001lmx/project/actions/runs/50406837766) 最终 success。
116 份 JUnit XML 共 846 项测试，0 失败、0 错误、0 跳过；Debug 构建、Debug/Release Lint、Release 构建和 APK/测试/Schema/Lint 工件上传均成功。
本次经 Git Data API 保留本地原始 commit/tree SHA，使用 force=false 快进 main。设备交互仍未执行；不能将构建通过当作真机验收。

## 取消模型请求熔断与未核销重复提交拦截

- 按用户要求取消本地模型请求熔断：连续失败不再开启冷却，取消半开探针占位；生图、LLM、Agent 与图床的公共请求入口均可继续提交。保留最近错误与连续失败次数作为诊断。
- 兼容旧持久化 OPEN/HALF_OPEN 状态：只读取失败记录，不恢复冷却或准入限制；无需用户手动重置。
- 取消 beginDispatch 中相同请求指纹/相同标签的未核销冲突拦截；每次提交持有独立 reservation，历史待核销记录继续可查，未删除账本或伪造已核销状态。
- 预检中的历史服务错误仅为 WARN，不再因活动模型历史熔断而产生 ERROR；模型设置页改为请求记录与清除记录，不再显示冷却倒计时或重置熔断。
- 本地独立 Kotlin 类型编译及 18 项 JVM 回归通过；覆盖历史熔断迁移、连续失败后请求、并发相同请求、待核销后重试与独立费用凭据。422 个 Kotlin 文件 PSI 检查无语法/命名参数问题，git diff --check 通过。
- 完整 Android/Compose、Lint、APK 构建以本轮后续 CI 结果为准；以上本地结果不代表真机验收。

### 取消请求限制的远端验收

应用源码 `290bb6e` 对应 [Actions #275](https://github.com/lmx001lmx/project/actions/runs/50416879280) 最终 success。117 份 JUnit XML 共 850 项测试，0 失败、0 错误、0 跳过；Debug、Debug/Release Lint、Release 构建及全部工件上传成功。

[Debug APK 工件](https://github.com/lmx001lmx/project/actions/runs/50416879280/artifacts/17279099948)。旧熔断记录在新版本中自动降为诊断，不需用户清空；相同请求可再次提交并各自记账。尚未进行真机实际生图验证。

## Seedream 5.5 漫画生图尺寸适配

- 用户模型 `doubao-seedream-5-5-261028` 在 3:4 漫画分格中收到 ShareLLM HTTP 400：旧映射 `768x1024` 共 786432 像素，低于官方自定义尺寸下限 921600 像素。依据：https://docs.volcengine.com/docs/ark/seedream-5-5?lang=zh 。
- 新增仅匹配 OpenAI 兼容 Seedream 5.5 模型的尺寸策略：把低于下限的旧尺寸按原比例提升到合法像素量，3:4 为 `960x1280`、4:3 为 `1280x960`、21:9 为 `1736x744`；保留已达下限的自定义尺寸与分辨率档位，其他模型保持原行为。
- 普通生图、漫画暂存分格、局部蒙版编辑和参考重绘统一调用尺寸解析，避免漫画路径直接使用低像素比例表而绕过适配。漫画仍按当前分格比例构图。
- 本地独立编译实际 ImageGenerationService 与尺寸策略通过，10 项 JVM 回归通过，含普通/暂存生图与参考局绘 HTTP 请求体、全部漫画比例、合法自定义尺寸、模型作用域和互质尺寸上界。另补充 Android 蒙版原生编辑请求体/选区外像素回归，待完整 CI 验证。425 个 Kotlin 文件 PSI 检查无问题，git diff --check 通过。
- 完整 Android 单测、Lint、APK 构建结果以本轮后续 CI 为准；未向 ShareLLM 发起付费生图，真机实际生成尚未验证。

### Seedream 5.5 尺寸适配远端验收

源码 `01268af` 对应 [Actions #277](https://github.com/lmx001lmx/project/actions/runs/50424467118) 最终 success。119 份 JUnit XML 共 861 项测试，0 失败、0 错误、0 跳过；Debug、Debug/Release Lint、Release 构建及全部工件上传成功。新增实际请求体与 Android 蒙版编辑回归已在完整 CI 中通过。

[Debug APK 工件](https://github.com/lmx001lmx/project/actions/runs/50424467118/artifacts/17284181224)。更新后现有 Seedream 5.5 / 3:4 工程无需重新创建，重试分格将请求 `960x1280`。本轮未执行 ShareLLM 付费生图或真机交互验证。
