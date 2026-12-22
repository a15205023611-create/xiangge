package com.wequn.sender.engine

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlin.math.abs

/**
 * Multi-strategy AccessibilityNodeInfo lookup utilities tuned for WeChat 8.0.x / 8.0.81
 * using screen-relative geometry and semantic descriptions instead of brittle obfuscated view IDs.
 */
object WeChatNodeFinder {

    const val WECHAT_PACKAGE = "com.tencent.mm"

    data class VisibleGroupItem(
        val name: String,
        val clickNode: AccessibilityNodeInfo,
        val bounds: Rect
    )

    sealed class GalleryPickTarget {
        data class NodeTarget(val node: AccessibilityNodeInfo, val bounds: Rect) : GalleryPickTarget()
        data class CoordinateTarget(val x: Float, val y: Float, val bounds: Rect) : GalleryPickTarget()
    }

    /**
     * Resolves WeChat's active application window root even when a floating overlay window
     * from our own app is displayed on top.
     */
    fun findWeChatRoot(service: AccessibilityService): AccessibilityNodeInfo? {
        val activeRoot = service.rootInActiveWindow
        if (activeRoot?.packageName?.toString() == WECHAT_PACKAGE) {
            return activeRoot
        }

        val appWindows = runCatching { service.windows }.getOrNull().orEmpty()
        var bestRoot: AccessibilityNodeInfo? = null
        var bestArea = -1L

        for (window in appWindows) {
            if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val root = runCatching { window.root }.getOrNull() ?: continue
            if (root.packageName?.toString() != WECHAT_PACKAGE) continue
            val rect = Rect()
            window.getBoundsInScreen(rect)
            val area = rect.width().toLong() * rect.height().toLong()
            if (area > bestArea) {
                bestArea = area
                bestRoot = root
            }
        }
        return bestRoot ?: activeRoot
    }

    fun screenSize(service: AccessibilityService): Pair<Int, Int> {
        val dm = service.resources.displayMetrics
        return Pair(dm.widthPixels.coerceAtLeast(720), dm.heightPixels.coerceAtLeast(1280))
    }

    fun collectAllNodes(root: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> {
        if (root == null) return emptyList()
        val result = ArrayList<AccessibilityNodeInfo>(160)
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            result.add(node)
            for (i in node.childCount - 1 downTo 0) {
                node.getChild(i)?.let { stack.add(it) }
            }
        }
        return result
    }

    fun isWeChatForeground(service: AccessibilityService): Boolean {
        val activePkg = service.rootInActiveWindow?.packageName?.toString()
        if (activePkg == WECHAT_PACKAGE) return true
        val appWindows = runCatching { service.windows }.getOrNull().orEmpty()
        return appWindows.any { w ->
            w.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                runCatching { w.root?.packageName?.toString() == WECHAT_PACKAGE }.getOrDefault(false)
        }
    }

    fun isOnWeChatHome(root: AccessibilityNodeInfo?, screenHeight: Int): Boolean {
        val nodes = collectAllNodes(root)
        val bottomThreshold = (screenHeight * 0.72f).toInt()
        val bottomTexts = nodes
            .filter { nodeBounds(it).top >= bottomThreshold }
            .flatMap { listOf(nodeText(it), nodeDesc(it)) }
            .filter { it.isNotEmpty() }

        val hasWeChat = bottomTexts.any { it == "微信" || it.startsWith("微信") }
        val hasContacts = bottomTexts.any { it == "通讯录" || it.startsWith("通讯录") }
        val hasDiscoverOrMe = bottomTexts.any { it == "发现" || it == "我" }
        return hasContacts && (hasWeChat || hasDiscoverOrMe)
    }

    fun findContactsTab(root: AccessibilityNodeInfo?, screenHeight: Int): AccessibilityNodeInfo? {
        val nodes = collectAllNodes(root)
        val bottomThreshold = (screenHeight * 0.72f).toInt()
        return nodes.firstOrNull { node ->
            val bounds = nodeBounds(node)
            bounds.top >= bottomThreshold &&
                bounds.width() > 0 && bounds.height() > 0 &&
                (nodeText(node) == "通讯录" || nodeDesc(node) == "通讯录")
        } ?: nodes.firstOrNull { node ->
            val bounds = nodeBounds(node)
            bounds.top >= bottomThreshold &&
                (nodeText(node).contains("通讯录") || nodeDesc(node).contains("通讯录"))
        }
    }

