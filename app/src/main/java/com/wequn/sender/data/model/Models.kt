package com.wequn.sender.data.model

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class AdTemplate(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "默认广告模板",
    val text: String = "",
    val imagePath1: String? = null,
    val imagePath2: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
) {
    /**
     * Ordered list of existing non-blank image paths (0 to 2 images).
     */
    fun imagePaths(): List<String> = listOfNotNull(
        imagePath1?.takeIf { it.isNotBlank() },
        imagePath2?.takeIf { it.isNotBlank() }
    )

    fun hasAnyContent(): Boolean = text.isNotBlank() || imagePaths().isNotEmpty()

    fun previewText(): String = text.trim()

    fun renderTextForGroup(groupName: String, replacePlaceholder: Boolean): String {
        val raw = text.trim()
        if (!replacePlaceholder) return raw
        return raw.replace("{群名}", groupName)
    }
}

@Serializable
data class GroupTarget(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val enabled: Boolean = true,
    val note: String = ""
)

@Serializable
enum class SendEngineMode(val displayName: String, val subtitle: String) {
    AUTO_ACCESSIBILITY(
        displayName = "自动无障碍群发（旧版微信）",
        subtitle = "自动打开微信 → 通讯录 → 群聊 → 挨个发文字与2张图（需 8.0.48/8.0.49 等未屏蔽节点的微信版本）"
    ),
    NATIVE_SHARE(
        displayName = "原生多选转发（微信 8.0.81+）",
        subtitle = "免无障碍，直接附带2张图唤起微信原生多选群聊，自动复制文案"
    )
}

@Serializable
enum class TargetSourceMode(val displayName: String, val subtitle: String) {
    ALL_SAVED_GROUPS(
        displayName = "通讯录 → 群聊（全部微信群）",
        subtitle = "自动打开微信「通讯录 → 群聊」，逐个发送列表里的所有微信群"
    ),
    CUSTOM_GROUP_LIST(
        displayName = "指定群名列表（搜索发送）",
        subtitle = "仅向下方手动添加并勾选的微信群搜索发送"
    )
}

@Serializable
enum class SendOrder(val displayName: String) {
    TEXT_FIRST("先发文字，再发图片"),
    IMAGES_FIRST("先发图片，再发文字")
}

@Serializable
data class SendConfig(
    val engineMode: SendEngineMode = SendEngineMode.AUTO_ACCESSIBILITY,
    val targetMode: TargetSourceMode = TargetSourceMode.ALL_SAVED_GROUPS,
    val excludedGroupNames: List<String> = emptyList(),
    val maxGroupsPerRun: Int = 0, // 0 = no limit (send to all groups)
    val sendOrder: SendOrder = SendOrder.TEXT_FIRST,
    val groupIntervalSeconds: Int = 8,
    val randomJitterSeconds: Int = 3,
    val stepDelayMs: Long = 1300L,
    val replaceGroupPlaceholder: Boolean = true,
    val dryRunPreview: Boolean = false,
    val sendOriginalImage: Boolean = false,
    val autoStartFloatingBar: Boolean = false
)

@Serializable
enum class SendRecordStatus(val label: String) {
    SUCCESS("已发送"),
    DRY_RUN("演练完成"),
    SKIPPED("已跳过"),
    FAILED("失败"),
    SHARED_IMAGES("已转发图片"),
    SHARED_TEXT("已转发文字")
}

@Serializable
data class SendLogEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: Long = System.currentTimeMillis(),
    val templateName: String,
    val groupName: String,
    val status: SendRecordStatus,
    val message: String = ""
)

@Serializable
data class SendCheckpoint(
    val templateId: String? = null,
    val templateName: String = "",
    val targetMode: TargetSourceMode = TargetSourceMode.ALL_SAVED_GROUPS,
    val sentGroupNames: List<String> = emptyList(),
    val lastGroupName: String = "",
    val updatedAt: Long = 0L
) {
    fun hasProgress(): Boolean = sentGroupNames.isNotEmpty()
}

@Serializable
data class AppPersistedState(
    val templates: List<AdTemplate> = emptyList(),
    val selectedTemplateId: String? = null,
    val groups: List<GroupTarget> = emptyList(),
    val config: SendConfig = SendConfig(),
    val logs: List<SendLogEntry> = emptyList(),
    val checkpoint: SendCheckpoint = SendCheckpoint()
)
