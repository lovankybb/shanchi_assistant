package com.shanchi.assistant.execution

import android.Manifest
import android.app.ActivityOptions
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.shanchi.assistant.R
import com.shanchi.assistant.execution.accessibility.AccessibilityBridge
import com.shanchi.assistant.service.FloatingOverlayService
import java.util.concurrent.atomic.AtomicInteger

enum class BackgroundLaunchStrategy {
    FOREGROUND,
    ACCESSIBILITY_SERVICE,
    OVERLAY_PRIVILEGED,
    BLOCKED_POST_NOTIFICATION
}

data class LaunchOutcome(
    val launched: Boolean,
    val blockedByBackgroundRestriction: Boolean = false,
    val notificationPosted: Boolean = false,
    val userMessage: String? = null
)

object BackgroundActivityLauncher {

    private const val TAG = "ShanchiBgLaunch"
    private const val ACTION_CHANNEL_ID = "shanchi_action_channel"
    private const val ACTION_CHANNEL_NAME = "Thực thi lệnh khi chạy nền"
    private val requestCodeSeq = AtomicInteger(1000)

    fun resolveStrategy(
        isForeground: Boolean,
        hasAccessibility: Boolean,
        canDrawOverlays: Boolean
    ): BackgroundLaunchStrategy = when {
        isForeground -> BackgroundLaunchStrategy.FOREGROUND
        hasAccessibility -> BackgroundLaunchStrategy.ACCESSIBILITY_SERVICE
        canDrawOverlays -> BackgroundLaunchStrategy.OVERLAY_PRIVILEGED
        else -> BackgroundLaunchStrategy.BLOCKED_POST_NOTIFICATION
    }

    fun launch(
        context: Context,
        intent: Intent,
        actionLabel: String
    ): LaunchOutcome {
        val launchIntent = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val accessibilityService = AccessibilityBridge.getServiceForAutomation()
        val strategy = resolveStrategy(
            isForeground = AppForegroundTracker.isForeground,
            hasAccessibility = accessibilityService != null,
            canDrawOverlays = Settings.canDrawOverlays(context)
        )

        return when (strategy) {
            BackgroundLaunchStrategy.FOREGROUND -> startDirect(context, launchIntent)

            BackgroundLaunchStrategy.ACCESSIBILITY_SERVICE -> {
                val service = accessibilityService ?: return startDirect(context, launchIntent)
                startDirect(service, launchIntent)
            }

            BackgroundLaunchStrategy.OVERLAY_PRIVILEGED -> {
                val launchContext = FloatingOverlayService.activeServiceOrNull() ?: context
                startWithOverlayPrivilege(launchContext, launchIntent)
            }

            BackgroundLaunchStrategy.BLOCKED_POST_NOTIFICATION -> {
                val posted = postActionNotification(context, launchIntent, actionLabel)
                val msg = if (posted) {
                    "Android chặn tự động $actionLabel khi chạy nền. Hãy chạm vào thông báo vừa hiện, hoặc bật quyền Trợ năng / Bong bóng nổi cho Shanchi."
                } else {
                    "Android chặn tự động $actionLabel khi chạy nền. Hãy bật quyền Trợ năng hoặc Bong bóng nổi trong Shanchi để thực thi lệnh dưới nền."
                }
                Log.w(TAG, "Background launch blocked for '$actionLabel' (notificationPosted=$posted)")
                LaunchOutcome(
                    launched = false,
                    blockedByBackgroundRestriction = true,
                    notificationPosted = posted,
                    userMessage = msg
                )
            }
        }
    }

    private fun startDirect(context: Context, intent: Intent): LaunchOutcome =
        try {
            context.startActivity(intent)
            LaunchOutcome(launched = true)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No activity found for intent=${intent.action}", e)
            LaunchOutcome(launched = false)
        } catch (e: SecurityException) {
            Log.w(TAG, "SecurityException starting activity=${intent.action}", e)
            LaunchOutcome(launched = false)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed starting activity=${intent.action}", t)
            LaunchOutcome(launched = false)
        }

    private fun startWithOverlayPrivilege(context: Context, intent: Intent): LaunchOutcome {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val sent = try {
                val pendingIntent = PendingIntent.getActivity(
                    context,
                    requestCodeSeq.getAndIncrement(),
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                val balMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
                } else {
                    @Suppress("DEPRECATION")
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                }
                val options = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(balMode)
                pendingIntent.send(context, 0, null, null, null, null, options.toBundle())
                true
            } catch (e: ActivityNotFoundException) {
                Log.w(TAG, "No activity found for PendingIntent=${intent.action}", e)
                return LaunchOutcome(launched = false)
            } catch (t: Throwable) {
                Log.w(TAG, "PendingIntent BAL launch failed, falling back to startActivity", t)
                false
            }
            if (sent) return LaunchOutcome(launched = true)
        }
        return startDirect(context, intent)
    }

    private fun postActionNotification(
        context: Context,
        intent: Intent,
        actionLabel: String
    ): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hasNotifPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasNotifPerm) return false
        }

        return runCatching {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                ACTION_CHANNEL_ID,
                ACTION_CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Hiển thị lối tắt chạm 1 lần khi hệ thống chặn mở ứng dụng tự động từ nền."
            }
            manager.createNotificationChannel(channel)

            val id = requestCodeSeq.getAndIncrement()
            val pendingIntent = PendingIntent.getActivity(
                context,
                id,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val notification = NotificationCompat.Builder(context, ACTION_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_shanchi_mic)
                .setContentTitle("Chạm để $actionLabel")
                .setContentText("Bật Trợ năng hoặc Bong bóng nổi để Shanchi tự mở khi chạy nền.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()

            manager.notify(id, notification)
            true
        }.getOrDefault(false)
    }
}
