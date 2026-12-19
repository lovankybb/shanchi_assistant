package com.shanchi.assistant.brain

import com.shanchi.assistant.core.model.PlanSource
import com.shanchi.assistant.core.model.ToolCall
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Deterministic, offline, low-latency router for clear Vietnamese/English voice commands.
 * Returns null for complex, ambiguous, or multi-step requests so they fall back to Cloud LLM.
 */
class FastLocalRouter {

    private val compoundMarkers = listOf(" roi ", " sau do ", " xong ", " va mo ", " va bat ", " va tat ", " then ", " and then ")

    fun tryRoute(rawTranscript: String): ToolCall? {
        val originalNormalized = VietnameseTextNormalizer.normalize(rawTranscript)
        val ascii = VietnameseTextNormalizer.stripDiacritics(rawTranscript)
        if (ascii.isBlank()) return null

        // Let the LLM plan compound / multi-step or context-dependent follow-up instructions
        val padded = " $ascii "
        if (compoundMarkers.any { padded.contains(it) }) return null
        if (hasContextualReference(padded)) return null

        // 1. Flashlight
        if (Regex("^(bat|mo|turn on)\\s+(den pin|den flash|flashlight|flash)$").matches(ascii)) {
            return localCall("toggle_flashlight", buildJsonObject { put("enabled", true) })
        }
        if (Regex("^(tat|turn off)\\s+(den pin|den flash|flashlight|flash)$").matches(ascii)) {
            return localCall("toggle_flashlight", buildJsonObject { put("enabled", false) })
        }

        // 2. Global Accessibility navigation actions
        routeGlobalAction(ascii)?.let { return it }

        // 3. Volume controls
        routeVolume(ascii)?.let { return it }

        // 4. Brightness controls
        routeBrightness(ascii)?.let { return it }

        // 5. Settings panels (Android 10+ restricts direct Wi-Fi/BT toggles)
        routeSettingsPanel(ascii)?.let { return it }

        // 6. Simple timer
        Regex("^(hen gio|dat hen gio|dem nguoc|set timer)\\s+(.+)$").find(ascii)?.let { match ->
            val seconds = VietnameseTextNormalizer.parseDurationSeconds(match.groupValues[2])
            if (seconds != null && seconds > 0) {
                return localCall("set_timer", buildJsonObject { put("seconds", seconds) })
            }
        }

        // 7. Simple alarm (e.g., "đặt báo thức 7 giờ 30", "báo thức 6 giờ rưỡi")
        Regex("^(dat )?(bao thuc|set alarm)\\s*(luc|vao luc|at)?\\s*(.+)$").find(ascii)?.let { match ->
            parseAlarmTime(match.groupValues[4])?.let { (hour, minute) ->
                return localCall(
                    "set_alarm",
                    buildJsonObject {
                        put("hour", hour)
                        put("minute", minute)
                    }
                )
            }
        }

        // 8. Web search (explicit)
        Regex("^(tim kiem|tim tren mang|google|search)\\s+(.+)$").find(ascii)?.let {
            val query = originalNormalized
                .replace(Regex("^(tìm kiếm|tim kiem|tìm trên mạng|tim tren mang|google|search)\\s+"), "")
                .trim()
            if (query.isNotBlank()) {
                return localCall("web_search", buildJsonObject { put("query", query) })
            }
        }

        // 9. Simple open app ("mở youtube", "mở app zalo", "open settings")
        Regex("^(mo|bat|chay|open|launch)\\s+(ung dung\\s+|app\\s+)?(.+)$").find(ascii)?.let { match ->
            val appQuery = match.groupValues[3].trim()
            if (appQuery.isNotBlank() && appQuery.split(" ").size <= 4) {
                return localCall("open_app", buildJsonObject { put("query", appQuery) })
            }
        }

        return null
    }

    private fun hasContextualReference(paddedAscii: String): Boolean {
        val markers = listOf(
            " no ",
            " cai do ",
            " cai nay ",
            " vua nay ",
            " luc nay ",
            " vua roi ",
            " vua dat ",
            " them nua ",
            " giam nua ",
            " tang nua ",
            " mo lai ",
            " bat lai ",
            " tat di ",
            " turn it ",
            " open it ",
            " that app ",
            " that one "
        )
        return markers.any { paddedAscii.contains(it) }
    }

    private fun routeGlobalAction(ascii: String): ToolCall? {
        val action = when {
            ascii in setOf("quay lai", "tro lai", "back", "go back") -> "back"
            ascii in setOf("ve trang chu", "trang chu", "man hinh chinh", "ve man hinh chinh", "home", "go home") -> "home"
            ascii in setOf("da nhiem", "ung dung gan day", "recent", "recents") -> "recents"
            ascii in setOf("mo thong bao", "xem thong bao", "thanh thong bao", "notifications") -> "notifications"
            ascii in setOf("cai dat nhanh", "quick settings") -> "quick_settings"
            ascii in setOf("chup man hinh", "chup anh man hinh", "screenshot", "take screenshot") -> "screenshot"
            ascii in setOf("khoa man hinh", "tat man hinh", "lock screen") -> "lock_screen"
            else -> null
        } ?: return null

        return localCall("global_action", buildJsonObject { put("action", action) })
    }

