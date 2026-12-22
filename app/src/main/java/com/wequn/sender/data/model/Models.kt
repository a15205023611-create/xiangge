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
}

@Serializable
data class GroupTarget(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    /** In v2.0 checklist mode, enabled == true means already sent in current campaign. */
    val enabled: Boolean = false,
    val note: String = ""
)

@Serializable
enum class SendOrder(val displayName: String) {
    IMAGES_FIRST("先发 2 张图 + 留言文案（推荐）"),
    TEXT_FIRST("先发文字，再发 2 张图")
}

@Serializable
data class SendConfig(
    val sendOrder: SendOrder = SendOrder.IMAGES_FIRST,
    val autoStartFloatingBar: Boolean = false
)

@Serializable
enum class SendRecordStatus(val label: String) {
    SHARED_IMAGES("已转发图片"),
    SHARED_TEXT("已转发文字"),
    SUCCESS("已发送"),
    DRY_RUN("演练"),
    SKIPPED("已跳过"),
    FAILED("失败")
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
data class AppPersistedState(
    val templates: List<AdTemplate> = emptyList(),
    val selectedTemplateId: String? = null,
    val groups: List<GroupTarget> = emptyList(),
    val config: SendConfig = SendConfig(),
    val logs: List<SendLogEntry> = emptyList()
)
