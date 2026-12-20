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
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.animation.doOnEnd
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.shanchi.assistant.R
import com.shanchi.assistant.ShanchiApp
import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.model.AssistantState
import com.shanchi.assistant.core.model.BubbleDisplayMode
import com.shanchi.assistant.core.model.BubbleStyle
import com.shanchi.assistant.execution.BackgroundActivityLauncher
import com.shanchi.assistant.service.threed.Mascot3DTextureView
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.roundToInt

class FloatingOverlayService : Service() {

    private data class OverlayAppearance(
        val style: BubbleStyle,
        val displayMode: BubbleDisplayMode,
        val sizeScale: Float
    )

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private var rootView: LinearLayout? = null
    private var bubbleView: View? = null
    private val bubbleController: AssistantBubbleController?
        get() = bubbleView as? AssistantBubbleController
    private var currentBubbleStyle: BubbleStyle = BubbleStyle.CORGI
    private var currentDisplayMode: BubbleDisplayMode = BubbleDisplayMode.DEFAULT
    private var currentSizeScale: Float = AssistantConfig.DEFAULT_BUBBLE_SIZE_SCALE
    private var latestBubbleMode: BubbleMode = BubbleMode.IDLE
    private var statusCard: LinearLayout? = null
    private var statusCardBg: GradientDrawable? = null
    private var statusText: TextView? = null
    private var actionRow: LinearLayout? = null
    private var confirmBtn: Button? = null
    private var cancelBtn: Button? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var pulseAnimator: ObjectAnimator? = null
    private var snapAnimator: ValueAnimator? = null
    private var inactivityFadeJob: Job? = null
    private var livelyPatrolJob: Job? = null
    private var livelyPatrolState: BubbleOverlayMath.LivelyPatrolState? = null
    private var isDraggingLively: Boolean = false
    private var lastLivelyTrackWidthPx: Int = 0
    private var lastLivelyMinX: Int = 0
    private var lastLivelyMaxX: Int = 0
    private var isOverlayVisible: Boolean = false
    private var isSnappedRight: Boolean = true
    private var bubbleRestingY: Int = -1

    @Volatile
    private var latestAssistantState: AssistantState = AssistantState.Idle

    @Volatile
    private var latestWakeState: WakeWordController.WakeWordState =
        WakeWordController.WakeWordState.Disabled