    private fun routeVolume(ascii: String): ToolCall? {
        val stream = when {
            ascii.contains("chuong") || ascii.contains("ring") -> "ring"
            ascii.contains("bao thuc") || ascii.contains("alarm") -> "alarm"
            else -> "media"
        }

        if (Regex("^(tat tieng|tat am|im lang|mute)$").matches(ascii)) {
            return localCall(
                "adjust_volume",
                buildJsonObject {
                    put("stream", stream)
                    put("action", "mute")
                }
            )
        }

        if (ascii.contains("am luong") || ascii.contains("volume")) {
            val number = VietnameseTextNormalizer.parseNumber(ascii)
            if (ascii.contains("tang") || ascii.contains("len") || ascii.contains("to hon") || ascii.contains("up")) {
                return localCall(
                    "adjust_volume",
                    buildJsonObject {
                        put("stream", stream)
                        put("action", "up")
                    }
                )
            }
            if (ascii.contains("giam") || ascii.contains("xuong") || ascii.contains("nho hon") || ascii.contains("down")) {
                return localCall(
                    "adjust_volume",
                    buildJsonObject {
                        put("stream", stream)
                        put("action", "down")
                    }
                )
            }
            if (ascii.contains("tat")) {
                return localCall(
                    "adjust_volume",
                    buildJsonObject {
                        put("stream", stream)
                        put("action", "mute")
                    }
                )
            }
            if (number != null && number in 0..100) {
                return localCall(
                    "adjust_volume",
                    buildJsonObject {
                        put("stream", stream)
                        put("action", "set")
                        put("level", number)
                    }
                )
            }
        }
        return null
    }

    private fun routeBrightness(ascii: String): ToolCall? {
        if (!ascii.contains("do sang") && !ascii.contains("brightness") && !ascii.contains("man hinh sang")) {
            return null
        }
        val percent = when {
            ascii.contains("toi da") || ascii.contains("max") -> 100
            ascii.contains("thap nhat") || ascii.contains("min") -> 10
            else -> VietnameseTextNormalizer.parseNumber(ascii)?.coerceIn(0, 100)
        } ?: return null

        return localCall("set_brightness", buildJsonObject { put("percent", percent) })
    }

    private fun routeSettingsPanel(ascii: String): ToolCall? {
        val panel = when {
            Regex("^(mo|bat|tat|cai dat)\\s+(wifi|wi fi|mang)$").matches(ascii) -> "wifi"
            Regex("^(mo|bat|tat|cai dat)\\s+bluetooth$").matches(ascii) -> "bluetooth"
            Regex("^(mo|bat|tat|cai dat)\\s+(che do may bay|airplane).*$").matches(ascii) -> "airplane"
            Regex("^(mo\\s+)?cai dat\\s+(pin|battery)$").matches(ascii) -> "battery"
            Regex("^(mo\\s+)?cai dat\\s+(am thanh|sound)$").matches(ascii) -> "sound"
            Regex("^(mo\\s+)?cai dat\\s+(hien thi|man hinh|display)$").matches(ascii) -> "display"
            Regex("^(mo\\s+)?cai dat\\s+(tro nang|accessibility)$").matches(ascii) -> "accessibility"
            else -> null
        } ?: return null

        return localCall("open_settings_panel", buildJsonObject { put("panel", panel) })
    }

    private fun parseAlarmTime(phrase: String): Pair<Int, Int>? {
        val colonMatch = Regex("(\\d{1,2})\\s*[:h]\\s*(\\d{1,2})").find(phrase)
        var hour: Int?
        var minute = 0

        if (colonMatch != null) {
            hour = colonMatch.groupValues[1].toIntOrNull()
            minute = colonMatch.groupValues[2].toIntOrNull() ?: 0
        } else {
            val hourMatch = Regex("(\\d{1,2}|mot|hai|ba|bon|nam|sau|bay|tam|chin|muoi|muoi mot|muoi hai)\\s*gio").find(phrase)
                ?: return null
            hour = VietnameseTextNormalizer.parseNumber(hourMatch.groupValues[1])
            val afterHour = phrase.substring(hourMatch.range.last + 1).trim()
            minute = when {
                afterHour.contains("ruoi") -> 30
                else -> VietnameseTextNormalizer.parseNumber(afterHour) ?: 0
            }
        }

        if (hour == null) return null
        if ((phrase.contains("chieu") || phrase.contains("toi")) && hour in 1..11) {
            hour += 12
        }
        if (phrase.contains("dem") && hour == 12) {
            hour = 0
        }
        return if (hour in 0..23 && minute in 0..59) hour to minute else null
    }

    private fun localCall(name: String, args: kotlinx.serialization.json.JsonObject) = ToolCall(
        toolName = name,
        args = args,
        source = PlanSource.LOCAL_ROUTER
    )
}
