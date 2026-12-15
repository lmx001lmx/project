package com.huangguo.drama.ui.workbench

/**
 * Wave-3 工作室可插拔面板统一测试标签，便于 Robolectric Compose UI 测试与主代理集成验收。
 */
object Wave3TestTags {
    // 面板 1：跨集连续性追踪
    const val CONTINUITY_PANEL = "wave3_continuity_panel"
    const val CONTINUITY_HEADER = "wave3_continuity_header"
    const val CONTINUITY_CONTENT = "wave3_continuity_content"
    const val CONTINUITY_WARNING_BADGE = "wave3_continuity_warning_badge"
    const val CONTINUITY_AUTO_EXTRACT_BTN = "wave3_continuity_auto_extract_btn"
    const val CONTINUITY_TOGGLE_ADD_BTN = "wave3_continuity_toggle_add_btn"
    const val CONTINUITY_ADD_FORM = "wave3_continuity_add_form"
    const val CONTINUITY_INPUT_SUBJECT = "wave3_continuity_input_subject"
    const val CONTINUITY_INPUT_DESC = "wave3_continuity_input_desc"
    const val CONTINUITY_INPUT_END_EPISODE = "wave3_continuity_input_end_episode"
    const val CONTINUITY_CONFIRM_ADD_BTN = "wave3_continuity_confirm_add_btn"
    const val CONTINUITY_CATEGORY_PREFIX = "wave3_continuity_cat_"
    const val CONTINUITY_ITEM_PREFIX = "wave3_continuity_item_"
    const val CONTINUITY_DELETE_PREFIX = "wave3_continuity_delete_"
    const val CONTINUITY_TOGGLE_ACTIVE_PREFIX = "wave3_continuity_toggle_active_"
    const val CONTINUITY_INACTIVE_BADGE_PREFIX = "wave3_continuity_inactive_badge_"

    // 面板 2：导演镜头光影预设库
    const val PRESET_PANEL = "wave3_preset_panel"
    const val PRESET_HEADER = "wave3_preset_header"
    const val PRESET_CONTENT = "wave3_preset_content"
    const val PRESET_TAB_BUILTIN = "wave3_preset_tab_builtin"
    const val PRESET_TAB_CUSTOM = "wave3_preset_tab_custom"
    const val PRESET_TOGGLE_SAVE_BTN = "wave3_preset_toggle_save_btn"
    const val PRESET_SAVE_FORM = "wave3_preset_save_form"
    const val PRESET_INPUT_NAME = "wave3_preset_input_name"
    const val PRESET_INPUT_CATEGORY = "wave3_preset_input_category"
    const val PRESET_INPUT_PROMPT = "wave3_preset_input_prompt"
    const val PRESET_CONFIRM_SAVE_BTN = "wave3_preset_confirm_save_btn"
    const val PRESET_ITEM_PREFIX = "wave3_preset_item_"
    const val PRESET_APPLY_SELECTED_PREFIX = "wave3_preset_apply_selected_"
    const val PRESET_APPLY_UNLOCKED_PREFIX = "wave3_preset_apply_unlocked_"
    const val PRESET_DELETE_PREFIX = "wave3_preset_delete_"

    // 面板 3：专业后期导出与多平台发行
    const val EXPORT_PANEL = "wave3_export_panel"
    const val EXPORT_HEADER = "wave3_export_header"
    const val EXPORT_CONTENT = "wave3_export_content"
    const val EXPORT_FCPXML_BTN = "wave3_export_fcpxml_btn"
    const val EXPORT_PROJECT_FCPXML_BTN = "wave3_export_project_fcpxml_btn"
    const val EXPORT_ASS_BTN = "wave3_export_ass_btn"
    const val EXPORT_PUBLISH_PACK_BTN = "wave3_export_publish_pack_btn"
    const val EXPORT_STATUS_BANNER = "wave3_export_status_banner"
    const val EXPORT_PLATFORM_PREFIX = "wave5_platform_"
}

enum class ContinuityCategoryUi(val label: String) {
    COSTUME("服装"),
    INJURY("伤痕"),
    PROP("道具"),
    WEATHER("天气"),
    OTHER("其他")
}

data class ContinuityStateUiItem(
    val id: String,
    val category: ContinuityCategoryUi,
    val subject: String,
    val description: String,
    val startEpisodeIndex: Int = 1,
    val endEpisodeIndex: Int? = null,
    val isWarning: Boolean = false,
    val warningMessage: String = "",
    val isActive: Boolean = true
)

data class PromptPresetUiItem(
    val id: String,
    val name: String,
    val category: String = "电影光影",
    val promptSnippet: String,
    val cameraSpec: String = "",
    val isBuiltIn: Boolean = true
)

enum class ProExportActionUi(val label: String) {
    FCPXML_1_10("导出 FCPXML 1.10（达芬奇/FCP）"),
    FCPXML_MULTI_CHAPTER("全项目多章 FCPXML 1.10"),
    ASS_SUBTITLE("导出 ASS 样式字幕"),
    MULTI_PLATFORM_PUBLISH_PACK("生成多平台发行包（B站/YouTube/抖音/小红书）")
}

data class ProExportStatusUi(
    val isBusy: Boolean = false,
    val activeAction: ProExportActionUi? = null,
    val lastMessage: String = "",
    val lastOutputPath: String = "",
    val isError: Boolean = false
)
