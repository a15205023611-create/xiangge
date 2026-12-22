package com.wequn.sender.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.wequn.sender.data.model.AdTemplate
import com.wequn.sender.data.model.SendOrder
import com.wequn.sender.ui.theme.WeChatBubbleGreen
import com.wequn.sender.ui.theme.WeChatChatBg
import com.wequn.sender.ui.theme.WeChatGreen
import java.io.File

@Composable
fun WeChatPreviewCard(
    template: AdTemplate,
    sendOrder: SendOrder,
    replaceGroupPlaceholder: Boolean,
    sampleGroupName: String = "VIP客户福利群",
    modifier: Modifier = Modifier
) {
    val renderedText = template.renderTextForGroup(sampleGroupName, replaceGroupPlaceholder)
    val images = template.imagePaths()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(WeChatChatBg)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "微信群聊发送效果预览 · $sampleGroupName",
            style = MaterialTheme.typography.labelMedium,
            color = Color(0xFF666666),
            fontWeight = FontWeight.Medium
        )

        if (!template.hasAnyContent()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "请添加文字或图片以查看预览",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF888888)
                )
            }
        } else {
            val showTextBlock: @Composable () -> Unit = {
                if (renderedText.isNotBlank()) {
                    ChatOutgoingRow {
                        Box(
                            modifier = Modifier
                                .widthIn(max = 240.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(WeChatBubbleGreen)
                                .padding(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            Text(
                                text = renderedText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color(0xFF111111)
                            )
                        }
                    }
                }
            }

            val showImagesBlock: @Composable () -> Unit = {
                images.forEachIndexed { idx, path ->
                    ChatOutgoingRow {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.White)
                        ) {
                            AsyncImage(
                                model = File(path),
                                contentDescription = "广告图片 ${idx + 1}",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(width = 140.dp, height = 110.dp)
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(4.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color(0xAA000000))
                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = "图${idx + 1}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White
                                )
                            }
                        }
                    }
                }
            }

            if (sendOrder == SendOrder.TEXT_FIRST) {
                showTextBlock()
                showImagesBlock()
            } else {
                showImagesBlock()
                showTextBlock()
            }
        }
    }
}

@Composable
private fun ChatOutgoingRow(content: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.Top
    ) {
        content()
        Spacer(modifier = Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(WeChatGreen),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Person,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
