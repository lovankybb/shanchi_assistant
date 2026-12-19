package com.shanchi.assistant.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.shanchi.assistant.R
import com.shanchi.assistant.ShanchiApp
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

class WakeWordService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            stopSelf()
            return
        }

        createNotificationChannel()
        startForegroundSafely(buildNotification(getString(R.string.wake_notification_text, "Trợ lý đâu")))

        val controller = (application as ShanchiApp).container.wakeWordController
        _isRunning.value = true
        controller.setWakeServiceActive(true)

        serviceScope.launch {
            controller.state.collect { wakeState ->
                val text = when (wakeState) {
                    is WakeWordController.WakeWordState.Listening -> {
                        val preview = wakeState.phrases.take(2).joinToString(", ")
                        getString(R.string.wake_notification_text, preview)
                    }
                    is WakeWordController.WakeWordState.WakeTriggered ->
                        "Đã nhận \"${wakeState.phrase}\" — đang thu lệnh..."
                    WakeWordController.WakeWordState.PausedForAssistant ->
                        "Đang xử lý mệnh lệnh..."
                    WakeWordController.WakeWordState.LoadingModel ->
                        "Đang nạp mô hình nhận diện offline..."
                    else -> "Đang chuẩn bị lắng nghe..."
                }
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, buildNotification(text))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            val container = (application as ShanchiApp).container
            serviceScope.launch {
                container.settingsRepository.updateConfig { it.copy(wakeWordEnabled = false) }
                stopSelf()
            }
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        _isRunning.value = false
        (application as ShanchiApp).container.wakeWordController.setWakeServiceActive(false)
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundSafely(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.wake_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.wake_channel_description)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, WakeWordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shanchi_mic)
            .setContentTitle(getString(R.string.wake_notification_title))
            .setContentText(contentText)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, getString(R.string.action_stop_wake_word), stopIntent)
            .build()
    }

    companion object {
        const val ACTION_START = "com.shanchi.assistant.action.START_WAKE_WORD"
        const val ACTION_STOP = "com.shanchi.assistant.action.STOP_WAKE_WORD"
        private const val CHANNEL_ID = "shanchi_wake_channel"
        private const val NOTIFICATION_ID = 1002

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, WakeWordService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WakeWordService::class.java))
        }
    }
}
