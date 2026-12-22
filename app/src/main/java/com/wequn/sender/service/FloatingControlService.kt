package com.wequn.sender.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.wequn.sender.MainActivity
import com.wequn.sender.R
import com.wequn.sender.WeQunApp
import com.wequn.sender.data.model.SendLogEntry
import com.wequn.sender.data.model.SendRecordStatus
import com.wequn.sender.share.WeChatShareHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Optional draggable floating quick-share bar so users sending to multiple batches of 9 groups
 * can copy ad text or trigger the next batch of 2 images right from inside WeChat.
 */
class FloatingControlService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectJob: Job? = null

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var titleView: TextView? = null
    private var batchCounter = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                _isRunning.value = false
                removeOverlay()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }

            else -> {
                if (!Settings.canDrawOverlays(this)) {
                    Toast.makeText(this, "请先授予悬浮窗权限", Toast.LENGTH_SHORT).show()
                    stopSelf()
                    return START_NOT_STICKY
                }
                _isRunning.value = true
                startForegroundCompat(buildNotification())
                showOverlayIfNeeded()
                observeTemplateChanges()
                return START_STICKY
            }
        }
    }

    override fun onDestroy() {
        _isRunning.value = false
        collectJob?.cancel()
        serviceScope.cancel()
        removeOverlay()
        super.onDestroy()
    }

    private fun observeTemplateChanges() {
        collectJob?.cancel()
        collectJob = serviceScope.launch {
            WeQunApp.instance.repository.state.collectLatest { state ->
                val tpl = state.templates.firstOrNull { it.id == state.selectedTemplateId }
                    ?: state.templates.firstOrNull()
                val name = tpl?.name ?: "未选模板"
                val imgCount = tpl?.imagePaths()?.size ?: 0
                val batchTag = if (batchCounter > 0) " · 已发${batchCounter}批" else ""
                titleView?.text = "微群助手：$name (${imgCount}图)$batchTag"
            }
        }
    }

    private fun showOverlayIfNeeded() {
        if (overlayView != null) return
        val wm = windowManager ?: return

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EE1E2329"))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
            elevation = dp(8).toFloat()
        }

        val title = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, dp(7))
            text = "微群助手 · 快捷转发条（可拖动）"
        }
        titleView = title

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val btnShareImages = createPillButton("发2图+复制文", "#07C160") {
            val repo = WeQunApp.instance.repository
            val state = repo.state.value
            val tpl = state.templates.firstOrNull { it.id == state.selectedTemplateId }
                ?: state.templates.firstOrNull()
            if (tpl == null) {
                Toast.makeText(this, "请先创建广告模板", Toast.LENGTH_SHORT).show()
                return@createPillButton
            }
            val result = WeChatShareHelper.shareTemplateImagesToWeChat(this, tpl)
            result.onSuccess { msg ->
                batchCounter++
                repo.appendLog(
                    SendLogEntry(
                        templateName = tpl.name,
                        groupName = "微信多选转发（第 $batchCounter 批）",
                        status = SendRecordStatus.SHARED_IMAGES,
                        message = msg
                    )
                )
                observeTemplateChanges()
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(this, err.message ?: "转发失败", Toast.LENGTH_SHORT).show()
            }
        }

        val btnCopy = createPillButton("复制文案", "#2563EB") {
            val state = WeQunApp.instance.repository.state.value
            val tpl = state.templates.firstOrNull { it.id == state.selectedTemplateId }
                ?: state.templates.firstOrNull()
            val copied = tpl?.let { WeChatShareHelper.copyTextToClipboard(this, it.text) } ?: false
            Toast.makeText(
                this,
                if (copied) "文案已复制，在微信直接粘贴即可" else "当前模板没有文案",
                Toast.LENGTH_SHORT
            ).show()
        }

        val btnClose = createPillButton("关闭", "#DC2626") {
            stopSelf()
        }

        buttonRow.addView(btnShareImages, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.5f).apply {
            marginEnd = dp(5)
        })
        buttonRow.addView(btnCopy, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f).apply {
            marginEnd = dp(5)
        })
        buttonRow.addView(btnClose, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.7f))

        container.addView(title)
        container.addView(buttonRow)

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            dp(292),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(90)
        }

        attachDragListener(container, params, wm)

        runCatching {
            wm.addView(container, params)
            overlayView = container
        }
    }

    private fun attachDragListener(
        view: View,
        params: WindowManager.LayoutParams,
        wm: WindowManager
    ) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    runCatching { wm.updateViewLayout(view, params) }
                    true
                }

                else -> false
            }
        }
    }

    private fun createPillButton(label: String, bgHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(7), dp(6), dp(7))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(8).toFloat()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun removeOverlay() {
        val view = overlayView ?: return
        runCatching { windowManager?.removeView(view) }
        overlayView = null
        titleView = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "快捷转发悬浮条",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "在微信内快捷复制文案或发起下一批 2 图转发"
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingControlService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle("微群助手 · 快捷转发条运行中")
            .setContentText("在微信内可一键复制文案或再发下一批 2 张广告图")
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .addAction(0, "关闭悬浮条", stopIntent)
            .build()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    companion object {
        const val ACTION_START = "com.wequn.sender.action.FLOATING_START"
        const val ACTION_STOP = "com.wequn.sender.action.FLOATING_STOP"

        private const val CHANNEL_ID = "wequn_quick_share_channel"
        private const val NOTIFICATION_ID = 1002

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
    }
}
