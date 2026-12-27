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

    // 面板 2：漫画画面预设库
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
    val isActive: Boolean = true,
    val isAuto: Boolean = false
)

data class PromptPresetUiItem(
    val id: String,
    val name: String,
    val category: String = "",
    val promptSnippet: String,
    val cameraSpec: String = "",
    val isBuiltIn: Boolean = true
)
