package com.wequn.sender.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.unit.dp
import com.wequn.sender.data.model.AppPersistedState
import com.wequn.sender.data.model.TargetSourceMode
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
    var excludeInput by remember { mutableStateOf("") }
    var showBatchDialog by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }

    val targetMode = state.config.targetMode
    val selectedCount = state.groups.count { it.enabled }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "目标微信群范围",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TargetSourceMode.entries.forEach { mode ->
                    val isSelected = targetMode == mode
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.updateConfig { copy(targetMode = mode) } },
                        colors = CardDefaults.cardColors(
                            containerColor = if (isSelected) WeChatGreenSoft else MaterialTheme.colorScheme.surface
                        ),
                        border = BorderStroke(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color = if (isSelected) WeChatGreen else Color(0xFFE5E7EB)
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = isSelected,
                                onClick = { viewModel.updateConfig { copy(targetMode = mode) } }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = mode.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = mode.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                            }
                        }
                    }
                }
            }
        }

        if (targetMode == TargetSourceMode.ALL_SAVED_GROUPS) {
            item {
                Surface(
                    color = Color(0xFFEFF6FF),
                    border = BorderStroke(1.dp, Color(0xFFBFDBFE)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "使用前提：请确保想群发的微信群已在微信群设置里打开了「保存到通讯录」，这样它们就会出现在微信「通讯录 → 群聊」中，启动群发后会自动翻页全部发送。",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF1E40AF),
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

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
                        Text(
                            text = "单次最多发送群数上限",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "选「不限」会发送通讯录→群聊里的全部微信群；也可设上限分批发送降低风控。",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0 to "不限(全部)", 10 to "10个", 20 to "20个", 50 to "50个").forEach { (limit, label) ->
                                FilterChip(
                                    selected = state.config.maxGroupsPerRun == limit,
                                    onClick = { viewModel.updateConfig { copy(maxGroupsPerRun = limit) } },
                                    label = { Text(label) }
                                )
                            }
                        }
                    }
                }
            }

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
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "排除名单（不发送的群，共 ${state.config.excludedGroupNames.size} 个）",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            if (state.config.excludedGroupNames.isNotEmpty()) {
                                TextButton(onClick = { viewModel.clearExcludedGroups() }) {
                                    Text("清空", color = DangerRed)
                                }
                            }
                        }

                        Text(
                            text = "群名包含以下任意关键词时自动跳过（例如：家人、公司、工作）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = excludeInput,
                                onValueChange = { excludeInput = it },
                                placeholder = { Text("输入要跳过的群名或关键词...") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = {
                                    if (excludeInput.isNotBlank()) {
                                        viewModel.addExcludedGroupsFromText(excludeInput)
                                        excludeInput = ""
                                    }
                                }
                            ) {
                                Text("排除")
                            }
                        }
                    }
                }
            }

            items(state.config.excludedGroupNames, key = { "ex_$it" }) { excluded ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "跳过：$excluded",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { viewModel.removeExcludedGroup(excluded) }) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "移除排除",
                                tint = TextSecondary
                            )
                        }
                    }
                }
            }
        } else {
            // Custom Group List Mode
            item {
                Text(
                    text = "指定微信群列表（已选 $selectedCount / 共 ${state.groups.size} 个）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
            }

            item {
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
            }

            item {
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
            }

            if (state.groups.isEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "尚未添加指定微信群",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "在上方输入群名，或直接切回上方的「通讯录 → 群聊（全部微信群）」模式。",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                        }
                    }
                }
            } else {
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
