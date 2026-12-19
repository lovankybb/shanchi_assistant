package com.shanchi.assistant.execution.tools

import com.shanchi.assistant.brain.AppCatalog
import com.shanchi.assistant.core.model.RiskLevel
import com.shanchi.assistant.core.model.ToolResult
import com.shanchi.assistant.execution.AssistantTool
import com.shanchi.assistant.execution.IntentExecutor
import com.shanchi.assistant.execution.SystemControlExecutor
import com.shanchi.assistant.execution.accessibility.AccessibilityBridge
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

object CoreTools {

    fun createAll(
        appCatalog: AppCatalog,
        intentExecutor: IntentExecutor,
        systemExecutor: SystemControlExecutor
    ): List<AssistantTool> = listOf(
        OpenAppTool(appCatalog),
        SetAlarmTool(intentExecutor),
        SetTimerTool(intentExecutor),
        AdjustVolumeTool(systemExecutor),
        SetBrightnessTool(systemExecutor),
        ToggleFlashlightTool(systemExecutor),
        OpenSettingsPanelTool(intentExecutor),
        WebSearchTool(intentExecutor),
        DialPhoneTool(intentExecutor),
        DraftSmsTool(intentExecutor),
        GlobalActionTool(),
        SpeakReplyTool()
    )

    private fun JsonObject.str(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }

    private fun JsonObject.int(key: String): Int? =
        this[key]?.jsonPrimitive?.intOrNull
            ?: this[key]?.jsonPrimitive?.contentOrNull?.toIntOrNull()

    private fun JsonObject.bool(key: String): Boolean? =
        this[key]?.jsonPrimitive?.booleanOrNull
            ?: this[key]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()

