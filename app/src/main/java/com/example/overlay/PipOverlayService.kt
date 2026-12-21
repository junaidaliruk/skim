package com.example.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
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
import com.example.MainActivity
import com.example.R
import com.example.accessibility.SkimAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Lightweight native-View floating manta companion ("Pip").
 * Shows a live status pill with a one-tap Stop button whenever the autonomous
 * Accessibility agent is actively controlling another app on the phone.
 */
class PipOverlayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var windowManager: WindowManager? = null
    private var bubbleView: View? = null
    private var menuView: View? = null
    private var statusView: LinearLayout? = null
    private var statusTextView: TextView? = null
    private var confirmBtnView: TextView? = null
    private var cancelBtnView: TextView? = null
    private var stopBtnView: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var isMenuOpen = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val fgOk = startForegroundSafe()
        if (!Settings.canDrawOverlays(this) || !fgOk) {
            stopSelf()
            return
        }
        setupBubble()
        observeAgentStatus()
        _isRunning.value = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        removeOverlayViews()
        _isRunning.value = false
        super.onDestroy()
    }

    private fun observeAgentStatus() {
        serviceScope.launch {
            _agentBannerState.collect { banner ->
                if (banner == null) {
                    hideStatusPill()
                } else {
                    showOrUpdateStatusPill(banner)
                }
            }
        }
    }

    private fun startForegroundSafe(): Boolean = try {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        true
    } catch (_: Exception) {
        false
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val manager = getSystemService(NotificationManager::class.java) ?: return
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.pip_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = getString(R.string.pip_channel_description)
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, PipOverlayService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(getString(R.string.pip_notification_title))
            .setContentText(getString(R.string.pip_notification_text))
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPending)
            .addAction(0, getString(R.string.pip_notification_stop), stopPending)
            .build()
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        resources.displayMetrics
    ).toInt()

    private fun overlayType(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        @Suppress("DEPRECATION")
        WindowManager.LayoutParams.TYPE_PHONE
    }

    private fun setupBubble() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val sizePx = dp(52)
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(240)
        }
        bubbleParams = params

        val view = PipBubbleView(this).apply {
            contentDescription = "Pip floating assistant"
            var initialX = 0
            var initialY = 0
            var touchX = 0f
            var touchY = 0f
            var moved = false

            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        touchX = event.rawX
                        touchY = event.rawY
                        moved = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchX).toInt()
                        val dy = (event.rawY - touchY).toInt()
                        if (abs(dx) > 8 || abs(dy) > 8) moved = true
                        params.x = initialX + dx
                        params.y = initialY + dy
                        runCatching { wm.updateViewLayout(v, params) }
                        if (isMenuOpen) hideQuickMenu()
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) {
                            v.performClick()
                            toggleQuickMenu()
                        }
                        true
                    }
                    else -> false
                }
            }
        }

        bubbleView = view
        try {
            wm.addView(view, params)
        } catch (_: Exception) {
            stopSelf()
        }
    }

    private fun showOrUpdateStatusPill(banner: AgentBannerState) {
        val wm = windowManager ?: return
        if (statusView == null) {
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(8), dp(8))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(24).toFloat()
                    setColor(Color.parseColor("#EB081C25"))
                    setStroke(dp(1), Color.parseColor("#5CF2D6"))
                }
            }
            val label = TextView(this).apply {
                this.text = banner.text
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = dp(if (banner.needsConfirmation) 150 else 200)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(Color.parseColor("#EAF7F8"))
                setPadding(0, 0, dp(8), 0)
            }
            val cancelBtn = TextView(this).apply {
                this.text = "Cancel"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(Color.parseColor("#EAF7F8"))
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(16).toFloat()
                    setColor(Color.parseColor("#1D3944"))
                }
                setOnClickListener {
                    _cancelRequested.tryEmit(Unit)
                }
            }
            val confirmBtn = TextView(this).apply {
                this.text = "Allow"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(Color.parseColor("#04231F"))
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(16).toFloat()
                    setColor(Color.parseColor("#5CF2D6"))
                }
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    leftMargin = dp(6)
                }
                layoutParams = lp
                setOnClickListener {
                    _confirmRequested.tryEmit(Unit)
                }
            }
            val stopBtn = TextView(this).apply {
                this.text = "Stop"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(Color.parseColor("#3A0006"))
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(16).toFloat()
                    setColor(Color.parseColor("#FF7A7A"))
                }
                setOnClickListener {
                    _stopRequested.tryEmit(Unit)
                }
            }
            container.addView(label)
            container.addView(cancelBtn)
            container.addView(confirmBtn)
            container.addView(stopBtn)
            statusTextView = label
            cancelBtnView = cancelBtn
            confirmBtnView = confirmBtn
            stopBtnView = stopBtn
            statusView = container

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(42)
            }
            try {
                wm.addView(container, params)
            } catch (_: Exception) {
                statusView = null
                statusTextView = null
                cancelBtnView = null
                confirmBtnView = null
                stopBtnView = null
            }
        }
        statusTextView?.text = banner.text
        statusTextView?.maxWidth = dp(if (banner.needsConfirmation) 150 else 200)
        cancelBtnView?.visibility = if (banner.needsConfirmation) View.VISIBLE else View.GONE
        confirmBtnView?.visibility = if (banner.needsConfirmation) View.VISIBLE else View.GONE
        stopBtnView?.visibility = if (banner.needsConfirmation) View.GONE else View.VISIBLE
    }

    private fun hideStatusPill() {
        statusView?.let { view ->
            try {
                windowManager?.removeView(view)
            } catch (_: Exception) {
            }
        }
        statusView = null
        statusTextView = null
        cancelBtnView = null
        confirmBtnView = null
        stopBtnView = null
    }

    private fun toggleQuickMenu() {
        if (isMenuOpen) hideQuickMenu() else showQuickMenu()
    }

    private fun showQuickMenu() {
        val wm = windowManager ?: return
        val bp = bubbleParams ?: return
        if (menuView != null) return

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24).toFloat()
                setColor(Color.parseColor("#E60B2029"))
                setStroke(dp(1), Color.parseColor("#5CF2D6"))
            }
        }

        fun pill(label: String, accent: Boolean = false, onClick: () -> Unit): TextView =
            TextView(this).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(
                    if (accent) Color.parseColor("#5CF2D6") else Color.parseColor("#EAF7F8")
                )
                setPadding(dp(10), dp(8), dp(10), dp(8))
                minHeight = dp(40)
                gravity = Gravity.CENTER
                setOnClickListener {
                    hideQuickMenu()
                    onClick()
                }
            }

        container.addView(pill("Open", accent = true) { launchSkim(action = null) })
        container.addView(pill("Voice") { launchSkim(action = EXTRA_TRIGGER_VOICE) })
        container.addView(pill("Read") { launchSkim(action = EXTRA_TRIGGER_READ_SCREEN) })
        container.addView(pill("Scroll") {
            serviceScope.launch {
                SkimAccessibilityService.instance()?.scrollActiveScreen(forward = true)
            }
        })
        container.addView(pill("Hide") { stopSelf() })

        val mp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = maxOf(dp(12), bp.x + dp(60))
            y = bp.y
        }

        menuView = container
        try {
            wm.addView(container, mp)
            isMenuOpen = true
        } catch (_: Exception) {
            menuView = null
            isMenuOpen = false
        }
    }

    private fun hideQuickMenu() {
        menuView?.let { view ->
            try {
                windowManager?.removeView(view)
            } catch (_: Exception) {
            }
        }
        menuView = null
        isMenuOpen = false
    }

    private fun removeOverlayViews() {
        hideStatusPill()
        hideQuickMenu()
        bubbleView?.let { view ->
            try {
                windowManager?.removeView(view)
            } catch (_: Exception) {
            }
        }
        bubbleView = null
    }

    private fun launchSkim(action: String?) {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (action != null) putExtra(action, true)
        }
        runCatching { startActivity(intent) }
    }

    private class PipBubbleView(context: Context) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E60B2029")
            style = Paint.Style.FILL
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#5CF2D6")
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
        }
        private val mantaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#5CF2D6")
            style = Paint.Style.FILL
        }
        private val wingPath = Path()

        override fun performClick(): Boolean = super.performClick()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val cx = w / 2f
            val cy = h / 2f
            val r = minOf(w, h) * 0.45f

            canvas.drawCircle(cx, cy, r, bgPaint)
            canvas.drawCircle(cx, cy, r - 2f, ringPaint)

            wingPath.reset()
            wingPath.moveTo(cx, cy - r * 0.42f)
            wingPath.quadTo(cx + r * 0.25f, cy - r * 0.15f, cx + r * 0.56f, cy + r * 0.05f)
            wingPath.quadTo(cx + r * 0.22f, cy + r * 0.10f, cx, cy + r * 0.36f)
            wingPath.lineTo(cx, cy + r * 0.58f)
            wingPath.lineTo(cx - r * 0.03f, cy + r * 0.36f)
            wingPath.quadTo(cx - r * 0.22f, cy + r * 0.10f, cx - r * 0.56f, cy + r * 0.05f)
            wingPath.quadTo(cx - r * 0.25f, cy - r * 0.15f, cx, cy - r * 0.42f)
            wingPath.close()
            canvas.drawPath(wingPath, mantaPaint)
        }
    }

    data class AgentBannerState(
        val text: String,
        val needsConfirmation: Boolean = false
    )

    companion object {
        private const val CHANNEL_ID = "skim_pip_overlay"
        private const val NOTIFICATION_ID = 4102
        const val ACTION_STOP = "com.example.overlay.ACTION_STOP"
        const val EXTRA_TRIGGER_READ_SCREEN = "extra_trigger_read_screen"
        const val EXTRA_TRIGGER_VOICE = "extra_trigger_voice"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _agentBannerState = MutableStateFlow<AgentBannerState?>(null)
        private val _stopRequested = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val stopRequested: SharedFlow<Unit> = _stopRequested.asSharedFlow()

        private val _confirmRequested = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val confirmRequested: SharedFlow<Unit> = _confirmRequested.asSharedFlow()

        private val _cancelRequested = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val cancelRequested: SharedFlow<Unit> = _cancelRequested.asSharedFlow()

        fun updateAgentBanner(text: String?, needsConfirmation: Boolean = false) {
            _agentBannerState.value = text?.let { AgentBannerState(it, needsConfirmation) }
        }

        fun start(context: Context) {
            if (!runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)) return
            val intent = Intent(context, PipOverlayService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            _agentBannerState.value = null
            runCatching { context.stopService(Intent(context, PipOverlayService::class.java)) }
        }
    }
}
