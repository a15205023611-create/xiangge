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
import com.wequn.sender.data.model.TargetSourceMode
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
        // Driven by active state machine polling WeChat's live window root during task execution.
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

    fun dumpCurrentScreen(): String {
        val (w, h) = WeChatNodeFinder.screenSize(this)
        return WeChatNodeFinder.dumpDebugSummary(currentRoot(), w, h)
    }

    fun executeTask(request: TaskRequest) {
        runningJob?.cancel()
        val controller = WeQunApp.instance.taskController

        runningJob = serviceScope.launch {
            var exportedBatch: GalleryImageExporter.ExportedBatch? = request.preExportedBatch
            try {
                val imagePaths = request.template.imagePaths()
                if (imagePaths.isNotEmpty() && exportedBatch == null) {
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
                    delay(800L)
                }

                controller.updateProgress {
                    copy(
                        phase = TaskPhase.RUNNING,
                        statusDetail = "等待微信进入前台..."
                    )
                }

                if (!controller.isWeChatInstalled()) {
                    controller.markError("未检测到微信客户端，请确认已安装微信")
                    return@launch
                }

                // Wait for WeChat to appear in foreground (with instant detection if WeChat shields nodes)
                when (waitForWeChatForeground(timeoutMs = 60_000L)) {
                    WeChatForegroundState.READY -> Unit
                    WeChatForegroundState.NODES_SHIELDED -> {
                        controller.markError(
                            "检测到当前微信版本屏蔽了无障碍子节点（totalNodes<=2），无法自动点击。" +
                                "请使用支持无障碍节点的旧版微信（如 8.0.48 / 8.0.49），或在页面顶部切换到「原生多选转发」模式。"
                        )
                        return@launch
                    }
                    WeChatForegroundState.TIMEOUT -> {
                        controller.markError("等待打开微信超时（请手动点开微信后重新开始）")
                        return@launch
                    }
                }

                // Wait briefly for WeChat UI tree to finish rendering
                delay(request.config.stepDelayMs + 500L)

                val imageCount = exportedBatch?.count ?: 0
                when (request.config.targetMode) {
                    TargetSourceMode.ALL_SAVED_GROUPS ->
                        executeAllSavedGroupsMode(request, imageCount)

                    TargetSourceMode.CUSTOM_GROUP_LIST ->
                        executeCustomGroupListMode(request, imageCount)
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

    /**
     * Mode 1: Navigate to 微信 → 通讯录 → 群聊 and iterate through EVERY saved WeChat group once.
     * - Persists a checkpoint after every completed group so interrupted runs resume right where they left off.
     * - Scrolls continuously past already-sent pages until the true bottom of the group list is reached,
     *   then clears the checkpoint automatically after completing one full cycle of all groups.
     */
    private suspend fun executeAllSavedGroupsMode(
        request: TaskRequest,
        imageCount: Int
    ) {
        val controller = WeQunApp.instance.taskController
        val repo = controller.repository()
        val config = request.config
        val stepDelay = config.stepDelayMs.coerceIn(600L, 4000L)
        val (w, h) = WeChatNodeFinder.screenSize(this)

        if (!navigateToSavedGroupChatsPage(stepDelay, w, h)) {
            controller.markError("未能进入微信「通讯录 → 群聊」页面，请先手动登录微信并确保群聊已保存到通讯录")
            return
        }

        val excludedSet = config.excludedGroupNames
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

        val priorSentNames = if (request.resumeFromCheckpoint) {
            repo.state.value.checkpoint.sentGroupNames
        } else {
            emptyList()
        }
        val visitedGroups = LinkedHashSet<String>(priorSentNames)

        var totalHandledCount = priorSentNames.size
        var processedThisRun = 0
        var successCount = 0
        var failedCount = 0
        var skippedCount = 0
        var consecutiveStuckScrolls = 0
        var totalScrollsInSeek = 0
        var reachedTrueBottom = false
        var emptyPageRetries = 0

        while (!controller.stopRequestedFlag.get()) {
            awaitIfPaused()
            if (controller.stopRequestedFlag.get()) break

            if (config.maxGroupsPerRun > 0 && processedThisRun >= config.maxGroupsPerRun) {
                break
            }

            if (!ensureOnSavedGroupChatsPage(stepDelay, w, h)) {
                controller.markError("中途未能返回「通讯录 → 群聊」列表，断点已保存，下次可继续发送")
                return
            }

            val visibleGroups = WeChatNodeFinder.extractVisibleGroupItems(currentRoot(), w, h)
            if (visibleGroups.isEmpty() && emptyPageRetries < 3) {
                emptyPageRetries++
                delay(800L)
                continue
            }
            emptyPageRetries = 0

            val nextItem = visibleGroups.firstOrNull { it.name !in visitedGroups }

            if (nextItem != null) {
                consecutiveStuckScrolls = 0
                totalScrollsInSeek = 0
                val groupName = nextItem.name
                visitedGroups.add(groupName)

                // Check exclusion list first
                if (excludedSet.any { ex -> groupName.equals(ex, ignoreCase = true) || groupName.contains(ex, ignoreCase = true) }) {
                    skippedCount++
                    repo.recordGroupInCheckpoint(
                        templateId = request.template.id,
                        templateName = request.template.name,
                        targetMode = config.targetMode,
                        groupName = groupName
                    )
                    repo.appendLog(
                        SendLogEntry(
                            templateName = request.template.name,
                            groupName = groupName,
                            status = SendRecordStatus.SKIPPED,
                            message = "命中排除名单，已自动跳过"
                        )
                    )
                    controller.updateProgress {
                        copy(
                            skippedCount = skippedCount,
                            currentGroupName = groupName,
                            statusDetail = "已跳过排除群：$groupName"
                        )
                    }
                    continue
                }

                controller.skipCurrentGroupFlag.set(false)
                processedThisRun++
                totalHandledCount++
                controller.updateProgress {
                    copy(
                        currentIndex = totalHandledCount,
                        currentGroupName = groupName,
                        statusDetail = "正在进入第 $totalHandledCount 个群：$groupName"
                    )
                }

                val outcome = try {
                    // Click the group row inside 通讯录 → 群聊
                    WeChatNodeFinder.clickNodeOrAncestor(this, nextItem.clickNode)
                    delay(stepDelay + 500L)

                    val entered = waitForCondition(timeoutMs = 5500L) {
                        WeChatNodeFinder.isInChatScreen(it, w, h)
                    }
                    if (!entered) {
                        GroupSendOutcome(SendRecordStatus.FAILED, "点击群「$groupName」后未检测到群聊输入界面")
                    } else {
                        sendContentInCurrentChat(
                            textContent = request.template.renderTextForGroup(
                                groupName,
                                config.replaceGroupPlaceholder
                            ),
                            imageCount = imageCount,
                            config = config,
                            stepDelay = stepDelay,
                            screenWidth = w,
                            screenHeight = h
                        )
                    }
                } catch (skip: SkipGroupException) {
                    GroupSendOutcome(SendRecordStatus.SKIPPED, skip.message ?: "用户手动跳过")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    GroupSendOutcome(SendRecordStatus.FAILED, e.message ?: "发送异常")
                }

                when (outcome.status) {
                    SendRecordStatus.SUCCESS,
                    SendRecordStatus.DRY_RUN,
                    SendRecordStatus.SHARED_IMAGES,
                    SendRecordStatus.SHARED_TEXT -> {
                        successCount++
                        repo.recordGroupInCheckpoint(
                            templateId = request.template.id,
                            templateName = request.template.name,
                            targetMode = config.targetMode,
                            groupName = groupName
                        )
                    }
                    SendRecordStatus.SKIPPED -> {
                        skippedCount++
                        repo.recordGroupInCheckpoint(
                            templateId = request.template.id,
                            templateName = request.template.name,
                            targetMode = config.targetMode,
                            groupName = groupName
                        )
                    }
                    SendRecordStatus.FAILED -> failedCount++
                }

                repo.appendLog(
                    SendLogEntry(
                        templateName = request.template.name,
                        groupName = groupName,
                        status = outcome.status,
                        message = outcome.detail
                    )
                )

                controller.updateProgress {
                    copy(
                        successCount = successCount,
                        failedCount = failedCount,
                        skippedCount = skippedCount,
                        statusDetail = "$groupName：${outcome.status.label}（${outcome.detail}）"
                    )
                }

                // Return to 通讯录 → 群聊 list
                returnToSavedGroupChatsPage(stepDelay, w, h)

                // Wait configured interval before next group
                if (!controller.stopRequestedFlag.get() &&
                    (config.maxGroupsPerRun <= 0 || processedThisRun < config.maxGroupsPerRun)
                ) {
                    waitIntervalSeconds(config)
                }
            } else {
                // All currently visible groups have already been processed:
                // Keep scrolling down until we genuinely reach the very bottom of the entire group list!
                val footerVisibleBefore = WeChatNodeFinder.isGroupListFooterVisible(currentRoot(), h)
                val beforeNames = visibleGroups.map { it.name }

                if (processedThisRun == 0 && priorSentNames.isNotEmpty()) {
                    updateStep("正在跳过已发群，定位上次断点（已跳过 ${priorSentNames.size} 群）...")
                } else {
                    updateStep("向下翻页检查更多微信群...")
                }

                val scrollDelay = if (processedThisRun == 0 && priorSentNames.isNotEmpty()) {
                    stepDelay.coerceAtMost(850L)
                } else {
                    stepDelay
                }
                scrollGroupListDown(w, h, scrollDelay)
                totalScrollsInSeek++

                val afterNames = WeChatNodeFinder.extractVisibleGroupItems(currentRoot(), w, h)
                    .map { it.name }
                val footerVisibleAfter = WeChatNodeFinder.isGroupListFooterVisible(currentRoot(), h)

                val hasUnvisitedAfterScroll = afterNames.any { it !in visitedGroups }
                if (hasUnvisitedAfterScroll) {
                    consecutiveStuckScrolls = 0
                } else if (afterNames != beforeNames) {
                    // The list actually moved down (still fast-forwarding past already-sent pages)
                    consecutiveStuckScrolls = 0
                    if (totalScrollsInSeek >= 250) {
                        reachedTrueBottom = true
                        break
                    }
                } else {
                    // List did NOT move at all after scrolling down
                    if (footerVisibleBefore || footerVisibleAfter) {
                        reachedTrueBottom = true
                        break
                    }
                    consecutiveStuckScrolls++
                    if (consecutiveStuckScrolls >= 3) {
                        reachedTrueBottom = true
                        break
                    }
                }
            }
        }

        if (!controller.stopRequestedFlag.get()) {
            if (reachedTrueBottom) {
                repo.clearCheckpoint()
                val summary = if (totalHandledCount == 0 && skippedCount == 0) {
                    "在「通讯录 → 群聊」中未识别到可发送的微信群（请确认群聊已开启「保存到通讯录」）"
                } else {
                    "已循环完成全部微信群一轮群发（累计 $totalHandledCount 群；本次成功 $successCount，失败 $failedCount，跳过 $skippedCount），进度已自动重置"
                }
                controller.markCompleted(summary)
            } else if (config.maxGroupsPerRun > 0 && processedThisRun >= config.maxGroupsPerRun) {
                val summary = "已达本次上限（本次处理 $processedThisRun 群，累计已发 $totalHandledCount 群），断点已保存，下次可继续发剩余微信群"
                controller.markCompleted(summary)
            } else {
                val summary = "群发已暂停/结束（本次成功 $successCount，失败 $failedCount），断点已保存"
                controller.markCompleted(summary)
            }
        }
    }

    /**
     * Mode 2: Search and send to a user-specified list of WeChat group names (with checkpoint resume).
     */
    private suspend fun executeCustomGroupListMode(
        request: TaskRequest,
        imageCount: Int
    ) {
        val controller = WeQunApp.instance.taskController
        val repo = controller.repository()
        val config = request.config
        val stepDelay = config.stepDelayMs.coerceIn(600L, 4000L)
        val (w, h) = WeChatNodeFinder.screenSize(this)

        val priorSentSet = if (request.resumeFromCheckpoint) {
            repo.state.value.checkpoint.sentGroupNames.toSet()
        } else {
            emptySet()
        }

        var successCount = 0
        var failedCount = 0
        var skippedCount = 0
        var completedAll = true

        for ((idx, group) in request.groups.withIndex()) {
            if (controller.stopRequestedFlag.get()) {
                completedAll = false
                break
            }
            if (group.name in priorSentSet) {
                continue
            }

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
            if (controller.stopRequestedFlag.get()) {
                completedAll = false
                break
            }

            val outcome = try {
                searchAndSendToSingleGroup(
                    groupName = group.name,
                    textContent = request.template.renderTextForGroup(
                        group.name,
                        config.replaceGroupPlaceholder
                    ),
                    imageCount = imageCount,
                    config = config,
                    stepDelay = stepDelay,
                    screenWidth = w,
                    screenHeight = h
                )
            } catch (skip: SkipGroupException) {
                GroupSendOutcome(SendRecordStatus.SKIPPED, skip.message ?: "用户手动跳过")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                GroupSendOutcome(SendRecordStatus.FAILED, e.message ?: "执行过程发生异常")
            }

            when (outcome.status) {
                SendRecordStatus.SUCCESS,
                SendRecordStatus.DRY_RUN,
                SendRecordStatus.SHARED_IMAGES,
                SendRecordStatus.SHARED_TEXT -> {
                    successCount++
                    repo.recordGroupInCheckpoint(
                        templateId = request.template.id,
                        templateName = request.template.name,
                        targetMode = config.targetMode,
                        groupName = group.name
                    )
                }
                SendRecordStatus.SKIPPED -> {
                    skippedCount++
                    repo.recordGroupInCheckpoint(
                        templateId = request.template.id,
                        templateName = request.template.name,
                        targetMode = config.targetMode,
                        groupName = group.name
                    )
                }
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

            returnToWeChatHome(stepDelay, h)

            if (idx < request.groups.lastIndex && !controller.stopRequestedFlag.get()) {
                waitIntervalSeconds(config)
            }
        }

        if (!controller.stopRequestedFlag.get() && completedAll) {
            repo.clearCheckpoint()
            val summary = "已完成全部指定群一轮群发：成功 $successCount，失败 $failedCount，跳过 $skippedCount"
            controller.markCompleted(summary)
        }
    }

    private suspend fun navigateToSavedGroupChatsPage(
        stepDelay: Long,
        screenWidth: Int,
        screenHeight: Int
    ): Boolean {
        if (waitForWeChatForeground(timeoutMs = 60_000L) != WeChatForegroundState.READY) {
            return false
        }

        val initialRoot = currentRoot()
        if (WeChatNodeFinder.isOnSavedGroupChatsPage(initialRoot, screenWidth, screenHeight)) {
            return true
        }

        // Fast path: already on Contacts tab with "群聊" row visible
        WeChatNodeFinder.findContactsGroupChatsEntry(initialRoot, screenHeight)?.let { entry ->
            updateStep("点击进入「群聊」列表...")
            WeChatNodeFinder.clickNodeOrAncestor(this, entry)
            delay(stepDelay + 400L)
            if (waitForCondition(timeoutMs = 5000L) {
                    WeChatNodeFinder.isOnSavedGroupChatsPage(it, screenWidth, screenHeight)
                }
            ) {
                return true
            }
        }

        // Step 1: Return to WeChat main screen ONLY if not already seeing bottom "通讯录" tab
        if (WeChatNodeFinder.findContactsTab(currentRoot(), screenHeight) == null) {
            updateStep("返回微信主界面...")
            if (!returnToWeChatHome(stepDelay, screenHeight)) {
                return false
            }
        }

        // Step 2: Tap bottom "通讯录" tab
        updateStep("切换到微信「通讯录」...")
        val contactsTab = waitForNode(timeoutMs = 5000L) {
            WeChatNodeFinder.findContactsTab(it, screenHeight)
        } ?: return false
        WeChatNodeFinder.clickNodeOrAncestor(this, contactsTab)
        delay(stepDelay)

        // Step 3: Find and tap "群聊" row (scroll up to top if Contacts was scrolled down)
        updateStep("查找通讯录顶部的「群聊」入口...")
        var groupEntry = waitForNode(timeoutMs = 3500L) {
            WeChatNodeFinder.findContactsGroupChatsEntry(it, screenHeight)
        }
        var scrollTopRetries = 0
        while (groupEntry == null && scrollTopRetries < 3) {
            checkInterrupted()
            WeChatNodeFinder.swipeListToTop(this, screenWidth, screenHeight)
            delay(stepDelay)
            groupEntry = WeChatNodeFinder.findContactsGroupChatsEntry(currentRoot(), screenHeight)
            scrollTopRetries++
        }
        if (groupEntry == null) return false

        updateStep("点击进入「群聊」列表...")
        WeChatNodeFinder.clickNodeOrAncestor(this, groupEntry)
        delay(stepDelay + 400L)

        return waitForCondition(timeoutMs = 6000L) {
            WeChatNodeFinder.isOnSavedGroupChatsPage(it, screenWidth, screenHeight)
        }
    }

    private suspend fun ensureOnSavedGroupChatsPage(
        stepDelay: Long,
        screenWidth: Int,
        screenHeight: Int
    ): Boolean {
        if (WeChatNodeFinder.isOnSavedGroupChatsPage(currentRoot(), screenWidth, screenHeight)) {
            return true
        }
        return returnToSavedGroupChatsPage(stepDelay, screenWidth, screenHeight)
    }

    private suspend fun returnToSavedGroupChatsPage(
        stepDelay: Long,
        screenWidth: Int,
        screenHeight: Int
    ): Boolean {
        if (waitForWeChatForeground(timeoutMs = 30_000L) != WeChatForegroundState.READY) return false
        repeat(4) {
            checkInterrupted()
            if (!WeChatNodeFinder.isWeChatForeground(this)) {
                return navigateToSavedGroupChatsPage(stepDelay, screenWidth, screenHeight)
            }
            val root = currentRoot()
            if (WeChatNodeFinder.isOnSavedGroupChatsPage(root, screenWidth, screenHeight)) {
                return true
            }
            if (WeChatNodeFinder.isOnWeChatHome(root, screenHeight)) {
                return navigateToSavedGroupChatsPage(stepDelay, screenWidth, screenHeight)
            }
            performGlobalAction(GLOBAL_ACTION_BACK)
            delay(stepDelay.coerceAtMost(900L))
        }
        return navigateToSavedGroupChatsPage(stepDelay, screenWidth, screenHeight)
    }

    private suspend fun scrollGroupListDown(
        screenWidth: Int,
        screenHeight: Int,
        stepDelay: Long
    ) {
        val before = WeChatNodeFinder.extractVisibleGroupItems(currentRoot(), screenWidth, screenHeight)
            .map { it.name }

        // First try smooth downward swipe (most reliable across WeChat 8.0.x RecyclerView/ListView)
        WeChatNodeFinder.swipeListDown(this, screenWidth, screenHeight)
        delay(stepDelay)

        val afterSwipe = WeChatNodeFinder.extractVisibleGroupItems(currentRoot(), screenWidth, screenHeight)
            .map { it.name }
        if (afterSwipe == before) {
            // Fallback to Accessibility ACTION_SCROLL_FORWARD
            WeChatNodeFinder.findScrollableList(currentRoot())
                ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            delay(stepDelay)
        }
    }

    private suspend fun searchAndSendToSingleGroup(
        groupName: String,
        textContent: String,
        imageCount: Int,
        config: SendConfig,
        stepDelay: Long,
        screenWidth: Int,
        screenHeight: Int
    ): GroupSendOutcome {
        val controller = WeQunApp.instance.taskController

        updateStep("返回微信首页...")
        if (!returnToWeChatHome(stepDelay, screenHeight)) {
            controller.launchWeChat()
            delay(stepDelay + 800L)
            if (!returnToWeChatHome(stepDelay, screenHeight)) {
                return GroupSendOutcome(SendRecordStatus.FAILED, "未能回到微信主界面，请确保微信已登录且在前台")
            }
        }

        updateStep("点击微信顶部搜索...")
        val searchBtn = waitForNode(timeoutMs = 5000L) {
            WeChatNodeFinder.findSearchButton(it, screenHeight)
        } ?: return GroupSendOutcome(SendRecordStatus.FAILED, "未找到微信「搜索」按钮")
        WeChatNodeFinder.clickNodeOrAncestor(this, searchBtn)
        delay(stepDelay)

        updateStep("搜索群名：$groupName")
        val searchInput = waitForNode(timeoutMs = 5000L) {
            WeChatNodeFinder.findSearchInput(it, screenHeight)
        } ?: return GroupSendOutcome(SendRecordStatus.FAILED, "未找到搜索输入框")
        WeChatNodeFinder.inputText(this, searchInput, groupName)
        delay(stepDelay + 500L)

        updateStep("匹配群聊结果：$groupName")
        val groupResult = waitForNode(timeoutMs = 6000L) {
            WeChatNodeFinder.findGroupResultNode(it, groupName, screenHeight)
        } ?: return GroupSendOutcome(SendRecordStatus.FAILED, "搜索结果中未找到群「$groupName」")
        WeChatNodeFinder.clickNodeOrAncestor(this, groupResult)
        delay(stepDelay + 500L)

        val enteredChat = waitForCondition(timeoutMs = 5500L) {
            WeChatNodeFinder.isInChatScreen(it, screenWidth, screenHeight)
        }
        if (!enteredChat) {
            return GroupSendOutcome(SendRecordStatus.FAILED, "点击后未能进入群聊页面")
        }

        return sendContentInCurrentChat(
            textContent = textContent,
            imageCount = imageCount,
            config = config,
            stepDelay = stepDelay,
            screenWidth = screenWidth,
            screenHeight = screenHeight
        )
    }

    private suspend fun sendContentInCurrentChat(
        textContent: String,
        imageCount: Int,
        config: SendConfig,
        stepDelay: Long,
        screenWidth: Int,
        screenHeight: Int
    ): GroupSendOutcome {
        val actions: List<suspend () -> GroupSendOutcome?> = when (config.sendOrder) {
            SendOrder.TEXT_FIRST -> listOf(
                {
                    sendTextMessage(
                        textContent = textContent,
                        config = config,
                        stepDelay = stepDelay,
                        screenHeight = screenHeight,
                        clearAfterDryRun = imageCount > 0
                    )
                },
                {
                    sendImagesMessage(
                        imageCount = imageCount,
                        config = config,
                        stepDelay = stepDelay,
                        screenWidth = screenWidth,
                        screenHeight = screenHeight
                    )
                }
            )

            SendOrder.IMAGES_FIRST -> listOf(
                {
                    sendImagesMessage(
                        imageCount = imageCount,
                        config = config,
                        stepDelay = stepDelay,
                        screenWidth = screenWidth,
                        screenHeight = screenHeight
                    )
                },
                {
                    sendTextMessage(
                        textContent = textContent,
                        config = config,
                        stepDelay = stepDelay,
                        screenHeight = screenHeight,
                        clearAfterDryRun = false
                    )
                }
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
        screenHeight: Int,
        clearAfterDryRun: Boolean
    ): GroupSendOutcome? {
        if (textContent.isBlank()) return null
        checkInterrupted()

        updateStep("输入广告文案...")
        var chatInput = WeChatNodeFinder.findChatInput(currentRoot(), screenHeight)
        if (chatInput == null) {
            val switchBtn = WeChatNodeFinder.findSwitchToKeyboardButton(currentRoot())
            if (switchBtn != null) {
                WeChatNodeFinder.clickNodeOrAncestor(this, switchBtn)
                delay(stepDelay)
                chatInput = waitForNode(timeoutMs = 3500L) {
                    WeChatNodeFinder.findChatInput(it, screenHeight)
                }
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
                WeChatNodeFinder.findChatInput(currentRoot(), screenHeight)?.let { liveInput ->
                    WeChatNodeFinder.inputText(this, liveInput, "")
                }
                delay(450L)
            }
            return null
        }

        updateStep("点击发送文案...")
        val sendBtn = waitForNode(timeoutMs = 4500L) { WeChatNodeFinder.findSendButton(it) }
            ?: return GroupSendOutcome(SendRecordStatus.FAILED, "未找到文字「发送」按钮")
        WeChatNodeFinder.clickNodeOrAncestor(this, sendBtn)
        delay(stepDelay)
        return null
    }

    private suspend fun sendImagesMessage(
        imageCount: Int,
        config: SendConfig,
        stepDelay: Long,
        screenWidth: Int,
        screenHeight: Int
    ): GroupSendOutcome? {
        if (imageCount <= 0) return null
        checkInterrupted()

        // Ensure chat input is empty so "+" button is visible (in case of leftover draft text)
        val existingInput = WeChatNodeFinder.findChatInput(currentRoot(), screenHeight)
        if (existingInput != null && !existingInput.text.isNullOrEmpty() &&
            WeChatNodeFinder.findMorePlusButton(currentRoot(), screenWidth, screenHeight) == null
        ) {
            WeChatNodeFinder.inputText(this, existingInput, "")
            delay(400L)
        }

        // 1. Tap "+" more function button
        updateStep("展开聊天「+」功能面板...")
        val moreBtn = waitForNode(timeoutMs = 4500L) {
            WeChatNodeFinder.findMorePlusButton(it, screenWidth, screenHeight)
        } ?: return GroupSendOutcome(SendRecordStatus.FAILED, "未找到聊天界面的「+」更多按钮")
        WeChatNodeFinder.clickNodeOrAncestor(this, moreBtn)
        delay(stepDelay)

        // 2. Tap "相册"
        updateStep("打开微信「相册」选图...")
        val albumBtn = waitForNode(timeoutMs = 4500L) {
            WeChatNodeFinder.findAlbumButton(it, screenHeight)
        } ?: return GroupSendOutcome(SendRecordStatus.FAILED, "未找到「相册」入口按钮")
        WeChatNodeFinder.clickNodeOrAncestor(this, albumBtn)
        delay(stepDelay + 600L)

        // 3. Select the top N images (exported to the very front of gallery)
        updateStep("勾选最新的 $imageCount 张广告图片...")
        val initialTargets = waitForList(timeoutMs = 6500L, minSize = imageCount) {
            WeChatNodeFinder.findGallerySelectionTargets(it, screenWidth, screenHeight)
        }
        if (initialTargets.size < imageCount) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            return GroupSendOutcome(
                SendRecordStatus.FAILED,
                "相册中可勾选图片不足 $imageCount 张（仅识别到 ${initialTargets.size} 个可选图片）"
            )
        }

        for (i in 0 until imageCount) {
            checkInterrupted()
            val liveTargets = WeChatNodeFinder.findGallerySelectionTargets(currentRoot(), screenWidth, screenHeight)
            val target = liveTargets.getOrNull(i) ?: initialTargets[i]
            WeChatNodeFinder.clickGalleryTarget(this, target)
            delay(550L)
        }

        // 4. Optional: toggle "原图"
        if (config.sendOriginalImage) {
            WeChatNodeFinder.findOriginalImageToggle(currentRoot(), screenHeight)?.let { orig ->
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
        val sendBtn = waitForNode(timeoutMs = 4500L) { WeChatNodeFinder.findSendButton(it) }
        if (sendBtn == null) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            return GroupSendOutcome(SendRecordStatus.FAILED, "相册页面未找到「发送」按钮")
        }
        WeChatNodeFinder.clickNodeOrAncestor(this, sendBtn)
        delay(stepDelay + 900L)
        return null
    }

    private suspend fun waitIntervalSeconds(config: SendConfig) {
        val controller = WeQunApp.instance.taskController
        val jitter = if (config.randomJitterSeconds > 0) {
            Random.nextInt(0, config.randomJitterSeconds + 1)
        } else {
            0
        }
        val waitSec = (config.groupIntervalSeconds + jitter).coerceAtLeast(1)
        for (remain in waitSec downTo 1) {
            awaitIfPaused()
            if (controller.stopRequestedFlag.get()) break
            controller.updateProgress {
                copy(statusDetail = "安全间隔等待 ${remain}s 后继续下一群...")
            }
            delay(1000L)
        }
    }

    private enum class WeChatForegroundState {
        READY,
        NODES_SHIELDED,
        TIMEOUT
    }

    private suspend fun waitForWeChatForeground(timeoutMs: Long): WeChatForegroundState {
        val controller = WeQunApp.instance.taskController
        val start = System.currentTimeMillis()
        var promptedManual = false
        var retriedLaunch = false
        var shieldedSinceMs = -1L

        while (System.currentTimeMillis() - start < timeoutMs) {
            checkInterrupted()
            if (WeChatNodeFinder.isWeChatForeground(this)) {
                val root = currentRoot()
                val nodeCount = WeChatNodeFinder.collectAllNodes(root).size
                if (root != null && nodeCount >= 4) {
                    return WeChatForegroundState.READY
                }
                val now = System.currentTimeMillis()
                if (shieldedSinceMs < 0L) {
                    shieldedSinceMs = now
                } else if (now - shieldedSinceMs >= 4500L) {
                    return WeChatForegroundState.NODES_SHIELDED
                }
            } else {
                shieldedSinceMs = -1L
                val elapsed = System.currentTimeMillis() - start
                if (elapsed > 2000L && !retriedLaunch) {
                    retriedLaunch = true
                    controller.launchWeChat()
                } else if (elapsed > 3500L && !promptedManual) {
                    promptedManual = true
                    updateStep("请手动点击打开「微信」，进入微信后将自动继续！")
                }
            }
            delay(400L)
        }
        return if (WeChatNodeFinder.isWeChatForeground(this)) {
            WeChatForegroundState.NODES_SHIELDED
        } else {
            WeChatForegroundState.TIMEOUT
        }
    }

    private suspend fun returnToWeChatHome(stepDelay: Long, screenHeight: Int): Boolean {
        if (waitForWeChatForeground(timeoutMs = 60_000L) != WeChatForegroundState.READY) {
            return false
        }
        // Wait briefly for WeChat UI to settle before considering BACK
        if (waitForCondition(timeoutMs = 2500L) { WeChatNodeFinder.isOnWeChatHome(it, screenHeight) }) {
            return true
        }
        repeat(5) {
            checkInterrupted()
            // CRITICAL: Never press BACK if WeChat is NOT in foreground (prevents backing out to desktop)
            if (!WeChatNodeFinder.isWeChatForeground(this)) {
                if (waitForWeChatForeground(timeoutMs = 30_000L) != WeChatForegroundState.READY) return false
            }
            if (WeChatNodeFinder.isOnWeChatHome(currentRoot(), screenHeight)) {
                return true
            }
            performGlobalAction(GLOBAL_ACTION_BACK)
            delay(stepDelay.coerceAtMost(1000L))
        }
        return WeChatNodeFinder.isOnWeChatHome(currentRoot(), screenHeight)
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

    private suspend fun <T> waitForList(
        timeoutMs: Long,
        minSize: Int,
        pollIntervalMs: Long = 400L,
        finder: (AccessibilityNodeInfo?) -> List<T>
    ): List<T> {
        val deadline = System.currentTimeMillis() + timeoutMs
        var latest: List<T> = emptyList()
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

    private fun currentRoot(): AccessibilityNodeInfo? = WeChatNodeFinder.findWeChatRoot(this)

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
