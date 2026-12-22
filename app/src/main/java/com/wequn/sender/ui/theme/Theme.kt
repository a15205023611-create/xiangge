package com.wequn.sender.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val WeChatGreen = Color(0xFF07C160)
val WeChatGreenDark = Color(0xFF06A050)
val WeChatGreenSoft = Color(0xFFE7F8EE)
val WeChatBubbleGreen = Color(0xFF95EC69)
val WeChatChatBg = Color(0xFFEDEDED)
val SurfaceBg = Color(0xFFF5F7F6)
val CardWhite = Color(0xFFFFFFFF)
val DangerRed = Color(0xFFDC2626)
val WarnAmber = Color(0xFFD97706)
val TextPrimary = Color(0xFF1A1D1F)
val TextSecondary = Color(0xFF6B7280)

private val LightColors = lightColorScheme(
    primary = WeChatGreen,
    onPrimary = Color.White,
    primaryContainer = WeChatGreenSoft,
    onPrimaryContainer = Color(0xFF055A2D),
    secondary = Color(0xFF2563EB),
    onSecondary = Color.White,
    background = SurfaceBg,
    onBackground = TextPrimary,
    surface = CardWhite,
    onSurface = TextPrimary,
    surfaceVariant = Color(0xFFEEF2F0),
    onSurfaceVariant = TextSecondary,
    error = DangerRed,
    onError = Color.White
)

@Composable
fun WeQunTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LightColors,
        content = content
    )
}
