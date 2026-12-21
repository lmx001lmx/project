# 附件审计后续修复

基线：`05e4a24`。该基线对应 Actions #263（50372943299），已完成测试/Debug、Lint/Release 与工件上传，最终 success。本文件记录后续改动，基线验收不覆盖本轮。

## 已实现

| 附件条目 | 本轮处理 |
| --- | --- |
| IMAGE 漏预检 | PreflightAgentSlots 增加 image，仓库解析、必需槽位校验、熔断健康关联均覆盖 IMAGE；增加缺 IMAGE 时阻止生产的回归。 |
| 槽位远端鉴权 | 已绑定的 OpenAI/Anthropic/Gemini 槽位按实际协议探测模型列表，401/403 明确报错；404/405 保留“未验证”提示。Wanx/本地槽位不误请求不支持的列表接口。 |
| Gemini 无流式 | 使用 streamGenerateContent?alt=sse，解析正文、thought、工具调用及 thoughtSignature；正文增量直接连接，不插入换行。 |
| IOException 重试 | 仅对 ConnectException / UnknownHostException / NoRouteToHostException 做有界退避；已发送后断流等结果未知情况不重复提交。不允许重试耗尽再触发非流式重发。 |
| 手动压缩重启丢失 | 压缩视图纳入 AgentSessionState，保存原始历史、压缩视图、会话身份和前缀匹配；源历史变化或会话身份不符时不复用旧摘要。兼容旧会话 JSON。 |
| 自定义技能覆盖确认 | 新增 SKILL_OVERWRITE 审批，绑定旧文档与本次参数；拒绝后停止；生产存储在文件锁内 compare-and-save，过期确认与创建碰撞均拒绝。修复回调后端把“技能不存在”误作“回调未配置”。 |
| SSE OOM | 公用 BoundedSseReader 在解析 JSON 前限制单行 1 Mi 字符、整流 8 Mi 字符；忽略的事件和心跳也计入。超限关闭流并禁止回退重发。 |
| 局绘本地读图 | Base64 前检查文件大小，实际读取也限制 IMAGE_LIMIT=32 MiB，防 stat 后增长。 |
| 熔断与超时 | NovelAgentClient 每次传输接入共享熔断，连接按 host:port 区分；单镜重写接入共享熔断和 210 秒 callTimeout；Wanx 状态 GET 接入生图熔断。 |
| 崩溃日志与诊断 | 清空 last_crash 及滚动 crash_*.log；诊断包加入无密钥的四槽位摘要；预算损坏仅标记预算字段错误，不丢弃其他摘要，含密钥备份继续拒绝损坏配置。 |
| 条漫切片命名 | 按切片总数动态补零，100+ 切片字典序正确。 |
| Retry-After / 方形占位 | 支持 RFC 1123 HTTP-date 和秒数；本地占位图保留 1:1。 |
| 共享 Sidecar 审计 | 生命周期、审片批注按记录报告孤儿项目及审计错误，单独返回 sharedOrphanedRecords；不把混合项目共享文件加入可删除文件清单。 |
| 体检导航 / 四槽位入口 | 队列“模型体检”直达实际体检页；体检页提供四槽位编辑跳转。 |
| 对话思考快捷设置 | 导演顶栏可展开开关与档位，按最新配置在写锁内仅修改 thinking 字段。 |
| 加载失败无重试 | 外部导入审阅与漫画数据弹窗提供原地重试；搜索展示加载、失败和重试，加载中不误报空结果。 |
| 局绘功能 | 新增矩形/套索，预览与导出蒙版使用相同填充语义；提供取消请求并连接已有生成任务取消入口。 |
| 气泡 Undo/Redo | 分格编辑弹窗新增 50 步气泡撤销/重做，覆盖画布拖拽、属性编辑、增删。 |
| AI 改写 Undo/Redo | 在 Room 事务取得完整前后快照，提交成功后记录历史并刷新 UI 撤销状态。 |
| MainActivity / 多文件分享 | singleTop；SEND_MULTIPLE 最多 50 个授权 content URI 去重、限量暂存后逐个审阅；队列随 Activity 状态恢复，新文件不覆盖当前审阅。 |
| 其他前端状态 | 复制正文有反馈；忠实度弹窗展示任务进度与状态；条漫保存当前像素偏移的界面状态；三视图路径提升到工作台 session，切 Tab 后保留。 |

