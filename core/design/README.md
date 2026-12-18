# :core:design

应用统一视觉主题与通用 Compose 组件模块，供各业务模块复用。包名保持不变，对外 API 位于 `com.huangguo.drama.ui.theme`、`com.huangguo.drama.ui.components` 与 `com.huangguo.drama.ui.workbench`。

## 主题约定（`ui/theme`）

- 视觉体系为方案 C「暖纸书卷」(Warm Paper)：暖米宣纸画布 `#FBF8F3`、纸白卡片 `#FFFFFF` + 暖边框 `#E8E1D5`、陶土主色 `#C05A3B`、暖杏气泡 `#F6E4D4`、暖墨正文 `#231F1B`。
- 颜色、渐变与语义底色统一通过 `HuangguoColors` 获取，不在业务代码中硬编码重复色值；Material 3 组件颜色由 `HuangguoTheme` 统一注入。
- 使用 `HuangguoTheme { ... }` 包裹界面；字体层级由主题内置的 `Typography` 控制。
- 响应式窗口分级使用 `StudioWindowClass`、`resolveStudioWindowClass(widthDp)` 与 `LocalStudioWindowClass`（COMPACT / MEDIUM / EXPANDED）。

## 公共组件（`ui/components`）

- `CommonComponents.kt`
  - `MangoGradientButton`：陶土渐变主操作按钮，支持禁用态与可选图标。
  - `ShotStatusBadge`：镜头生成状态徽标（结合 `ShotStatus` 与进度百分比）。
- `DramaPosterArtwork.kt`
  - `resolveValidCoverModel` / `resolveValidCoverModelOnIo`：封面 URI/本地文件校验工具，供跨模块与测试调用。
- `ProgressiveDisclosureKit.kt`
  - `StudioTierHeader`：主创作流与进阶配置区分层标题。
  - `DirectorDisclosureCard`：渐进式披露折叠卡片，支持受控/非受控展开与测试 tag。
  - `CompactAdvancedToggleRow`：紧凑型内联高级选项开关行。
- `StudioBottomSheet.kt`
  - `StudioBottomSheet`：统一暖纸风格的 ModalBottomSheet 容器。
- `HuangguoIcons.kt`
  - `HuangguoIcons`：内置矢量图标集合（如 `Tune`、`AutoAwesome`、`Bookmark`、`History` 等）。

## 工作台弹窗（`ui/workbench`）

- `DestructiveActionDialog.kt`
  - `DestructiveActionDialog`：统一暖纸风格的危险操作二次确认弹窗（支持自定义标题、说明与确认/取消文案）。

## 依赖边界

仅依赖 `:core:model`（领域模型如 `ShotStatus`）及外部库（Compose、Kotlin Coroutines 等）；不得依赖业务功能模块。公开声明保持稳定，仅模块内部使用的辅助实现保持 `private`/`internal`。
