package com.shanchi.assistant.execution

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.provider.Settings
import kotlin.math.roundToInt

class SystemControlExecutor(private val context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    @Volatile
    private var torchEnabled: Boolean = false

    fun adjustVolume(stream: String, action: String, levelPercent: Int?): Pair<Boolean, String> {
        val streamType = when (stream.lowercase()) {
            "ring" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            else -> AudioManager.STREAM_MUSIC
        }
        val streamLabel = when (stream.lowercase()) {
            "ring" -> "nhạc chuông"
            "alarm" -> "báo thức"
            else -> "âm thanh phương tiện"
        }

        val max = audioManager.getStreamMaxVolume(streamType).coerceAtLeast(1)

        return try {
            when (action.lowercase()) {
                "up" -> {
                    audioManager.adjustStreamVolume(
                        streamType,
                        AudioManager.ADJUST_RAISE,
                        AudioManager.FLAG_SHOW_UI
                    )
                    true to "Đã tăng âm lượng $streamLabel."
                }
                "down" -> {
                    audioManager.adjustStreamVolume(
                        streamType,
                        AudioManager.ADJUST_LOWER,
                        AudioManager.FLAG_SHOW_UI
                    )
                    true to "Đã giảm âm lượng $streamLabel."
                }
                "mute" -> {
                    audioManager.setStreamVolume(streamType, 0, AudioManager.FLAG_SHOW_UI)
                    true to "Đã tắt tiếng $streamLabel."
                }
                "set" -> {
                    val percent = (levelPercent ?: 50).coerceIn(0, 100)
                    val target = ((percent / 100f) * max).roundToInt().coerceIn(0, max)
                    audioManager.setStreamVolume(streamType, target, AudioManager.FLAG_SHOW_UI)
                    true to "Đã đặt âm lượng $streamLabel ở mức $percent%."
                }
                else -> false to "Thao tác âm lượng '$action' không hợp lệ."
            }
        } catch (_: SecurityException) {
            false to "Hệ thống không cho phép đổi âm lượng ở chế độ hiện tại (ví dụ Không làm phiền)."
        }
    }

    fun setBrightness(percent: Int): Pair<Boolean, String> {
        val clamped = percent.coerceIn(0, 100)
        if (!Settings.System.canWrite(context)) {
            val intent = Intent(Settings.ACTION_DISPLAY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            BackgroundActivityLauncher.launch(
                context = context,
                intent = intent,
                actionLabel = "mở cài đặt hiển thị"
            )
            return false to "Bạn cần cấp quyền sửa cài đặt hệ thống để chỉnh độ sáng tự động. Mình đã mở cài đặt hiển thị."
        }
        val value = ((clamped / 100f) * 255f).roundToInt().coerceIn(1, 255)
        return runCatching {
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                value
            )
            true to "Đã chỉnh độ sáng màn hình khoảng $clamped%."
        }.getOrElse {
            false to "Không thể thay đổi độ sáng màn hình."
        }
    }

    fun toggleFlashlight(enabled: Boolean?): Pair<Boolean, String> {
        val cameraId = runCatching {
            cameraManager.cameraIdList.firstOrNull { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val isBack = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                hasFlash && isBack
            }
        }.getOrNull() ?: return false to "Thiết bị không có đèn flash khả dụng."

        val target = enabled ?: !torchEnabled
        return runCatching {
            cameraManager.setTorchMode(cameraId, target)
            torchEnabled = target
            true to if (target) "Đã bật đèn pin." else "Đã tắt đèn pin."
        }.getOrElse {
            false to "Không thể điều khiển đèn pin lúc này."
        }
    }
}
