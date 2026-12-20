package com.shanchi.assistant.brain

import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FastLocalRouterTest {

    private val router = FastLocalRouter()

    @Test
    fun routesFlashlightCommands() {
        val on = router.tryRoute("Bật đèn pin")
        assertNotNull(on)
        assertEquals("toggle_flashlight", on!!.toolName)
        assertTrue(on.args["enabled"]!!.jsonPrimitive.boolean)

        val off = router.tryRoute("tat den pin")
        assertNotNull(off)
        assertEquals(false, off!!.args["enabled"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun routesGlobalActions() {
        assertEquals("back", router.tryRoute("Quay lại")?.args?.get("action")?.jsonPrimitive?.content)
        assertEquals("home", router.tryRoute("Về trang chủ")?.args?.get("action")?.jsonPrimitive?.content)
        assertEquals("screenshot", router.tryRoute("Chụp màn hình")?.args?.get("action")?.jsonPrimitive?.content)
        assertEquals("notifications", router.tryRoute("Mở thông báo")?.args?.get("action")?.jsonPrimitive?.content)
    }

    @Test
    fun routesVolumeAndBrightness() {
        val up = router.tryRoute("Tăng âm lượng")
        assertEquals("adjust_volume", up?.toolName)
        assertEquals("up", up?.args?.get("action")?.jsonPrimitive?.content)

        val set = router.tryRoute("Âm lượng 30 phần trăm")
        assertEquals("set", set?.args?.get("action")?.jsonPrimitive?.content)
        assertEquals(30, set?.args?.get("level")?.jsonPrimitive?.int)

        val brightness = router.tryRoute("Giảm độ sáng xuống 40 phần trăm")
        assertEquals("set_brightness", brightness?.toolName)
        assertEquals(40, brightness?.args?.get("percent")?.jsonPrimitive?.int)
    }

    @Test
    fun routesTimerAlarmAndSettings() {
        val timer = router.tryRoute("Hẹn giờ 5 phút")
        assertEquals("set_timer", timer?.toolName)
        assertEquals(300, timer?.args?.get("seconds")?.jsonPrimitive?.int)

        val alarm = router.tryRoute("Đặt báo thức 7 giờ rưỡi")
        assertEquals("set_alarm", alarm?.toolName)
        assertEquals(7, alarm?.args?.get("hour")?.jsonPrimitive?.int)
        assertEquals(30, alarm?.args?.get("minute")?.jsonPrimitive?.int)

        val wifi = router.tryRoute("Mở wifi")
        assertEquals("open_settings_panel", wifi?.toolName)
        assertEquals("wifi", wifi?.args?.get("panel")?.jsonPrimitive?.content)
    }

    @Test
    fun routesOpenAppAndDefersSearchQueriesToModel() {
        val openApp = router.tryRoute("Mở ứng dụng YouTube")
        assertEquals("open_app", openApp?.toolName)
        assertEquals("youtube", openApp?.args?.get("query")?.jsonPrimitive?.content)

        assertNull(router.tryRoute("Tìm kiếm thời tiết Hà Nội"))
        assertNull(router.tryRoute("Tìm trên mạng giá vàng hôm nay"))
        assertNull(router.tryRoute("Google cách nấu phở bò"))
        assertNull(router.tryRoute("Search Kotlin coroutines"))
    }

    @Test
    fun defersCompoundAndNaturalLanguageCommandsToLlm() {
        assertNull(router.tryRoute("Tắt đèn pin rồi mở máy ảnh"))
        assertNull(router.tryRoute("Hôm nay trời có mưa không bạn ơi"))
        assertNull(router.tryRoute("Nhắn tin cho mẹ bảo tối nay con về muộn"))
    }

    @Test
    fun defersContextualFollowUpsToLlm() {
        assertNull(router.tryRoute("Tắt nó đi"))
        assertNull(router.tryRoute("Mở lại cái đó"))
        assertNull(router.tryRoute("Mở app vừa nãy"))
        assertNull(router.tryRoute("Tăng thêm nữa"))
    }
}
