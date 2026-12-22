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
import androidx.core.app.NotificationCompat
import com.wequn.sender.MainActivity
import com.wequn.sender.R
import com.wequn.sender.WeQunApp
import com.wequn.sender.engine.TaskPhase
import com.wequn.sender.engine.TaskRunState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class FloatingControlService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateCollectJob: Job? = null

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var titleView: TextView? = null
    private var detailView: TextView? = null
    private var pauseButton: TextView? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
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
                removeOverlay()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }

            else -> {
                val notification = buildNotification(WeQunApp.instance.taskController.runState.value)
                startForegroundCompat(notification)
                if (Settings.canDrawOverlays(this)) {
                    showOverlayIfNeeded()
                }
                startObservingState()
                return START_STICKY
            }
        }
    }

    override fun onDestroy() {
        stateCollectJob?.cancel()
        serviceScope.cancel()
        removeOverlay()
        super.onDestroy()
    }

    private fun startObservingState() {
        stateCollectJob?.cancel()
        stateCollectJob = serviceScope.launch {
            WeQunApp.instance.taskController.runState.collectLatest { state ->
                updateOverlay(state)
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, buildNotification(state))
            }
        }
    }

    private fun showOverlayIfNeeded() {
        if (overlayView != null) return
        val wm = windowManager ?: return

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padH = dp(12)
            val padV = dp(10)
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EE1E2329"))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
            elevation = dp(8).toFloat()
        }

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
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("wechat_diag", dump))
            android.widget.Toast.makeText(
                applicationContext,
                "已抓取当前微信页面节点并复制到剪贴板",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }

        val btnStop = createPillButton("停止", "#DC2626") {
            WeQunApp.instance.taskController.stopTask("用户点击悬浮窗停止任务")
        }

        buttonRow.addView(btnPause, weightedButtonParams(endMarginDp = 5))
        buttonRow.addView(btnSkip, weightedButtonParams(endMarginDp = 5))
        buttonRow.addView(btnDiag, weightedButtonParams(endMarginDp = 5))
        buttonRow.addView(btnStop, weightedButtonParams(endMarginDp = 0))

        container.addView(title)
        container.addView(detail)
        container.addView(buttonRow)

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            dp(278),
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

        attachDragListener(container, params, wm)

        runCatching {
            wm.addView(container, params)
            overlayView = container
            layoutParams = params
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

    private fun updateOverlay(state: TaskRunState) {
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(8).toFloat()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun weightedButtonParams(endMarginDp: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(endMarginDp)
        }
    }

    private fun removeOverlay() {
        val view = overlayView ?: return
        runCatching { windowManager?.removeView(view) }
        overlayView = null
        layoutParams = null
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
                description = "显示微信群发进度与暂停/停止快捷按钮"
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(state: TaskRunState): Notification {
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
        const val ACTION_TOGGLE_PAUSE = "com.wequn.sender.action.FLOATING_TOGGLE_PAUSE"
        const val ACTION_EMERGENCY_STOP = "com.wequn.sender.action.FLOATING_EMERGENCY_STOP"

        private const val CHANNEL_ID = "wequn_sender_task_channel"
        private const val NOTIFICATION_ID = 1001
    }
}
