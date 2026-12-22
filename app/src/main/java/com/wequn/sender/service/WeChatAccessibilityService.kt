package com.wequn.sender.service

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.wequn.sender.WeQunApp
import com.wequn.sender.data.media.GalleryImageExporter
import com.wequn.sender.data.model.SendConfig
import com.wequn.sender.data.model.SendLogEntry
import com.wequn.sender.data.model.SendOrder
import com.wequn.sender.data.model.SendRecordStatus
import com.wequn.sender.engine.TaskPhase
import com.wequn.sender.engine.TaskRequest
import com.wequn.sender.engine.WeChatNodeFinder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

class WeChatAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var runningJob: Job? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        WeQunApp.instance.taskController.setAccessibilityConnected(true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Driven by active state machine polling live rootInActiveWindow during task execution.
    }

    override fun onInterrupt() {
        // No-op; user controls task via FloatingControlService or App UI.
    }

    override fun onDestroy() {
        runningJob?.cancel()
        serviceScope.cancel()
        if (instance === this) {
            instance = null
        }
        WeQunApp.instance.taskController.setAccessibilityConnected(false)
        super.onDestroy()
    }

    fun cancelRunningJob() {
        runningJob?.cancel()
        runningJob = null
    }

    fun executeTask(request: TaskRequest) {
        runningJob?.cancel()
        val controller = WeQunApp.instance.taskController
        val repo = controller.repository()

        runningJob = serviceScope.launch {
            var exportedBatch: GalleryImageExporter.ExportedBatch? = null
            try {
                val imagePaths = request.template.imagePaths()
                if (imagePaths.isNotEmpty()) {
                    controller.updateProgress {
                        copy(statusDetail = "正在将 ${imagePaths.size} 张广告图同步至系统相册顶部...")
                    }
                    exportedBatch = GalleryImageExporter.exportForWeChatPicker(
                        applicationContext,
                        imagePaths
                    )
                    if (exportedBatch.count == 0) {
                        controller.markError("导出广告图片到相册失败，请检查存储权限或重新选图")
                        return@launch
                    }
                    // Give MediaStore a moment to index the new images before WeChat opens gallery
                    delay(800L)
                }

                controller.updateProgress {
                    copy(
                        phase = TaskPhase.RUNNING,
                        statusDetail = "正在打开微信..."
                    )
                }

                if (!controller.launchWeChat()) {
                    controller.markError("未检测到微信客户端，请确认已安装微信")
                    return@launch
                }

                delay(request.config.stepDelayMs + 1200L)

                var successCount = 0
                var failedCount = 0
                var skippedCount = 0

                for ((idx, group) in request.groups.withIndex()) {
                    if (controller.stopRequestedFlag.get()) break
                    controller.skipCurrentGroupFlag.set(false)

                    val humanIndex = idx + 1
                    controller.updateProgress {
                        copy(
                            currentIndex = humanIndex,
                            currentGroupName = group.name,
                            statusDetail = "准备处理第 $humanIndex/${request.groups.size} 个群：${group.name}"
                        )
                    }

                    awaitIfPaused()
                    if (controller.stopRequestedFlag.get()) break

                    val outcome = try {
                        sendToSingleGroup(
                            groupName = group.name,
                            textContent = request.template.renderTextForGroup(
                                group.name,
                                request.config.replaceGroupPlaceholder
                            ),
                            imageCount = exportedBatch?.count ?: 0,
                            config = request.config
                        )
                    } catch (skip: SkipGroupException) {
                        GroupSendOutcome(SendRecordStatus.SKIPPED, skip.message ?: "用户手动跳过")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        GroupSendOutcome(SendRecordStatus.FAILED, e.message ?: "执行过程发生异常")
                    }

                    when (outcome.status) {
                        SendRecordStatus.SUCCESS, SendRecordStatus.DRY_RUN -> successCount++
                        SendRecordStatus.SKIPPED -> skippedCount++
                        SendRecordStatus.FAILED -> failedCount++
                    }

                    repo.appendLog(
                        SendLogEntry(
                            templateName = request.template.name,
                            groupName = group.name,
                            status = outcome.status,
                            message = outcome.detail
                        )
                    )

                    controller.updateProgress {
                        copy(
                            successCount = successCount,
                            failedCount = failedCount,
                            skippedCount = skippedCount,
                            statusDetail = "${group.name}：${outcome.status.label}（${outcome.detail}）"
                        )
                    }

                    // Return to WeChat home screen before the next group
                    returnToWeChatHome(request.config.stepDelayMs)

                    // Interval delay between groups (except after the last group)
                    if (idx < request.groups.lastIndex && !controller.stopRequestedFlag.get()) {
                        val jitter = if (request.config.randomJitterSeconds > 0) {
                            Random.nextInt(0, request.config.randomJitterSeconds + 1)
                        } else {
                            0
                        }
                        val waitSec = (request.config.groupIntervalSeconds + jitter).coerceAtLeast(1)
                        for (remain in waitSec downTo 1) {
                            awaitIfPaused()
                            if (controller.stopRequestedFlag.get()) break
                            controller.updateProgress {
                                copy(statusDetail = "安全间隔等待 ${remain}s 后继续下一群...")
                            }
                            delay(1000L)
                        }
                    }
                }

                if (!controller.stopRequestedFlag.get()) {
                    val summary = "群发完成：成功 $successCount，失败 $failedCount，跳过 $skippedCount"
                    controller.markCompleted(summary)
                }
            } catch (_: CancellationException) {
                // Task cancelled by stopTask()
            } catch (e: Exception) {
                controller.markError("群发引擎异常：${e.message ?: "未知错误"}")
            } finally {
                exportedBatch?.let {
                    GalleryImageExporter.cleanupPreviousExports(applicationContext, it.uris)
                }
            }
        }
    }

    private suspend fun sendToSingleGroup(
        groupName: String,
        textContent: String,
        imageCount: Int,
        config: SendConfig
    ): GroupSendOutcome {
        val controller = WeQunApp.instance.taskController
        val stepDelay = config.stepDelayMs.coerceIn(500L, 4000L)

        // 1. Ensure we are on WeChat main screen
        updateStep("返回微信首页...")
        if (!returnToWeChatHome(stepDelay)) {
            controller.launchWeChat()
            delay(stepDelay + 800L)
            if (!returnToWeChatHome(stepDelay)) {
                return GroupSendOutcome(SendRecordStatus.FAILED, "未能回到微信主界面，请确保微信已登录且在前台")
            }
        }

        // 2. Click Search button
        updateStep("点击微信顶部搜索...")
        val searchBtn = waitForNode(timeoutMs = 5000L) { WeChatNodeFinder.findSearchButton(it) }
            ?: return GroupSendOutcome(SendRecordStatus.FAILED, "未找到微信「搜索」按钮")
        WeChatNodeFinder.clickNodeOrAncestor(this, searchBtn)
        delay(stepDelay)

        // 3. Input group name into search box
        updateStep("搜索群名：$groupName")
        val searchInput = waitForNode(timeoutMs = 5000L) { WeChatNodeFinder.findSearchInput(it) }
            ?: return GroupSendOutcome(SendRecordStatus.FAILED, "未找到搜索输入框")
        WeChatNodeFinder.inputText(this, searchInput, groupName)
        delay(stepDelay + 500L)

        // 4. Find and click matching group in search results
        updateStep("匹配群聊结果：$groupName")
        val groupResult = waitForNode(timeoutMs = 6000L) {
            WeChatNodeFinder.findGroupResultNode(it, groupName)
        } ?: return GroupSendOutcome(SendRecordStatus.FAILED, "搜索结果中未找到群「$groupName」")
        WeChatNodeFinder.clickNodeOrAncestor(this, groupResult)
        delay(stepDelay + 400L)

        // 5. Verify we entered the chat screen
        val enteredChat = waitForCondition(timeoutMs = 5000L) {
            WeChatNodeFinder.isInChatScreen(it)
        }
        if (!enteredChat) {
            return GroupSendOutcome(SendRecordStatus.FAILED, "点击后未能进入群聊页面")
        }

        // 6. Send text and images according to configured order
        val actions: List<suspend () -> GroupSendOutcome?> = when (config.sendOrder) {
            SendOrder.TEXT_FIRST -> listOf(
                { sendTextMessage(textContent, config, stepDelay, clearAfterDryRun = imageCount > 0) },
                { sendImagesMessage(imageCount, config, stepDelay) }
            )
            SendOrder.IMAGES_FIRST -> listOf(
                { sendImagesMessage(imageCount, config, stepDelay) },
                { sendTextMessage(textContent, config, stepDelay, clearAfterDryRun = false) }
            )
        }

        for (action in actions) {
            checkInterrupted()
            val errorOutcome = action()
            if (errorOutcome != null) return errorOutcome
        }

        return if (config.dryRunPreview) {
            GroupSendOutcome(SendRecordStatus.DRY_RUN, "演练模式已就绪（未点击最终发送）")
        } else {
            val parts = buildList {
                if (textContent.isNotBlank()) add("文字")
                if (imageCount > 0) add("${imageCount}张图片")
            }.joinToString("+")
            GroupSendOutcome(SendRecordStatus.SUCCESS, "已发送 $parts")
        }
    }

    private suspend fun sendTextMessage(
        textContent: String,
        config: SendConfig,
        stepDelay: Long,
        clearAfterDryRun: Boolean
    ): GroupSendOutcome? {
        if (textContent.isBlank()) return null
        checkInterrupted()

        updateStep("输入广告文案...")
        var chatInput = WeChatNodeFinder.findChatInput(currentRoot())
        if (chatInput == null) {
            // Switch from voice input mode to keyboard mode
            val switchBtn = WeChatNodeFinder.findSwitchToKeyboardButton(currentRoot())
            if (switchBtn != null) {
                WeChatNodeFinder.clickNodeOrAncestor(this, switchBtn)
                delay(stepDelay)
                chatInput = waitForNode(timeoutMs = 3000L) { WeChatNodeFinder.findChatInput(it) }
            }
        }
        if (chatInput == null) {
            return GroupSendOutcome(SendRecordStatus.FAILED, "未找到群聊文字输入框")
        }

        val filled = WeChatNodeFinder.inputText(this, chatInput, textContent)
        if (!filled) {
            return GroupSendOutcome(SendRecordStatus.FAILED, "向群聊输入框写入文案失败")
        }
        delay(stepDelay)

        if (config.dryRunPreview) {
            updateStep("演练模式：已填入文案，跳过点击发送")
            delay(stepDelay + 400L)
            if (clearAfterDryRun) {
                // Clear input so WeChat's '+' button reappears for dry-run image selection
                WeChatNodeFinder.findChatInput(currentRoot())?.let { liveInput ->
                    WeChatNodeFinder.inputText(this, liveInput, "")
                }
                delay(400L)
            }
            return null
        }

        updateStep("点击发送文案...")
        val sendBtn = waitForNode(timeoutMs = 4000L) { WeChatNodeFinder.findSendButton(it) }
            ?: return GroupSendOutcome(SendRecordStatus.FAILED, "未找到文字「发送」按钮")
        WeChatNodeFinder.clickNodeOrAncestor(this, sendBtn)
        delay(stepDelay)
        return null
    }

    private suspend fun sendImagesMessage(
        imageCount: Int,
        config: SendConfig,
        stepDelay: Long
    ): GroupSendOutcome? {
        if (imageCount <= 0) return null
        checkInterrupted()

        // 1. Tap "+" more function button
        updateStep("展开聊天「+」功能面板...")
        val moreBtn = waitForNode(timeoutMs = 4000L) { WeChatNodeFinder.findMorePlusButton(it) }
            ?: return GroupSendOutcome(SendRecordStatus.FAILED, "未找到聊天界面的「+」更多按钮")
        WeChatNodeFinder.clickNodeOrAncestor(this, moreBtn)
        delay(stepDelay)

        // 2. Tap "相册"
        updateStep("打开微信「相册」选图...")
        val albumBtn = waitForNode(timeoutMs = 4000L) { WeChatNodeFinder.findAlbumButton(it) }
            ?: return GroupSendOutcome(SendRecordStatus.FAILED, "未找到「相册」入口按钮")
        WeChatNodeFinder.clickNodeOrAncestor(this, albumBtn)
        delay(stepDelay + 500L)

        // 3. Select the top N images (exported to the very front of gallery)
        updateStep("勾选最新的 $imageCount 张广告图片...")
        val checkboxes = waitForList(timeoutMs = 6000L, minSize = imageCount) {
            WeChatNodeFinder.findGallerySelectionCheckboxes(it)
        }
        if (checkboxes.size < imageCount) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            return GroupSendOutcome(
                SendRecordStatus.FAILED,
                "相册中可勾选图片不足 $imageCount 张（仅识别到 ${checkboxes.size} 个勾选框）"
            )
        }

        for (i in 0 until imageCount) {
            checkInterrupted()
            // Re-query checkboxes each iteration because AccessibilityNodeInfo can go stale after click
            val liveBoxes = WeChatNodeFinder.findGallerySelectionCheckboxes(currentRoot())
            val targetBox = liveBoxes.getOrNull(i) ?: checkboxes[i]
            WeChatNodeFinder.clickNodeOrAncestor(this, targetBox)
            delay(500L)
        }

        // 4. Optional: toggle "原图"
        if (config.sendOriginalImage) {
            WeChatNodeFinder.findOriginalImageToggle(currentRoot())?.let { orig ->
                WeChatNodeFinder.clickNodeOrAncestor(this, orig)
                delay(400L)
            }
        }

        delay(stepDelay)

        if (config.dryRunPreview) {
            updateStep("演练模式：已选中 $imageCount 张图片，返回聊天页")
            delay(stepDelay)
            performGlobalAction(GLOBAL_ACTION_BACK)
            delay(stepDelay)
            return null
        }

        // 5. Click "发送(N)"
        updateStep("点击发送 $imageCount 张图片...")
        val sendBtn = waitForNode(timeoutMs = 4000L) { WeChatNodeFinder.findSendButton(it) }
        if (sendBtn == null) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            return GroupSendOutcome(SendRecordStatus.FAILED, "相册页面未找到「发送」按钮")
        }
        WeChatNodeFinder.clickNodeOrAncestor(this, sendBtn)
        delay(stepDelay + 800L)
        return null
    }

    private suspend fun returnToWeChatHome(stepDelay: Long): Boolean {
        repeat(5) {
            checkInterrupted()
            if (WeChatNodeFinder.isOnWeChatHome(currentRoot())) {
                return true
            }
            performGlobalAction(GLOBAL_ACTION_BACK)
            delay(stepDelay.coerceAtMost(900L))
        }
        return WeChatNodeFinder.isOnWeChatHome(currentRoot())
    }

    private suspend fun waitForNode(
        timeoutMs: Long,
        pollIntervalMs: Long = 350L,
        finder: (AccessibilityNodeInfo?) -> AccessibilityNodeInfo?
    ): AccessibilityNodeInfo? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            checkInterrupted()
            val found = finder(currentRoot())
            if (found != null) return found
            delay(pollIntervalMs)
        }
        return finder(currentRoot())
    }

    private suspend fun waitForList(
        timeoutMs: Long,
        minSize: Int,
        pollIntervalMs: Long = 400L,
        finder: (AccessibilityNodeInfo?) -> List<AccessibilityNodeInfo>
    ): List<AccessibilityNodeInfo> {
        val deadline = System.currentTimeMillis() + timeoutMs
        var latest: List<AccessibilityNodeInfo> = emptyList()
        while (System.currentTimeMillis() < deadline) {
            checkInterrupted()
            latest = finder(currentRoot())
            if (latest.size >= minSize) return latest
            delay(pollIntervalMs)
        }
        return latest
    }

    private suspend fun waitForCondition(
        timeoutMs: Long,
        pollIntervalMs: Long = 350L,
        predicate: (AccessibilityNodeInfo?) -> Boolean
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            checkInterrupted()
            if (predicate(currentRoot())) return true
            delay(pollIntervalMs)
        }
        return predicate(currentRoot())
    }

    private suspend fun awaitIfPaused() {
        val controller = WeQunApp.instance.taskController
        while (controller.isPausedFlag.get() && !controller.stopRequestedFlag.get()) {
            delay(250L)
        }
    }

    private suspend fun checkInterrupted() {
        awaitIfPaused()
        val controller = WeQunApp.instance.taskController
        if (controller.stopRequestedFlag.get()) {
            throw CancellationException("Stopped by user")
        }
        if (controller.skipCurrentGroupFlag.get()) {
            throw SkipGroupException("用户跳过该群")
        }
    }

    private fun updateStep(detail: String) {
        WeQunApp.instance.taskController.updateProgress {
            copy(statusDetail = detail)
        }
    }

    private fun currentRoot(): AccessibilityNodeInfo? = rootInActiveWindow

    private data class GroupSendOutcome(
        val status: SendRecordStatus,
        val detail: String
    )

    private class SkipGroupException(message: String) : Exception(message)

    companion object {
        @Volatile
        private var instance: WeChatAccessibilityService? = null

        fun currentInstance(): WeChatAccessibilityService? = instance
    }
}