    private class OpenAppTool(private val appCatalog: AppCatalog) : AssistantTool {
        override val name = "open_app"
        override val description = "Mở một ứng dụng đã cài trên điện thoại theo tên hoặc biệt danh tiếng Việt."
        override val defaultRiskLevel = RiskLevel.LOW
        override val parametersSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("query", buildJsonObject {
                    put("type", "string")
                    put("description", "Tên ứng dụng cần mở, ví dụ: YouTube, Zalo, Maps, Máy ảnh, Cài đặt.")
                })
            })
            put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("query")) })
        }

        override suspend fun execute(args: JsonObject): ToolResult {
            val query = args.str("query")
                ?: return ToolResult(name, false, "Mình chưa nghe rõ tên ứng dụng bạn muốn mở.")
            val app = appCatalog.findApp(query)
                ?: return ToolResult(name, false, "Mình chưa tìm thấy ứng dụng '$query' trên máy.")
            val outcome = appCatalog.launchAppDetailed(app)
            return when {
                outcome.launched -> ToolResult(name, true, "Đang mở ${app.label}.")
                outcome.userMessage != null -> ToolResult(name, false, outcome.userMessage)
                else -> ToolResult(name, false, "Không thể mở ứng dụng ${app.label}.")
            }
        }
    }

    private class SetAlarmTool(private val intentExecutor: IntentExecutor) : AssistantTool {
        override val name = "set_alarm"
        override val description = "Đặt báo thức mới trên ứng dụng Đồng hồ."
        override val defaultRiskLevel = RiskLevel.MEDIUM
        override val parametersSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("hour", buildJsonObject {
                    put("type", "integer")
                    put("description", "Giờ (0 đến 23).")
                })
                put("minute", buildJsonObject {
                    put("type", "integer")
                    put("description", "Phút (0 đến 59).")
                })
                put("label", buildJsonObject {
                    put("type", "string")
                    put("description", "Nhãn báo thức (tùy chọn).")
                })
            })
            put("required", buildJsonArray {
                add(kotlinx.serialization.json.JsonPrimitive("hour"))
                add(kotlinx.serialization.json.JsonPrimitive("minute"))
            })
        }

        override suspend fun execute(args: JsonObject): ToolResult {
            val hour = args.int("hour") ?: return ToolResult(name, false, "Thiếu giờ báo thức.")
            val minute = args.int("minute") ?: 0
            val label = args.str("label")
            val outcome = intentExecutor.setAlarmDetailed(hour, minute, label)
            val formatted = String.format("%02d:%02d", hour.coerceIn(0, 23), minute.coerceIn(0, 59))
            return when {
                outcome.launched -> ToolResult(name, true, "Đã đặt báo thức lúc $formatted.")
                outcome.userMessage != null -> ToolResult(name, false, outcome.userMessage)
                else -> ToolResult(name, false, "Không mở được ứng dụng đồng hồ để đặt báo thức.")
            }
        }
    }

    private class SetTimerTool(private val intentExecutor: IntentExecutor) : AssistantTool {
        override val name = "set_timer"
        override val description = "Đặt đồng hồ đếm ngược (hẹn giờ) theo số giây."
        override val defaultRiskLevel = RiskLevel.MEDIUM
        override val parametersSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("seconds", buildJsonObject {
                    put("type", "integer")
                    put("description", "Số giây đếm ngược.")
                })
                put("label", buildJsonObject {
                    put("type", "string")
                    put("description", "Ghi chú hẹn giờ (tùy chọn).")
                })
            })
            put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("seconds")) })
        }

        override suspend fun execute(args: JsonObject): ToolResult {
            val seconds = args.int("seconds")?.takeIf { it > 0 }
                ?: return ToolResult(name, false, "Số giây hẹn giờ chưa hợp lệ.")
            val label = args.str("label")
            val outcome = intentExecutor.setTimerDetailed(seconds, label)
            val human = formatDuration(seconds)
            return when {
                outcome.launched -> ToolResult(name, true, "Đã đặt hẹn giờ $human.")
                outcome.userMessage != null -> ToolResult(name, false, outcome.userMessage)
                else -> ToolResult(name, false, "Không mở được ứng dụng đồng hồ để hẹn giờ.")
            }
        }

        private fun formatDuration(totalSeconds: Int): String {
            val hours = totalSeconds / 3600
            val mins = (totalSeconds % 3600) / 60
            val secs = totalSeconds % 60
            return buildList {
                if (hours > 0) add("$hours giờ")
                if (mins > 0) add("$mins phút")
                if (secs > 0) add("$secs giây")
            }.joinToString(" ")
        }
    }

    private class AdjustVolumeTool(private val systemExecutor: SystemControlExecutor) : AssistantTool {
        override val name = "adjust_volume"
        override val description = "Điều chỉnh âm lượng phương tiện, nhạc chuông hoặc báo thức."
        override val defaultRiskLevel = RiskLevel.LOW
        override val parametersSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("stream", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(kotlinx.serialization.json.JsonPrimitive("media"))
                        add(kotlinx.serialization.json.JsonPrimitive("ring"))
                        add(kotlinx.serialization.json.JsonPrimitive("alarm"))
                    })
                })
                put("action", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(kotlinx.serialization.json.JsonPrimitive("up"))
                        add(kotlinx.serialization.json.JsonPrimitive("down"))
                        add(kotlinx.serialization.json.JsonPrimitive("mute"))
                        add(kotlinx.serialization.json.JsonPrimitive("set"))
                    })
                })
                put("level", buildJsonObject {
                    put("type", "integer")
                    put("description", "Phần trăm âm lượng 0..100 khi action=set.")
                })
            })
            put("required", buildJsonArray {
                add(kotlinx.serialization.json.JsonPrimitive("stream"))
                add(kotlinx.serialization.json.JsonPrimitive("action"))
            })
        }

        override suspend fun execute(args: JsonObject): ToolResult {
            val stream = args.str("stream") ?: "media"
            val action = args.str("action") ?: "up"
            val level = args.int("level")
            val (ok, msg) = systemExecutor.adjustVolume(stream, action, level)
            return ToolResult(name, ok, msg)
        }
    }

    private class SetBrightnessTool(private val systemExecutor: SystemControlExecutor) : AssistantTool {
        override val name = "set_brightness"
        override val description = "Chỉnh độ sáng màn hình theo phần trăm 0..100."
        override val defaultRiskLevel = RiskLevel.LOW
        override val parametersSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("percent", buildJsonObject {
                    put("type", "integer")
                    put("description", "Mức độ sáng từ 0 đến 100.")
                })
            })
            put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("percent")) })
        }

        override suspend fun execute(args: JsonObject): ToolResult {
            val percent = args.int("percent") ?: return ToolResult(name, false, "Thiếu mức độ sáng.")
            val (ok, msg) = systemExecutor.setBrightness(percent)
            return ToolResult(name, ok, msg)
        }
    }

    private class ToggleFlashlightTool(private val systemExecutor: SystemControlExecutor) : AssistantTool {
        override val name = "toggle_flashlight"
        override val description = "Bật hoặc tắt đèn pin (flash) của điện thoại."
        override val defaultRiskLevel = RiskLevel.LOW
        override val parametersSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("enabled", buildJsonObject {
                    put("type", "boolean")
                    put("description", "true để bật, false để tắt.")
                })
            })
        }

        override suspend fun execute(args: JsonObject): ToolResult {
            val enabled = args.bool("enabled")
            val (ok, msg) = systemExecutor.toggleFlashlight(enabled)
            return ToolResult(name, ok, msg)
        }
    }

    private class OpenSettingsPanelTool(private val intentExecutor: IntentExecutor) : AssistantTool {
        override val name = "open_settings_panel"
        override val description = "Mở bảng cài đặt nhanh cho wifi, bluetooth, chế độ máy bay, âm thanh, màn hình, pin hoặc trợ năng."
        override val defaultRiskLevel = RiskLevel.LOW
        override val parametersSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("panel", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(kotlinx.serialization.json.JsonPrimitive("wifi"))
                        add(kotlinx.serialization.json.JsonPrimitive("bluetooth"))
                        add(kotlinx.serialization.json.JsonPrimitive("airplane"))
                        add(kotlinx.serialization.json.JsonPrimitive("sound"))
                        add(kotlinx.serialization.json.JsonPrimitive("display"))
                        add(kotlinx.serialization.json.JsonPrimitive("battery"))
                        add(kotlinx.serialization.json.JsonPrimitive("accessibility"))
                        add(kotlinx.serialization.json.JsonPrimitive("home"))
                    })
                })
            })
            put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("panel")) })
        }

        override suspend fun execute(args: JsonObject): ToolResult {
            val panel = args.str("panel") ?: "home"
            val (ok, msg) = intentExecutor.openSettingsPanel(panel)
            return ToolResult(name, ok, msg)
        }
    }

    private class WebSearchTool(private val intentExecutor: IntentExecutor) : AssistantTool {
        override val name = "web_search"
        override val description = "Tìm kiếm thông tin trên mạng bằng trình duyệt hoặc công cụ tìm kiếm."
        override val defaultRiskLevel = RiskLevel.LOW
        override val parametersSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("query", buildJsonObject {
                    put("type", "string")
                    put("description", "Từ khóa cần tìm kiếm.")
                })
            })
            put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("query")) })
        }

        override suspend fun execute(args: JsonObject): ToolResult {
            val query = args.str("query") ?: return ToolResult(name, false, "Thiếu từ khóa tìm kiếm.")
            val outcome = intentExecutor.webSearchDetailed(query)
            return when {
                outcome.launched -> ToolResult(name, true, "Đang tìm kiếm '$query'.")
                outcome.userMessage != null -> ToolResult(name, false, outcome.userMessage)
                else -> ToolResult(name, false, "Không mở được công cụ tìm kiếm.")
            }
        }
    }

    private class DialPhoneTool(private val intentExecutor: IntentExecutor) : AssistantTool {
        override val name = "dial_phone"
        override val description = "Mở màn hình quay số hoặc gọi điện trực tiếp tới một số điện thoại."
        override val defaultRiskLevel = RiskLevel.MEDIUM
        override val parametersSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("phoneNumber", buildJsonObject {
                    put("type", "string")
                    put("description", "Số điện thoại cần gọi.")
                })
                put("directCall", buildJsonObject {
                    put("type", "boolean")
                    put("description", "true để gọi trực tiếp (cần xác nhận), false để mở màn quay số.")
                })
            })
            put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("phoneNumber")) })
        }

        override fun resolveRiskLevel(args: JsonObject): RiskLevel =
            if (args.bool("directCall") == true) RiskLevel.HIGH else RiskLevel.MEDIUM

        override fun describeConfirmation(args: JsonObject): String {
            val number = args.str("phoneNumber") ?: "số này"
            return "Bạn có chắc muốn gọi trực tiếp tới số $number không?"
        }

        override suspend fun execute(args: JsonObject): ToolResult {
            val number = args.str("phoneNumber")
                ?: return ToolResult(name, false, "Mình chưa có số điện thoại để gọi.")
            val directCall = args.bool("directCall") == true
            val (ok, msg) = intentExecutor.dial(number, directCall)
            return ToolResult(name, ok, msg)
        }
    }

    private class DraftSmsTool(private val intentExecutor: IntentExecutor) : AssistantTool {
        override val name = "draft_sms"
        override val description = "Soạn sẵn tin nhắn SMS trong ứng dụng Tin nhắn (không tự gửi)."
        override val defaultRiskLevel = RiskLevel.MEDIUM
        override val parametersSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("phoneNumber", buildJsonObject {
                    put("type", "string")
                    put("description", "Số điện thoại người nhận (tùy chọn).")
                })
                put("message", buildJsonObject {
                    put("type", "string")
                    put("description", "Nội dung tin nhắn cần soạn.")
                })
            })
            put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("message")) })
        }

        override suspend fun execute(args: JsonObject): ToolResult {
            val message = args.str("message")
                ?: return ToolResult(name, false, "Mình chưa có nội dung tin nhắn.")
            val number = args.str("phoneNumber")
            val outcome = intentExecutor.draftSmsDetailed(number, message)
            return when {
                outcome.launched -> ToolResult(name, true, "Đã mở màn hình soạn tin nhắn.")
                outcome.userMessage != null -> ToolResult(name, false, outcome.userMessage)
                else -> ToolResult(name, false, "Không mở được ứng dụng tin nhắn.")
            }
        }
    }

    private class GlobalActionTool : AssistantTool {
        override val name = "global_action"
        override val description = "Thực hiện thao tác điều hướng hệ thống qua Accessibility: back, home, recents, notifications, quick_settings, screenshot, lock_screen."
        override val defaultRiskLevel = RiskLevel.LOW
        override val parametersSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("action", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(kotlinx.serialization.json.JsonPrimitive("back"))
                        add(kotlinx.serialization.json.JsonPrimitive("home"))
                        add(kotlinx.serialization.json.JsonPrimitive("recents"))
                        add(kotlinx.serialization.json.JsonPrimitive("notifications"))
                        add(kotlinx.serialization.json.JsonPrimitive("quick_settings"))
                        add(kotlinx.serialization.json.JsonPrimitive("screenshot"))
                        add(kotlinx.serialization.json.JsonPrimitive("lock_screen"))
                    })
                })
            })
            put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("action")) })
        }

        override suspend fun execute(args: JsonObject): ToolResult {
            val action = args.str("action") ?: return ToolResult(name, false, "Thiếu thao tác điều hướng.")
            val (ok, msg) = AccessibilityBridge.performGlobalAction(action)
            return ToolResult(name, ok, msg)
        }
    }

    private class SpeakReplyTool : AssistantTool {
        override val name = "speak_reply"
        override val description = "Trả lời người dùng bằng giọng nói khi không cần thực thi tác vụ hệ thống."
        override val defaultRiskLevel = RiskLevel.LOW
        override val parametersSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("text", buildJsonObject {
                    put("type", "string")
                    put("description", "Câu trả lời ngắn gọn bằng tiếng Việt.")
                })
            })
            put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("text")) })
        }

        override suspend fun execute(args: JsonObject): ToolResult {
            val text = args.str("text") ?: ""
            return ToolResult(name, true, text)
        }
    }
}
