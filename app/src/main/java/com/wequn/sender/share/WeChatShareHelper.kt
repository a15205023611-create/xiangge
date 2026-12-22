package com.wequn.sender.share

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.wequn.sender.data.model.AdTemplate
import java.io.File

/**
 * Official, WeChat-8.0.81-compatible sharing helper using Android FileProvider,
 * ACTION_SEND_MULTIPLE / ACTION_SEND, and system clipboard.
 */
object WeChatShareHelper {

    const val WECHAT_PACKAGE = "com.tencent.mm"
    private const val WECHAT_SHARE_IMG_UI = "com.tencent.mm.ui.tools.ShareImgUI"

    fun isWeChatInstalled(context: Context): Boolean {
        return context.packageManager.getLaunchIntentForPackage(WECHAT_PACKAGE) != null
    }

    fun copyTextToClipboard(context: Context, text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return false
        cm.setPrimaryClip(ClipData.newPlainText("wequn_ad_text", trimmed))
        return true
    }

    /**
     * Copies ad text to clipboard (if present) and launches WeChat's native
     * "选择聊天 / 多选群聊" screen with 1 or 2 images attached.
     * If the template only has text (no images), automatically falls back to sharing text.
     */
    fun shareTemplateImagesToWeChat(
        context: Context,
        template: AdTemplate
    ): Result<String> {
        if (!template.hasAnyContent()) {
            return Result.failure(IllegalArgumentException("当前模板内容为空，请先选择图片或填写文案"))
        }
        if (!isWeChatInstalled(context)) {
            return Result.failure(IllegalStateException("未检测到微信客户端，请确认已安装微信"))
        }

        val copiedText = if (template.text.isNotBlank()) {
            copyTextToClipboard(context, template.text)
        } else {
            false
        }

        val existingFiles = template.imagePaths()
            .map { File(it) }
            .filter { it.exists() && it.length() > 0L }

        if (existingFiles.isEmpty()) {
            return shareTextToWeChat(context, template.text)
        }

        val authority = "${context.packageName}.fileprovider"
        val uris = ArrayList<Uri>(existingFiles.size)
        for (file in existingFiles) {
            val uri = runCatching {
                FileProvider.getUriForFile(context, authority, file)
            }.getOrNull() ?: return Result.failure(IllegalStateException("读取广告图片失败，请重新在模板中选图"))
            uris.add(uri)
            runCatching {
                context.grantUriPermission(
                    WECHAT_PACKAGE,
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }

        val shareIntent = if (uris.size > 1) {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "image/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
        } else {
            Intent(Intent.ACTION_SEND).apply {
                type = "image/*"
                putExtra(Intent.EXTRA_STREAM, uris.first())
            }
        }.apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            // Attach ClipData so FLAG_GRANT_READ_URI_PERMISSION propagates reliably on Android 11-15
            val clip = ClipData.newUri(context.contentResolver, "wequn_images", uris.first())
            for (i in 1 until uris.size) {
                clip.addItem(ClipData.Item(uris[i]))
            }
            clipData = clip
        }

        return launchWeChatShareIntent(context, shareIntent).map {
            val copyTip = if (copiedText) "，文案已复制（在「给朋友留言」粘贴即可）" else ""
            "已唤起微信转发 ${uris.size} 张图片$copyTip"
        }
    }

    /**
     * Shares only the text content directly to WeChat's native "选择聊天 / 多选群聊" screen.
     */
    fun shareTextToWeChat(
        context: Context,
        text: String
    ): Result<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("当前模板未填写广告文案"))
        }
        if (!isWeChatInstalled(context)) {
            return Result.failure(IllegalStateException("未检测到微信客户端，请确认已安装微信"))
        }

        copyTextToClipboard(context, trimmed)

        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, trimmed)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        return launchWeChatShareIntent(context, intent).map {
            "已唤起微信转发广告文案"
        }
    }

    private fun launchWeChatShareIntent(context: Context, baseIntent: Intent): Result<Unit> {
        val pm = context.packageManager

        // Priority 1: Direct jump to WeChat's "发送给朋友 / 群聊" activity (skips system chooser sheet)
        val directIntent = Intent(baseIntent).apply {
            component = ComponentName(WECHAT_PACKAGE, WECHAT_SHARE_IMG_UI)
        }
        if (pm.resolveActivity(directIntent, 0) != null) {
            val ok = runCatching {
                context.startActivity(directIntent)
                true
            }.getOrDefault(false)
            if (ok) return Result.success(Unit)
        }

        // Priority 2: Package-scoped intent for WeChat
        val pkgIntent = Intent(baseIntent).apply {
            component = null
            setPackage(WECHAT_PACKAGE)
        }
        if (pm.resolveActivity(pkgIntent, 0) != null) {
            val ok = runCatching {
                context.startActivity(pkgIntent)
                true
            }.getOrDefault(false)
            if (ok) return Result.success(Unit)
        }

        // Priority 3: Standard Android chooser fallback
        val chooser = Intent.createChooser(baseIntent, "转发到微信群").apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        return runCatching {
            context.startActivity(chooser)
            Unit
        }
    }
}
