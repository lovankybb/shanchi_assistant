package com.shanchi.assistant.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.shanchi.assistant.R
import com.shanchi.assistant.ShanchiApp
import com.shanchi.assistant.core.model.AssistantState
import com.shanchi.assistant.ui.MainActivity
import com.shanchi.assistant.voice.wakeword.WakeWordController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

class FloatingOverlayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private var rootView: LinearLayout? = null
    private var bubbleView: FrameLayout? = null
    private var bubbleBg: GradientDrawable? = null
    private var statusCard: LinearLayout? = null
    private var statusText: TextView? = null
    private var actionRow: LinearLayout? = null
    private var confirmBtn: Button? = null
    private var cancelBtn: Button? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var pulseAnimator: ObjectAnimator? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        startForegroundSafely()

        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        _isRunning.value = true
        (application as ShanchiApp).container.wakeWordController.setOverlayServiceActive(true)
        buildOverlayView()
        observeOrchestrator()
        observeWakeWord()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TRIGGER_VOICE -> {
                (application as ShanchiApp).container.orchestrator.startVoiceCommand()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        _isRunning.value = false
        (application as ShanchiApp).container.wakeWordController.setOverlayServiceActive(false)
        stopBubblePulse()
        serviceScope.cancel()
        rootView?.let { runCatching { windowManager.removeView(it) } }
        rootView = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundSafely() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val hasMic = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val type = if (hasMic) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
            startForeground(NOTIFICATION_ID, notification, type)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.overlay_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.overlay_channel_description)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(customText: String? = null): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingOverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shanchi_mic)
            .setContentTitle(getString(R.string.overlay_notification_title))
            .setContentText(customText ?: getString(R.string.overlay_notification_text))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, getString(R.string.action_stop_overlay), stopIntent)
            .build()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildOverlayView() {
        val orchestrator = (application as ShanchiApp).container.orchestrator

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val cardBg = GradientDrawable().apply {
            setColor(Color.parseColor("#FAFFFFFF"))
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), Color.parseColor("#BFDBFE"))
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            elevation = dp(6).toFloat()
            setPadding(dp(14), dp(10), dp(14), dp(10))
            visibility = View.GONE
        }

        val tv = TextView(this).apply {
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxWidth = dp(230)
        }

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            visibility = View.GONE
            setPadding(0, dp(8), 0, 0)
        }

        val cancel = Button(this).apply {
            text = "Hủy"
            isAllCaps = false
            setTextColor(Color.parseColor("#475569"))
            setBackgroundColor(Color.parseColor("#E2E8F0"))
            setOnClickListener { orchestrator.rejectPending() }
        }

        val confirm = Button(this).apply {
            text = "Xác nhận"
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#4A90F5"))
            setOnClickListener { orchestrator.confirmPending() }
        }

        actions.addView(cancel)
        val spacer = View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(8), 1) }
        actions.addView(spacer)
        actions.addView(confirm)

        card.addView(tv)
        card.addView(actions)

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(COLOR_IDLE)
            setStroke(dp(2), Color.parseColor("#F8FAFC"))
        }

        val icon = ImageView(this).apply {
            setImageResource(R.drawable.ic_shanchi_mic)
            val pad = dp(14)
            setPadding(pad, pad, pad, pad)
        }

        val bubble = FrameLayout(this).apply {
            background = bg
            elevation = dp(8).toFloat()
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56)).apply {
                marginStart = dp(8)
            }
            addView(icon)
        }

        container.addView(card)
        container.addView(bubble)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(16)
            y = dp(220)
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false

        bubble.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (initialTouchX - event.rawX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    params.x = (initialX + dx).coerceAtLeast(0)
                    params.y = (initialY + dy).coerceAtLeast(dp(40))
                    runCatching { windowManager.updateViewLayout(container, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        orchestrator.startVoiceCommand()
                    }
                    true
                }
                else -> false
            }
        }

        windowManager.addView(container, params)
        rootView = container
        bubbleView = bubble
        bubbleBg = bg
        statusCard = card
        statusText = tv
        actionRow = actions
        confirmBtn = confirm
        cancelBtn = cancel
        layoutParams = params
    }

    private fun observeOrchestrator() {
        val orchestrator = (application as ShanchiApp).container.orchestrator
        serviceScope.launch {
            orchestrator.state.collect { state ->
                when (state) {
                    AssistantState.Idle -> {
                        stopBubblePulse()
                        bubbleBg?.setColor(COLOR_IDLE)
                        statusCard?.visibility = View.GONE
                        actionRow?.visibility = View.GONE
                    }
                    is AssistantState.Listening -> {
                        startBubblePulse()
                        bubbleBg?.setColor(COLOR_LISTENING)
                        statusCard?.visibility = View.VISIBLE
                        actionRow?.visibility = View.GONE
                        statusText?.text = state.partialText.ifBlank { "Đang lắng nghe..." }
                    }
                    is AssistantState.Thinking -> {
                        stopBubblePulse()
                        bubbleBg?.setColor(COLOR_THINKING)
                        statusCard?.visibility = View.VISIBLE
                        actionRow?.visibility = View.GONE
                        statusText?.text = "Đang xử lý: \"${state.transcript}\""
                    }
                    is AssistantState.AwaitingConfirmation -> {
                        stopBubblePulse()
                        bubbleBg?.setColor(COLOR_CONFIRM)
                        statusCard?.visibility = View.VISIBLE
                        actionRow?.visibility = View.VISIBLE
                        statusText?.text = state.confirmation.prompt
                    }
                    is AssistantState.Executing -> {
                        stopBubblePulse()
                        bubbleBg?.setColor(COLOR_THINKING)
                        statusCard?.visibility = View.VISIBLE
                        actionRow?.visibility = View.GONE
                        statusText?.text = "Đang thực thi ${state.toolName}..."
                    }
                    is AssistantState.Speaking -> {
                        startBubblePulse()
                        bubbleBg?.setColor(COLOR_SPEAKING)
                        statusCard?.visibility = View.VISIBLE
                        actionRow?.visibility = View.GONE
                        statusText?.text = state.text
                    }
                    is AssistantState.Error -> {
                        stopBubblePulse()
                        bubbleBg?.setColor(COLOR_ERROR)
                        statusCard?.visibility = View.VISIBLE
                        actionRow?.visibility = View.GONE
                        statusText?.text = state.message
                    }
                }
            }
        }
    }

    private fun observeWakeWord() {
        val controller = (application as ShanchiApp).container.wakeWordController
        serviceScope.launch {
            controller.state.collect { wakeState ->
                val text = when (wakeState) {
                    is WakeWordController.WakeWordState.Listening ->
                        "Đang chờ: \"${wakeState.phrases.take(2).joinToString(", ")}\" (hoặc chạm bong bóng)"
                    else -> getString(R.string.overlay_notification_text)
                }
                val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.notify(NOTIFICATION_ID, buildNotification(text))
            }
        }
    }

    private fun startBubblePulse() {
        val target = bubbleView ?: return
        if (pulseAnimator?.isRunning == true) return
        pulseAnimator = ObjectAnimator.ofPropertyValuesHolder(
            target,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.12f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.12f)
        ).apply {
            duration = 650
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            start()
        }
    }

    private fun stopBubblePulse() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        bubbleView?.apply {
            scaleX = 1f
            scaleY = 1f
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    companion object {
        const val ACTION_START = "com.shanchi.assistant.action.START_OVERLAY"
        const val ACTION_STOP = "com.shanchi.assistant.action.STOP_OVERLAY"
        const val ACTION_TRIGGER_VOICE = "com.shanchi.assistant.action.TRIGGER_VOICE"

        private const val CHANNEL_ID = "shanchi_overlay_channel"
        private const val NOTIFICATION_ID = 1001

        private val COLOR_IDLE = Color.parseColor("#4A90F5")
        private val COLOR_LISTENING = Color.parseColor("#2563EB")
        private val COLOR_THINKING = Color.parseColor("#60A5FA")
        private val COLOR_CONFIRM = Color.parseColor("#F59E0B")
        private val COLOR_SPEAKING = Color.parseColor("#7BB3FA")
        private val COLOR_ERROR = Color.parseColor("#EF4444")

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, FloatingOverlayService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingOverlayService::class.java))
        }
    }
}
