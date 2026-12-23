package com.wequn.sender.data.repository

import android.content.Context
import android.net.Uri
import com.wequn.sender.data.model.AdTemplate
import com.wequn.sender.data.model.AppPersistedState
import com.wequn.sender.data.model.GroupTarget
import com.wequn.sender.data.model.SendCheckpoint
import com.wequn.sender.data.model.SendConfig
import com.wequn.sender.data.model.SendLogEntry
import com.wequn.sender.data.model.TargetSourceMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

class AppDataRepository(
    private val storageDir: File,
    private val imagesDir: File = File(storageDir, "template_images")
) {
    constructor(context: Context) : this(
        storageDir = context.filesDir,
        imagesDir = File(context.filesDir, "template_images")
    )

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val stateFile: File
        get() = File(storageDir, "wequn_state.json")

    private val _state = MutableStateFlow(loadInitialState())
    val state: StateFlow<AppPersistedState> = _state.asStateFlow()

    init {
        if (!imagesDir.exists()) {
            imagesDir.mkdirs()
        }
    }

    private fun loadInitialState(): AppPersistedState {
        if (!stateFile.exists()) {
            return createDefaultState().also { persistSync(it) }
        }
        return runCatching {
            val raw = stateFile.readText(Charsets.UTF_8)
            val parsed = json.decodeFromString<AppPersistedState>(raw)
            if (parsed.templates.isEmpty()) {
                val defaultTemplate = defaultTemplate()
                parsed.copy(
                    templates = listOf(defaultTemplate),
                    selectedTemplateId = defaultTemplate.id
                )
            } else {
                val validSelectedId = parsed.selectedTemplateId
                    ?.takeIf { id -> parsed.templates.any { it.id == id } }
                    ?: parsed.templates.first().id
                parsed.copy(selectedTemplateId = validSelectedId)
            }
        }.getOrElse {
            createDefaultState().also { persistSync(it) }
        }
    }

    private fun createDefaultState(): AppPersistedState {
        val sample = defaultTemplate()
        return AppPersistedState(
            templates = listOf(sample),
            selectedTemplateId = sample.id,
            groups = emptyList(),
            config = SendConfig(),
            logs = emptyList()
        )
    }

    private fun defaultTemplate(): AdTemplate = AdTemplate(
        name = "周末活动推广示例",
        text = "【{群名}专属福利】限时优惠来袭！\n详情请看上方/下方2张海报图片，欢迎私聊咨询~"
    )

    @Synchronized
    private fun persistSync(newState: AppPersistedState) {
        if (!storageDir.exists()) storageDir.mkdirs()
        val tempFile = File(storageDir, "wequn_state.json.tmp")
        tempFile.writeText(json.encodeToString(newState), Charsets.UTF_8)
        if (!tempFile.renameTo(stateFile)) {
            stateFile.writeText(json.encodeToString(newState), Charsets.UTF_8)
            tempFile.delete()
        }
    }

    @Synchronized
    private fun updateState(transform: (AppPersistedState) -> AppPersistedState) {
        val updated = transform(_state.value)
        _state.value = updated
        persistSync(updated)
    }

    fun selectTemplate(templateId: String) {
        updateState { current ->
            if (current.templates.any { it.id == templateId }) {
                current.copy(selectedTemplateId = templateId)
            } else {
                current
            }
        }
    }

    fun saveTemplate(template: AdTemplate, selectAfterSave: Boolean = true) {
        val stamped = template.copy(updatedAt = System.currentTimeMillis())
        updateState { current ->
            val exists = current.templates.any { it.id == stamped.id }
            val nextList = if (exists) {
                current.templates.map { if (it.id == stamped.id) stamped else it }
            } else {
                listOf(stamped) + current.templates
            }
            current.copy(
                templates = nextList,
                selectedTemplateId = if (selectAfterSave) stamped.id else current.selectedTemplateId
            )
        }
    }

    fun duplicateTemplate(templateId: String): AdTemplate? {
        val original = _state.value.templates.firstOrNull { it.id == templateId } ?: return null
        val copiedImg1 = original.imagePath1?.let { copyInternalImage(it) }
        val copiedImg2 = original.imagePath2?.let { copyInternalImage(it) }
        val copy = original.copy(
            id = UUID.randomUUID().toString(),
            name = "${original.name} (副本)",
            imagePath1 = copiedImg1,
            imagePath2 = copiedImg2,
            updatedAt = System.currentTimeMillis()
        )
        saveTemplate(copy, selectAfterSave = true)
        return copy
    }

    fun deleteTemplate(templateId: String) {
        val toDelete = _state.value.templates.firstOrNull { it.id == templateId } ?: return
        updateState { current ->
            val remaining = current.templates.filterNot { it.id == templateId }
            val nextTemplates = if (remaining.isEmpty()) listOf(defaultTemplate()) else remaining
            val nextSelected = when {
                current.selectedTemplateId == templateId -> nextTemplates.first().id
                nextTemplates.any { it.id == current.selectedTemplateId } -> current.selectedTemplateId
                else -> nextTemplates.first().id
            }
            current.copy(templates = nextTemplates, selectedTemplateId = nextSelected)
        }
        deleteImageIfUnused(toDelete.imagePath1)
        deleteImageIfUnused(toDelete.imagePath2)
    }

    fun addGroupsFromText(rawText: String): Int {
        val parsedNames = parseGroupNames(rawText)
        if (parsedNames.isEmpty()) return 0
        var addedCount = 0
        updateState { current ->
            val existingNames = current.groups.map { it.name }.toSet()
            val newTargets = parsedNames
                .filterNot { it in existingNames }
                .map { GroupTarget(name = it, enabled = true) }
            addedCount = newTargets.size
            current.copy(groups = current.groups + newTargets)
        }
        return addedCount
    }

    fun toggleGroupEnabled(groupId: String, enabled: Boolean) {
        updateState { current ->
            current.copy(
                groups = current.groups.map {
                    if (it.id == groupId) it.copy(enabled = enabled) else it
                }
            )
        }
    }

    fun setAllGroupsEnabled(enabled: Boolean) {
        updateState { current ->
            current.copy(groups = current.groups.map { it.copy(enabled = enabled) })
        }
    }

    fun deleteGroup(groupId: String) {
        updateState { current ->
            current.copy(groups = current.groups.filterNot { it.id == groupId })
        }
    }

    fun clearAllGroups() {
        updateState { current -> current.copy(groups = emptyList()) }
    }

    fun addExcludedGroupsFromText(rawText: String): Int {
        val parsed = parseGroupNames(rawText)
        if (parsed.isEmpty()) return 0
        var added = 0
        updateState { current ->
            val existing = current.config.excludedGroupNames.toSet()
            val toAdd = parsed.filterNot { it in existing }
            added = toAdd.size
            current.copy(
                config = current.config.copy(
                    excludedGroupNames = current.config.excludedGroupNames + toAdd
                )
            )
        }
        return added
    }

    fun removeExcludedGroup(groupName: String) {
        updateState { current ->
            current.copy(
                config = current.config.copy(
                    excludedGroupNames = current.config.excludedGroupNames.filterNot { it == groupName }
                )
            )
        }
    }

    fun clearExcludedGroups() {
        updateState { current ->
            current.copy(config = current.config.copy(excludedGroupNames = emptyList()))
        }
    }

    fun updateConfig(transform: SendConfig.() -> SendConfig) {
        updateState { current -> current.copy(config = current.config.transform()) }
    }

    fun appendLog(entry: SendLogEntry) {
        updateState { current ->
            val nextLogs = (listOf(entry) + current.logs).take(300)
            current.copy(logs = nextLogs)
        }
    }

    fun clearLogs() {
        updateState { current -> current.copy(logs = emptyList()) }
    }

    fun recordGroupInCheckpoint(
        templateId: String,
        templateName: String,
        targetMode: TargetSourceMode,
        groupName: String
    ) {
        val trimmed = groupName.trim()
        if (trimmed.isEmpty()) return
        updateState { current ->
            val prev = current.checkpoint
            val nextList = if (trimmed in prev.sentGroupNames) {
                prev.sentGroupNames
            } else {
                prev.sentGroupNames + trimmed
            }
            current.copy(
                checkpoint = SendCheckpoint(
                    templateId = templateId,
                    templateName = templateName,
                    targetMode = targetMode,
                    sentGroupNames = nextList,
                    lastGroupName = trimmed,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    fun clearCheckpoint() {
        updateState { current -> current.copy(checkpoint = SendCheckpoint()) }
    }

    suspend fun importImageFromUri(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            if (!imagesDir.exists()) imagesDir.mkdirs()
            val mimeType = context.contentResolver.getType(uri).orEmpty()
            val extension = when {
                mimeType.contains("png", ignoreCase = true) -> "png"
                mimeType.contains("webp", ignoreCase = true) -> "webp"
                else -> "jpg"
            }
            val destFile = File(imagesDir, "ad_${UUID.randomUUID()}.$extension")
            context.contentResolver.openInputStream(uri)?.use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: return@withContext null
            destFile.absolutePath
        }.getOrNull()
    }

    private fun copyInternalImage(sourcePath: String): String? {
        val src = File(sourcePath)
        if (!src.exists()) return null
        if (!imagesDir.exists()) imagesDir.mkdirs()
        val ext = src.extension.ifBlank { "jpg" }
        val dst = File(imagesDir, "ad_${UUID.randomUUID()}.$ext")
        return runCatching {
            src.copyTo(dst, overwrite = true)
            dst.absolutePath
        }.getOrNull()
    }

    private fun deleteImageIfUnused(path: String?) {
        if (path.isNullOrBlank()) return
        val stillUsed = _state.value.templates.any {
            it.imagePath1 == path || it.imagePath2 == path
        }
        if (!stillUsed) {
            runCatching { File(path).delete() }
        }
    }

    companion object {
        fun parseGroupNames(raw: String): List<String> {
            return raw
                .split('\n', '\r', ',', '，', ';', '；')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        }
    }
}