### 漫画工作台后续改造

- Room 与 Comic 通过话次中的分格 ID 和分镜 ID 关联，阅读器观察剧本变化，提供逐字段差异报告与双向确认写入。
- 条漫续读保存分格索引和像素偏移，应用转入后台时刷新待写进度。
- 书架、导演对话、设定集与视觉设定按 760 dp 切换多栏。支持 `huangguo://comic/<项目ID>/<话次ID>[/<分格ID>]` 和后台漫画通知跳转。
- 按 WorkManager UUID 在本机隐藏单条已结束任务，支持按失败原因分组重试。单条清理不会取消任务或清空断点。

## 核对后不按报告直接修改

- “删除角色未清分镜引用”不成立：DramaRepository.deleteCharacter 已在 withCharacterRemoval 事务内执行 rewriteCharacterBindings，同时失效有关导出，保留锁定分镜保护。
- “工作台与漫画没有桥接”不成立：ProjectStudioScreen 的 onOpenComicStudio 已接至应用层漫画工坊入口。直接在 studio 再复制三套 sheet 会重新引入重复 UI。
- 未开放外部 file://：当前导入必须校验 content URI 临时授权，并拒绝本应用内部 provider。无 URI 授权的 file 路径会扩大为对私有文件的直接读取；保留系统文件选择器与授权分享路径。
- 未强行给 Room v8 添加外键：当前 upsert 广泛使用 REPLACE，级联外键会改变替换语义并可能删除子记录；需要独立 schema 迁移、UPSERT 改造及历史数据迁移测试，不能仅添加注解。

## 尚未完成的增强/改造

- 设备上的矩形/套索坐标、取消后的任务结算、气泡拖拽撤销、外部多文件分享需真机验证。

## 原审计验证记录

- 使用 Kotlin 2.0.21、序列化插件及真实 OkHttp/MockWebServer，独立编译网络/会话模型/技能存储；技能工具以生产逻辑抽取后独立编译，排除 Android 仓库适配层。
- `FollowupNetworkReliabilityTest` 7 项通过；与现有 `NovelAgentSkillAndCheckToolsTest` 合计 16 项通过，含覆盖审批与陈旧审批拒绝。
- 修改了 IMAGE 预检与压缩恢复的 Android 项目回归，须完整 CI 验证。
- 全仓 Kotlin PSI 与命名参数检查、git diff --check、Manifest XML 解析作为本地静态检查；不能代替 Compose/Room 编译或真机验收。
- 本机无 Android SDK；未执行本地 Gradle。完整 testDebugUnitTest / assembleDebug / lintDebug / lintRelease / assembleRelease 由远端 Actions 验证。

CI #264：engine、comic、director、settings 编译完成，studio 因三视图路径提升时误替换命名参数失败。已将参数名恢复为 turnaroundFilePaths，保留右侧 session 状态；后续新运行继续验收。

CI #265：全模块源码编译与 app:assembleDebug 已完成；新增网络测试错误放在 app 而跨模块访问 engine internal，已迁到 engine/src/test 并添加 JUnit/MockWebServer/协程测试依赖，生产 internal 保持原可见性。

CI #266：全模块编译和 Debug 完成，app 812 项测试中 2 项失败。已将 IMAGE 在生产体检中显式设为必需（保留纯对话槽位原定义），并更新预算损坏回归：脱敏诊断保留其他摘要，含密钥备份继续失败。

CI #267（cf3a5ad）：全模块单测/Debug、Lint/Release、工件上传最终 success。本结论不覆盖 CLEANUP_FIXES.md 中的后续新改动。
