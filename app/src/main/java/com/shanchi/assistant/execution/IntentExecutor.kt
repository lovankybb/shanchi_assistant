package com.shanchi.assistant.execution

import android.Manifest
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.net.URLEncoder

class IntentExecutor(private val context: Context) {

    fun setAlarm(hour: Int, minute: Int, label: String?): Boolean =
        setAlarmDetailed(hour, minute, label).launched

    fun setAlarmDetailed(hour: Int, minute: Int, label: String?): LaunchOutcome {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
            putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            if (!label.isNullOrBlank()) {
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafely(intent, "đặt báo thức")
    }

    fun setTimer(seconds: Int, label: String?): Boolean =
        setTimerDetailed(seconds, label).launched

    fun setTimerDetailed(seconds: Int, label: String?): LaunchOutcome {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds.coerceAtLeast(1))
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            if (!label.isNullOrBlank()) {
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafely(intent, "đặt hẹn giờ")
    }

    fun webSearch(query: String): Boolean =
        webSearchDetailed(query).launched

    fun webSearchDetailed(query: String): LaunchOutcome {
        val searchIntent = Intent(Intent.ACTION_WEB_SEARCH).apply {
            putExtra(SearchManager.QUERY, query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val searchOutcome = startSafely(searchIntent, "tìm kiếm '$query'")
        if (searchOutcome.launched || searchOutcome.blockedByBackgroundRestriction) {
            return searchOutcome
        }

        val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
        val browserIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/search?q=$encoded")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return startSafely(browserIntent, "tìm kiếm '$query'")
    }

    fun dial(number: String, directCall: Boolean): Pair<Boolean, String> {
        val sanitized = number.replace(Regex("[^0-9+*#]"), "")
        if (sanitized.isBlank()) {
            return false to "Mình chưa có số điện thoại hợp lệ để gọi."
        }
        val uri = Uri.parse("tel:${Uri.encode(sanitized)}")
        val hasCallPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        return if (directCall && hasCallPerm) {
            val outcome = startSafely(
                Intent(Intent.ACTION_CALL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                "gọi $sanitized"
            )
            when {
                outcome.launched -> true to "Đang gọi $sanitized."
                outcome.userMessage != null -> false to outcome.userMessage
                else -> false to "Không thể thực hiện cuộc gọi."
            }
        } else {
            val outcome = startSafely(
                Intent(Intent.ACTION_DIAL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                "mở quay số $sanitized"
            )
            when {
                outcome.launched -> true to "Đã mở màn hình quay số $sanitized."
                outcome.userMessage != null -> false to outcome.userMessage
                else -> false to "Không mở được trình quay số."
            }
        }
    }

    fun draftSms(phoneNumber: String?, message: String): Boolean =
        draftSmsDetailed(phoneNumber, message).launched

    fun draftSmsDetailed(phoneNumber: String?, message: String): LaunchOutcome {
        val target = phoneNumber?.replace(Regex("[^0-9+*#]"), "").orEmpty()
        val uri = if (target.isNotBlank()) Uri.parse("smsto:$target") else Uri.parse("smsto:")
        val intent = Intent(Intent.ACTION_SENDTO, uri).apply {
            putExtra("sms_body", message)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafely(intent, "soạn tin nhắn")
    }

    fun openSettingsPanel(panel: String): Pair<Boolean, String> {
        val action = when (panel.lowercase()) {
            "wifi" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Settings.Panel.ACTION_WIFI
            } else {
                Settings.ACTION_WIFI_SETTINGS
            }
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "airplane" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "sound" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Settings.Panel.ACTION_VOLUME
            } else {
                Settings.ACTION_SOUND_SETTINGS
            }
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "battery" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        val outcome = startSafely(
            Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            "mở cài đặt $panel"
        )
        return when {
            outcome.launched -> true to "Đã mở bảng cài đặt $panel."
            outcome.userMessage != null -> false to outcome.userMessage
            else -> false to "Không mở được phần cài đặt $panel."
        }
    }

    private fun startSafely(intent: Intent, actionLabel: String): LaunchOutcome =
        BackgroundActivityLauncher.launch(
            context = context,
            intent = intent,
            actionLabel = actionLabel
        )
}
