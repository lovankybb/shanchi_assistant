package com.shanchi.assistant.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppCatalogMatcherTest {

    private val sampleApps = listOf(
        InstalledApp("com.google.android.youtube", "YouTube"),
        InstalledApp("com.zing.zalo", "Zalo"),
        InstalledApp("com.google.android.apps.maps", "Maps"),
        InstalledApp("com.android.settings", "Settings"),
        InstalledApp("com.android.camera", "Camera"),
        InstalledApp("com.spotify.music", "Spotify")
    )

    @Test
    fun matchesVietnameseAliases() {
        assertEquals("com.google.android.apps.maps", AppNameMatcher.findBestMatch("bản đồ", sampleApps)?.packageName)
        assertEquals("com.android.camera", AppNameMatcher.findBestMatch("máy ảnh", sampleApps)?.packageName)
        assertEquals("com.android.settings", AppNameMatcher.findBestMatch("cài đặt", sampleApps)?.packageName)
    }

    @Test
    fun matchesExactAndDiacriticFreeNames() {
        assertEquals("com.google.android.youtube", AppNameMatcher.findBestMatch("youtube", sampleApps)?.packageName)
        assertEquals("com.zing.zalo", AppNameMatcher.findBestMatch("Zalo", sampleApps)?.packageName)
        assertEquals("com.google.android.youtube", AppNameMatcher.findBestMatch("du tup", sampleApps)?.packageName)
    }

    @Test
    fun returnsNullForUnknownApp() {
        assertNull(AppNameMatcher.findBestMatch("ung dung khong ton tai xyz", sampleApps))
    }
}
