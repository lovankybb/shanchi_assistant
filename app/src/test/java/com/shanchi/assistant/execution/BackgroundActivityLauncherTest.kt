package com.shanchi.assistant.execution

import org.junit.Assert.assertEquals
import org.junit.Test

class BackgroundActivityLauncherTest {

    @Test
    fun resolveStrategyPrefersForegroundWhenAppVisible() {
        assertEquals(
            BackgroundLaunchStrategy.FOREGROUND,
            BackgroundActivityLauncher.resolveStrategy(
                isForeground = true,
                hasAccessibility = true,
                canDrawOverlays = true
            )
        )
        assertEquals(
            BackgroundLaunchStrategy.FOREGROUND,
            BackgroundActivityLauncher.resolveStrategy(
                isForeground = true,
                hasAccessibility = false,
                canDrawOverlays = false
            )
        )
    }

    @Test
    fun resolveStrategyPrefersAccessibilityThenOverlayInBackground() {
        assertEquals(
            BackgroundLaunchStrategy.ACCESSIBILITY_SERVICE,
            BackgroundActivityLauncher.resolveStrategy(
                isForeground = false,
                hasAccessibility = true,
                canDrawOverlays = true
            )
        )
        assertEquals(
            BackgroundLaunchStrategy.ACCESSIBILITY_SERVICE,
            BackgroundActivityLauncher.resolveStrategy(
                isForeground = false,
                hasAccessibility = true,
                canDrawOverlays = false
            )
        )
        assertEquals(
            BackgroundLaunchStrategy.OVERLAY_PRIVILEGED,
            BackgroundActivityLauncher.resolveStrategy(
                isForeground = false,
                hasAccessibility = false,
                canDrawOverlays = true
            )
        )
    }

    @Test
    fun resolveStrategyBlocksAndPostsNotificationWhenNoBackgroundPrivilege() {
        assertEquals(
            BackgroundLaunchStrategy.BLOCKED_POST_NOTIFICATION,
            BackgroundActivityLauncher.resolveStrategy(
                isForeground = false,
                hasAccessibility = false,
                canDrawOverlays = false
            )
        )
    }
}
