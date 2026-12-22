package com.wequn.sender.ui.screens

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.wequn.sender.data.model.AppPersistedState
import com.wequn.sender.data.model.SendLogEntry
import com.wequn.sender.data.model.SendOrder
import com.wequn.sender.data.model.SendRecordStatus
import com.wequn.sender.data.model.TargetSourceMode
import com.wequn.sender.engine.TaskPhase
import com.wequn.sender.engine.TaskRunState
import com.wequn.sender.ui.MainViewModel
import com.wequn.sender.ui.PermissionStatus
import com.wequn.sender.ui.components.WeChatPreviewCard
import com.wequn.sender.ui.theme.DangerRed
import com.wequn.sender.ui.theme.TextSecondary
import com.wequn.sender.ui.theme.WarnAmber
import com.wequn.sender.ui.theme.WeChatGreen
import com.wequn.sender.ui.theme.WeChatGreenSoft
import com.wequn.sender.util.PermissionHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SendScreen(
    state: AppPersistedState,
    runState: TaskRunState,
    permissions: PermissionStatus,
    viewModel: MainViewModel
) {
    val context = LocalContext.current
    val selectedTemplate = state.templates.firstOrNull { it.id == state.selectedTemplateId }
        ?: state.templates.firstOrNull()
    val isAllSavedGroupsMode = state.config.targetMode == TargetSourceMode.ALL_SAVED_GROUPS
    val enabledGroupsCount = state.groups.count { it.enabled }
    val latestDiagnostic by viewModel.latestDiagnostic.collectAsState()
    val isPreparingMedia by viewModel.isPreparingMedia.collectAsState()
    var showDiagnosticDialog by remember { mutableStateOf(false) }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshPermissions()
    }

    val legacyStorageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshPermissions()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Live Execution Banner (when active or recently finished)
        if (runState.phase != TaskPhase.IDLE) {
            item {
                TaskProgressCard(
                    runState = runState,
                    onTogglePause = { viewModel.togglePause() },
                    onStop = { viewModel.stopSending() }
                )
            }
        }

        // 2. Permissions Checklist
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "运行环境检查",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { viewModel.refreshPermissions() }) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("刷新")
                        }
                    }

                    PermissionRow(
                        title = "微信客户端",
                        granted = permissions.weChatInstalled,
                        grantedText = "已安装",
                        missingText = "未检测到微信"
                    )

                    PermissionRow(
                        title = "无障碍群发服务（必选）",
                        granted = permissions.accessibilityEnabled,
                        grantedText = "已开启",
                        missingText = "未开启",
                        actionLabel = "去开启",
                        onAction = { PermissionHelper.openAccessibilitySettings(context) }
                    )

                    PermissionRow(
                        title = "悬浮窗暂停/停止条（推荐）",
                        granted = permissions.overlayGranted,
                        grantedText = "已授权",
                        missingText = "未授权",
                        actionLabel = "去授权",
                        onAction = { PermissionHelper.openOverlaySettings(context) }
                    )

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        PermissionRow(
                            title = "通知栏进度提示",
                            granted = permissions.notificationGranted,
                            grantedText = "已允许",
                            missingText = "未允许",
                            actionLabel = "授权",
                            onAction = {
                                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        )
                    }

                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                        PermissionRow(
                            title = "相册写入权限（导出广告图）",
                            granted = permissions.legacyStorageGranted,
                            grantedText = "已授权",
                            missingText = "未授权",
                            actionLabel = "授权",
                            onAction = {
                                legacyStorageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                            }
                        )
                    }
                }
            }
        }

        // 3. Current Template Summary & Preview
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "本次群发任务概览",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("当前模板", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                        Text(
                            text = selectedTemplate?.name ?: "未选择",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("内容构成", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                        val imgCount = selectedTemplate?.imagePaths()?.size ?: 0
                        val hasText = selectedTemplate?.text?.isNotBlank() == true
                        Text(
                            text = "${imgCount} 张图片 + ${if (hasText) "文字文案" else "无文字"}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("目标微信群", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                        if (isAllSavedGroupsMode) {
                            val capText = if (state.config.maxGroupsPerRun > 0) "，上限 ${state.config.maxGroupsPerRun} 群" else ""
                            val exText = if (state.config.excludedGroupNames.isNotEmpty()) "，排除 ${state.config.excludedGroupNames.size} 个" else ""
                            Text(
                                text = "通讯录→群聊 全部微信群$capText$exText",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = WeChatGreen
                            )
                        } else {
                            Text(
                                text = "已勾选 $enabledGroupsCount 个指定群",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (enabledGroupsCount > 0) WeChatGreen else DangerRed
                            )
                        }
                    }

                    if (selectedTemplate != null) {
                        WeChatPreviewCard(
                            template = selectedTemplate,
                            sendOrder = state.config.sendOrder,
                            replaceGroupPlaceholder = state.config.replaceGroupPlaceholder,
                            sampleGroupName = state.groups.firstOrNull { it.enabled }?.name ?: "示例微信群"
                        )
                    }
                }
            }
        }

        // 4. Send Settings Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "发送策略与防风控配置",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )

                    Text("发送顺序", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SendOrder.entries.forEach { order ->
                            FilterChip(
                                selected = state.config.sendOrder == order,
                                onClick = { viewModel.updateConfig { copy(sendOrder = order) } },
                                label = { Text(order.displayName) }
                            )
                        }
                    }

                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("群间隔时间", style = MaterialTheme.typography.bodySmall)
                            Text(
                                "${state.config.groupIntervalSeconds} 秒 (+0~${state.config.randomJitterSeconds}s 随机)",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = WeChatGreen
                            )
                        }
                        Slider(
                            value = state.config.groupIntervalSeconds.toFloat(),
                            onValueChange = { v ->
                                viewModel.updateConfig { copy(groupIntervalSeconds = v.roundToInt()) }
                            },
                            valueRange = 3f..60f
                        )
                    }

                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("单步操作延迟（老旧手机可调大）", style = MaterialTheme.typography.bodySmall)
                            Text(
                                "${state.config.stepDelayMs} ms",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Slider(
                            value = state.config.stepDelayMs.toFloat(),
                            onValueChange = { v ->
                                val rounded = ((v / 100f).roundToInt() * 100L).coerceIn(600L, 2500L)
                                viewModel.updateConfig { copy(stepDelayMs = rounded) }
                            },
                            valueRange = 600f..2500f
                        )
                    }

                    SettingSwitchRow(
                        title = "自动替换文案中的 {群名}",
                        subtitle = "按当前群名称自动个性化文案",
                        checked = state.config.replaceGroupPlaceholder,
                        onCheckedChange = { checked ->
                            viewModel.updateConfig { copy(replaceGroupPlaceholder = checked) }
                        }
                    )

                    SettingSwitchRow(
                        title = "勾选微信「原图」发送",
                        subtitle = "清晰度更高，但发送耗时略增加",
                        checked = state.config.sendOriginalImage,
                        onCheckedChange = { checked ->
                            viewModel.updateConfig { copy(sendOriginalImage = checked) }
                        }
                    )

                    SettingSwitchRow(
                        title = "演练模式（推荐首次测试开启）",
                        subtitle = "仅自动搜索进群并填入文案/勾选图片，不点最终发送",
                        checked = state.config.dryRunPreview,
                        onCheckedChange = { checked ->
                            viewModel.updateConfig { copy(dryRunPreview = checked) }
                        }
                    )
                }
            }
        }

        // 5. Primary Start / Stop CTA
        item {
            if (!runState.isActive) {
                Button(
                    onClick = { viewModel.startSending(context.findActivity()) },
                    enabled = !isPreparingMedia,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = when {
                            isPreparingMedia ->
                                "正在同步广告图片，马上打开微信..."
                            isAllSavedGroupsMode && state.config.dryRunPreview ->
                                "开始演练「通讯录→群聊」全部微信群"
                            isAllSavedGroupsMode ->
                                "一键群发「通讯录→群聊」全部微信群"
                            state.config.dryRunPreview ->
                                "开始演练测试（$enabledGroupsCount 个群）"
                            else ->
                                "一键开始微信群发（$enabledGroupsCount 个群）"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { viewModel.togglePause() },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Icon(
                            if (runState.phase == TaskPhase.PAUSED) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = null
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (runState.phase == TaskPhase.PAUSED) "继续" else "暂停")
                    }
                    Button(
                        onClick = { viewModel.stopSending() },
                        colors = ButtonDefaults.buttonColors(containerColor = DangerRed),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("紧急停止")
                    }
                }
            }
        }

        // 6. Risk Notice
        item {
            Surface(
                color = Color(0xFFFFFBEB),
                border = BorderStroke(1.dp, Color(0xFFFDE68A)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = WarnAmber,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "风险提示：个人微信对高频群发存在风控限制，建议先开启「演练模式」验证手机适配效果，正式发送时保持 8~15 秒以上间隔并控制单次群数量，避免触发微信限制。",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF92400E)
                    )
                }
            }
        }

        // 7. Send Logs Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "最近发送记录（${state.logs.size}）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                if (!latestDiagnostic.isNullOrBlank()) {
                    TextButton(onClick = { showDiagnosticDialog = true }) {
                        Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(2.dp))
                        Text("诊断日志")
                    }
                }
                if (!isAllSavedGroupsMode && state.logs.any { it.status == SendRecordStatus.FAILED }) {
                    TextButton(onClick = { viewModel.selectOnlyFailedGroupsFromLogs() }) {
                        Text("仅勾失败群")
                    }
                }
                if (state.logs.isNotEmpty()) {
                    TextButton(onClick = { viewModel.clearLogs() }) {
                        Text("清空", color = TextSecondary)
                    }
                }
            }
        }

        if (state.logs.isEmpty()) {
            item {
                Text(
                    text = "暂无发送记录",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
        } else {
            items(state.logs.take(30), key = { it.id }) { log ->
                LogEntryRow(entry = log)
            }
        }
    }

    if (showDiagnosticDialog && !latestDiagnostic.isNullOrBlank()) {
        AlertDialog(
            onDismissRequest = { showDiagnosticDialog = false },
            title = { Text("微信页面节点诊断结果") },
            text = {
                Text(
                    text = latestDiagnostic.orEmpty().take(2000),
                    style = MaterialTheme.typography.bodySmall
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("wechat_diag", latestDiagnostic))
                        Toast.makeText(context, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
                        showDiagnosticDialog = false
                    }
                ) {
                    Text("复制全部")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiagnosticDialog = false }) {
                    Text("关闭")
                }
            }
        )
    }
}

