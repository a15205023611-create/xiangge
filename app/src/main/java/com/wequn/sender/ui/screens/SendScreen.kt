package com.wequn.sender.ui.screens

import android.Manifest
import android.os.Build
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.wequn.sender.data.model.AppPersistedState
import com.wequn.sender.data.model.SendLogEntry
import com.wequn.sender.data.model.SendRecordStatus
import com.wequn.sender.ui.AppEnvStatus
import com.wequn.sender.ui.MainViewModel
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

@Composable
fun SendScreen(
    state: AppPersistedState,
    envStatus: AppEnvStatus,
    viewModel: MainViewModel
) {
    val context = LocalContext.current
    val selectedTemplate = state.templates.firstOrNull { it.id == state.selectedTemplateId }
        ?: state.templates.firstOrNull()
    val floatingRunning by viewModel.floatingBarRunning.collectAsState()

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshEnvStatus()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. 3-Step Visual Guide Banner
        item {
            Surface(
                color = WeChatGreenSoft,
                border = BorderStroke(1.dp, WeChatGreen),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "微信 8.0.81 原生多选群发（零封号、免无障碍）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF065F46)
                    )
                    Text(
                        text = "① 点下方绿色按钮 → 自动复制文案并直接打开微信「选择聊天」\n" +
                            "② 在微信右上角点「多选」，勾选要发的微信群（每次最多 9 个群；可点「选择群聊」查看全部群）\n" +
                            "③ 弹窗里的「给朋友留言」直接粘贴文案，点「发送」→ 2 张图 + 文字一次性发出！",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF064E3B)
                    )
                }
            }
        }

        // 2. Current Template Summary & Preview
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "当前待发模板：${selectedTemplate?.name ?: "未选择"}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        val imgCount = selectedTemplate?.imagePaths()?.size ?: 0
                        Text(
                            text = "${imgCount} 张图 + ${if (selectedTemplate?.text?.isNotBlank() == true) "文案" else "无文案"}",
                            style = MaterialTheme.typography.labelMedium,
                            color = WeChatGreen,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    if (selectedTemplate != null) {
                        WeChatPreviewCard(
                            template = selectedTemplate,
                            sendOrder = state.config.sendOrder
                        )
                    }
                }
            }
        }

        // 3. Primary Share Actions
        item {
            val imgCount = selectedTemplate?.imagePaths()?.size ?: 0
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = { viewModel.shareImagesToWeChat(context) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (imgCount > 0) {
                            "一键转发 $imgCount 张图片到微信群（自动复制文案）"
                        } else {
                            "一键转发文案到微信群"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { viewModel.shareTextOnlyToWeChat(context) },
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.TextFields, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("单独转发文字")
                    }
                    OutlinedButton(
                        onClick = { viewModel.copyCurrentTextOnly() },
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("仅复制文案")
                    }
                }
            }
        }

        // 4. Optional In-WeChat Floating Quick Bar (Super handy for sending multiple batches of 9 groups!)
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
                        text = "多批群发辅助（可选）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "如果要发超过 9 个群（需要分批多选），开启悬浮快捷条后，发完一批可直接点悬浮条的「发2图+复制文」继续下一批，无需切回微群助手。",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (envStatus.weChatInstalled) Icons.Default.CheckCircle else Icons.Default.Error,
                            contentDescription = null,
                            tint = if (envStatus.weChatInstalled) WeChatGreen else DangerRed,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (envStatus.weChatInstalled) "微信客户端已就绪" else "未检测到微信客户端",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "转发时自动显示悬浮快捷条",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = if (envStatus.overlayGranted) "悬浮窗权限已授权" else "需先点下方授予悬浮窗权限",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (envStatus.overlayGranted) WeChatGreen else WarnAmber
                            )
                        }
                        Switch(
                            checked = state.config.autoStartFloatingBar,
                            onCheckedChange = { checked ->
                                viewModel.updateConfig { copy(autoStartFloatingBar = checked) }
                            }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (!envStatus.overlayGranted) {
                            OutlinedButton(
                                onClick = { PermissionHelper.openOverlaySettings(context) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("授予悬浮窗权限")
                            }
                        } else if (!floatingRunning) {
                            OutlinedButton(
                                onClick = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !envStatus.notificationGranted) {
                                        notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                    viewModel.startFloatingBar()
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("开启悬浮快捷条")
                            }
                        } else {
                            Button(
                                onClick = { viewModel.stopFloatingBar() },
                                colors = ButtonDefaults.buttonColors(containerColor = DangerRed),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("关闭悬浮快捷条")
                            }
                        }
                    }
                }
            }
        }

        // 5. Recent Share History
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "最近转发记录（${state.logs.size}）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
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
                    text = "暂无转发记录",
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
}

@Composable
private fun LogEntryRow(entry: SendLogEntry) {
    val badgeColor = when (entry.status) {
        SendRecordStatus.SHARED_IMAGES, SendRecordStatus.SUCCESS -> WeChatGreen
        SendRecordStatus.SHARED_TEXT, SendRecordStatus.DRY_RUN -> Color(0xFF2563EB)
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
                    text = entry.templateName,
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
                text = "${entry.groupName} · ${entry.message}",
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
