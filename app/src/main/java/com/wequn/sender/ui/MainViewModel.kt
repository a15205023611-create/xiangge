package com.wequn.sender.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.wequn.sender.WeQunApp
import com.wequn.sender.data.model.AdTemplate
import com.wequn.sender.data.model.AppPersistedState
import com.wequn.sender.data.model.SendConfig
import com.wequn.sender.data.model.SendRecordStatus
import com.wequn.sender.engine.TaskRunState
import com.wequn.sender.util.PermissionHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class PermissionStatus(
    val weChatInstalled: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    val overlayGranted: Boolean = false,
    val notificationGranted: Boolean = true,
    val legacyStorageGranted: Boolean = true
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as WeQunApp
    private val repository = app.repository
    private val taskController = app.taskController

    val persistedState: StateFlow<AppPersistedState> = repository.state
    val taskRunState: StateFlow<TaskRunState> = taskController.runState
    val accessibilityConnected: StateFlow<Boolean> = taskController.accessibilityConnected
    val latestDiagnostic: StateFlow<String?> = taskController.latestDiagnostic

    private val _permissions = MutableStateFlow(PermissionStatus())
    val permissions: StateFlow<PermissionStatus> = _permissions.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    init {
        refreshPermissions()
    }

    fun refreshPermissions() {
        val ctx = getApplication<Application>()
        _permissions.value = PermissionStatus(
            weChatInstalled = taskController.isWeChatInstalled(),
            accessibilityEnabled = PermissionHelper.isAccessibilityEnabled(ctx),
            overlayGranted = PermissionHelper.canDrawOverlays(ctx),
            notificationGranted = PermissionHelper.hasNotificationPermission(ctx),
            legacyStorageGranted = PermissionHelper.hasLegacyStorageWritePermission(ctx)
        )
    }

    fun clearToast() {
        _toastMessage.value = null
    }

    private fun showToast(msg: String) {
        _toastMessage.value = msg
    }

    fun selectTemplate(templateId: String) {
        repository.selectTemplate(templateId)
    }

    fun saveTemplate(template: AdTemplate) {
        if (template.name.isBlank()) {
            showToast("请填写模板名称")
            return
        }
        repository.saveTemplate(template, selectAfterSave = true)
        showToast("已保存模板「${template.name}」")
    }

    fun duplicateTemplate(templateId: String) {
        val copy = repository.duplicateTemplate(templateId)
        if (copy != null) {
            showToast("已复制模板「${copy.name}」")
        }
    }

    fun deleteTemplate(templateId: String) {
        repository.deleteTemplate(templateId)
        showToast("已删除模板")
    }

    fun importImage(uri: Uri, onImported: (String) -> Unit) {
        viewModelScope.launch {
            val path = repository.importImageFromUri(getApplication(), uri)
            if (path != null) {
                onImported(path)
            } else {
                showToast("读取图片失败，请重新选择")
            }
        }
    }

    fun addGroupsFromText(raw: String) {
        val count = repository.addGroupsFromText(raw)
        if (count > 0) {
            showToast("已新增 $count 个目标微信群")
        } else {
            showToast("未发现新的有效群名（可能为空或已存在）")
        }
    }

    fun toggleGroup(groupId: String, enabled: Boolean) {
        repository.toggleGroupEnabled(groupId, enabled)
    }

    fun setAllGroupsEnabled(enabled: Boolean) {
        repository.setAllGroupsEnabled(enabled)
    }

    fun deleteGroup(groupId: String) {
        repository.deleteGroup(groupId)
    }

    fun clearAllGroups() {
        repository.clearAllGroups()
        showToast("已清空群列表")
    }

    fun addExcludedGroupsFromText(raw: String) {
        val added = repository.addExcludedGroupsFromText(raw)
        if (added > 0) {
            showToast("已添加 $added 个排除群关键词")
        } else {
            showToast("未发现新的有效排除群名")
        }
    }

    fun removeExcludedGroup(name: String) {
        repository.removeExcludedGroup(name)
    }

    fun clearExcludedGroups() {
        repository.clearExcludedGroups()
        showToast("已清空排除名单")
    }

    fun clearDiagnostic() {
        taskController.clearDiagnostic()
    }

    fun updateConfig(transform: SendConfig.() -> SendConfig) {
        repository.updateConfig(transform)
    }

    fun clearLogs() {
        repository.clearLogs()
        showToast("已清空发送记录")
    }

    fun selectOnlyFailedGroupsFromLogs() {
        val state = persistedState.value
        val failedNames = state.logs
            .filter { it.status == SendRecordStatus.FAILED }
            .map { it.groupName }
            .toSet()
        if (failedNames.isEmpty()) {
            showToast("当前日志中没有失败记录")
            return
        }
        var matched = 0
        state.groups.forEach { group ->
            val shouldEnable = group.name in failedNames
            if (shouldEnable) matched++
            repository.toggleGroupEnabled(group.id, shouldEnable)
        }
        showToast("已仅勾选 $matched 个失败群，可直接点击开始重试")
    }

    fun startSending() {
        refreshPermissions()
        val state = persistedState.value
        val template = state.templates.firstOrNull { it.id == state.selectedTemplateId }
            ?: state.templates.firstOrNull()
        if (template == null) {
            showToast("请先创建一个广告模板")
            return
        }
        val result = taskController.startTask(
            template = template,
            groups = state.groups,
            config = state.config
        )
        result.onFailure { err ->
            showToast(err.message ?: "启动群发失败")
        }
    }

    fun togglePause() {
        taskController.togglePause()
    }

    fun stopSending() {
        taskController.stopTask("用户在应用内停止了任务")
    }
}
