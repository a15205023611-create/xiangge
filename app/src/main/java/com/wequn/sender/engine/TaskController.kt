package com.wequn.sender.engine

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import com.wequn.sender.data.media.GalleryImageExporter
import com.wequn.sender.data.model.AdTemplate
import com.wequn.sender.data.model.GroupTarget
import com.wequn.sender.data.model.SendConfig
import com.wequn.sender.data.model.TargetSourceMode
import com.wequn.sender.data.repository.AppDataRepository
import com.wequn.sender.service.FloatingControlService
import com.wequn.sender.service.WeChatAccessibilityService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

enum class TaskPhase(val label: String) {
    IDLE("空闲"),
    PREPARING("准备图片与任务"),
    RUNNING("正在群发"),
    PAUSED("已暂停"),
    COMPLETED("任务已完成"),
    STOPPED("已手动停止"),
    ERROR("执行异常")
}

data class TaskRequest(
    val template: AdTemplate,
    val groups: List<GroupTarget>,
    val config: SendConfig,
    val preExportedBatch: GalleryImageExporter.ExportedBatch? = null,
    val resumeFromCheckpoint: Boolean = true
)

data class TaskRunState(
    val phase: TaskPhase = TaskPhase.IDLE,
    val templateName: String = "",
    val targetMode: TargetSourceMode = TargetSourceMode.ALL_SAVED_GROUPS,
    val totalCount: Int = 0, // 0 means dynamic discovery (ALL_SAVED_GROUPS)
    val currentIndex: Int = 0,
    val successCount: Int = 0,
    val failedCount: Int = 0,
    val skippedCount: Int = 0,
    val currentGroupName: String = "",
    val statusDetail: String = "等待开始任务",
    val isDryRun: Boolean = false
) {
    val isActive: Boolean
        get() = phase == TaskPhase.PREPARING || phase == TaskPhase.RUNNING || phase == TaskPhase.PAUSED

    fun progressLabel(): String {
        return if (totalCount > 0) {
            "$currentIndex/$totalCount"
        } else {
            "已处理 $currentIndex 群"
        }
    }
}

