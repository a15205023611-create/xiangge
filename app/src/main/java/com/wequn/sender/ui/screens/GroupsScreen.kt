package com.wequn.sender.ui.screens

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
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.unit.dp
import com.wequn.sender.data.model.AppPersistedState
import com.wequn.sender.ui.MainViewModel
import com.wequn.sender.ui.theme.DangerRed
import com.wequn.sender.ui.theme.TextSecondary

@Composable
fun GroupsScreen(
    state: AppPersistedState,
    viewModel: MainViewModel
) {
    var singleInput by remember { mutableStateOf("") }
    var showBatchDialog by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }

    val selectedCount = state.groups.count { it.enabled }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "目标微信群管理（已选 $selectedCount / 共 ${state.groups.size} 个）",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "填写微信中显示的完整群名称（建议唯一且准确），群发引擎将按顺序搜索并发送。",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
        )

        // Single add row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = singleInput,
                onValueChange = { singleInput = it },
                placeholder = { Text("输入微信群名称...") },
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

        // Action strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(onClick = { showBatchDialog = true }) {
                Icon(Icons.Default.PlaylistAdd, contentDescription = null)
                Spacer(modifier = Modifier.width(4.dp))
                Text("批量粘贴导入")
            }
            Spacer(modifier = Modifier.weight(1f))
            if (state.groups.isNotEmpty()) {
                TextButton(onClick = { viewModel.setAllGroupsEnabled(selectedCount < state.groups.size) }) {
                    Text(if (selectedCount < state.groups.size) "全选" else "全不选")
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
                        text = "尚未添加目标微信群",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "在上方输入群名，或点击「批量粘贴导入」一次添加多个群。",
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
                items(state.groups, key = { it.id }) { group ->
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
                                    viewModel.toggleGroup(group.id, checked)
                                }
                            )
                            Text(
                                text = group.name,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { viewModel.deleteGroup(group.id) }) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "删除群",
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
            title = { Text("批量导入微信群名") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "每行输入一个群名称（也支持用逗号或分号分隔），会自动去除重复项。",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                    OutlinedTextField(
                        value = batchText,
                        onValueChange = { batchText = it },
                        placeholder = { Text("客户福利1群\n客户福利2群\n老客回馈群") },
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
            title = { Text("清空全部群聊") },
            text = { Text("确定要清空当前保存的全部 ${state.groups.size} 个目标微信群吗？") },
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