    fun findContactsGroupChatsEntry(
        root: AccessibilityNodeInfo?,
        screenHeight: Int
    ): AccessibilityNodeInfo? {
        val nodes = collectAllNodes(root)
        val minY = (screenHeight * 0.08f).toInt()
        val maxY = (screenHeight * 0.84f).toInt()
        return nodes.firstOrNull { node ->
            if (isEditText(node)) return@firstOrNull false
            val bounds = nodeBounds(node)
            val text = nodeText(node)
            val desc = nodeDesc(node)
            bounds.top in minY..maxY &&
                bounds.width() > 0 && bounds.height() > 0 &&
                (text == "群聊" || desc == "群聊")
        }
    }

    fun isOnSavedGroupChatsPage(
        root: AccessibilityNodeInfo?,
        screenWidth: Int,
        screenHeight: Int
    ): Boolean {
        if (root == null) return false
        if (isOnWeChatHome(root, screenHeight)) return false
        if (isInChatScreen(root, screenWidth, screenHeight)) return false

        val nodes = collectAllNodes(root)
        val topBarMaxY = (screenHeight * 0.16f).toInt()
        val hasGroupChatsHeader = nodes.any { node ->
            val bounds = nodeBounds(node)
            val t = nodeText(node)
            val d = nodeDesc(node)
            bounds.top in 0..topBarMaxY &&
                !isEditText(node) &&
                (t == "群聊" || t.startsWith("群聊(") || t.startsWith("群聊（") ||
                    d == "群聊" || d.startsWith("群聊(") || d.startsWith("群聊（"))
        }
        return hasGroupChatsHeader
    }

    /**
     * Extracts all visible WeChat group rows from the "通讯录 → 群聊" list page,
     * sorted from top to bottom.
     */
    fun extractVisibleGroupItems(
        root: AccessibilityNodeInfo?,
        screenWidth: Int,
        screenHeight: Int
    ): List<VisibleGroupItem> {
        if (root == null) return emptyList()
        val nodes = collectAllNodes(root)

        val bodyTop = (screenHeight * 0.13f).toInt()
        val bodyBottom = (screenHeight * 0.96f).toInt()

        // Find the search bar bottom if present so we strictly stay below it
        val searchBottom = nodes.firstOrNull { node ->
            val b = nodeBounds(node)
            b.top < (screenHeight * 0.25f).toInt() &&
                (nodeText(node) == "搜索" || nodeDesc(node) == "搜索" || isEditText(node))
        }?.let { nodeBounds(it).bottom } ?: bodyTop

        val effectiveTop = maxOf(bodyTop, searchBottom + 4)

        val rawCandidates = nodes.mapNotNull { node ->
            if (isEditText(node)) return@mapNotNull null
            val cls = node.className?.toString().orEmpty()
            if (!cls.endsWith("TextView", ignoreCase = true)) return@mapNotNull null

            val text = nodeText(node)
            if (isIgnoredGroupListLabel(text)) return@mapNotNull null

            val bounds = nodeBounds(node)
            if (bounds.top < effectiveTop || bounds.bottom > bodyBottom) return@mapNotNull null
            if (bounds.width() < 24 || bounds.height() < 18) return@mapNotNull null
            // Group names sit to the right of the group avatar icon
            if (bounds.left < (screenWidth * 0.05f).toInt()) return@mapNotNull null
            // Skip right-side alphabet quick-scroll sidebar letters
            if (bounds.left > (screenWidth * 0.88f).toInt()) return@mapNotNull null

            val clickTarget = findClickableAncestor(node, maxDepth = 4) ?: node
            val rowBounds = nodeBounds(clickTarget)
            // Ignore full-screen container false matches
            if (rowBounds.height() > (screenHeight * 0.35f).toInt()) return@mapNotNull null

            VisibleGroupItem(name = text, clickNode = clickTarget, bounds = bounds)
        }.sortedBy { it.bounds.top }

        // Deduplicate text nodes that belong to the same row (within 32px vertically)
        val merged = mutableListOf<VisibleGroupItem>()
        for (item in rawCandidates) {
            val prev = merged.lastOrNull()
            if (prev != null && abs(prev.bounds.centerY() - item.bounds.centerY()) <= 32) {
                // Keep the longer/more descriptive label in the same row
                if (item.name.length > prev.name.length) {
                    merged[merged.lastIndex] = item
                }
            } else {
                merged.add(item)
            }
        }
        return merged
    }