class TaskController(
    private val appContext: Context,
    private val repository: AppDataRepository
) {
    private val _runState = MutableStateFlow(TaskRunState())
    val runState: StateFlow<TaskRunState> = _runState.asStateFlow()

    private val _accessibilityConnected = MutableStateFlow(false)
    val accessibilityConnected: StateFlow<Boolean> = _accessibilityConnected.asStateFlow()

    private val _latestDiagnostic = MutableStateFlow<String?>(null)
    val latestDiagnostic: StateFlow<String?> = _latestDiagnostic.asStateFlow()

    val isPausedFlag = AtomicBoolean(false)
    val stopRequestedFlag = AtomicBoolean(false)
    val skipCurrentGroupFlag = AtomicBoolean(false)

    @Volatile
    private var activeRequest: TaskRequest? = null

    fun setAccessibilityConnected(connected: Boolean) {
        _accessibilityConnected.value = connected
        if (!connected && _runState.value.isActive) {
            stopTask("无障碍服务已断开")
        }
    }

    fun startTask(
        template: AdTemplate,
        groups: List<GroupTarget>,
        config: SendConfig,
        preExportedBatch: GalleryImageExporter.ExportedBatch? = null,
        launcherActivity: Activity? = null,
        resumeFromCheckpoint: Boolean = true
    ): Result<Unit> {
        if (!template.hasAnyContent()) {
            return Result.failure(IllegalArgumentException("广告模板内容为空，请至少填写文案或选择图片"))
        }

        val enabledGroups = if (config.targetMode == TargetSourceMode.CUSTOM_GROUP_LIST) {
            val list = groups.filter { it.enabled && it.name.isNotBlank() }
            if (list.isEmpty()) {
                return Result.failure(IllegalArgumentException("请至少勾选一个目标微信群，或切换到「通讯录→群聊（全部微信群）」模式"))
            }
            list
        } else {
            emptyList()
        }

        val service = WeChatAccessibilityService.currentInstance()
            ?: return Result.failure(IllegalStateException("请先在系统设置中开启「微群助手」无障碍服务"))

        if (_runState.value.isActive) {
            return Result.failure(IllegalStateException("当前已有群发任务正在执行"))
        }

        if (!resumeFromCheckpoint) {
            repository.clearCheckpoint()
        }

        isPausedFlag.set(false)
        stopRequestedFlag.set(false)
        skipCurrentGroupFlag.set(false)

        val checkpoint = repository.state.value.checkpoint
        val initialCompleted = if (resumeFromCheckpoint && checkpoint.hasProgress()) {
            checkpoint.sentGroupNames.size
        } else {
            0
        }

        val request = TaskRequest(
            template = template,
            groups = enabledGroups,
            config = config,
            preExportedBatch = preExportedBatch,
            resumeFromCheckpoint = resumeFromCheckpoint
        )
        activeRequest = request

        _runState.value = TaskRunState(
            phase = TaskPhase.PREPARING,
            templateName = template.name,
            targetMode = config.targetMode,
            totalCount = if (config.targetMode == TargetSourceMode.CUSTOM_GROUP_LIST) enabledGroups.size else 0,
            currentIndex = initialCompleted,
            currentGroupName = enabledGroups.firstOrNull()?.name.orEmpty(),
            statusDetail = if (initialCompleted > 0) {
                "正在打开微信（将跳过已发 $initialCompleted 群继续发送）..."
            } else {
                "正在打开微信..."
            },
            isDryRun = config.dryRunPreview
        )

        startFloatingOverlay()
        // Launch WeChat immediately from foreground Activity so Android 10-15 / ColorOS BAL allows it!
        launchWeChat(launcherActivity)
        service.executeTask(request)
        return Result.success(Unit)
    }

    fun captureWeChatDiagnostic(): String {
        val service = WeChatAccessibilityService.currentInstance()
        val snapshot = service?.dumpCurrentScreen()
            ?: "无障碍服务尚未连接，请先在系统设置中开启「微群助手」无障碍服务"
        _latestDiagnostic.value = snapshot
        return snapshot
    }

    fun clearDiagnostic() {
        _latestDiagnostic.value = null
    }

    fun togglePause() {
        val current = _runState.value
        if (!current.isActive) return
        val nextPaused = !isPausedFlag.get()
        isPausedFlag.set(nextPaused)
        _runState.value = current.copy(
            phase = if (nextPaused) TaskPhase.PAUSED else TaskPhase.RUNNING,
            statusDetail = if (nextPaused) "已暂停，点击继续恢复发送" else "已恢复执行..."
        )
    }

    fun requestSkipCurrentGroup() {
        if (!_runState.value.isActive) return
        skipCurrentGroupFlag.set(true)
        if (isPausedFlag.get()) {
            isPausedFlag.set(false)
        }
        updateProgress {
            copy(
                phase = TaskPhase.RUNNING,
                statusDetail = "正在跳过当前群：$currentGroupName"
            )
        }
    }

    fun stopTask(reason: String = "用户已手动停止任务") {
        stopRequestedFlag.set(true)
        isPausedFlag.set(false)
        skipCurrentGroupFlag.set(false)
        WeChatAccessibilityService.currentInstance()?.cancelRunningJob()
        _runState.value = _runState.value.copy(
            phase = TaskPhase.STOPPED,
            statusDetail = reason
        )
        stopFloatingOverlay()
    }

    fun updateProgress(transform: TaskRunState.() -> TaskRunState) {
        _runState.value = _runState.value.transform()
    }

    fun markCompleted(detail: String) {
        activeRequest = null
        _runState.value = _runState.value.copy(
            phase = TaskPhase.COMPLETED,
            statusDetail = detail
        )
        stopFloatingOverlay()
    }

    fun markError(detail: String) {
        activeRequest = null
        _runState.value = _runState.value.copy(
            phase = TaskPhase.ERROR,
            statusDetail = detail
        )
        stopFloatingOverlay()
    }

    fun launchWeChat(launcherActivity: Activity? = null): Boolean {
        val launchIntent = appContext.packageManager
            .getLaunchIntentForPackage(WECHAT_PACKAGE)
            ?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            } ?: return false
        return runCatching {
            if (launcherActivity != null && !launcherActivity.isFinishing) {
                launcherActivity.startActivity(launchIntent)
            } else {
                appContext.startActivity(launchIntent)
            }
            true
        }.getOrDefault(false)
    }

    fun isWeChatInstalled(): Boolean {
        return appContext.packageManager.getLaunchIntentForPackage(WECHAT_PACKAGE) != null
    }

    private fun startFloatingOverlay() {
        val intent = Intent(appContext, FloatingControlService::class.java).apply {
            action = FloatingControlService.ACTION_START
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appContext.startForegroundService(intent)
            } else {
                appContext.startService(intent)
            }
        }
    }

    private fun stopFloatingOverlay() {
        val intent = Intent(appContext, FloatingControlService::class.java).apply {
            action = FloatingControlService.ACTION_STOP
        }
        runCatching {
            appContext.startService(intent)
        }
    }

    fun repository(): AppDataRepository = repository

    companion object {
        const val WECHAT_PACKAGE = "com.tencent.mm"
    }
}
