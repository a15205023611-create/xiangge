package com.wequn.sender.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.wequn.sender.WeQunApp
import com.wequn.sender.data.media.GalleryImageExporter
import com.wequn.sender.data.model.AdTemplate
import com.wequn.sender.data.model.AppPersistedState
import com.wequn.sender.data.model.SendConfig
import com.wequn.sender.data.model.SendLogEntry
import com.wequn.sender.data.model.SendRecordStatus
import com.wequn.sender.engine.TaskRunState
import com.wequn.sender.service.FloatingControlService
import com.wequn.sender.share.WeChatShareHelper
import com.wequn.sender.util.PermissionHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class PermissionStatus(
    val weChatInstalled: Boolean = false,
    val weChatVersion: String? = null,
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
    val latestDiagnostic: StateFlow<String?> = taskController.latestDiagnostic
    val quickBarRunning: StateFlow<Boolean> = FloatingControlService.quickBarRunning

    private val _permissions = MutableStateFlow(PermissionStatus())
    val permissions: StateFlow<PermissionStatus> = _permissions.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _isPreparingMedia = MutableStateFlow(false)
    val isPreparingMedia: StateFlow<Boolean> = _isPreparingMedia.asStateFlow()

    init {
        refreshPermissions()
    }

    fun refreshPermissions() {
        val ctx = getApplication<Application>()
        _permissions.value = PermissionStatus(
            weChatInstalled = taskController.isWeChatInstalled(),
            weChatVersion = PermissionHelper.getWeChatVersionName(ctx),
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

    fun currentTemplate(): AdTemplate? {
        val state = persistedState.value
        return state.templates.firstOrNull { it.id == state.selectedTemplateId }
            ?: state.templates.firstOrNull()
    }

    fun selectTemplate(templateId: String) = repository.selectTemplate(templateId)

    fun saveTemplate(template: AdTemplate) {
        if (template.name.isBlank()) {
            showToast("请填写模板名称")
            return
        }
        repository.saveTemplate(template, selectAfterSave = true)
        showToast("已保存模板「${template.name}」")
    }

    fun duplicateTemplate(templateId: String) {
        repository.duplicateTemplate(templateId)?.let {
            showToast("已复制模板「${it.name}」")
        }
    }

    fun deleteTemplate(templateId: String) {
        repository.deleteTemplate(templateId)
        showToast("已删除模板")
    }

    fun importImage(uri: Uri, onImported: (String) -> Unit) {
        viewModelScope.launch {
            val path = repository.importImageFromUri(getApplication(), uri)
            if (path != null) onImported(path) else showToast("读取图片失败，请重新选择")
        }
    }

    fun addGroupsFromText(raw: String) {
        val count = repository.addGroupsFromText(raw)
        showToast(if (count > 0) "已新增 $count 个目标微信群" else "未发现新的有效群名")
    }

    fun toggleGroup(groupId: String, enabled: Boolean) = repository.toggleGroupEnabled(groupId, enabled)

    fun setAllGroupsEnabled(enabled: Boolean) = repository.setAllGroupsEnabled(enabled)

    fun deleteGroup(groupId: String) = repository.deleteGroup(groupId)

    fun clearAllGroups() {
        repository.clearAllGroups()
        showToast("已清空群列表")
    }

    fun addExcludedGroupsFromText(raw: String) {
        val added = repository.addExcludedGroupsFromText(raw)
        showToast(if (added > 0) "已添加 $added 个排除群关键词" else "未发现新的有效排除群名")
    }

    fun removeExcludedGroup(name: String) = repository.removeExcludedGroup(name)

    fun clearExcludedGroups() {
        repository.clearExcludedGroups()
        showToast("已清空排除名单")
    }

    fun updateConfig(transform: SendConfig.() -> SendConfig) = repository.updateConfig(transform)

    fun clearLogs() {
        repository.clearLogs()
        showToast("已清空发送记录")
    }

    fun clearCheckpoint() {
        repository.clearCheckpoint()
        showToast("已重置群发进度，下次将从第 1 个群重新开始")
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

    // --- Mode 1: Auto Accessibility Sending (for older WeChat 8.0.x builds) ---

    fun startAutoSending(
        launcherActivity: Activity?,
        resumeFromCheckpoint: Boolean = true
    ) {
        if (_isPreparingMedia.value) return
        refreshPermissions()
        val state = persistedState.value
        val template = currentTemplate()
        if (template == null) {
            showToast("请先创建一个广告模板")
            return
        }
        if (!template.hasAnyContent()) {
            showToast("广告模板内容为空，请至少填写文案或选择图片")
            return
        }
        if (!permissions.value.accessibilityEnabled) {
            showToast("请先在系统设置中开启「微群助手」无障碍服务")
            return
        }

        viewModelScope.launch {
            _isPreparingMedia.value = true
            try {
                val imagePaths = template.imagePaths()
                val exportedBatch = if (imagePaths.isNotEmpty()) {
                    showToast("正在同步 ${imagePaths.size} 张图片到相册...")
                    val batch = GalleryImageExporter.exportForWeChatPicker(getApplication(), imagePaths)
                    if (batch.count == 0) {
                        showToast("导出广告图片到相册失败，请检查存储权限或重新选图")
                        return@launch
                    }
                    batch
                } else {
                    null
                }

                val result = taskController.startTask(
                    template = template,
                    groups = state.groups,
                    config = state.config,
                    preExportedBatch = exportedBatch,
                    launcherActivity = launcherActivity,
                    resumeFromCheckpoint = resumeFromCheckpoint
                )
                result.onFailure { err ->
                    showToast(err.message ?: "启动群发失败")
                }
            } finally {
                _isPreparingMedia.value = false
            }
        }
    }

    fun togglePause() = taskController.togglePause()

    fun stopAutoSending() = taskController.stopTask("用户在应用内停止了任务")

    // --- Mode 2: Native Multi-Select Share (for WeChat 8.0.81+) ---

    fun shareImagesToWeChat(launcherContext: Context) {
        val tpl = currentTemplate()
        if (tpl == null) {
            showToast("请先创建一个广告模板")
            return
        }
        if (persistedState.value.config.autoStartFloatingBar &&
            PermissionHelper.canDrawOverlays(launcherContext) &&
            !quickBarRunning.value
        ) {
            startQuickShareBar()
        }
        val result = WeChatShareHelper.shareTemplateImagesToWeChat(launcherContext, tpl)
        result.onSuccess { msg ->
            repository.appendLog(
                SendLogEntry(
                    templateName = tpl.name,
                    groupName = "微信多选群聊",
                    status = SendRecordStatus.SHARED_IMAGES,
                    message = msg
                )
            )
            showToast(msg)
        }.onFailure { err ->
            showToast(err.message ?: "唤起微信失败")
        }
    }

    fun shareTextOnlyToWeChat(launcherContext: Context) {
        val tpl = currentTemplate()
        if (tpl == null) {
            showToast("请先创建一个广告模板")
            return
        }
        val result = WeChatShareHelper.shareTextToWeChat(launcherContext, tpl.text)
        result.onSuccess { msg ->
            repository.appendLog(
                SendLogEntry(
                    templateName = tpl.name,
                    groupName = "微信多选群聊",
                    status = SendRecordStatus.SHARED_TEXT,
                    message = msg
                )
            )
            showToast(msg)
        }.onFailure { err ->
            showToast(err.message ?: "唤起微信失败")
        }
    }

    fun copyCurrentTextOnly() {
        val tpl = currentTemplate()
        if (tpl == null || tpl.text.isBlank()) {
            showToast("当前模板未填写广告文案")
            return
        }
        val ok = WeChatShareHelper.copyTextToClipboard(getApplication(), tpl.text)
        showToast(if (ok) "广告文案已复制到剪贴板" else "复制失败")
    }

    fun startQuickShareBar() {
        val ctx = getApplication<Application>()
        if (!PermissionHelper.canDrawOverlays(ctx)) {
            showToast("请先授予悬浮窗权限")
            return
        }
        val intent = Intent(ctx, FloatingControlService::class.java).apply {
            action = FloatingControlService.ACTION_START_QUICK_SHARE
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(intent)
            } else {
                ctx.startService(intent)
            }
            showToast("已开启微信内悬浮快捷转发条")
        }
    }

    fun stopQuickShareBar() {
        val ctx = getApplication<Application>()
        val intent = Intent(ctx, FloatingControlService::class.java).apply {
            action = FloatingControlService.ACTION_STOP
        }
        runCatching { ctx.startService(intent) }
        showToast("已关闭悬浮快捷条")
    }
}