    fun isGroupListFooterVisible(root: AccessibilityNodeInfo?, screenHeight: Int): Boolean {
        val nodes = collectAllNodes(root)
        return nodes.any { node ->
            val b = nodeBounds(node)
            b.top > (screenHeight * 0.15f).toInt() && GROUP_FOOTER_REGEX.matches(nodeText(node))
        }
    }

    fun findScrollableList(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val nodes = collectAllNodes(root)
        return nodes
            .filter { node ->
                val cls = node.className?.toString().orEmpty()
                node.isScrollable ||
                    cls.endsWith("RecyclerView", ignoreCase = true) ||
                    cls.endsWith("ListView", ignoreCase = true)
            }
            .maxByOrNull { node ->
                val r = nodeBounds(node)
                r.width().toLong() * r.height().toLong()
            }
    }

    fun findSearchButton(root: AccessibilityNodeInfo?, screenHeight: Int): AccessibilityNodeInfo? {
        val nodes = collectAllNodes(root)
        val topMaxY = (screenHeight * 0.22f).toInt()
        return nodes.firstOrNull { node ->
            val desc = nodeDesc(node)
            val text = nodeText(node)
            val bounds = nodeBounds(node)
            (desc == "搜索" || text == "搜索") &&
                !isEditText(node) &&
                bounds.top in 0..topMaxY &&
                bounds.width() > 0 && bounds.height() > 0
        } ?: nodes.firstOrNull { node ->
            val desc = nodeDesc(node)
            desc.contains("搜索") && !isEditText(node) && nodeBounds(node).top in 0..topMaxY
        }
    }

    fun findSearchInput(root: AccessibilityNodeInfo?, screenHeight: Int): AccessibilityNodeInfo? {
        val nodes = collectAllNodes(root)
        val topMaxY = (screenHeight * 0.28f).toInt()
        return nodes
            .filter { isEditText(it) && nodeBounds(it).top in 0..topMaxY }
            .minByOrNull { nodeBounds(it).top }
            ?: nodes.firstOrNull { isEditText(it) }
    }

    fun findGroupResultNode(
        root: AccessibilityNodeInfo?,
        groupName: String,
        screenHeight: Int
    ): AccessibilityNodeInfo? {
        val trimmed = groupName.trim()
        if (trimmed.isEmpty()) return null
        val nodes = collectAllNodes(root)
        val minY = (screenHeight * 0.10f).toInt()

        val groupHeaderY = nodes.firstOrNull {
            nodeText(it) == "群聊" && !isEditText(it)
        }?.let { nodeBounds(it).top }

        val candidates = nodes.filter { node ->
            if (isEditText(node)) return@filter false
            val text = nodeText(node)
            if (text.isEmpty()) return@filter false
            val bounds = nodeBounds(node)
            bounds.width() > 0 && bounds.height() > 0 && bounds.top > minY &&
                (text.equals(trimmed, ignoreCase = true) || text.contains(trimmed, ignoreCase = true))
        }

        if (candidates.isEmpty()) return null

        if (groupHeaderY != null) {
            candidates
                .filter { nodeBounds(it).top > groupHeaderY && nodeText(it).equals(trimmed, ignoreCase = true) }
                .minByOrNull { nodeBounds(it).top }
                ?.let { return it }

            candidates
                .filter { nodeBounds(it).top > groupHeaderY }
                .minByOrNull { nodeBounds(it).top }
                ?.let { return it }
        }

        candidates
            .filter { nodeText(it).equals(trimmed, ignoreCase = true) }
            .minByOrNull { nodeBounds(it).top }
            ?.let { return it }

        return candidates.minByOrNull { nodeBounds(it).top }
    }

