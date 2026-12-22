package com.wequn.sender.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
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
import com.wequn.sender.engine.TaskPhase
import com.wequn.sender.engine.TaskRunState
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

class FloatingControlService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateCollectJob: Job? = null

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null

    private var titleView: TextView? = null
    private var detailView: TextView? = null
    private var pauseButton: TextView? = null
    private var currentOverlayMode: String = MODE_AUTO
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
                _quickBarRunning.value = false
                removeOverlay()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_TOGGLE_PAUSE -> {
                WeQunApp.instance.taskController.togglePause()
                return START_STICKY
            }

            ACTION_EMERGENCY_STOP -> {
                WeQunApp.instance.taskController.stopTask("已通过通知栏/悬浮窗停止任务")
                _quickBarRunning.value = false
                removeOverlay()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START_QUICK_SHARE -> {
                if (!Settings.canDrawOverlays(this)) {
                    Toast.makeText(this, "请先授予悬浮窗权限", Toast.LENGTH_SHORT).show()
                    stopSelf()
                    return START_NOT_STICKY
                }
                currentOverlayMode = MODE_QUICK_SHARE
                _quickBarRunning.value = true
                startForegroundCompat(buildQuickShareNotification())
                removeOverlay()
                showQuickShareOverlay()
                observeTemplateForQuickShare()
                return START_STICKY
            }

            else -> {
                currentOverlayMode = MODE_AUTO
                _quickBarRunning.value = false
                val notification = buildAutoNotification(WeQunApp.instance.taskController.runState.value)
                startForegroundCompat(notification)
                if (Settings.canDrawOverlays(this)) {
                    removeOverlay()
                    showAutoControlOverlay()
                }
                startObservingAutoState()
                return START_STICKY
            }
        }
    }

    override fun onDestroy() {
        _quickBarRunning.value = false
        stateCollectJob?.cancel()
        serviceScope.cancel()
        removeOverlay()
        super.onDestroy()
    }

    private fun startObservingAutoState() {
        stateCollectJob?.cancel()
        stateCollectJob = serviceScope.launch {
            WeQunApp.instance.taskController.runState.collectLatest { state ->
                if (currentOverlayMode == MODE_AUTO) {
                    updateAutoOverlay(state)
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIFICATION_ID, buildAutoNotification(state))
                }
            }
        }
    }

    private fun observeTemplateForQuickShare() {
        stateCollectJob?.cancel()
        stateCollectJob = serviceScope.launch {
            WeQunApp.instance.repository.state.collectLatest { state ->
                if (currentOverlayMode == MODE_QUICK_SHARE) {
                    val tpl = state.templates.firstOrNull { it.id == state.selectedTemplateId }
                        ?: state.templates.firstOrNull()
                    val name = tpl?.name ?: "未选模板"
                    val imgCount = tpl?.imagePaths()?.size ?: 0
                    val batchTag = if (batchCounter > 0) " · 已发${batchCounter}批" else ""
                    titleView?.text = "微群助手：$name (${imgCount}图)$batchTag"
                }
            }
        }
    }

    private fun showAutoControlOverlay() {
        val wm = windowManager ?: return
        val container = createBaseContainer()

        val title = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            text = "微群助手 · 准备中"
        }
        titleView = title

        val detail = TextView(this).apply {
            setTextColor(Color.parseColor("#CCD4DC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(3), 0, dp(8))
            text = "拖动卡片可移动位置"
        }
        detailView = detail

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val btnPause = createPillButton("暂停", "#2563EB") {
            WeQunApp.instance.taskController.togglePause()
        }
        pauseButton = btnPause

        val btnSkip = createPillButton("跳过", "#4B5563") {
            WeQunApp.instance.taskController.requestSkipCurrentGroup()
        }

        val btnDiag = createPillButton("诊断", "#0F766E") {
            val dump = WeQunApp.instance.taskController.captureWeChatDiagnostic()
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("wechat_diag", dump))
            Toast.makeText(
                applicationContext,
                "已抓取当前微信页面节点并复制到剪贴板",
                Toast.LENGTH_SHORT
            ).show()
        }

        val btnStop = createPillButton("停止", "#DC2626") {
            WeQunApp.instance.taskController.stopTask("用户点击悬浮窗停止任务")
        }

        buttonRow.addView(btnPause, weightedButtonParams(1f, 5))
        buttonRow.addView(btnSkip, weightedButtonParams(1f, 5))
        buttonRow.addView(btnDiag, weightedButtonParams(1f, 5))
        buttonRow.addView(btnStop, weightedButtonParams(1f, 0))

        container.addView(title)
        container.addView(detail)
        container.addView(buttonRow)

        attachOverlay(wm, container, widthDp = 278)
    }

    private fun showQuickShareOverlay() {
        val wm = windowManager ?: return
        val container = createBaseContainer()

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
                observeTemplateForQuickShare()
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

        buttonRow.addView(btnShareImages, weightedButtonParams(1.5f, 5))
        buttonRow.addView(btnCopy, weightedButtonParams(1.0f, 5))
        buttonRow.addView(btnClose, weightedButtonParams(0.7f, 0))

        container.addView(title)
        container.addView(buttonRow)

        attachOverlay(wm, container, widthDp = 292)
    }

    private fun createBaseContainer(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#EE1E2329"))
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), Color.parseColor("#33FFFFFF"))
        }
        elevation = dp(8).toFloat()
    }

    private fun attachOverlay(wm: WindowManager, view: View, widthDp: Int) {
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            dp(widthDp),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(96)
        }

        attachDragListener(view, params, wm)

        runCatching {
            wm.addView(view, params)
            overlayView = view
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

    private fun updateAutoOverlay(state: TaskRunState) {
        val dryRunTag = if (state.isDryRun) "[演练] " else ""
        val progress = if (state.isActive || state.currentIndex > 0) {
            state.progressLabel()
        } else {
            state.phase.label
        }
        val groupLabel = state.currentGroupName.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
        titleView?.text = "${dryRunTag}微群助手 ($progress)$groupLabel"
        detailView?.text = state.statusDetail

        val isPaused = state.phase == TaskPhase.PAUSED
        pauseButton?.text = if (isPaused) "继续" else "暂停"
        (pauseButton?.background as? GradientDrawable)?.setColor(
            Color.parseColor(if (isPaused) "#07C160" else "#2563EB")
        )
    }

    private fun createPillButton(label: String, bgHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(8).toFloat()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun weightedButtonParams(weight: Float, endMarginDp: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight).apply {
            marginEnd = dp(endMarginDp)
        }
    }

    private fun removeOverlay() {
        val view = overlayView ?: return
        runCatching { windowManager?.removeView(view) }
        overlayView = null
        titleView = null
        detailView = null
        pauseButton = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "群发任务控制",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "显示微信群发进度与控制快捷按钮"
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildAutoNotification(state: TaskRunState): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val pauseIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingControlService::class.java).apply { action = ACTION_TOGGLE_PAUSE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, FloatingControlService::class.java).apply { action = ACTION_EMERGENCY_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseLabel = if (state.phase == TaskPhase.PAUSED) "继续" else "暂停"
        val title = "微群助手：${state.phase.label} (${state.progressLabel()})"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle(title)
            .setContentText(state.statusDetail)
            .setContentIntent(openAppIntent)
            .setOngoing(state.isActive)
            .addAction(0, pauseLabel, pauseIntent)
            .addAction(0, "停止", stopIntent)
            .build()
    }

    private fun buildQuickShareNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            3,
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
        const val ACTION_START_QUICK_SHARE = "com.wequn.sender.action.FLOATING_QUICK_SHARE"
        const val ACTION_STOP = "com.wequn.sender.action.FLOATING_STOP"
        const val ACTION_TOGGLE_PAUSE = "com.wequn.sender.action.FLOATING_TOGGLE_PAUSE"
        const val ACTION_EMERGENCY_STOP = "com.wequn.sender.action.FLOATING_EMERGENCY_STOP"

        private const val MODE_AUTO = "auto"
        private const val MODE_QUICK_SHARE = "quick_share"
        private const val CHANNEL_ID = "wequn_sender_task_channel"
        private const val NOTIFICATION_ID = 1001

        private val _quickBarRunning = MutableStateFlow(false)
        val quickBarRunning: StateFlow<Boolean> = _quickBarRunning.asStateFlow()
    }
}