    @Volatile
    private var isAppInForeground: Boolean = false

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
        observeAppearance()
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
        snapAnimator?.cancel()
        snapAnimator = null
        inactivityFadeJob?.cancel()
        inactivityFadeJob = null
        livelyPatrolJob?.cancel()
        livelyPatrolJob = null
        rootView?.animate()?.cancel()
        bubbleView?.animate()?.cancel()
        bubbleController?.stopAnimation()
        serviceScope.cancel()
        updateBackdropHighlight(active = false, touchable = false)
        rootView?.let { runCatching { windowManager.removeView(it) } }
        rootView = null
        layoutParams = null
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val container = rootView ?: return
        val params = layoutParams ?: return
        when (currentDisplayMode) {
            BubbleDisplayMode.DEFAULT -> {
                params.y = computeBottomOffsetPx()
                runCatching { windowManager.updateViewLayout(container, params) }
            }
            BubbleDisplayMode.BUBBLE -> {
                snapAnimator?.cancel()
                snapAnimator = null
                applyRestingEdgeLayout()
            }
            BubbleDisplayMode.LIVELY -> {
                applyLivelyTopLayout()
                container.post {
                    if (currentDisplayMode == BubbleDisplayMode.LIVELY) {
                        applyLivelyTopLayout()
                    }
                }
            }
        }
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
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            alpha = 0f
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
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            x = 0
            y = computeBottomOffsetPx()
        }

        windowManager.addView(container, params)
        rootView = container
        bubbleView = bubble
        statusCard = card
        statusCardBg = cardBg
        statusText = tv
        actionRow = actions
        confirmBtn = confirm
        cancelBtn = cancel
        layoutParams = params
        applyContainerLayoutForMode()
        attachBubbleTouchListener(bubble)
    }

    private fun currentBubbleSizePx(): Int =
        dp(BubbleOverlayMath.bubbleSizeDp(currentDisplayMode, currentBubbleStyle, currentSizeScale))

    private fun bubbleEdgeMarginPx(): Int = dp(BUBBLE_EDGE_MARGIN_DP)

    private fun computeSafeBounds(): BubbleOverlayMath.SafeBounds {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val bounds = metrics.bounds
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            return BubbleOverlayMath.SafeBounds(
                left = insets.left,
                top = insets.top,
                right = bounds.width() - insets.right,
                bottom = bounds.height() - insets.bottom
            )
        }
        val dm = resources.displayMetrics
        @SuppressLint("DiscouragedApi")
        val statusRes = resources.getIdentifier("status_bar_height", "dimen", "android")
        val statusH = if (statusRes > 0) resources.getDimensionPixelSize(statusRes) else dp(24)
        @SuppressLint("DiscouragedApi")
        val navRes = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        val navH = if (navRes > 0) resources.getDimensionPixelSize(navRes) else 0
        return BubbleOverlayMath.SafeBounds(
            left = 0,
            top = statusH,
            right = dm.widthPixels,
            bottom = dm.heightPixels - navH
        )
    }

    private fun physicalScreenWidthPx(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.currentWindowMetrics.bounds.width()
        } else {
            resources.displayMetrics.widthPixels
        }
    }

    private fun computeBottomOffsetPx(): Int {
        val bottomInset = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(
                    WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout()
                )
                .bottom
        } else {
            @SuppressLint("DiscouragedApi")
            val resId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
            if (resId > 0) resources.getDimensionPixelSize(resId) else 0
        }
        val extraMargin = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            dp(16)
        } else {
            dp(28)
        }
        return bottomInset + extraMargin
    }

    private fun createBubbleView(style: BubbleStyle): View {
        val sizePx = currentBubbleSizePx()
        val view: View = when {
            currentDisplayMode == BubbleDisplayMode.LIVELY -> Mascot3DTextureView(this, style)
            style != BubbleStyle.SIRI_ORB -> MascotBubbleView(this, style)
            else -> GeminiSiriBubbleView(this)
        }
        view.layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
        (view as? AssistantBubbleController)?.setBubbleMode(latestBubbleMode)
        return view
    }

    private fun applyContainerLayoutForMode() {
        val container = rootView ?: return
        val card = statusCard ?: return
        val bubble = bubbleView ?: return

        val desiredCardMargin = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        val wantBubbleFirst: Boolean
        when (currentDisplayMode) {
            BubbleDisplayMode.DEFAULT -> {
                container.orientation = LinearLayout.VERTICAL
                container.gravity = Gravity.CENTER_HORIZONTAL
                desiredCardMargin.bottomMargin = dp(10)
                wantBubbleFirst = false
            }
            BubbleDisplayMode.BUBBLE -> {
                container.orientation = LinearLayout.HORIZONTAL
                container.gravity = Gravity.CENTER_VERTICAL
                if (isSnappedRight) {
                    desiredCardMargin.marginEnd = dp(6)
                    wantBubbleFirst = false
                } else {
                    desiredCardMargin.marginStart = dp(6)
                    wantBubbleFirst = true
                }
            }
            BubbleDisplayMode.LIVELY -> {
                // Mascot stays pinned at top; confirmation card expands below it.
                container.orientation = LinearLayout.VERTICAL
                container.gravity = Gravity.CENTER_HORIZONTAL
                desiredCardMargin.topMargin = dp(8)
                wantBubbleFirst = true
            }
        }
        card.layoutParams = desiredCardMargin

        val firstChild = container.getChildAt(0)
        val needsReorder = if (wantBubbleFirst) firstChild !== bubble else firstChild !== card
        if (needsReorder && container.childCount >= 2) {
            container.removeAllViews()
            if (wantBubbleFirst) {
                container.addView(bubble)
                container.addView(card)
            } else {
                container.addView(card)
                container.addView(bubble)
            }
        }
    }

    private fun applyLivelyTopLayout() {
        val container = rootView ?: return
        val params = layoutParams ?: return
        val bounds = computeSafeBounds()
        val mascotSize = currentBubbleSizePx()
        val edgeMargin = dp(LIVELY_EDGE_MARGIN_DP)
        val topY = BubbleOverlayMath.livelyTopY(bounds, dp(LIVELY_TOP_MARGIN_DP))
        val minX = BubbleOverlayMath.livelyMinX(bounds, edgeMargin)
        val maxX = BubbleOverlayMath.livelyMaxX(bounds, mascotSize, edgeMargin)

        val currentX = livelyPatrolState?.xPx?.roundToInt() ?: ((minX + maxX) / 2)
        val clampedMascotX = if (lastLivelyTrackWidthPx > 0 && lastLivelyTrackWidthPx != bounds.width) {
            BubbleOverlayMath.reconcileLivelyXForResize(
                oldX = currentX,
                oldMinX = lastLivelyMinX,
                oldMaxX = lastLivelyMaxX,
                newMinX = minX,
                newMaxX = maxX
            )
        } else {
            currentX.coerceIn(minX, maxX)
        }
        lastLivelyTrackWidthPx = bounds.width
        lastLivelyMinX = minX
        lastLivelyMaxX = maxX

        val existing = livelyPatrolState
        livelyPatrolState = existing?.copy(xPx = clampedMascotX.toFloat())
            ?: BubbleOverlayMath.LivelyPatrolState(
                xPx = clampedMascotX.toFloat(),
                direction = 1,
                isWalking = true,
                phaseRemainingSec = 3.6f,
                behavior = LivelyBehavior.STROLL,
                phaseDurationSec = 3.6f
            )

        applyContainerLayoutForMode()
        val cardVisible = statusCard?.visibility == View.VISIBLE
        val containerW = if (cardVisible && container.width > mascotSize) container.width else mascotSize
        params.gravity = Gravity.TOP or Gravity.START
        params.x = if (cardVisible) {
            BubbleOverlayMath.clampCardContainerX(clampedMascotX, mascotSize, containerW, bounds)
        } else {
            clampedMascotX - (bubbleView?.left ?: 0)
        }
        val activeYOffset = if (isConversationActive()) 0 else (livelyPatrolState?.yOffsetPx?.roundToInt() ?: 0)
        params.y = topY + activeYOffset
        runCatching { windowManager.updateViewLayout(container, params) }
    }

    private fun applyRestingEdgeLayout() {
        val container = rootView ?: return
        val params = layoutParams ?: return
        val bounds = computeSafeBounds()
        val screenW = physicalScreenWidthPx()
        val bubbleSize = currentBubbleSizePx()
        val containerH = container.height.takeIf { it > 0 } ?: bubbleSize
        if (bubbleRestingY < 0) {
            bubbleRestingY = dp(DEFAULT_BUBBLE_TOP_DP)
        }
        bubbleRestingY = BubbleOverlayMath.clampDragY(bubbleRestingY, containerH, bounds)

        applyContainerLayoutForMode()
        val edgeMargin = bubbleEdgeMarginPx()
        params.gravity = Gravity.TOP or if (isSnappedRight) Gravity.END else Gravity.START
        params.x = if (isSnappedRight) {
            (screenW - bounds.right).coerceAtLeast(0) + edgeMargin
        } else {
            bounds.left + edgeMargin
        }
        params.y = bubbleRestingY
        runCatching { windowManager.updateViewLayout(container, params) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachBubbleTouchListener(bubble: View) {
        var dragStartBubbleScreenX = 0
        var dragStartY = 0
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
                    when {
                        currentDisplayMode == BubbleDisplayMode.DEFAULT -> dismissConversationAndBubble()
                        currentDisplayMode == BubbleDisplayMode.LIVELY && isConversationActive() ->
                            dismissConversationAndBubble()
                        else -> openShanchiApp()
                    }
                    return true
                }
            }
        )

        bubble.setOnTouchListener { _, event ->
            if (currentDisplayMode == BubbleDisplayMode.DEFAULT) {
                return@setOnTouchListener when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        bubbleController?.onPressChanged(true)
                        gestureDetector.onTouchEvent(event)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        bubbleController?.onPressChanged(false)
                        gestureDetector.onTouchEvent(event)
                        true
                    }
                    else -> false
                }
            }

            if (currentDisplayMode == BubbleDisplayMode.LIVELY) {
                val container = rootView ?: return@setOnTouchListener false
                val params = layoutParams ?: return@setOnTouchListener false
                return@setOnTouchListener when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        isDraggingLively = true
                        livelyPatrolState = livelyPatrolState?.let { BubbleOverlayMath.wakeLivelyState(it) }
                        syncLivelyPatrolState()
                        dragStartBubbleScreenX = params.x + bubble.left
                        dragStartY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        lastTouchX = event.rawX
                        lastTouchY = event.rawY
                        moved = false
                        bubbleController?.onPressChanged(true)
                        gestureDetector.onTouchEvent(event)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - initialTouchX).toInt()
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
                            val bounds = computeSafeBounds()
                            val mascotSize = bubbleWidthPx(bubble)
                            val clampedX = BubbleOverlayMath.clampLivelyX(
                                candidateX = dragStartBubbleScreenX + dx,
                                mascotWidthPx = mascotSize,
                                edgeMarginPx = dp(LIVELY_EDGE_MARGIN_DP),
                                bounds = bounds
                            )
                            val topY = BubbleOverlayMath.livelyTopY(bounds, dp(LIVELY_TOP_MARGIN_DP))
                            val maxRoamPx = dp(LIVELY_TOP_ROAM_DP)
                            val clampedY = (dragStartY + dy).coerceIn(topY, topY + maxRoamPx)
                            val yOff = (clampedY - topY).toFloat()
                            livelyPatrolState = (livelyPatrolState ?: BubbleOverlayMath.LivelyPatrolState(
                                xPx = clampedX.toFloat()
                            )).copy(
                                xPx = clampedX.toFloat(),
                                isWalking = false,
                                yOffsetPx = yOff
                            )
                            val leanYaw = if (abs(stepDx) > 0.5f) {
                                (stepDx * 4f).coerceIn(-45f, 45f)
                            } else 0f
                            bubbleController?.onDragDelta(stepDx, stepDy)
                            bubbleController?.setLivelyBehavior(
                                behavior = LivelyBehavior.LOOK_AROUND,
                                walkSpeedNorm = 0f,
                                targetYawDeg = leanYaw,
                                headLookYawDeg = 0f
                            )
                            params.x = clampedX - bubble.left
                            params.y = clampedY
                            runCatching { windowManager.updateViewLayout(container, params) }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        isDraggingLively = false
                        bubbleController?.onPressChanged(false)
                        if (moved) {
                            bubbleController?.triggerLandingSettle()
                            livelyPatrolState = livelyPatrolState?.let { BubbleOverlayMath.wakeLivelyState(it) }
                        } else {
                            gestureDetector.onTouchEvent(event)
                        }
                        syncLivelyPatrolState()
                        true
                    }
                    else -> false
                }
            }

            val container = rootView ?: return@setOnTouchListener false
            val params = layoutParams ?: return@setOnTouchListener false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    snapAnimator = null
                    dragStartBubbleScreenX = switchToAbsoluteStartGravity(container, params, bubble)
                    dragStartY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    lastTouchX = event.rawX
                    lastTouchY = event.rawY
                    moved = false
                    bubbleController?.onPressChanged(true)
                    wakeBubbleVisibility(scheduleFade = shouldScheduleIdleFade())
                    gestureDetector.onTouchEvent(event)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    val stepDx = event.rawX - lastTouchX
                    val stepDy = event.rawY - lastTouchY
                    lastTouchX = event.rawX
                    lastTouchY = event.rawY

                    if (!moved && (abs(dx) > dp(6) || abs(dy) > dp(6))) {
                        moved = true
                        inactivityFadeJob?.cancel()
                        inactivityFadeJob = null
                        val cancelEvent = MotionEvent.obtain(event).apply {
                            action = MotionEvent.ACTION_CANCEL
                        }
                        gestureDetector.onTouchEvent(cancelEvent)
                        cancelEvent.recycle()
                    }
                    if (moved) {
                        val bounds = computeSafeBounds()
                        val bubbleW = bubbleWidthPx(bubble)
                        val containerH = container.height.takeIf { it > 0 } ?: bubbleW
                        val clampedBubbleX = BubbleOverlayMath.clampDragX(
                            dragStartBubbleScreenX + dx,
                            bubbleW,
                            bounds
                        )
                        val clampedY = BubbleOverlayMath.clampDragY(
                            dragStartY + dy,
                            containerH,
                            bounds
                        )
                        params.x = clampedBubbleX - bubble.left
                        params.y = clampedY
                        bubbleRestingY = clampedY
                        bubbleController?.onDragDelta(stepDx, stepDy)
                        runCatching { windowManager.updateViewLayout(container, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    bubbleController?.onPressChanged(false)
                    wakeBubbleVisibility(scheduleFade = shouldScheduleIdleFade())
                    if (moved) {
                        snapBubbleToNearestEdge(container, params, bubble)
                    } else {
                        if (isSnappedRight) {
                            applyRestingEdgeLayout()
                        }
                        gestureDetector.onTouchEvent(event)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun bubbleWidthPx(bubble: View? = bubbleView): Int =
        bubble?.width?.takeIf { it > 0 } ?: currentBubbleSizePx()

    /**
     * Converts current WindowManager params to [Gravity.TOP] | [Gravity.START] for smooth
     * horizontal dragging and returns the bubble's current left coordinate on screen.
     */
    private fun switchToAbsoluteStartGravity(
        container: LinearLayout,
        params: WindowManager.LayoutParams,
        bubble: View
    ): Int {
        val bubbleW = bubbleWidthPx(bubble)
        val startGravity = Gravity.TOP or Gravity.START
        if (params.gravity == startGravity) {
            return params.x + bubble.left
        }
        val screenW = physicalScreenWidthPx()
        val trailingPad = (container.width - bubble.right).coerceAtLeast(0)
        val bubbleScreenX = screenW - params.x - bubbleW - trailingPad
        params.gravity = startGravity
        params.x = bubbleScreenX - bubble.left
        runCatching { windowManager.updateViewLayout(container, params) }
        return bubbleScreenX
    }

    private fun snapBubbleToNearestEdge(
        container: LinearLayout,
        params: WindowManager.LayoutParams,
        bubble: View
    ) {
        snapAnimator?.cancel()
        val bounds = computeSafeBounds()
        val bubbleW = bubbleWidthPx(bubble)
        val containerH = container.height.takeIf { it > 0 } ?: bubbleW
        val currentBubbleX = if (params.gravity == (Gravity.TOP or Gravity.START)) {
            params.x + bubble.left
        } else {
            switchToAbsoluteStartGravity(container, params, bubble)
        }
        val snap = BubbleOverlayMath.computeSnapTarget(
            currentBubbleX = currentBubbleX,
            currentY = params.y,
            bubbleWidthPx = bubbleW,
            containerHeightPx = containerH,
            edgeMarginPx = bubbleEdgeMarginPx(),
            bounds = bounds
        )
        bubbleRestingY = snap.targetY
        params.y = snap.targetY

        val startContainerX = params.x
        val targetContainerX = snap.targetBubbleX - bubble.left
        if (startContainerX == targetContainerX) {
            isSnappedRight = snap.snapToRight
            applyRestingEdgeLayout()
            return
        }

        snapAnimator = ValueAnimator.ofInt(startContainerX, targetContainerX).apply {
            duration = SNAP_DURATION_MS
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { anim ->
                params.x = anim.animatedValue as Int
                runCatching { windowManager.updateViewLayout(container, params) }
            }
            doOnEnd {
                snapAnimator = null
                if (currentDisplayMode == BubbleDisplayMode.BUBBLE) {
                    isSnappedRight = snap.snapToRight
                    applyRestingEdgeLayout()
                }
            }
            start()
        }
    }

    private fun observeAppearance() {
        val repo = (application as ShanchiApp).container.settingsRepository
        serviceScope.launch {
            repo.configFlow
                .map { config ->
                    OverlayAppearance(
                        style = config.bubbleStyle,
                        displayMode = config.bubbleDisplayMode,
                        sizeScale = AssistantConfig.clampBubbleSizeScale(config.bubbleSizeScale)
                    )
                }
                .distinctUntilChanged()
                .collect { appearance ->
                    applyAppearance(appearance)
                }
        }
    }

    private fun applyAppearance(appearance: OverlayAppearance) {
        val modeChanged = currentDisplayMode != appearance.displayMode
        val sizeChanged = abs(currentSizeScale - appearance.sizeScale) > 0.001f
        val styleChanged = currentBubbleStyle != appearance.style

        currentDisplayMode = appearance.displayMode
        currentSizeScale = appearance.sizeScale

        if (styleChanged || bubbleView == null) {
            applyBubbleStyle(appearance.style)
        } else if (sizeChanged || modeChanged) {
            updateBubbleViewSize()
        }

        if (modeChanged) {
            applyDisplayModeChange()
        } else if (sizeChanged) {
            when (currentDisplayMode) {
                BubbleDisplayMode.BUBBLE -> applyRestingEdgeLayout()
                BubbleDisplayMode.LIVELY -> applyLivelyTopLayout()
                BubbleDisplayMode.DEFAULT -> Unit
            }
        }
    }

    private fun updateBubbleViewSize() {
        val bubble = bubbleView ?: return
        val container = rootView ?: return
        val sizePx = currentBubbleSizePx()
        val lp = (bubble.layoutParams as? LinearLayout.LayoutParams)
            ?: LinearLayout.LayoutParams(sizePx, sizePx)
        if (lp.width != sizePx || lp.height != sizePx) {
            lp.width = sizePx
            lp.height = sizePx
            bubble.layoutParams = lp
            bubble.requestLayout()
            layoutParams?.let { params ->
                runCatching { windowManager.updateViewLayout(container, params) }
            }
        }
    }

    private fun applyDisplayModeChange() {
        val container = rootView ?: return
        val params = layoutParams ?: return
        snapAnimator?.cancel()
        snapAnimator = null
        inactivityFadeJob?.cancel()
        inactivityFadeJob = null
        livelyPatrolJob?.cancel()
        livelyPatrolJob = null
        isDraggingLively = false
        container.animate().cancel()
        bubbleView?.animate()?.cancel()
        bubbleView?.alpha = 1f

        val needLivelyView = currentDisplayMode == BubbleDisplayMode.LIVELY
        val hasLivelyView = bubbleView is Mascot3DTextureView
        if (needLivelyView != hasLivelyView) {
            rebuildBubbleView(currentBubbleStyle)
        } else {
            updateBubbleViewSize()
        }

        applyContainerLayoutForMode()
        applyStatusCardForState(latestAssistantState)
        when (currentDisplayMode) {
            BubbleDisplayMode.DEFAULT -> {
                params.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                params.x = 0
                params.y = computeBottomOffsetPx()
                runCatching { windowManager.updateViewLayout(container, params) }
            }
            BubbleDisplayMode.BUBBLE -> {
                applyRestingEdgeLayout()
            }
            BubbleDisplayMode.LIVELY -> {
                applyLivelyTopLayout()
            }
        }
        isOverlayVisible = !computeDesiredOverlayVisibility()
        syncOverlayVisibility()
    }

    private fun applyBubbleStyle(style: BubbleStyle) {
        if (currentBubbleStyle == style && bubbleView != null) return
        val existing = bubbleView
        if (currentDisplayMode == BubbleDisplayMode.LIVELY && existing is Mascot3DTextureView) {
            currentBubbleStyle = style
            existing.setMascotStyle(style)
            updateBubbleViewSize()
            applyLivelyTopLayout()
            return
        }
        if (currentBubbleStyle != BubbleStyle.SIRI_ORB &&
            style != BubbleStyle.SIRI_ORB &&
            existing is MascotBubbleView
        ) {
            currentBubbleStyle = style
            existing.setMascotStyle(style)
            updateBubbleViewSize()
            if (currentDisplayMode == BubbleDisplayMode.BUBBLE) {
                wakeBubbleVisibility(scheduleFade = shouldScheduleIdleFade())
            }
            return
        }
        rebuildBubbleView(style)
    }

    private fun rebuildBubbleView(style: BubbleStyle) {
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
        val insertIndex = when {
            currentDisplayMode == BubbleDisplayMode.BUBBLE && !isSnappedRight -> 0
            currentDisplayMode == BubbleDisplayMode.LIVELY -> 0
            else -> container.childCount
        }
        container.addView(nextBubble, insertIndex)
        bubbleView = nextBubble
        applyContainerLayoutForMode()
        attachBubbleTouchListener(nextBubble)
        if (!isOverlayVisible) {
            (nextBubble as? AssistantBubbleController)?.stopAnimation()
        }
        runCatching { windowManager.updateViewLayout(container, params) }
        if (currentDisplayMode == BubbleDisplayMode.BUBBLE && isOverlayVisible) {
            wakeBubbleVisibility(scheduleFade = shouldScheduleIdleFade())
        }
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

    private fun shouldScheduleIdleFade(): Boolean =
        currentDisplayMode == BubbleDisplayMode.BUBBLE &&
            latestAssistantState is AssistantState.Idle &&
            latestWakeState !is WakeWordController.WakeWordState.WakeTriggered

    private fun wakeBubbleVisibility(scheduleFade: Boolean) {
        inactivityFadeJob?.cancel()
        inactivityFadeJob = null
        if (currentDisplayMode != BubbleDisplayMode.BUBBLE) return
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

    private fun dismissConversationAndBubble() {
        val container = (application as ShanchiApp).container
        container.wakeWordController.cancelPendingWake()
        container.orchestrator.cancelActive()
        latestAssistantState = AssistantState.Idle
        if (latestWakeState is WakeWordController.WakeWordState.WakeTriggered) {
            latestWakeState = WakeWordController.WakeWordState.PausedForAssistant
        }
        statusCard?.visibility = View.GONE
        actionRow?.visibility = View.GONE
        syncOverlayVisibility()
    }

    private fun isConversationActive(): Boolean =
        (latestAssistantState !is AssistantState.Idle) ||
            (latestWakeState is WakeWordController.WakeWordState.WakeTriggered)

    private fun computeDesiredOverlayVisibility(): Boolean {
        if (isAppInForeground) return false
        return when (currentDisplayMode) {
            BubbleDisplayMode.DEFAULT -> isConversationActive()
            BubbleDisplayMode.BUBBLE, BubbleDisplayMode.LIVELY -> true
        }
    }

    private fun syncOverlayVisibility() {
        val container = rootView ?: return
        val shouldShow = computeDesiredOverlayVisibility()
        if (shouldShow == isOverlayVisible) {
            if (shouldShow && currentDisplayMode == BubbleDisplayMode.BUBBLE) {
                wakeBubbleVisibility(scheduleFade = shouldScheduleIdleFade())
            }
            syncLivelyPatrolState()
            return
        }
        isOverlayVisible = shouldShow

        container.animate().cancel()
        if (shouldShow) {
            val useDimBackdrop = currentDisplayMode == BubbleDisplayMode.DEFAULT
            updateBackdropHighlight(active = useDimBackdrop, touchable = true)
            container.visibility = View.VISIBLE
            bubbleController?.startAnimation()
            if (latestWakeState is WakeWordController.WakeWordState.WakeTriggered) {
                bubbleController?.triggerHappyReaction()
            }
            when (currentDisplayMode) {
                BubbleDisplayMode.DEFAULT -> {
                    container.alpha = 0f
                    container.scaleX = 0.78f
                    container.scaleY = 0.78f
                    container.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(SHOW_DURATION_MS)
                        .setInterpolator(OvershootInterpolator(1.25f))
                        .start()
                }
                BubbleDisplayMode.BUBBLE -> {
                    container.alpha = 1f
                    container.scaleX = 1f
                    container.scaleY = 1f
                    applyRestingEdgeLayout()
                    wakeBubbleVisibility(scheduleFade = shouldScheduleIdleFade())
                }
                BubbleDisplayMode.LIVELY -> {
                    container.alpha = 1f
                    container.scaleX = 1f
                    container.scaleY = 1f
                    bubbleView?.alpha = 1f
                    applyLivelyTopLayout()
                }
            }
        } else {
            stopBubblePulse()
            inactivityFadeJob?.cancel()
            inactivityFadeJob = null
            livelyPatrolJob?.cancel()
            livelyPatrolJob = null
            updateBackdropHighlight(active = false, touchable = false)
            if (currentDisplayMode == BubbleDisplayMode.DEFAULT) {
                container.animate()
                    .alpha(0f)
                    .scaleX(0.84f)
                    .scaleY(0.84f)
                    .setDuration(HIDE_DURATION_MS)
                    .withEndAction {
                        if (!isOverlayVisible) {
                            container.visibility = View.GONE
                            bubbleController?.stopAnimation()
                        }
                    }
                    .start()
            } else {
                container.visibility = View.GONE
                bubbleController?.stopAnimation()
            }
        }
        syncLivelyPatrolState()
    }

    private fun syncLivelyPatrolState() {
        val shouldPatrol = currentDisplayMode == BubbleDisplayMode.LIVELY &&
            isOverlayVisible &&
            !isDraggingLively &&
            !isConversationActive()

        if (!shouldPatrol) {
            livelyPatrolJob?.cancel()
            livelyPatrolJob = null
            if (currentDisplayMode == BubbleDisplayMode.LIVELY && !isDraggingLively) {
                if (isConversationActive()) {
                    livelyPatrolState = livelyPatrolState?.let { BubbleOverlayMath.wakeLivelyState(it) }
                    bubbleController?.setLivelyBehavior(
                        behavior = LivelyBehavior.LOOK_AROUND,
                        walkSpeedNorm = 0f,
                        targetYawDeg = 0f,
                        headLookYawDeg = 0f
                    )
                } else {
                    livelyPatrolState = livelyPatrolState?.copy(isWalking = false, yOffsetPx = 0f)
                    bubbleController?.setLivelyBehavior(
                        behavior = LivelyBehavior.SIT_REST,
                        walkSpeedNorm = 0f,
                        targetYawDeg = 0f,
                        headLookYawDeg = 0f
                    )
                }
                rootView?.post {
                    if (currentDisplayMode == BubbleDisplayMode.LIVELY) {
                        applyLivelyTopLayout()
                    }
                }
            }
            return
        }

        if (livelyPatrolJob?.isActive == true) return
        livelyPatrolJob = serviceScope.launch {
            var lastMs = SystemClock.uptimeMillis()
            while (isActive) {
                delay(LIVELY_PATROL_STEP_MS)
                if (currentDisplayMode != BubbleDisplayMode.LIVELY ||
                    !isOverlayVisible ||
                    isDraggingLively ||
                    isConversationActive()
                ) {
                    break
                }

                val nowMs = SystemClock.uptimeMillis()
                val dt = ((nowMs - lastMs) / 1000f).coerceIn(0.001f, 0.1f)
                lastMs = nowMs

                val container = rootView ?: continue
                val params = layoutParams ?: continue
                val bounds = computeSafeBounds()
                val mascotSize = currentBubbleSizePx()
                val edgeMargin = dp(LIVELY_EDGE_MARGIN_DP)
                val minX = BubbleOverlayMath.livelyMinX(bounds, edgeMargin).toFloat()
                val maxX = BubbleOverlayMath.livelyMaxX(bounds, mascotSize, edgeMargin).toFloat()
                val topY = BubbleOverlayMath.livelyTopY(bounds, dp(LIVELY_TOP_MARGIN_DP))

                val current = livelyPatrolState ?: BubbleOverlayMath.LivelyPatrolState(
                    xPx = (minX + maxX) / 2f,
                    direction = 1,
                    isWalking = true,
                    phaseRemainingSec = 3.6f,
                    behavior = LivelyBehavior.STROLL,
                    phaseDurationSec = 3.6f
                )
                val next = BubbleOverlayMath.stepLivelyBehavior(
                    state = current,
                    dtSec = dt,
                    minX = minX,
                    maxX = maxX,
                    baseSpeedPxPerSec = dp(LIVELY_WALK_SPEED_DP_PER_SEC).toFloat(),
                    maxTopRoamPx = dp(LIVELY_TOP_ROAM_DP).toFloat()
                )
                livelyPatrolState = next

                val walkNorm = when (next.behavior) {
                    LivelyBehavior.STROLL -> 1.0f
                    LivelyBehavior.TROT -> 1.55f
                    LivelyBehavior.HOP_STEP -> 1.25f
                    LivelyBehavior.LOOK_AROUND,
                    LivelyBehavior.SIT_REST,
                    LivelyBehavior.NAP,
                    LivelyBehavior.WAVE_GREET -> 0f
                }
                val targetYaw = if (next.isWalking) {
                    val yawMag = if (next.behavior == LivelyBehavior.TROT) {
                        LIVELY_WALK_YAW_DEG + 6f
                    } else {
                        LIVELY_WALK_YAW_DEG
                    }
                    if (next.direction >= 0) yawMag else -yawMag
                } else {
                    0f
                }
                bubbleController?.setLivelyBehavior(
                    behavior = next.behavior,
                    walkSpeedNorm = walkNorm,
                    targetYawDeg = targetYaw,
                    headLookYawDeg = next.lookYawDeg
                )

                val nextScreenX = next.xPx.roundToInt() - (bubbleView?.left ?: 0)
                val nextScreenY = topY + next.yOffsetPx.roundToInt()
                if (params.x != nextScreenX || params.y != nextScreenY) {
                    params.x = nextScreenX
                    params.y = nextScreenY
                    runCatching { windowManager.updateViewLayout(container, params) }
                }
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
                    }
                    is AssistantState.Listening -> {
                        startBubblePulseIfNeeded()
                        updateBubbleMode(BubbleMode.LISTENING)
                    }
                    is AssistantState.Thinking -> {
                        stopBubblePulse()
                        updateBubbleMode(BubbleMode.THINKING)
                    }
                    is AssistantState.AwaitingConfirmation -> {
                        stopBubblePulse()
                        updateBubbleMode(BubbleMode.AWAITING_CONFIRMATION)
                    }
                    is AssistantState.Executing -> {
                        stopBubblePulse()
                        updateBubbleMode(BubbleMode.THINKING)
                    }
                    is AssistantState.Speaking -> {
                        startBubblePulseIfNeeded()
                        updateBubbleMode(BubbleMode.SPEAKING)
                    }
                    is AssistantState.Error -> {
                        stopBubblePulse()
                        updateBubbleMode(BubbleMode.ERROR)
                    }
                }
                applyStatusCardForState(state)
                syncOverlayVisibility()
                if (currentDisplayMode == BubbleDisplayMode.LIVELY && isOverlayVisible) {
                    rootView?.post {
                        if (currentDisplayMode == BubbleDisplayMode.LIVELY) {
                            applyLivelyTopLayout()
                        }
                    }
                }
            }
        }
    }

    private fun applyStatusCardForState(state: AssistantState) {
        val card = statusCard ?: return
        val tv = statusText ?: return
        val actions = actionRow ?: return
        val bg = statusCardBg

        if (state is AssistantState.AwaitingConfirmation) {
            bg?.apply {
                setColor(Color.parseColor("#FAFFFFFF"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor("#F59E0B"))
            }
            card.setPadding(dp(14), dp(10), dp(14), dp(10))
            tv.maxLines = Int.MAX_VALUE
            tv.ellipsize = null
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            tv.setTextColor(Color.parseColor("#0F172A"))
            tv.text = state.confirmation.prompt
            card.visibility = View.VISIBLE
            actions.visibility = View.VISIBLE
            return
        }

        actions.visibility = View.GONE
        card.visibility = View.GONE
    }

    private fun updateBackdropHighlight(active: Boolean, touchable: Boolean = active) {
        val container = rootView ?: return
        val params = layoutParams ?: return
        params.flags = if (touchable) {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        if (active) {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_DIM_BEHIND
            params.dimAmount = ACTIVE_DIM_AMOUNT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val blurEnabled = runCatching { windowManager.isCrossWindowBlurEnabled }
                    .getOrDefault(false)
                if (blurEnabled) {
                    params.flags = params.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                    params.blurBehindRadius = dp(10)
                } else {
                    params.flags = params.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
                    params.blurBehindRadius = 0
                }
            }
        } else {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv()
            params.dimAmount = 0f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                params.flags = params.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
                params.blurBehindRadius = 0
            }
        }
        runCatching { windowManager.updateViewLayout(container, params) }
    }

    private fun updateBubbleMode(mode: BubbleMode) {
        latestBubbleMode = mode
        bubbleController?.setBubbleMode(mode)
    }

    private fun observeWakeWord() {
        val controller = (application as ShanchiApp).container.wakeWordController
        isAppInForeground = controller.isAppForeground.value
        serviceScope.launch {
            controller.isAppForeground.collect { inForeground ->
                isAppInForeground = inForeground
                syncOverlayVisibility()
            }
        }
        serviceScope.launch {
            controller.state.collect { wakeState ->
                latestWakeState = wakeState
                syncOverlayVisibility()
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
        private const val SHOW_DURATION_MS = 240L
        private const val HIDE_DURATION_MS = 180L
        private const val SNAP_DURATION_MS = 240L
        private const val INACTIVITY_FADE_DELAY_MS = 5_000L
        private const val IDLE_FADE_ALPHA = 0.05f
        private const val MASCOT_IDLE_FADE_ALPHA = 0.52f
        private const val FADE_OUT_DURATION_MS = 450L
        private const val FADE_IN_DURATION_MS = 180L
        private const val BUBBLE_EDGE_MARGIN_DP = 12
        private const val DEFAULT_BUBBLE_TOP_DP = 220
        private const val LIVELY_EDGE_MARGIN_DP = 8
        private const val LIVELY_TOP_MARGIN_DP = 2
        private const val LIVELY_TOP_ROAM_DP = 14
        private const val LIVELY_PATROL_STEP_MS = 33L
        private const val LIVELY_WALK_SPEED_DP_PER_SEC = 34
        private const val LIVELY_WALK_YAW_DEG = 38f
        private const val ACTIVE_DIM_AMOUNT = 0.42f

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
