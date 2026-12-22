package com.wequn.sender.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.wequn.sender.WeQunApp
import com.wequn.sender.data.model.AdTemplate
import com.wequn.sender.data.model.AppPersistedState
import com.wequn.sender.data.model.SendConfig
import com.wequn.sender.data.model.SendLogEntry
import com.wequn.sender.data.model.SendRecordStatus
import com.wequn.sender.service.FloatingControlService
import com.wequn.sender.share.WeChatShareHelper
import com.wequn.sender.util.PermissionHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class AppEnvStatus(
    val weChatInstalled: Boolean = false,
    val overlayGranted: Boolean = false,
    val notificationGranted: Boolean = true
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as WeQunApp
    private val repository = app.repository

    val persistedState: StateFlow<AppPersistedState> = repository.state
    val floatingBarRunning: StateFlow<Boolean> = FloatingControlService.isRunning

    private val _envStatus = MutableStateFlow(AppEnvStatus())
    val envStatus: StateFlow<AppEnvStatus> = _envStatus.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    init {
        refreshEnvStatus()
    }

    fun refreshEnvStatus() {
        val ctx = getApplication<Application>()
        _envStatus.value = AppEnvStatus(
            weChatInstalled = WeChatShareHelper.isWeChatInstalled(ctx),
            overlayGranted = PermissionHelper.canDrawOverlays(ctx),
            notificationGranted = PermissionHelper.hasNotificationPermission(ctx)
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
            showToast("已新增 $count 个群聊记录")
        } else {
            showToast("未发现新的有效群名（可能为空或已存在）")
        }
    }

    fun toggleGroupMarked(groupId: String, marked: Boolean) {
        repository.toggleGroupMarked(groupId, marked)
    }

    fun setAllGroupsMarked(marked: Boolean) {
        repository.setAllGroupsMarked(marked)
    }

    fun deleteGroup(groupId: String) {
        repository.deleteGroup(groupId)
    }

    fun clearAllGroups() {
        repository.clearAllGroups()
        showToast("已清空清单")
    }

    fun updateConfig(transform: SendConfig.() -> SendConfig) {
        repository.updateConfig(transform)
    }

    fun clearLogs() {
        repository.clearLogs()
        showToast("已清空转发记录")
    }

    fun shareImagesToWeChat(launcherContext: Context) {
        val tpl = currentTemplate()
        if (tpl == null) {
            showToast("请先创建一个广告模板")
            return
        }
        if (persistedState.value.config.autoStartFloatingBar &&
            PermissionHelper.canDrawOverlays(launcherContext) &&
            !floatingBarRunning.value
        ) {
            startFloatingBar()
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

    fun startFloatingBar() {
        val ctx = getApplication<Application>()
        if (!PermissionHelper.canDrawOverlays(ctx)) {
            showToast("请先授予悬浮窗权限，再开启快捷悬浮条")
            return
        }
        val intent = Intent(ctx, FloatingControlService::class.java).apply {
            action = FloatingControlService.ACTION_START
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(intent)
            } else {
                ctx.startService(intent)
            }
            showToast("已开启微信内悬浮快捷转发条")
        }.onFailure {
            showToast("开启悬浮条失败：${it.message}")
        }
    }

    fun stopFloatingBar() {
        val ctx = getApplication<Application>()
        val intent = Intent(ctx, FloatingControlService::class.java).apply {
            action = FloatingControlService.ACTION_STOP
        }
        runCatching { ctx.startService(intent) }
        showToast("已关闭悬浮快捷条")
    }
}
