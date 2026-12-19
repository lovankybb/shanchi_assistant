package com.shanchi.assistant.execution.accessibility

import android.accessibilityservice.AccessibilityService
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference

object AccessibilityBridge {

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    @Volatile
    private var serviceRef: WeakReference<ShanchiAccessibilityService>? = null

    fun onServiceConnected(service: ShanchiAccessibilityService) {
        serviceRef = WeakReference(service)
        _isConnected.value = true
    }

    fun onServiceDisconnected() {
        serviceRef?.clear()
        serviceRef = null
        _isConnected.value = false
    }

    fun performGlobalAction(actionKey: String): Pair<Boolean, String> {
        val service = serviceRef?.get()
            ?: return false to "Bạn chưa bật quyền Trợ năng (Accessibility) cho Shanchi Assistant."

        val actionId = when (actionKey.lowercase()) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            "screenshot" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT
                } else {
                    return false to "Thiết bị Android này chưa hỗ trợ chụp màn hình qua Trợ năng."
                }
            }
            "lock_screen" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
                } else {
                    return false to "Thiết bị Android này chưa hỗ trợ khóa màn hình qua Trợ năng."
                }
            }
            else -> return false to "Thao tác điều hướng '$actionKey' không được hỗ trợ."
        }

        val ok = runCatching { service.performGlobalAction(actionId) }.getOrDefault(false)
        val label = when (actionKey.lowercase()) {
            "back" -> "Đã quay lại."
            "home" -> "Đã về màn hình chính."
            "recents" -> "Đã mở đa nhiệm."
            "notifications" -> "Đã mở thanh thông báo."
            "quick_settings" -> "Đã mở cài đặt nhanh."
            "screenshot" -> "Đã chụp màn hình."
            "lock_screen" -> "Đã khóa màn hình."
            else -> "Đã thực hiện."
        }
        return if (ok) true to label else false to "Không thực hiện được thao tác $actionKey."
    }

    /**
     * Phase 2 extension hook: capture simplified screen node tree for UI automation agent.
     */
    fun getServiceForAutomation(): ShanchiAccessibilityService? = serviceRef?.get()
}
