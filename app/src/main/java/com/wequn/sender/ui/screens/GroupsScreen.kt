package com.wequn.sender.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.wequn.sender.data.model.AppPersistedState
import com.wequn.sender.ui.MainViewModel
import com.wequn.sender.ui.theme.DangerRed
import com.wequn.sender.ui.theme.TextSecondary
import com.wequn.sender.ui.theme.WeChatGreen
import com.wequn.sender.ui.theme.WeChatGreenSoft

@Composable
fun GroupsScreen(
    state: AppPersistedState,
    viewModel: MainViewModel
) {
    var singleInput by remember { mutableStateOf("") }
    var showBatchDialog by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }

    val sentCount = state.groups.count { it.enabled }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "发群进度备忘清单（已勾 $sentCount / 共 ${state.groups.size} 群）",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )

        Surface(
            color = WeChatGreenSoft,
            border = BorderStroke(1.dp, WeChatGreen.copy(alpha = 0.4f)),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "本清单为可选项（不填也能直接去「一键转发」发给微信里任意群）。如果微信群超过 9 个，可在这里记下群名，按每 9 个群自动分组打勾，防止漏发或重发。",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF065F46),
                modifier = Modifier.padding(12.dp)
            )
        }

        // Single add row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = singleInput,
                onValueChange = { singleInput = it },
                placeholder = { Text("记录一个微信群名...") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = {
                    if (singleInput.isNotBlank()) {
                        viewModel.addGroupsFromText(singleInput)
                        singleInput = ""
                    }
                }
            ) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(modifier = Modifier.width(4.dp))
                Text("添加")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(onClick = { showBatchDialog = true }) {
                Icon(Icons.Default.PlaylistAdd, contentDescription = null)
                Spacer(modifier = Modifier.width(4.dp))
                Text("批量导入")
            }
            Spacer(modifier = Modifier.weight(1f))
            if (state.groups.isNotEmpty()) {
                TextButton(onClick = { viewModel.setAllGroupsMarked(false) }) {
                    Text("重置打勾")
                }
                TextButton(onClick = { showClearDialog = true }) {
                    Text("清空", color = DangerRed)
                }
            }
        }

        if (state.groups.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "清单为空（不影响直接转发）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "你可直接切到右侧「一键转发」标签页把 2 张图片 + 文案发到微信群。",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(state.groups, key = { _, g -> g.id }) { index, group ->
                    if (index % 9 == 0) {
                        val batchNum = (index / 9) + 1
                        val endIdx = minOf(index + 9, state.groups.size)
                        Text(
                            text = "第 $batchNum 批（第 ${index + 1} ~ $endIdx 群，微信多选每批最多 9 群）",
                            style = MaterialTheme.typography.labelMedium,
                            color = WeChatGreen,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = if (index == 0) 0.dp else 8.dp, bottom = 2.dp)
                        )
                    }
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = group.enabled,
                                onCheckedChange = { checked ->
                                    viewModel.toggleGroupMarked(group.id, checked)
                                }
                            )
                            Text(
                                text = group.name,
                                style = MaterialTheme.typography.bodyMedium,
                                textDecoration = if (group.enabled) TextDecoration.LineThrough else TextDecoration.None,
                                color = if (group.enabled) TextSecondary else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { viewModel.deleteGroup(group.id) }) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "删除",
                                    tint = Color(0xFF9CA3AF)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showBatchDialog) {
        var batchText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showBatchDialog = false },
            title = { Text("批量导入群名清单") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "每行输入一个群名称（也支持逗号/分号分隔），导入后将自动按每 9 个群分批。",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                    OutlinedTextField(
                        value = batchText,
                        onValueChange = { batchText = it },
                        placeholder = { Text("VIP客户1群\nVIP客户2群\n老客福利群") },
                        minLines = 5,
                        maxLines = 10,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.addGroupsFromText(batchText)
                        showBatchDialog = false
                    }
                ) {
                    Text("导入")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("清空备忘清单") },
            text = { Text("确定要清空当前记录的全部 ${state.groups.size} 个群聊吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearAllGroups()
                        showClearDialog = false
                    }
                ) {
                    Text("确认清空", color = DangerRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text("取消")
                }
            }
        )
    }
}