@Composable
private fun TaskProgressCard(
    runState: TaskRunState,
    onTogglePause: () -> Unit,
    onStop: () -> Unit
) {
    val progress = if (runState.totalCount > 0) {
        (runState.currentIndex.toFloat() / runState.totalCount.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = WeChatGreenSoft),
        border = BorderStroke(1.dp, WeChatGreen),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${if (runState.isDryRun) "[演练] " else ""}${runState.phase.label} · ${runState.progressLabel()}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF065F46),
                    modifier = Modifier.weight(1f)
                )
                if (runState.isActive) {
                    TextButton(onClick = onTogglePause) {
                        Text(if (runState.phase == TaskPhase.PAUSED) "继续" else "暂停")
                    }
                    TextButton(onClick = onStop) {
                        Text("停止", color = DangerRed)
                    }
                }
            }

            if (runState.totalCount > 0) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth(),
                    color = WeChatGreen
                )
            } else if (runState.isActive) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = WeChatGreen
                )
            }

            Text(
                text = runState.statusDetail,
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF064E3B)
            )

            Text(
                text = "成功 ${runState.successCount} · 失败 ${runState.failedCount} · 跳过 ${runState.skippedCount}",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF047857)
            )
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    granted: Boolean,
    grantedText: String,
    missingText: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.Error,
            contentDescription = null,
            tint = if (granted) WeChatGreen else WarnAmber,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            Text(
                text = if (granted) grantedText else missingText,
                style = MaterialTheme.typography.labelSmall,
                color = if (granted) WeChatGreen else WarnAmber
            )
        }
        if (!granted && actionLabel != null && onAction != null) {
            OutlinedButton(
                onClick = onAction,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Text(actionLabel, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun LogEntryRow(entry: SendLogEntry) {
    val badgeColor = when (entry.status) {
        SendRecordStatus.SUCCESS -> WeChatGreen
        SendRecordStatus.DRY_RUN -> Color(0xFF2563EB)
        SendRecordStatus.SKIPPED -> WarnAmber
        SendRecordStatus.FAILED -> DangerRed
    }
    val formatter = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(10.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = entry.groupName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .background(badgeColor.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = entry.status.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "${entry.templateName} · ${entry.message}",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = Color(0xFFF3F4F6))
            Text(
                text = formatter.format(Date(entry.timestamp)),
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF9CA3AF)
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
