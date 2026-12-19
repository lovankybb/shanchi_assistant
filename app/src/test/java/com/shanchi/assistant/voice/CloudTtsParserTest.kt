package com.shanchi.assistant.voice

import com.shanchi.assistant.brain.llm.GeminiHttpHelper
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class CloudTtsParserTest {

    @Test
    fun sanitizeForSpeechStripsMarkdownFormatting() {
        val raw = """
            ### Xin chào!
            - **Bước 1:** Mở [YouTube](https://youtube.com)
            - *Bước 2:* Chạy `lệnh` ~~cũ~~
        """.trimIndent()
        val sanitized = SpeechTextFormatter.sanitizeForSpeech(raw)
        assertEquals("Xin chào!. Bước 1: Mở YouTube. Bước 2: Chạy lệnh cũ", sanitized)
    }

    @Test
    fun chunkForTtsSplitsLongTextAtBoundaries() {
        val sentence = "Đây là một câu kiểm tra độ dài văn bản tiếng Việt. "
        val longText = sentence.repeat(10)
        val chunks = SpeechTextFormatter.chunkForTts(longText, maxLength = 120)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 120 && it.isNotBlank() })
        assertEquals(longText.trim(), chunks.joinToString(" "))
    }

    @Test
    fun parsesGeminiAudioResponse() {
        val samplePcm = byteArrayOf(1, 2, 3, 4, 5, 6)
        val encoded = java.util.Base64.getEncoder().encodeToString(samplePcm)
        val raw = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      {
                        "inlineData": {
                          "mimeType": "audio/L16;codec=pcm;rate=24000",
                          "data": "$encoded"
                        }
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val parsed = CloudTtsEngine.parseGeminiAudioResponse(raw)
        assertTrue(parsed.isSuccess)
        val payload = parsed.getOrThrow()
        assertEquals("audio/L16;codec=pcm;rate=24000", payload.mimeType)
        assertArrayEquals(samplePcm, payload.bytes)
    }

    @Test
    fun parsesPcmSampleRateFromMimeType() {
        assertEquals(24_000, CloudTtsEngine.parsePcmSampleRate("audio/L16;codec=pcm;rate=24000"))
        assertEquals(16_000, CloudTtsEngine.parsePcmSampleRate("audio/pcm; rate=16000"))
        assertEquals(24_000, CloudTtsEngine.parsePcmSampleRate("audio/pcm"))
        assertEquals(24_000, CloudTtsEngine.parsePcmSampleRate(null))
    }

    @Test
    fun parsesWavAudioWithExtraMetadataChunk() {
        val pcm = byteArrayOf(10, 0, 20, 0, 30, 0, 40, 0)
        val wav = buildWavWithListChunk(sampleRate = 22_050, channels = 1, bitsPerSample = 16, pcm = pcm)

        val parsed = CloudTtsEngine.parseWavAudio(wav)
        assertNotNull(parsed)
        assertEquals(22_050, parsed!!.sampleRate)
        assertEquals(1, parsed.channels)
        assertEquals(16, parsed.bitsPerSample)
        assertEquals(pcm.size, parsed.pcmLength)
        assertArrayEquals(pcm, wav.copyOfRange(parsed.pcmOffset, parsed.pcmOffset + parsed.pcmLength))
    }

    @Test
    fun rejectsNonWavBytes() {
        assertNull(CloudTtsEngine.parseWavAudio(byteArrayOf(1, 2, 3, 4)))
        assertNull(CloudTtsEngine.parseWavAudio("ID3\u0003\u0000\u0000".toByteArray()))
    }

    @Test
    fun buildsExpectedGeminiAndOpenAiPayloads() {
        val geminiBody = CloudTtsEngine.buildGeminiTtsRequestBody("Xin chào", "Aoede")
        val genConfig = geminiBody["generationConfig"]!!.jsonObject
        assertEquals("AUDIO", genConfig["responseModalities"]!!.jsonArray[0].jsonPrimitive.content)
        val voiceName = genConfig["speechConfig"]!!.jsonObject["voiceConfig"]!!.jsonObject["prebuiltVoiceConfig"]!!.jsonObject["voiceName"]!!.jsonPrimitive.content
        assertEquals("Aoede", voiceName)

        assertEquals("https://api.openai.com/v1/audio/speech", CloudTtsEngine.resolveOpenAiSpeechUrl("https://api.openai.com/v1/chat/completions"))
        assertEquals("nova", CloudTtsEngine.mapOpenAiVoice("Kore"))
        assertEquals("shimmer", CloudTtsEngine.mapOpenAiVoice("Aoede"))
        assertEquals("alloy", CloudTtsEngine.mapOpenAiVoice("alloy"))
    }

    @Test
    fun geminiHttpHelperSkips404FallbackWhenDisabled() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setBody("""{"error":{"code":404,"message":"tts model not found"}}""")
        )
        server.start()
        try {
            val result = GeminiHttpHelper.executeGenerateContent(
                apiKey = "test-key",
                model = CloudTtsEngine.GEMINI_TTS_MODEL,
                bodyJson = buildJsonObject {},
                baseUrl = server.url("/").toString().trimEnd('/'),
                fallbackToDefaultOn404 = false
            )
            assertTrue(result.isFailure)
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    private fun buildWavWithListChunk(
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        pcm: ByteArray
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val listPayload = byteArrayOf('I'.code.toByte(), 'N'.code.toByte(), 'F'.code.toByte(), 'O'.code.toByte())
        val totalSize = 4 + (8 + 16) + (8 + listPayload.size) + (8 + pcm.size)

        out.write("RIFF".toByteArray())
        writeIntLe(out, totalSize)
        out.write("WAVE".toByteArray())

        out.write("fmt ".toByteArray())
        writeIntLe(out, 16)
        writeShortLe(out, 1) // PCM
        writeShortLe(out, channels)
        writeIntLe(out, sampleRate)
        writeIntLe(out, byteRate)
        writeShortLe(out, blockAlign)
        writeShortLe(out, bitsPerSample)

        out.write("LIST".toByteArray())
        writeIntLe(out, listPayload.size)
        out.write(listPayload)

        out.write("data".toByteArray())
        writeIntLe(out, pcm.size)
        out.write(pcm)

        return out.toByteArray()
    }

    private fun writeIntLe(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value shr 8) and 0xFF)
        out.write((value shr 16) and 0xFF)
        out.write((value shr 24) and 0xFF)
    }

    private fun writeShortLe(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value shr 8) and 0xFF)
    }
}
