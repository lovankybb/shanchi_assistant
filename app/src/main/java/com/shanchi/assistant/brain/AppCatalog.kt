package com.shanchi.assistant.brain

import android.content.Context
import android.content.Intent
import com.shanchi.assistant.execution.BackgroundActivityLauncher
import com.shanchi.assistant.execution.LaunchOutcome

data class InstalledApp(
    val packageName: String,
    val label: String,
    val normalizedLabel: String = VietnameseTextNormalizer.stripDiacritics(label)
)

object AppNameMatcher {

    /** Common Vietnamese spoken aliases mapped to candidate normalized app names / package hints. */
    private val VIETNAMESE_ALIASES: Map<String, List<String>> = mapOf(
        "ban do" to listOf("maps", "google maps", "com.google.android.apps.maps"),
        "may anh" to listOf("camera", "may anh"),
        "chup anh" to listOf("camera", "may anh"),
        "cai dat" to listOf("settings", "cai dat", "com.android.settings"),
        "tin nhan" to listOf("messages", "tin nhan", "sms"),
        "dien thoai" to listOf("phone", "dien thoai", "dialer"),
        "danh ba" to listOf("contacts", "danh ba"),
        "dong ho" to listOf("clock", "dong ho", "alarm"),
        "bao thuc" to listOf("clock", "dong ho", "alarm"),
        "lich" to listOf("calendar", "lich"),
        "may tinh" to listOf("calculator", "may tinh"),
        "bo suu tap" to listOf("gallery", "photos", "anh", "bo suu tap"),
        "thu vien anh" to listOf("gallery", "photos", "anh", "bo suu tap"),
        "anh" to listOf("photos", "gallery", "anh"),
        "trinh duyet" to listOf("chrome", "browser", "trinh duyet"),
        "ghi chu" to listOf("notes", "keep", "ghi chu"),
        "cua hang" to listOf("play store", "ch play", "com.android.vending"),
        "ch play" to listOf("play store", "com.android.vending"),
        "nhac" to listOf("youtube music", "spotify", "music", "nhac"),
        "duong" to listOf("maps", "google maps"),
        "you tube" to listOf("youtube"),
        "yu tup" to listOf("youtube"),
        "du tup" to listOf("youtube"),
        "face book" to listOf("facebook"),
        "fb" to listOf("facebook"),
        "tik tok" to listOf("tiktok"),
        "mess" to listOf("messenger"),
        "me sen go" to listOf("messenger")
    )

    fun findBestMatch(query: String, apps: List<InstalledApp>): InstalledApp? {
        val raw = VietnameseTextNormalizer.stripDiacritics(query)
        if (raw.isBlank() || apps.isEmpty()) return null

        val candidates = buildList {
            add(raw)
            VIETNAMESE_ALIASES[raw]?.let { addAll(it) }
        }

        // 1. Exact label or package name match
        for (candidate in candidates) {
            apps.firstOrNull {
                it.normalizedLabel == candidate || it.packageName.equals(candidate, ignoreCase = true)
            }?.let { return it }
        }

        // 2. Prefix match
        for (candidate in candidates) {
            apps.filter { it.normalizedLabel.startsWith(candidate) }
                .minByOrNull { it.normalizedLabel.length }
                ?.let { return it }
        }

        // 3. Contains match
        for (candidate in candidates) {
            if (candidate.length >= 2) {
                apps.filter { it.normalizedLabel.contains(candidate) }
                    .minByOrNull { it.normalizedLabel.length }
                    ?.let { return it }
            }
        }

        // 4. Token overlap scoring
        val queryTokens = raw.split(" ").filter { it.isNotBlank() }.toSet()
        var bestApp: InstalledApp? = null
        var bestScore = 0.0
        for (app in apps) {
            val appTokens = app.normalizedLabel.split(" ").filter { it.isNotBlank() }.toSet()
            if (appTokens.isEmpty()) continue
            val overlap = queryTokens.intersect(appTokens).size
            if (overlap == 0) continue
            val score = overlap.toDouble() / maxOf(queryTokens.size, appTokens.size)
            if (score > bestScore && score >= 0.5) {
                bestScore = score
                bestApp = app
            }
        }
        return bestApp
    }
}

class AppCatalog(private val context: Context) {

    @Volatile
    private var cachedApps: List<InstalledApp> = emptyList()

    fun getInstalledApps(forceRefresh: Boolean = false): List<InstalledApp> {
        if (!forceRefresh && cachedApps.isNotEmpty()) return cachedApps

        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(intent, 0)
        val apps = resolved
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == context.packageName) return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
                if (label.isBlank()) return@mapNotNull null
                InstalledApp(packageName = pkg, label = label)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }

        cachedApps = apps
        return apps
    }

    fun findApp(query: String): InstalledApp? {
        val current = getInstalledApps(forceRefresh = false)
        return AppNameMatcher.findBestMatch(query, current)
            ?: AppNameMatcher.findBestMatch(query, getInstalledApps(forceRefresh = true))
    }

    fun launchApp(app: InstalledApp): Boolean =
        launchAppDetailed(app).launched

    fun launchAppDetailed(app: InstalledApp): LaunchOutcome {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(app.packageName)
            ?: return LaunchOutcome(launched = false)
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return BackgroundActivityLauncher.launch(
            context = context,
            intent = launchIntent,
            actionLabel = "mở ${app.label}"
        )
    }
}
