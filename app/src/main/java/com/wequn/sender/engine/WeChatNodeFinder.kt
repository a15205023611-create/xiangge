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

/**
 * Multi-strategy AccessibilityNodeInfo lookup utilities designed to stay resilient
 * across WeChat 8.0.x UI updates without relying on brittle obfuscated view IDs.
 */
object WeChatNodeFinder {

    fun collectAllNodes(root: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> {
        if (root == null) return emptyList()
        val result = ArrayList<AccessibilityNodeInfo>(128)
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

    fun isOnWeChatHome(root: AccessibilityNodeInfo?): Boolean {
        val nodes = collectAllNodes(root)
        val hasWeChatTab = nodes.any { nodeText(it) == "微信" }
        val hasContactsTab = nodes.any { nodeText(it) == "通讯录" }
        val hasDiscoverOrMe = nodes.any { nodeText(it) == "发现" || nodeText(it) == "我" }
        return hasWeChatTab && (hasContactsTab || hasDiscoverOrMe)
    }

    fun findSearchButton(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val nodes = collectAllNodes(root)
        // Prefer top toolbar search icon button with exact description "搜索"
        return nodes.firstOrNull { node ->
            val desc = nodeDesc(node)
            val text = nodeText(node)
            val bounds = nodeBounds(node)
            (desc == "搜索" || text == "搜索") &&
                !isEditText(node) &&
                bounds.top in 0..420 &&
                bounds.width() > 0 && bounds.height() > 0
        } ?: nodes.firstOrNull { node ->
            val desc = nodeDesc(node)
            desc.contains("搜索") && !isEditText(node) && nodeBounds(node).top in 0..420
        }
    }

    fun findSearchInput(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val nodes = collectAllNodes(root)
        return nodes
            .filter { isEditText(it) && nodeBounds(it).top in 0..450 }
            .minByOrNull { nodeBounds(it).top }
            ?: nodes.firstOrNull { isEditText(it) }
    }

    fun findGroupResultNode(
        root: AccessibilityNodeInfo?,
        groupName: String
    ): AccessibilityNodeInfo? {
        val trimmed = groupName.trim()
        if (trimmed.isEmpty()) return null
        val nodes = collectAllNodes(root)

        // Locate "群聊" section header Y coordinate if present so we prioritize actual group chats
        val groupHeaderY = nodes.firstOrNull {
            nodeText(it) == "群聊" && !isEditText(it)
        }?.let { nodeBounds(it).top }

        val candidates = nodes.filter { node ->
            if (isEditText(node)) return@filter false
            val text = nodeText(node)
            if (text.isEmpty()) return@filter false
            val bounds = nodeBounds(node)
            bounds.width() > 0 && bounds.height() > 0 && bounds.top > 150 &&
                (text.equals(trimmed, ignoreCase = true) || text.contains(trimmed, ignoreCase = true))
        }

        if (candidates.isEmpty()) return null

        // Priority 1: Exact match below the "群聊" header
        if (groupHeaderY != null) {
            candidates
                .filter { nodeBounds(it).top > groupHeaderY && nodeText(it).equals(trimmed, ignoreCase = true) }
                .minByOrNull { nodeBounds(it).top }
                ?.let { return it }

            // Priority 2: Contains match below the "群聊" header
            candidates
                .filter { nodeBounds(it).top > groupHeaderY }
                .minByOrNull { nodeBounds(it).top }
                ?.let { return it }
        }

        // Priority 3: Exact match anywhere in search results
        candidates
            .filter { nodeText(it).equals(trimmed, ignoreCase = true) }
            .minByOrNull { nodeBounds(it).top }
            ?.let { return it }

        // Priority 4: First partial match
        return candidates.minByOrNull { nodeBounds(it).top }
    }

    fun isInChatScreen(root: AccessibilityNodeInfo?): Boolean {
        val nodes = collectAllNodes(root)
        val hasMoreButton = findMorePlusButton(root) != null
        val hasChatInput = findChatInput(root) != null
        val hasSwitchKeyboard = findSwitchToKeyboardButton(root) != null
        val hasVoiceButton = nodes.any {
            nodeDesc(it).contains("切换到按住说话") || nodeText(it) == "按住 说话"
        }
        return hasMoreButton && (hasChatInput || hasSwitchKeyboard || hasVoiceButton)
    }

    fun findChatInput(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val nodes = collectAllNodes(root)
        // Chat input EditText sits in the lower half of the screen
        return nodes
            .filter { isEditText(it) && nodeBounds(it).bottom > 500 }
            .maxByOrNull { nodeBounds(it).bottom }
    }

    fun findSwitchToKeyboardButton(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val nodes = collectAllNodes(root)
        return nodes.firstOrNull { node ->
            val desc = nodeDesc(node)
            desc == "切换到键盘" || desc.contains("切换到键盘")
        }
    }

    fun findMorePlusButton(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val nodes = collectAllNodes(root)
        return nodes.firstOrNull { node ->
            val desc = nodeDesc(node)
            desc == "更多功能按钮" ||
                desc.contains("更多功能按钮") ||
                desc == "更多功能按钮，已折叠" ||
                desc == "更多功能按钮，已展开"
        }
    }

    fun findAlbumButton(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val nodes = collectAllNodes(root)
        return nodes.firstOrNull { node ->
            val text = nodeText(node)
            val desc = nodeDesc(node)
            (text == "相册" || desc == "相册") && nodeBounds(node).bottom > 500
        }
    }

    /**
     * Finds the image selection checkboxes in WeChat's photo gallery grid,
     * sorted in visual reading order (top-to-bottom, left-to-right), so index 0 and 1
     * correspond to the 2 most recently exported images.
     */
    fun findGallerySelectionCheckboxes(root: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> {
        val nodes = collectAllNodes(root)

        val candidates = nodes.filter { node ->
            val cls = node.className?.toString().orEmpty()
            val text = nodeText(node)
            val desc = nodeDesc(node)
            val bounds = nodeBounds(node)

            // Skip top bar, bottom bar ("原图", "预览", "发送"), and tiny/invisible nodes
            if (bounds.width() < 20 || bounds.height() < 20) return@filter false
            if (bounds.top < 140) return@filter false
            if (text.contains("原图") || desc.contains("原图") || text.contains("发送")) return@filter false

            val isCheckBox = cls.endsWith("CheckBox", ignoreCase = true)
            val isSelectableBadge = (desc.contains("未选中") || desc.contains("复选框")) &&
                !desc.contains("原图")

            (isCheckBox || isSelectableBadge) && (node.isClickable || node.parent?.isClickable == true)
        }

        return sortNodesByReadingOrder(candidates)
    }

    fun findOriginalImageToggle(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val nodes = collectAllNodes(root)
        return nodes.firstOrNull { node ->
            val text = nodeText(node)
            val desc = nodeDesc(node)
            (text == "原图" || desc.contains("原图")) && nodeBounds(node).bottom > 700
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
                desc.startsWith("发送(")
            matches && nodeBounds(node).width() > 0 && nodeBounds(node).height() > 0
        }
    }

    fun findChatTitle(root: AccessibilityNodeInfo?): String? {
        val nodes = collectAllNodes(root)
        return nodes
            .filter { node ->
                val text = nodeText(node)
                val bounds = nodeBounds(node)
                text.isNotEmpty() &&
                    !isEditText(node) &&
                    bounds.top in 40..280 &&
                    bounds.left > 80 &&
                    text != "返回" &&
                    text != "聊天信息"
            }
            .minByOrNull { nodeBounds(it).top }
            ?.let { nodeText(it) }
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
        // Fallback: dispatch a short tap gesture at the center of the node bounds
        val bounds = nodeBounds(node)
        if (bounds.width() > 0 && bounds.height() > 0) {
            return tapAt(service, bounds.exactCenterX(), bounds.exactCenterY())
        }
        return false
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
        // Fallback: copy to clipboard and paste
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return false
        clipboard.setPrimaryClip(ClipData.newPlainText("wequn_msg", text))
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    fun tapAt(service: AccessibilityService, x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return service.dispatchGesture(gesture, null, null)
    }

    /**
     * Sorts UI nodes into top-to-bottom rows (with 40px row tolerance) and left-to-right within each row.
     */
    fun sortNodesByReadingOrder(nodes: List<AccessibilityNodeInfo>): List<AccessibilityNodeInfo> {
        return nodes.sortedWith { a, b ->
            val ra = nodeBounds(a)
            val rb = nodeBounds(b)
            compareReadingOrder(ra.top, ra.left, rb.top, rb.left)
        }
    }

    fun compareReadingOrder(topA: Int, leftA: Int, topB: Int, leftB: Int, rowTolerancePx: Int = 40): Int {
        val rowDiff = topA - topB
        return if (kotlin.math.abs(rowDiff) <= rowTolerancePx) {
            leftA.compareTo(leftB)
        } else {
            rowDiff
        }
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
}
