package com.shanchi.assistant.execution.accessibility

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

class ShanchiAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        AccessibilityBridge.onServiceConnected(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Phase 1 only uses global actions.
        // Phase 2 will inspect window state/content events for UI automation.
    }

    override fun onInterrupt() {
        // No continuous feedback stream to interrupt.
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        AccessibilityBridge.onServiceDisconnected()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        AccessibilityBridge.onServiceDisconnected()
        super.onDestroy()
    }
}