    fun isInChatScreen(
        root: AccessibilityNodeInfo?,
        screenWidth: Int,
        screenHeight: Int
    ): Boolean {
        if (root == null) return false
        if (isOnWeChatHome(root, screenHeight)) return false

        val nodes = collectAllNodes(root)
        val hasChatInput = findChatInput(root, screenHeight) != null
        val hasMoreButton = findMorePlusButton(root, screenWidth, screenHeight) != null
        val hasSwitchKeyboard = findSwitchToKeyboardButton(root) != null
        val hasVoiceControl = nodes.any { node ->
            val desc = nodeDesc(node)
            val text = nodeText(node)
            (desc.contains("切换到按住说话") || desc.contains("切换到语音") || text == "按住 说话") &&
                nodeBounds(node).bottom > (screenHeight * 0.45f).toInt()
        }
        val hasEmojiBtn = nodes.any { node ->
            val desc = nodeDesc(node)
            desc.contains("表情") && nodeBounds(node).bottom > (screenHeight * 0.45f).toInt()
        }

        return (hasChatInput && (hasMoreButton || hasEmojiBtn || hasVoiceControl)) ||
            (hasMoreButton && (hasSwitchKeyboard || hasVoiceControl || hasEmojiBtn))
    }

    fun findChatInput(root: AccessibilityNodeInfo?, screenHeight: Int): AccessibilityNodeInfo? {
        val nodes = collectAllNodes(root)
        val minBottom = (screenHeight * 0.40f).toInt()
        return nodes
            .filter { isEditText(it) && nodeBounds(it).bottom > minBottom }
            .maxByOrNull { nodeBounds(it).bottom }
    }

    fun findSwitchToKeyboardButton(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val nodes = collectAllNodes(root)
        return nodes.firstOrNull { node ->
            val desc = nodeDesc(node)
            desc == "切换到键盘" || desc.contains("切换到键盘") || desc.contains("切换到文字")
        }
    }

    fun findMorePlusButton(
        root: AccessibilityNodeInfo?,
        screenWidth: Int,
        screenHeight: Int
    ): AccessibilityNodeInfo? {
        val nodes = collectAllNodes(root)
        val lowerHalf = (screenHeight * 0.45f).toInt()

        // Priority 1: Explicit WeChat semantic contentDescription
        nodes.firstOrNull { node ->
            val desc = nodeDesc(node)
            val b = nodeBounds(node)
            b.bottom > lowerHalf && b.width() > 0 && b.height() > 0 && (
                desc == "更多功能按钮" ||
                    desc.contains("更多功能按钮") ||
                    desc == "更多功能" ||
                    desc == "附加功能"
                )
        }?.let { return it }

        // Priority 2: Bottom-right clickable ImageButton/ImageView aligned with chat input bar
        val anchor = findChatInput(root, screenHeight)
            ?: nodes.firstOrNull { nodeDesc(it).contains("表情") && nodeBounds(it).bottom > lowerHalf }
            ?: nodes.firstOrNull { nodeText(it) == "按住 说话" && nodeBounds(it).bottom > lowerHalf }

        if (anchor != null) {
            val anchorBounds = nodeBounds(anchor)
            val rightThreshold = (screenWidth * 0.78f).toInt()
            return nodes
                .filter { node ->
                    val b = nodeBounds(node)
                    val cls = node.className?.toString().orEmpty()
                    val isIconButton = cls.endsWith("ImageButton", true) ||
                        cls.endsWith("ImageView", true) ||
                        cls.endsWith("Button", true)
                    isIconButton &&
                        (node.isClickable || node.parent?.isClickable == true) &&
                        b.left >= rightThreshold &&
                        abs(b.centerY() - anchorBounds.centerY()) <= 90 &&
                        b.width() in 24..260 &&
                        nodeText(node) != "发送"
                }
                .maxByOrNull { nodeBounds(it).right }
        }

        return null
    }

    fun findAlbumButton(root: AccessibilityNodeInfo?, screenHeight: Int): AccessibilityNodeInfo? {
        val nodes = collectAllNodes(root)
        val minTop = (screenHeight * 0.42f).toInt()
        return nodes.firstOrNull { node ->
            val text = nodeText(node)
            val desc = nodeDesc(node)
            val b = nodeBounds(node)
            b.top >= minTop && b.width() > 0 && b.height() > 0 &&
                (text == "相册" || desc == "相册")
        } ?: nodes.firstOrNull { node ->
            val text = nodeText(node)
            val desc = nodeDesc(node)
            val b = nodeBounds(node)
            b.top >= minTop && (text.contains("相册") || desc.contains("相册"))
        }
    }

