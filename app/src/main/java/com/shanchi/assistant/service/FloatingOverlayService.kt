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
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.shanchi.assistant.R
import com.shanchi.assistant.ShanchiApp
import com.shanchi.assistant.core.model.AssistantState
import com.shanchi.assistant.core.model.BubbleStyle
import com.shanchi.assistant.execution.BackgroundActivityLauncher
import com.shanchi.assistant.ui.MainActivity
import com.shanchi.assistant.voice.wakeword.WakeWordController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import kotlin.math.abs

class FloatingOverlayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private var rootView: LinearLayout? = null
    private var bubbleView: View? = null
    private val bubbleController: AssistantBubbleController?
        get() = bubbleView as? AssistantBubbleController
    private var currentBubbleStyle: BubbleStyle = BubbleStyle.CORGI
    private var latestBubbleMode: BubbleMode = BubbleMode.IDLE
    private var statusCard: LinearLayout? = null
    private var statusText: TextView? = null
    private var actionRow: LinearLayout? = null
    private var confirmBtn: Button? = null
    private var cancelBtn: Button? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var pulseAnimator: ObjectAnimator? = null
    private var inactivityFadeJob: Job? = null

    @Volatile
    private var latestAssistantState: AssistantState = AssistantState.Idle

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
        activeServiceRef = WeakReference(this)
        (application as ShanchiApp).container.wakeWordController.setOverlayServiceActive(true)
        buildOverlayView()
        observeBubbleStyle()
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
        if (activeServiceRef?.get() === this) {
            activeServiceRef?.clear()
            activeServiceRef = null
        }
        (application as ShanchiApp).container.wakeWordController.setOverlayServiceActive(false)
        stopBubblePulse()
        inactivityFadeJob?.cancel()
        inactivityFadeJob = null
        bubbleView?.animate()?.cancel()
        bubbleController?.stopAnimation()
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

        val bubble = createBubbleView(currentBubbleStyle)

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

        windowManager.addView(container, params)
        rootView = container
        bubbleView = bubble
        statusCard = card
        statusText = tv
        actionRow = actions
        confirmBtn = confirm
        cancelBtn = cancel
        layoutParams = params
        attachBubbleTouchListener(bubble, container, params)
        wakeBubbleVisibility(scheduleFade = true)
    }

    private fun createBubbleView(style: BubbleStyle): View {
        val sizeDp = if (style != BubbleStyle.SIRI_ORB) MASCOT_BUBBLE_SIZE_DP else ORB_BUBBLE_SIZE_DP
        val view: View = if (style != BubbleStyle.SIRI_ORB) {
            MascotBubbleView(this, style)
        } else {
            GeminiSiriBubbleView(this)
        }
        view.layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply {
            marginStart = dp(6)
        }
        (view as? AssistantBubbleController)?.setBubbleMode(latestBubbleMode)
        return view
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachBubbleTouchListener(
        bubble: View,
        container: LinearLayout,
        params: WindowManager.LayoutParams
    ) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var lastTouchX = 0f
        var lastTouchY = 0f
        var moved = false

        val gestureDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    bubbleController?.triggerHappyReaction()
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    openShanchiApp()
                    return true
                }
            }
        )

        bubble.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    lastTouchX = event.rawX
                    lastTouchY = event.rawY
                    moved = false
                    bubbleController?.onPressChanged(true)
                    wakeBubbleVisibility(scheduleFade = latestAssistantState is AssistantState.Idle)
                    gestureDetector.onTouchEvent(event)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (initialTouchX - event.rawX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    val stepDx = event.rawX - lastTouchX
                    val stepDy = event.rawY - lastTouchY
                    lastTouchX = event.rawX
                    lastTouchY = event.rawY
                    if (!moved && (abs(dx) > dp(6) || abs(dy) > dp(6))) {
                        moved = true
                        val cancelEvent = MotionEvent.obtain(event).apply {
                            action = MotionEvent.ACTION_CANCEL
                        }
                        gestureDetector.onTouchEvent(cancelEvent)
                        cancelEvent.recycle()
                    }
                    if (moved) {
                        params.x = (initialX + dx).coerceAtLeast(0)
                        params.y = (initialY + dy).coerceAtLeast(dp(40))
                        bubbleController?.onDragDelta(stepDx, stepDy)
                        runCatching { windowManager.updateViewLayout(container, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    bubbleController?.onPressChanged(false)
                    wakeBubbleVisibility(scheduleFade = latestAssistantState is AssistantState.Idle)
                    if (!moved) {
                        gestureDetector.onTouchEvent(event)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    bubbleController?.onPressChanged(false)
                    gestureDetector.onTouchEvent(event)
                    true
                }
                else -> false
            }
        }
    }

    private fun observeBubbleStyle() {
        val repo = (application as ShanchiApp).container.settingsRepository
        serviceScope.launch {
            repo.configFlow
                .map { it.bubbleStyle }
                .distinctUntilChanged()
                .collect { style ->
                    applyBubbleStyle(style)
                }
        }
    }

    private fun applyBubbleStyle(style: BubbleStyle) {
        if (currentBubbleStyle == style && bubbleView != null) return
        val existing = bubbleView
        if (currentBubbleStyle != BubbleStyle.SIRI_ORB &&
            style != BubbleStyle.SIRI_ORB &&
            existing is MascotBubbleView
        ) {
            currentBubbleStyle = style
            existing.setMascotStyle(style)
            wakeBubbleVisibility(scheduleFade = latestAssistantState is AssistantState.Idle)
            return
        }
        currentBubbleStyle = style
        val container = rootView ?: return
        val params = layoutParams ?: return

        stopBubblePulse()
        bubbleView?.let { old ->
            old.animate().cancel()
            (old as? AssistantBubbleController)?.stopAnimation()
            container.removeView(old)
        }

        val nextBubble = createBubbleView(style)
        container.addView(nextBubble)
        bubbleView = nextBubble
        attachBubbleTouchListener(nextBubble, container, params)
        runCatching { windowManager.updateViewLayout(container, params) }
        wakeBubbleVisibility(scheduleFade = latestAssistantState is AssistantState.Idle)
    }

    private fun openShanchiApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            )
        }
        BackgroundActivityLauncher.launch(
            context = this,
            intent = intent,
            actionLabel = "mở ứng dụng Shanchi"
        )
    }

    private fun wakeBubbleVisibility(scheduleFade: Boolean) {
        inactivityFadeJob?.cancel()
        inactivityFadeJob = null
        val bubble = bubbleView ?: return
        bubble.animate().cancel()
        if (bubble.alpha < 1f) {
            bubble.animate()
                .alpha(1f)
                .setDuration(FADE_IN_DURATION_MS)
                .start()
        }
        if (scheduleFade) {
            val fadeAlpha = if (currentBubbleStyle != BubbleStyle.SIRI_ORB) {
                MASCOT_IDLE_FADE_ALPHA
            } else {
                IDLE_FADE_ALPHA
            }
            inactivityFadeJob = serviceScope.launch {
                delay(INACTIVITY_FADE_DELAY_MS)
                bubbleView?.animate()
                    ?.alpha(fadeAlpha)
                    ?.setDuration(FADE_OUT_DURATION_MS)
                    ?.start()
            }
        }
    }

    private fun observeOrchestrator() {
        val orchestrator = (application as ShanchiApp).container.orchestrator
        serviceScope.launch {
            orchestrator.audioLevel.collect { level ->
                bubbleController?.setAudioLevel(level)
            }
        }
        serviceScope.launch {
            orchestrator.state.collect { state ->
                latestAssistantState = state
                when (state) {
                    AssistantState.Idle -> {
                        stopBubblePulse()
                        updateBubbleMode(BubbleMode.IDLE)
                        statusCard?.visibility = View.GONE
                        actionRow?.visibility = View.GONE
                        wakeBubbleVisibility(scheduleFade = true)
                    }
                    is AssistantState.Listening -> {
                        wakeBubbleVisibility(scheduleFade = false)
                        startBubblePulseIfNeeded()
                        updateBubbleMode(BubbleMode.LISTENING)
                        statusCard?.visibility = View.GONE
                        actionRow?.visibility = View.GONE
                    }
                    is AssistantState.Thinking -> {
                        wakeBubbleVisibility(scheduleFade = false)
                        stopBubblePulse()
                        updateBubbleMode(BubbleMode.THINKING)
                        statusCard?.visibility = View.GONE
                        actionRow?.visibility = View.GONE
                    }
                    is AssistantState.AwaitingConfirmation -> {
                        wakeBubbleVisibility(scheduleFade = false)
                        stopBubblePulse()
                        updateBubbleMode(BubbleMode.AWAITING_CONFIRMATION)
                        statusCard?.visibility = View.VISIBLE
                        actionRow?.visibility = View.VISIBLE
                        statusText?.text = state.confirmation.prompt
                    }
                    is AssistantState.Executing -> {
                        wakeBubbleVisibility(scheduleFade = false)
                        stopBubblePulse()
                        updateBubbleMode(BubbleMode.THINKING)
                        statusCard?.visibility = View.GONE
                        actionRow?.visibility = View.GONE
                    }
                    is AssistantState.Speaking -> {
                        wakeBubbleVisibility(scheduleFade = false)
                        startBubblePulseIfNeeded()
                        updateBubbleMode(BubbleMode.SPEAKING)
                        statusCard?.visibility = View.GONE
                        actionRow?.visibility = View.GONE
                    }
                    is AssistantState.Error -> {
                        wakeBubbleVisibility(scheduleFade = false)
                        stopBubblePulse()
                        updateBubbleMode(BubbleMode.ERROR)
                        statusCard?.visibility = View.GONE
                        actionRow?.visibility = View.GONE
                    }
                }
            }
        }
    }

    private fun updateBubbleMode(mode: BubbleMode) {
        latestBubbleMode = mode
        bubbleController?.setBubbleMode(mode)
    }

    private fun observeWakeWord() {
        val controller = (application as ShanchiApp).container.wakeWordController
        serviceScope.launch {
            controller.state.collect { wakeState ->
                val text = when (wakeState) {
                    is WakeWordController.WakeWordState.Listening ->
                        "Đang chờ câu đánh thức: \"${wakeState.phrases.take(2).joinToString(", ")}\""
                    else -> getString(R.string.overlay_notification_text)
                }
                val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.notify(NOTIFICATION_ID, buildNotification(text))
            }
        }
    }

    private fun startBubblePulseIfNeeded() {
        // MascotBubbleView renders its own grounded bounce & squash physics; external scaling is only for Siri orb.
        if (currentBubbleStyle != BubbleStyle.SIRI_ORB) return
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
        private const val INACTIVITY_FADE_DELAY_MS = 5_000L
        private const val IDLE_FADE_ALPHA = 0.05f
        private const val MASCOT_IDLE_FADE_ALPHA = 0.52f
        private const val FADE_OUT_DURATION_MS = 450L
        private const val FADE_IN_DURATION_MS = 180L
        private const val MASCOT_BUBBLE_SIZE_DP = 78
        private const val ORB_BUBBLE_SIZE_DP = 64

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        @Volatile
        private var activeServiceRef: WeakReference<FloatingOverlayService>? = null

        fun activeServiceOrNull(): FloatingOverlayService? = activeServiceRef?.get()

        fun start(context: Context) {
            val intent = Intent(context, FloatingOverlayService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingOverlayService::class.java))
        }
    }
}
