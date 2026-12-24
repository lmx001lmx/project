package com.huangguo.drama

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
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** User-controlled, visible floating indicator for keeping the workbench available in background. */
class KeepAliveOverlayService : Service() {
    private var windowManager: WindowManager? = null
    private var overlay: TextView? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            active.value = false
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            ensureForegroundNotification()
        } catch (error: RuntimeException) {
            android.util.Log.w(TAG, "Unable to promote keep-alive service to foreground", error)
            android.widget.Toast.makeText(this, "悬浮窗启动失败，请检查系统权限", android.widget.Toast.LENGTH_LONG).show()
            active.value = false
            stopSelf()
            return START_NOT_STICKY
        }
        if (!Settings.canDrawOverlays(this)) {
            active.value = false
            stopSelf()
            return START_NOT_STICKY
        }
        if (overlay == null) {
            try {
                showOverlay()
                active.value = true
            } catch (error: RuntimeException) {
                android.util.Log.w(TAG, "Unable to start visible overlay", error)
                android.widget.Toast.makeText(this, "悬浮窗启动失败，请检查系统权限", android.widget.Toast.LENGTH_LONG).show()
                active.value = false
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun ensureForegroundNotification() {
        createNotificationChannel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun showOverlay() {
        if (overlay != null) return
        val label = TextView(this).apply {
            text = "● 工作台后台已开启 · 点按返回"
            textSize = 12f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(22).toFloat()
                setColor(0xEE263238.toInt())
                setStroke(dp(1), 0x66FFFFFF)
            }
            setOnClickListener {
                val launch = packageManager.getLaunchIntentForPackage(packageName)
                    ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                if (launch != null) startActivity(launch)
            }
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(12)
            y = dp(112)
        }
        var downRawX = 0f
        var downRawY = 0f
        var downX = 0
        var downY = 0
        var moved = false
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        label.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    downX = params.x
                    downY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (kotlin.math.abs(dx) > touchSlop || kotlin.math.abs(dy) > touchSlop) moved = true
                    if (moved) {
                        params.x = (downX - dx).coerceAtLeast(0)
                        params.y = (downY + dy).coerceAtLeast(0)
                        runCatching { windowManager?.updateViewLayout(view, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) view.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
        checkNotNull(windowManager).addView(label, params)
        overlay = label
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, KeepAliveOverlayService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(
            this, 0, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openIntent = packageManager.getLaunchIntentForPackage(packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val openPendingIntent = openIntent?.let {
            PendingIntent.getActivity(this, 1, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("后台悬浮窗已开启")
            .setContentText("可从悬浮窗返回工作台；点击“关闭”停止后台运行")
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openPendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "关闭", stopPendingIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = checkNotNull(getSystemService(NotificationManager::class.java))
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "后台悬浮窗", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "显示用户主动开启的工作台后台悬浮窗状态"
                    setShowBadge(false)
                }
            )
        }
    }

    override fun onDestroy() {
        active.value = false
        overlay?.let { view -> runCatching { windowManager?.removeView(view) } }
        overlay = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "KeepAliveOverlay"
        private const val CHANNEL_ID = "workbench_keep_alive"
        private const val NOTIFICATION_ID = 7314
        private const val ACTION_STOP = "com.huangguo.drama.action.STOP_KEEP_ALIVE_OVERLAY"
        private val active = MutableStateFlow(false)
        val running = active.asStateFlow()

        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            context.startForegroundService(Intent(context, KeepAliveOverlayService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, KeepAliveOverlayService::class.java))
        }
    }
}