    /**
     * Multi-tier photo selection finder for WeChat 8.0.x / 8.0.81 album picker.
     * Automatically excludes the top bar, bottom bar ("原图"/"发送"), and the "拍摄" camera tile.
     */
    fun findGallerySelectionTargets(
        root: AccessibilityNodeInfo?,
        screenWidth: Int,
        screenHeight: Int
    ): List<GalleryPickTarget> {
        if (root == null) return emptyList()
        val nodes = collectAllNodes(root)

        val topLimit = (screenHeight * 0.09f).toInt()
        val bottomLimit = (screenHeight * 0.89f).toInt()

        // Tier 1 & 2: Explicit CheckBoxes or accessibility selection badges inside gallery grid
        val explicitNodes = nodes.filter { node ->
            val cls = node.className?.toString().orEmpty()
            val text = nodeText(node)
            val desc = nodeDesc(node)
            val bounds = nodeBounds(node)

            if (bounds.width() < 20 || bounds.height() < 20) return@filter false
            if (bounds.top < topLimit || bounds.bottom > bottomLimit) return@filter false
            if (text.contains("原图") || desc.contains("原图") ||
                text.contains("发送") || desc.contains("发送") ||
                text.contains("预览") || desc.contains("预览") ||
                text.contains("拍摄") || desc.contains("拍摄")
            ) return@filter false

            val isCheckBox = cls.endsWith("CheckBox", ignoreCase = true)
            val isBadge = desc.contains("未选中") || desc.contains("复选框") ||
                desc.contains("选择图片") || desc.contains("选中")

            (isCheckBox || isBadge) && (node.isClickable || node.parent?.isClickable == true)
        }

        if (explicitNodes.isNotEmpty()) {
            return sortNodesByReadingOrder(explicitNodes).map { node ->
                GalleryPickTarget.NodeTarget(node, nodeBounds(node))
            }
        }

        // Tier 3: Grid tile fallback for newer WeChat 8.0.81 custom views where checkbox is a plain View
        val gridContainer = nodes.firstOrNull { node ->
            val cls = node.className?.toString().orEmpty()
            val b = nodeBounds(node)
            (cls.endsWith("RecyclerView", true) || cls.endsWith("GridView", true)) &&
                b.height() > (screenHeight * 0.45f).toInt()
        }

        if (gridContainer != null) {
            val minTileW = (screenWidth * 0.18f).toInt()
            val maxTileW = (screenWidth * 0.40f).toInt()
            val tileTargets = mutableListOf<GalleryPickTarget>()

            for (i in 0 until gridContainer.childCount) {
                val tile = gridContainer.getChild(i) ?: continue
                val b = nodeBounds(tile)
                if (b.top < topLimit || b.bottom > bottomLimit) continue
                if (b.width() !in minTileW..maxTileW) continue
                val ratio = b.height().toFloat() / b.width().coerceAtLeast(1).toFloat()
                if (ratio !in 0.7f..1.4f) continue

                // Skip camera capture tile ("拍摄"/"相机"/"拍照")
                val tileNodes = collectAllNodes(tile)
                val isCameraTile = tileNodes.any { child ->
                    val t = nodeText(child)
                    val d = nodeDesc(child)
                    t.contains("拍摄") || t.contains("相机") || t.contains("拍照") ||
                        d.contains("拍摄") || d.contains("相机") || d.contains("拍照")
                }
                if (isCameraTile) continue

                // Look for a small clickable badge in the top-right quadrant of the photo tile
                val cornerNode = tileNodes.firstOrNull { child ->
                    if (child == tile) return@firstOrNull false
                    val cb = nodeBounds(child)
                    val isSmall = cb.width() in 20..(b.width() * 2 / 3) && cb.height() in 20..(b.height() * 2 / 3)
                    val isTopRight = cb.centerX() >= b.centerX() && cb.centerY() <= b.centerY()
                    isSmall && isTopRight && child.isClickable
                }

                if (cornerNode != null) {
                    tileTargets.add(GalleryPickTarget.NodeTarget(cornerNode, nodeBounds(cornerNode)))
                } else {
                    // Fallback coordinate: top-right selection circle of the photo tile
                    val tapX = b.right - b.width() * 0.16f
                    val tapY = b.top + b.height() * 0.16f
                    tileTargets.add(GalleryPickTarget.CoordinateTarget(tapX, tapY, b))
                }
            }

            if (tileTargets.isNotEmpty()) {
                return tileTargets.sortedWith { a, b ->
                    val ra = when (a) {
                        is GalleryPickTarget.NodeTarget -> a.bounds
                        is GalleryPickTarget.CoordinateTarget -> a.bounds
                    }
                    val rb = when (b) {
                        is GalleryPickTarget.NodeTarget -> b.bounds
                        is GalleryPickTarget.CoordinateTarget -> b.bounds
                    }
                    compareReadingOrder(ra.top, ra.left, rb.top, rb.left)
                }
            }
        }

        return emptyList()
    }

