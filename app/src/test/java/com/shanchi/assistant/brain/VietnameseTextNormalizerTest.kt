package com.shanchi.assistant.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VietnameseTextNormalizerTest {

    @Test
    fun stripDiacriticsHandlesVietnameseCharacters() {
        assertEquals("mo den pin va chup man hinh", VietnameseTextNormalizer.stripDiacritics("Mở đèn pin và chụp màn hình!"))
        assertEquals("dong ho bao thuc", VietnameseTextNormalizer.stripDiacritics("Đồng hồ báo thức"))
    }

    @Test
    fun parseNumberHandlesDigitsAndWords() {
        assertEquals(30, VietnameseTextNormalizer.parseNumber("âm lượng 30 phần trăm"))
        assertEquals(50, VietnameseTextNormalizer.parseNumber("năm mươi phần trăm"))
        assertEquals(25, VietnameseTextNormalizer.parseNumber("hai mươi lăm"))
        assertEquals(100, VietnameseTextNormalizer.parseNumber("một trăm"))
        assertEquals(5, VietnameseTextNormalizer.parseNumber("năm phần trăm"))
        assertEquals(0, VietnameseTextNormalizer.parseNumber("không phần trăm"))
        assertNull(VietnameseTextNormalizer.parseNumber("không có số"))
    }

    @Test
    fun parseDurationSecondsHandlesCommonFormats() {
        assertEquals(300, VietnameseTextNormalizer.parseDurationSeconds("5 phút"))
        assertEquals(5400, VietnameseTextNormalizer.parseDurationSeconds("1 tiếng rưỡi"))
        assertEquals(1800, VietnameseTextNormalizer.parseDurationSeconds("nửa tiếng"))
        assertEquals(90, VietnameseTextNormalizer.parseDurationSeconds("1 phút 30 giây"))
        assertNull(VietnameseTextNormalizer.parseDurationSeconds("bật nhạc đi"))
    }
}