    fun findOriginalImageToggle(root: AccessibilityNodeInfo?, screenHeight: Int): AccessibilityNodeInfo? {
        val nodes = collectAllNodes(root)
        val minTop = (screenHeight * 0.75f).toInt()
        return nodes.firstOrNull { node ->
            val text = nodeText(node)
            val desc = nodeDesc(node)
            val b = nodeBounds(node)
            b.top >= minTop && (text == "原图" || desc.contains("原图"))
        }
    }

    fun findSendButton(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val nodes = collectAllNodes(root)
        return nodes.firstOrNull { node ->
            val text = nodeText(node)
            val desc = nodeDesc(node)
            val matches = text == "发送" ||
                text.startsWith("发送(") ||
                text.startsWith("发送（") ||
                desc == "发送" ||
                desc.startsWith("发送(") ||
                desc.startsWith("发送（")
            matches && node.isEnabled && nodeBounds(node).width() > 0 && nodeBounds(node).height() > 0
        }
    }

    fun clickNodeOrAncestor(
        service: AccessibilityService,
        node: AccessibilityNodeInfo?
    ): Boolean {
        if (node == null) return false
        var current: AccessibilityNodeInfo? = node
        repeat(5) {
            val target = current ?: return@repeat
            if (target.isClickable && target.isEnabled) {
                if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
            }
            current = target.parent
        }
        val bounds = nodeBounds(node)
        if (bounds.width() > 0 && bounds.height() > 0) {
            return tapAt(service, bounds.exactCenterX(), bounds.exactCenterY())
        }
        return false
    }

    fun clickGalleryTarget(service: AccessibilityService, target: GalleryPickTarget): Boolean {
        return when (target) {
            is GalleryPickTarget.NodeTarget -> clickNodeOrAncestor(service, target.node)
            is GalleryPickTarget.CoordinateTarget -> tapAt(service, target.x, target.y)
        }
    }

    fun inputText(
        context: Context,
        node: AccessibilityNodeInfo,
        text: String
    ): Boolean {
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return true
        }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return false
        clipboard.setPrimaryClip(ClipData.newPlainText("wequn_msg", text))
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    fun tapAt(service: AccessibilityService, x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 70L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return service.dispatchGesture(gesture, null, null)
    }

    fun swipeListDown(service: AccessibilityService, screenWidth: Int, screenHeight: Int): Boolean {
        val x = screenWidth * 0.5f
        val startY = screenHeight * 0.76f
        val endY = screenHeight * 0.26f
        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 420L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return service.dispatchGesture(gesture, null, null)
    }

    fun swipeListToTop(service: AccessibilityService, screenWidth: Int, screenHeight: Int): Boolean {
        val x = screenWidth * 0.5f
        val startY = screenHeight * 0.26f
        val endY = screenHeight * 0.80f
        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 350L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return service.dispatchGesture(gesture, null, null)
    }

    /**
     * Generates a compact diagnostic snapshot of visible UI elements on the current WeChat screen.
     */
    fun dumpDebugSummary(root: AccessibilityNodeInfo?, screenWidth: Int, screenHeight: Int): String {
        if (root == null) return "未读取到任何微信窗口节点（请确认微信在前台且无障碍服务已开启）"
        val pkg = root.packageName?.toString().orEmpty()
        val nodes = collectAllNodes(root)
        val interesting = nodes.mapNotNull { node ->
            val t = nodeText(node)
            val d = nodeDesc(node)
            val cls = node.className?.toString()?.substringAfterLast('.').orEmpty()
            val b = nodeBounds(node)
            if (b.width() <= 0 || b.height() <= 0) return@mapNotNull null
            if (t.isEmpty() && d.isEmpty() && !cls.contains("EditText") && !cls.contains("CheckBox")) {
                return@mapNotNull null
            }
            "$cls[t='${t.take(18)}', d='${d.take(18)}', click=${node.isClickable}, (${b.left},${b.top}-${b.right},${b.bottom})]"
        }.take(45)

        val stateSummary = buildString {
            appendLine("pkg=$pkg, screen=${screenWidth}x${screenHeight}, totalNodes=${nodes.size}")
            appendLine("home=${isOnWeChatHome(root, screenHeight)}, groupList=${isOnSavedGroupChatsPage(root, screenWidth, screenHeight)}, inChat=${isInChatScreen(root, screenWidth, screenHeight)}")
            appendLine("chatInput=${findChatInput(root, screenHeight) != null}, morePlus=${findMorePlusButton(root, screenWidth, screenHeight) != null}, album=${findAlbumButton(root, screenHeight) != null}, send=${findSendButton(root) != null}")
            appendLine("visibleGroups=${extractVisibleGroupItems(root, screenWidth, screenHeight).map { it.name }}")
            appendLine("--- nodes ---")
            interesting.forEach { appendLine(it) }
        }
        return stateSummary
    }

    fun sortNodesByReadingOrder(nodes: List<AccessibilityNodeInfo>): List<AccessibilityNodeInfo> {
        return nodes.sortedWith { a, b ->
            val ra = nodeBounds(a)
            val rb = nodeBounds(b)
            compareReadingOrder(ra.top, ra.left, rb.top, rb.left)
        }
    }

    fun compareReadingOrder(topA: Int, leftA: Int, topB: Int, leftB: Int, rowTolerancePx: Int = 40): Int {
        val rowDiff = topA - topB
        return if (abs(rowDiff) <= rowTolerancePx) {
            leftA.compareTo(leftB)
        } else {
            rowDiff
        }
    }

    fun isIgnoredGroupListLabel(raw: String): Boolean {
        val text = raw.trim()
        if (text.isEmpty()) return true
        if (text in IGNORED_GROUP_LIST_LABELS) return true
        if (GROUP_HEADER_COUNT_REGEX.matches(text)) return true
        if (GROUP_FOOTER_REGEX.matches(text)) return true
        if (SINGLE_INDEX_REGEX.matches(text)) return true
        if (MEMBER_COUNT_ONLY_REGEX.matches(text)) return true
        return false
    }

    private fun findClickableAncestor(node: AccessibilityNodeInfo, maxDepth: Int): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        repeat(maxDepth) {
            val target = current ?: return null
            if (target.isClickable && target.isEnabled) return target
            current = target.parent
        }
        return null
    }

    private fun isEditText(node: AccessibilityNodeInfo): Boolean {
        val cls = node.className?.toString().orEmpty()
        return cls.endsWith("EditText", ignoreCase = true) || node.isEditable
    }

    private fun nodeText(node: AccessibilityNodeInfo): String =
        node.text?.toString()?.trim().orEmpty()

    private fun nodeDesc(node: AccessibilityNodeInfo): String =
        node.contentDescription?.toString()?.trim().orEmpty()

    private fun nodeBounds(node: AccessibilityNodeInfo): Rect {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        return rect
    }

    private val GROUP_HEADER_COUNT_REGEX = Regex("^群聊[（(]\\d+[）)]$")
    private val GROUP_FOOTER_REGEX = Regex("^(共\\s*)?\\d+\\s*个群聊$")
    private val SINGLE_INDEX_REGEX = Regex("^[A-Za-z#↑☆*]$")
    private val MEMBER_COUNT_ONLY_REGEX = Regex("^[（(]\\d+[）)]$")

    private val IGNORED_GROUP_LIST_LABELS = setOf(
        "群聊",
        "搜索",
        "返回",
        "更多",
        "发起群聊",
        "保存到通讯录的群聊",
        "我管理的群聊",
        "我加入的群聊",
        "我创建的群聊",
        "暂无群聊",
        "没有更多了",
        "新的朋友",
        "仅聊天的朋友",
        "标签",
        "公众号",
        "服务号",
        "企业微信联系人",
        "微信",
        "通讯录",
        "发现",
        "我"
    )
}
